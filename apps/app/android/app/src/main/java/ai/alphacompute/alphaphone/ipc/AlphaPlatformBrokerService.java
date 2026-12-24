package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaCoreSignInHost;
import ai.alphacompute.alphaphone.AlphaCoreSpeechHost;
import ai.alphacompute.alphaphone.AlphaGoogleReturnActivity;
import ai.alphacompute.alphaphone.AlphaHeadlessPhoneStatus;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaWorkflowNotices;
import ai.alphacompute.alphaphone.BillingReturn;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.InboxNoticeDelivery;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService;
import ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaBrowserDraftSource;
import ai.alphacompute.ipc.IAlphaCameraCaptureSource;
import ai.alphacompute.ipc.IAlphaCarrierVisit;
import ai.alphacompute.ipc.IAlphaCloudCallback;
import ai.alphacompute.ipc.IAlphaEventCallback;
import ai.alphacompute.ipc.IAlphaPlatformBroker;
import ai.alphacompute.ipc.IAlphaSavedNoteVisit;
import ai.alphacompute.ipc.IAlphaWorkflowNoticeVisit;
import ai.alphacompute.ipc.PfdStreams;
import ai.alphacompute.ipc.SavedNoteSpeech;
import ai.eliza.os.agent.AgentConfig;
import ai.eliza.plugins.securestore.nativeonly.SecureSlotPolicy.Caller;
import ai.eliza.plugins.securestore.nativeonly.SecureSlotPolicy.ExchangeOutcome;
import ai.eliza.plugins.securestore.nativeonly.SecureSlots;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import ai.eliza.plugins.signin.CloudRequests;
import ai.eliza.os.agent.AgentDirectories;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.LargeBodyGrant;
import android.Manifest;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteCallbackList;
import android.os.RemoteException;
import android.provider.Settings;
import androidx.core.content.ContextCompat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Signature-protected Binder broker anchoring Cloud custody, Sign-In state, SecureStore slots, and Google consent in AlphaCore. */
public final class AlphaPlatformBrokerService extends Service {
    private static final String CAPACITOR_CONFIG = "capacitor.config.json";
    private static final int MAX_CLOUD_REPLY_BYTES = 64 * 1024 * 1024;
    private static final long CORE_SPEECH_TIMEOUT_MS = 15_000L;

    private volatile AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
    private volatile boolean destroyed;
    private final ExecutorService workers = PfdStreams.newBoundedDaemonPool(4, 64, "AlphaPlatformBroker");
    private final RemoteCallbackList<IAlphaEventCallback> signInObservers = new RemoteCallbackList<>();
    private final Map<AlphaBrokerSpeech.Client, AlphaBrokerSpeech> speechClients = new LinkedHashMap<>();
    private final Handler platformEvents = new Handler(Looper.getMainLooper());
    private long signInEventSeq;
    private final AtomicBoolean recognizingSavedNote = new AtomicBoolean(false);

    private LargeBodyGrant grants;
    private CloudRequestPolicy cloudPolicy;
    private CloudRequests cloudRequests;
    private final ConcurrentHashMap<String, String> activeCloudCalls = new ConcurrentHashMap<>();
    private AlphaCoreSpeechHost savedNoteHost;
    private AutoCloseable speechLockSubscription;
    private AutoCloseable signInSubscription;
    private AutoCloseable signInHostSubscription;
    private AutoCloseable billingReturnSubscription;
    private AutoCloseable localLlmProgressSubscription;

    private final IAlphaPlatformBroker.Stub binder = new IAlphaPlatformBroker.Stub() {
        @Override public void cloudRequest(
            String callId,
            String method,
            String path,
            String queryJson,
            String headersJson,
            byte[] inlineBody,
            ParcelFileDescriptor bodyFd,
            String expectedCredentialId,
            String expectedSessionCredentialId,
            IAlphaCloudCallback cb
        ) {
            if (cb == null) {
                closeQuietly(bodyFd);
                return;
            }
            if (destroyed) {
                closeQuietly(bodyFd);
                notifyCloudError(cb, callId, "network", "Broker shutting down");
                return;
            }
            String callingPkg = verifyPackageOrNull();
            if (callingPkg == null) {
                closeQuietly(bodyFd);
                notifyCloudError(cb, callId, AlphaIpcContract.CLOUD_NOT_LISTED, "Caller signature rejected");
                return;
            }
            if (!policy.isCloudRouteAllowed(callingPkg, path)) {
                closeQuietly(bodyFd);
                notifyCloudError(cb, callId, AlphaIpcContract.CLOUD_NOT_LISTED, "Cloud route not permitted for " + callingPkg);
                return;
            }
            if (cloudRequests == null) {
                closeQuietly(bodyFd);
                notifyCloudError(cb, callId, AlphaIpcContract.CLOUD_NOT_CONFIGURED, "Cloud policy not loaded");
                return;
            }
            String target = buildTarget(path, queryJson);
            if (target == null || method == null || method.isBlank()) {
                closeQuietly(bodyFd);
                notifyCloudError(cb, callId, AlphaIpcContract.CLOUD_INVALID_REQUEST, "Invalid cloud request");
                return;
            }
            Map<String, String> headers = parseStringMap(headersJson);
            int uid = Binder.getCallingUid();
            String verb = method.toUpperCase(Locale.ROOT);
            CloudScope scope;
            boolean drive = DriveCloudRequest.CALLER.equals(callingPkg);
            try {
                var custody = DeviceCustody.cloud(AlphaPlatformBrokerService.this, BuildConfig.CLOUD_API_ORIGIN);
                boolean bound = residentBound(callingPkg, expectedCredentialId);
                var resident = bound ? AlphaAgentService.servingSession(AlphaPlatformBrokerService.this) : null;
                String expected = expectedCredentialId;
                if (bound) {
                    if (expectedSessionCredentialId != null) throw new SecurityException("Unexpected billing session");
                    expected = residentCredential(resident, expected, custody.credentials().state().custody());
                } else if (isGoogleDisconnect(verb, target)) {
                    expected = InboxNoticeDelivery.disconnectCredential(AlphaPlatformBrokerService.this, expected);
                }
                scope = new CloudScope(custody, () -> cloudCallerCurrent(uid, callingPkg, cb)
                    && (!bound || resident.equals(AlphaAgentService.servingSession(AlphaPlatformBrokerService.this))),
                    expected, expectedSessionCredentialId);
            } catch (RuntimeException unavailable) {
                closeQuietly(bodyFd);
                rejectStaleCloud(cb, callId);
                return;
            }
            Runnable task = PfdStreams.pfdTask(
                bodyFd,
                () -> executeCloud(callId, verb, target, inlineBody, bodyFd, scope, cb,
                    body -> sendCloud(scope, callingPkg, callId, verb, target, headers,
                        drive ? DriveCloudRequest.checkedBody(verb, path, queryJson, headersJson, body) : body, cb)),
                () -> notifyCloudError(cb, callId, "network", "Broker shutting down")
            );
            try {
                workers.execute(task);
            } catch (RejectedExecutionException shuttingDown) {
                closeQuietly(bodyFd);
                notifyCloudError(cb, callId, "network", "Broker shutting down");
            }
        }

        @Override public boolean cancelCloudRequest(String callId) {
            String token = activeCloudCalls.get(requireAuthorizedPackage() + ":" + callId);
            return token != null && cloudRequests.cancel(token);
        }

        @Override public String signInCall(String method, String argsJson) {
            String callingPkg = requireAuthorizedPackage();
            if (!policy.isSignInMethodAllowed(callingPkg, method)
                    || ("signOut".equals(method) && AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(callingPkg)
                        && !policy.isLifecycleCommandAllowed(callingPkg))) {
                return signInError("rejected", "Sign-in method not permitted for " + callingPkg);
            }
            return handleSignInMethod(callingPkg, method, argsJson);
        }

        @Override public String secureStoreCall(String op, String key, String expected, String value) {
            String callingPkg = requireAuthorizedPackage();
            if ("status".equals(op)) {
                return handleSecureStoreStatus();
            }
            if (!policy.isSecureStoreSlotAllowed(callingPkg, key)) {
                return secureStoreFailure(AlphaIpcContract.SECURE_DENIED, null);
            }
            return handleSecureStoreOp(op, key, expected, value);
        }

        @Override public boolean setAgentGoogleConsent(boolean gmailChanges, boolean calendarEdits) {
            String callingPkg = requireAuthorizedPackage();
            if (!policy.isGoogleConsentAllowed(callingPkg)) {
                throw new SecurityException("Google consent change not permitted for " + callingPkg);
            }
            return googleConsentCallerCurrent() && keepGoogleConsent(gmailChanges, calendarEdits);
        }

        @Override public boolean setAgentGoogleConsentForAccount(
                String expectedCredentialId, boolean gmailChanges, boolean calendarEdits, boolean driveChanges) {
            String callingPkg = requireAuthorizedPackage();
            if (!policy.isGoogleConsentAllowed(callingPkg)) {
                throw new SecurityException("Google consent change not permitted for " + callingPkg);
            }
            return googleConsentCallerCurrent()
                && AlphaAgentService.keepForAccount(AlphaPlatformBrokerService.this, expectedCredentialId,
                    new AgentConfig.GoogleConsent(gmailChanges, calendarEdits, driveChanges));
        }

        @Override public String diagnosticsFactsJson() {
            requireAuthorizedPackage();
            return buildDiagnosticsFactsJson();
        }

        // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
        @Override public String workflowNoticeCall(String method, String argsJson, long expectedEpoch, IAlphaWorkflowNoticeVisit visit) {
            String caller = requireAuthorizedPackage();
            int uid = Binder.getCallingUid();
            if (destroyed || !BuildConfig.ALPHA_CORE_HEADLESS || !AlphaWorkflowNotices.caller(caller)
                || !android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(uid))
                || !AlphaCameraCaptureHandoff.signedOnlyPackage(AlphaPlatformBrokerService.this, uid, caller)) {
                return pluginErrorEnvelope("UNAUTHORIZED", "Workflow notices require Workflows");
            }
            long identity = Binder.clearCallingIdentity();
            try {
                var result = AlphaWorkflowNotices.call(AlphaPlatformBrokerService.this, caller, method,
                    new JSONObject(argsJson), expectedEpoch, visit);
                return new JSONObject().put("ok", true).put("result", result).toString();
            } catch (Exception unavailable) {
                return pluginErrorEnvelope("UNAVAILABLE", "Workflow notices require the current unlocked visit");
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
        @Override public String readCarrierSetup(boolean eidOnly, IAlphaCarrierVisit visit) {
            String caller = requireAuthorizedPackage();
            int uid = Binder.getCallingUid();
            var context = AlphaPlatformBrokerService.this;
            if (visit == null || destroyed
                || !android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(uid))
                || !AlphaCameraCaptureHandoff.signedOnlyPackage(context, uid, caller)) {
                return pluginErrorEnvelope("UNAUTHORIZED", "Carrier identifiers require Settings");
            }
            long identity = Binder.clearCallingIdentity();
            try {
                var result = AlphaCorePluginDispatch.readCarrierSetup(context, caller, eidOnly, () -> {
                    try {
                        return !destroyed && AlphaIpcContract.isInteractiveAndUnlocked(context) && visit.current();
                    } catch (RemoteException unavailable) {
                        return false;
                    }
                });
                return new JSONObject().put("ok", true).put("result", result).toString();
            } catch (JSONException | RuntimeException unavailable) {
                return pluginErrorEnvelope("UNAVAILABLE", "Carrier identifiers require the current unlocked visit");
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }

        @Override public String corePluginCall(String pluginName, String method, String argsJson) {
            String callingPkg = requireAuthorizedPackage();
            if (pluginName == null || pluginName.isBlank() || method == null || method.isBlank()) {
                return pluginErrorEnvelope("INVALID", "Plugin name and method are required");
            }
            if (AlphaIpcContract.IMPORTED_MESSAGES_DRAFT_PLUGIN.equals(pluginName)) {
                if (!policy.isImportedMessagesDraftPresenceAllowed(callingPkg, method)) {
                    return pluginErrorEnvelope("UNAUTHORIZED", "Installed Messages draft check not permitted");
                }
                try {
                    return AlphaCorePluginDispatch.importedMessagesDraftPresence(AlphaPlatformBrokerService.this, argsJson);
                } catch (JSONException | IllegalArgumentException invalid) {
                    return pluginErrorEnvelope("INVALID", "Invalid installed Messages draft check");
                }
            }
            if ("AlphaDevice".equals(pluginName) && "setAgentGoogleConsent".equals(method)
                && (!policy.isGoogleConsentAllowed(callingPkg) || !googleConsentCallerCurrent())) {
                return pluginErrorEnvelope("UNAUTHORIZED", "Google consent change not permitted for " + callingPkg);
            }
            if ("AlphaDevice".equals(pluginName)
                && ("installUpdate".equals(method) || "continueUpdate".equals(method))
                && !isUpdateControlAllowed(callingPkg)) {
                return pluginErrorEnvelope("UNAUTHORIZED", "App update controls are restricted to Alpha Settings");
            }
            if (("ElizaDirectLlm".equals(pluginName) || "ElizaDirectVoice".equals(pluginName))
                && !isDirectConfigControlAllowed(callingPkg)) {
                return pluginErrorEnvelope("UNAUTHORIZED", "Direct provider key controls are restricted to Alpha Settings");
            }
            if ("AlphaVoiceCloud".equals(pluginName) && "transcribeSavedNote".equals(method)) {
                return pluginErrorEnvelope("UNAUTHORIZED", "A saved note must supply its owned audio window");
            }
            if ("AlphaVoiceCloud".equals(pluginName) || "ElizaCloudSpeech".equals(pluginName)) {
                return invokeSpeechPluginSync(speechClient(callingPkg), pluginName, method, argsJson);
            }
            return AlphaCorePluginDispatch.invokeSyncJson(
                AlphaPlatformBrokerService.this,
                policy,
                callingPkg,
                pluginName,
                method,
                argsJson
            );
        }

        @Override public String transcribeSavedNoteWindow(String request, ParcelFileDescriptor audio, int bytes, IAlphaSavedNoteVisit visit) {
            try (audio) {
                if (!SavedNoteSpeech.admits(verifyPackageOrNull(), request, bytes) || audio == null || visit == null) {
                    return pluginErrorEnvelope("UNAUTHORIZED", "The Notes recording window was refused");
                }
                if (!recognizingSavedNote.compareAndSet(false, true)) {
                    return pluginErrorEnvelope("BUSY", "A Notes recording is already being transcribed");
                }
                try {
                    return recognizeSavedNoteWindow(request, audio, bytes, visit);
                } finally {
                    recognizingSavedNote.set(false);
                }
            } catch (IOException unavailable) {
                return pluginErrorEnvelope("UNAVAILABLE", "The Notes recording window is unavailable");
            }
        }

        @Override public void registerSignInObserver(IAlphaEventCallback cb) {
            requireAuthorizedPackage();
            if (cb != null) {
                signInObservers.register(cb);
            }
        }

        @Override public void unregisterSignInObserver(IAlphaEventCallback cb) {
            requireAuthorizedPackage();
            if (cb != null) {
                signInObservers.unregister(cb);
            }
        }

        @Override public void registerSpeechObserver(IAlphaEventCallback cb) {
            AlphaBrokerSpeech client = speechClient(requireAuthorizedPackage());
            if (cb != null) client.register(cb);
        }

        @Override public void unregisterSpeechObserver(IAlphaEventCallback cb) {
            AlphaBrokerSpeech client = speechClient(requireAuthorizedPackage());
            if (cb != null) client.unregister(cb);
        }

        @Override public boolean launchSiblingApp(String targetPackage, String uri, String extrasJson) {
            requireAuthorizedPackage();
            return AlphaCorePluginDispatch.launchSiblingApp(
                AlphaPlatformBrokerService.this,
                policy,
                targetPackage,
                uri,
                extrasJson
            );
        }

        @Override public boolean openCameraCapture(String claim, String kind, IAlphaCameraCaptureSource source) {
            if (destroyed || !AlphaCameraCaptureHandoff.signedOnlyPackage(
                AlphaPlatformBrokerService.this, Binder.getCallingUid(), AlphaCameraCaptureHandoff.CAMERA_PACKAGE)) return false;
            return AlphaCorePluginDispatch.launchCameraCapture(AlphaPlatformBrokerService.this, claim, kind, source,
                new IAlphaActionCallback.Stub() {
                    @Override public void onResult(String id, boolean switched, String result, String error) {}
                });
        }

        @Override public boolean openAlphaOverlay(String entrySource, String initialQuery, boolean startVoice) {
            requireAuthorizedPackage();
            return AlphaCorePluginDispatch.openAlphaOverlay(
                AlphaPlatformBrokerService.this,
                entrySource,
                initialQuery,
                startVoice
            );
        }

        @Override public String beginBrowserDraft(String ownerScope, long epoch) {
            if (!browserCaller() || ownerScope == null || epoch <= 0L) return null;
            return onOverlayMain(() -> {
                var controller = AlphaFloatingOverlayController.shared(AlphaPlatformBrokerService.this);
                String ticket = controller.beginBrowserDraft(ownerScope, epoch);
                if (ticket != null) AlphaFloatingOverlayService.start(AlphaPlatformBrokerService.this);
                return ticket;
            });
        }

        @Override public boolean commitBrowserDraft(String ticket, IAlphaBrowserDraftSource source) {
            if (!browserCaller() || ticket == null || ticket.length() != 36 || source == null) return false;
            if (!Boolean.TRUE.equals(onOverlayMain(() -> AlphaFloatingOverlayController
                .shared(AlphaPlatformBrokerService.this).claimBrowserDraft(ticket)))) return false;
            String words = readBrowserDraft(ticket, source);
            return Boolean.TRUE.equals(onOverlayMain(() -> AlphaFloatingOverlayController
                .shared(AlphaPlatformBrokerService.this).commitBrowserDraft(ticket, words)));
        }

        @Override public boolean openAlphaQuickSettingsAssist() {
            if (!AlphaIpcContract.OS_OVERLAY_PACKAGE.equals(requireAuthorizedPackage())) {
                throw new SecurityException("Only the OS overlay can open Quick Settings assist");
            }
            return !destroyed && AlphaVoiceInteractionService.requestQuickSettingsAssist(AlphaPlatformBrokerService.this);
        }
    };

    public static boolean isUpdateControlAllowed(String callingPkg) {
        return AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(callingPkg)
            || "ai.alphacompute.settings".equals(callingPkg)
            || AlphaIpcContract.CORE_PACKAGE.equals(callingPkg);
    }

    public static boolean isDirectConfigControlAllowed(String callingPkg) {
        return isUpdateControlAllowed(callingPkg);
    }

    String buildDiagnosticsFactsJson() {
        JSONObject facts = new JSONObject();
        try {
            boolean overlayGranted = Settings.canDrawOverlays(this);
            boolean micGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED;
            AgentConfig.GoogleConsent googleConsent = AlphaAgentService.kept(this);
            facts.put("appVersion", BuildConfig.VERSION_NAME)
                .put("versionCode", BuildConfig.VERSION_CODE)
                .put("variant", "core")
                .put("buildType", BuildConfig.BUILD_TYPE)
                .put("testMocks", false)
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("androidRelease", Build.VERSION.RELEASE)
                .put("securityPatch", Build.VERSION.SECURITY_PATCH)
                .put("overlayPermissionGranted", overlayGranted)
                .put("recordAudioPermissionGranted", micGranted)
                .put("agentGoogleConsent", new JSONObject()
                    .put("saved", googleConsent != null)
                    .put("gmailChanges", googleConsent != null && googleConsent.gmailChanges())
                    .put("calendarEdits", googleConsent != null && googleConsent.calendarEdits())
                    .put("driveChanges", googleConsent != null && googleConsent.driveChanges()));
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return facts.toString();
    }

    @Override public void onCreate() {
        super.onCreate();
        policy = AlphaSuitePolicyLoader.load(this);
        grants = new LargeBodyGrant(getCacheDir());
        cloudPolicy = new CloudRequestPolicy(loadCloudRoutesJson());
        if (cloudPolicy.loaded()) {
            cloudRequests = new CloudRequests(cloudPolicy, grants);
        }
        speechLockSubscription = AlphaBrokerSpeech.observeLock(this, this::retireSpeechClients);
        signInSubscription = AlphaCorePluginDispatch.observeSignIn(this, this::broadcastSignInSettled);
        signInHostSubscription = AlphaCoreSignInHost.shared(this).subscribe(this::broadcastSignInEvent);
        billingReturnSubscription = BillingReturn.subscribe(this::broadcastBillingReturn);
        localLlmProgressSubscription = AlphaCorePluginDispatch.subscribeLocalLlmProgress(this,
            progress -> broadcastSignInEvent("downloadProgress", progress)
        );
    }

    @Override public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override public void onDestroy() {
        destroyed = true;
        platformEvents.removeCallbacksAndMessages(null);
        closeAutoQuietly(signInSubscription);
        signInSubscription = null;
        closeAutoQuietly(signInHostSubscription);
        signInHostSubscription = null;
        closeAutoQuietly(billingReturnSubscription);
        billingReturnSubscription = null;
        closeAutoQuietly(localLlmProgressSubscription);
        localLlmProgressSubscription = null;
        signInObservers.kill();
        closeAutoQuietly(speechLockSubscription);
        speechLockSubscription = null;
        closeSpeechHosts();
        if (cloudRequests != null) activeCloudCalls.values().forEach(cloudRequests::cancel);
        PfdStreams.shutdownAndClosePending(workers);
        if (grants != null) grants.clear();
        super.onDestroy();
    }

    private static boolean isGoogleDisconnect(String method, String target) {
        return "POST".equalsIgnoreCase(method) && "/api/v1/eliza/google/disconnect".equals(target);
    }

    static boolean residentBound(String caller, String reference) {
        return DriveCloudRequest.CALLER.equals(caller)
            || ("ai.alphacompute.native.maps".equals(caller) && reference != null);
    }

    static String residentCredential(AlphaAgentService.Session session, String reference, CredentialPolicy.Custody owner) {
        if (session == null || session.epoch() <= 0
            || !("resident:" + session.epoch() + ":" + session.ownerScope()).equals(reference)
            || !(owner instanceof CredentialPolicy.Custody.Active active)
            || !active.account().complete()
            || !AgentDirectories.accountDigest(active.account().userId(), active.account().organizationId())
                .equals(session.ownerScope())
            || active.credentialId() == null || active.credentialId().isBlank()) {
            throw new SecurityException("Resident account changed");
        }
        return active.credentialId();
    }

    static final class CloudScope {
        private final CloudRequests.Custody custody;
        private final CredentialPolicy.Custody owner;
        private final int generation;
        private final BooleanSupplier callerCurrent;
        private final String expectedCredential;
        private final boolean billingSession;

        CloudScope(CloudRequests.Custody custody, BooleanSupplier callerCurrent, String expectedCredential,
                   String expectedSessionCredential) {
            this.custody = custody;
            this.callerCurrent = callerCurrent;
            CredentialPolicy.State state = custody.credentials().state();
            owner = state.custody();
            generation = state.generation();
            billingSession = expectedSessionCredential != null && !expectedSessionCredential.isBlank();
            this.expectedCredential = billingSession ? expectedSessionCredential : expectedCredential;
            if (billingSession && expectedCredential != null && !expectedSessionCredential.equals(expectedCredential)) {
                throw new SecurityException("Conflicting cloud credentials");
            }
            if (!current()) throw new SecurityException("Cloud account unavailable");
        }

        boolean current() {
            try {
                if (!callerCurrent.getAsBoolean()) return false;
                CredentialPolicy.State now = custody.credentials().state();
                if (generation != now.generation() || !owner.equals(now.custody())) return false;
                if (!(owner instanceof CredentialPolicy.Custody.Active active)) return expectedCredential == null;
                return active.keyExpiresAt() > now.now() && active.account().complete()
                    && active.credentialId() != null && !active.credentialId().isBlank()
                    && (expectedCredential == null || expectedCredential.equals(active.credentialId()));
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        // spec/app/account/google.md, "The accounts are read again on the owner's request, one read at a time, and only the newest read is taken"
        CloudBinding requestBinding(String caller, String method, String target, CloudRequestPolicy.Auth auth) {
            if (DriveCloudRequest.CALLER.equals(caller)) return DriveCloudRequest.binding(method, auth, expectedCredential);
            if (AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(caller) && "GET".equals(method)) {
                int query = target.indexOf('?');
                String path = query < 0 ? target : target.substring(0, query);
                if ("/api/v1/eliza/google/accounts".equals(path) || "/api/v1/eliza/google/status".equals(path)) {
                    if (auth != CloudRequestPolicy.Auth.MAIL || expectedCredential == null || billingSession) {
                        throw new SecurityException("Google account read requires the reviewed sign-in and mail lease");
                    }
                    return new CloudBinding(null, false);
                }
            }
            return binding(auth);
        }

        CloudBinding binding(CloudRequestPolicy.Auth auth) {
            if (expectedCredential != null) return new CloudBinding(expectedCredential, billingSession);
            if (auth == CloudRequestPolicy.Auth.PUBLIC) return new CloudBinding(null, false);
            if (!(owner instanceof CredentialPolicy.Custody.Active active)) throw new SecurityException("Sign-in required");
            return switch (auth) {
                case KEY_OR_SESSION -> new CloudBinding(active.credentialId(), false);
                case FRESH_SESSION -> new CloudBinding(active.credentialId(), true);
                default -> new CloudBinding(null, false);
            };
        }
    }

    record CloudBinding(String credentialId, boolean billingSession) {}

    private boolean cloudCallerCurrent(int uid, String pkg, IAlphaCloudCallback callback) {
        return !destroyed && callback.asBinder().isBinderAlive()
            && android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(uid))
            && AlphaAgentService.isUnlockedForegroundUser(this)
            && pkg.equals(AlphaIpcContract.verifySameSignaturePackage(this, uid, policy));
    }

    private CloudRequests.Outcome sendCloud(
        CloudScope scope, String caller, String callId, String method, String target,
        Map<String, String> headers, byte[] body, IAlphaCloudCallback cb
    ) throws RemoteException {
        String origin = BuildConfig.CLOUD_API_ORIGIN;
        CloudRequestPolicy.Auth auth = cloudPolicy.plan(
            new CloudRequestPolicy.Holding(0, false, false, false, false), CloudRequestPolicy.originOf(origin),
            method, target, headers, body
        ).route().auth();
        CloudBinding binding = scope.requestBinding(caller, method, target, auth);
        String name = caller + ":" + callId;
        String token = java.util.UUID.randomUUID().toString();
        if (activeCloudCalls.putIfAbsent(name, token) != null) return new CloudRequests.Failed(CloudRequests.Failure.NAME_IN_USE);
        CloudRequests.Call call = cloudRequests.open(token);
        IBinder.DeathRecipient died = () -> cloudRequests.cancel(token);
        try (var changes = scope.custody.credentials().listen(notice -> {
            if (notice instanceof CredentialPolicy.Notice.SignedOutNotice
                || notice instanceof CredentialPolicy.Notice.ExpiredNotice
                || notice instanceof CredentialPolicy.Notice.Announce) cloudRequests.cancel(token);
        })) {
            cb.asBinder().linkToDeath(died, 0);
            try {
                if (!scope.current()) throw new SecurityException("Cloud account changed");
                Runnable confirmGoogleReturn = null;
                if (target.startsWith("/api/v1/subscriptions/checkout") || target.startsWith("/api/v1/subscriptions/portal")) {
                    BillingReturn.recordCheckoutCaller(caller);
                } else if ("POST".equals(method) && "/api/v1/eliza/google/connect/initiate".equals(target)
                    && scope.owner instanceof CredentialPolicy.Custody.Active active) {
                    confirmGoogleReturn = AlphaGoogleReturnActivity.begin(this, caller, active.ownerGeneration(), body);
                }
                var outcome = cloudRequests.sendOpened(call, origin, scope.custody, method, target, headers, body,
                    binding.credentialId(), binding.billingSession());
                if (confirmGoogleReturn != null && outcome instanceof CloudRequests.Answered answer
                    && answer.status() == 200 && scope.current()) confirmGoogleReturn.run();
                return outcome;
            } finally {
                cb.asBinder().unlinkToDeath(died, 0);
            }
        } finally {
            cloudRequests.release(call);
            activeCloudCalls.remove(name, token);
        }
    }

    @FunctionalInterface
    interface CloudSend {
        CloudRequests.Outcome send(byte[] body) throws RemoteException;
    }

    private static void rejectStaleCloud(IAlphaCloudCallback cb, String callId) {
        notifyCloudError(cb, callId, "sign-in-required", "Cloud account unavailable or changed");
    }

    void executeCloud(
        String callId, String method, String target, byte[] inlineBody, ParcelFileDescriptor bodyFd,
        CloudScope scope, IAlphaCloudCallback cb, CloudSend send
    ) {
        if (!scope.current()) {
            closeQuietly(bodyFd);
            rejectStaleCloud(cb, callId);
            return;
        }
        byte[] requestBytes;
        try {
            requestBytes = normalizeCloudRequestBody(
                PfdStreams.unpack(inlineBody, bodyFd, AlphaIpcContract.MAX_PFD_BODY_BYTES)
            );
        } catch (IOException failed) {
            String code = failed instanceof PfdStreams.PayloadTooLargeException ? "body-too-large" : "network";
            notifyCloudError(cb, callId, code, code);
            return;
        }
        if (!scope.current()) {
            rejectStaleCloud(cb, callId);
            return;
        }
        CloudRequests.Outcome outcome;
        try {
            outcome = send.send(requestBytes);
        } catch (RuntimeException | RemoteException unavailable) {
            rejectStaleCloud(cb, callId);
            return;
        }
        if (outcome instanceof CloudRequests.Failed failed) {
            String wire = failed.failure().name().toLowerCase(Locale.ROOT).replace('_', '-');
            if (scope.current()) notifyCloudError(cb, callId, wire, wire);
            else rejectStaleCloud(cb, callId);
            return;
        }
        CloudRequests.Answered answered = (CloudRequests.Answered) outcome;
        byte[] replyBytes;
        try {
            replyBytes = readReplyBytes(answered);
        } catch (IOException failed) {
            notifyCloudError(cb, callId, "reply-too-large", "Cloud reply unavailable");
            return;
        }
        if (!scope.current()) {
            rejectStaleCloud(cb, callId);
            return;
        }
        if ("GET".equalsIgnoreCase(method)
            && AlphaHeadlessPhoneStatus.isUserProfileTarget(target)
            && answered.status() == 200
            && scope.owner instanceof CredentialPolicy.Custody.Active active) {
            AlphaHeadlessPhoneStatus.recordAccountContactFromUserReply(
                this,
                active.account().userId(),
                active.account().organizationId(),
                active.credentialId(),
                replyBytes
            );
        }
        if (isGoogleDisconnect(method, target) && answered.status() >= 200 && answered.status() < 300) {
            try {
                InboxNoticeDelivery.disconnectSucceeded(this, scope.expectedCredential, requestBytes, replyBytes);
            } catch (Exception unavailable) {
                notifyCloudError(cb, callId, "unavailable", "Could not verify Google account and notification removal");
                return;
            }
        }
        String replyHeadersJson = encodeCloudHeaders(answered);
        try (PfdStreams.Payload packed = PfdStreams.pack(replyBytes, MAX_CLOUD_REPLY_BYTES)) {
            if (scope.current()) cb.onResponse(callId, answered.status(), replyHeadersJson, packed.inlineBody(), packed.bodyFd());
            else rejectStaleCloud(cb, callId);
        } catch (IOException | RemoteException failed) {
            notifyCloudError(cb, callId, "network", "Cloud reply could not be delivered");
        }
    }

    private byte[] readReplyBytes(CloudRequests.Answered answered) throws IOException {
        LargeBodyGrant.Grant grant = answered.grant();
        if (grant == null) {
            return answered.body() == null ? new byte[0] : answered.body();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(grant.size(), 1024 * 1024));
        while (true) {
            LargeBodyGrant.Chunk chunk = grants.read(grant.id());
            if (chunk == null) throw new IOException("Cloud reply grant missing");
            out.write(chunk.data());
            if (out.size() > MAX_CLOUD_REPLY_BYTES) throw new IOException("Cloud reply exceeds limit");
            if (chunk.done()) break;
        }
        return out.toByteArray();
    }

    private String handleSignInMethod(String callingPkg, String method, String argsJson) {
        return AlphaCoreSignInHost.shared(this).invokeSync(callingPkg, method, argsJson);
    }

    private synchronized AlphaBrokerSpeech speechClient(String pkg) {
        int uid = Binder.getCallingUid();
        if (destroyed || !android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(uid))
                || !AlphaCameraCaptureHandoff.signedOnlyPackage(this, uid, pkg)) {
            throw new SecurityException("Speech requires one current signed app");
        }
        return speechClients.computeIfAbsent(new AlphaBrokerSpeech.Client(uid, pkg), client ->
            new AlphaBrokerSpeech(client, () -> {
                BooleanSupplier owner = AlphaCoreSpeechHost.brokerOwner(this);
                return () -> !destroyed && AlphaIpcContract.isInteractiveAndUnlocked(this) && owner.getAsBoolean();
            }));
    }

    private synchronized AlphaCoreSpeechHost savedNoteHost() {
        if (destroyed) return null;
        if (savedNoteHost == null) savedNoteHost = new AlphaCoreSpeechHost(this, (plugin, name, data) -> {});
        return savedNoteHost;
    }

    private synchronized void retireSpeechClients() {
        speechClients.values().forEach(AlphaBrokerSpeech::retire);
    }

    private synchronized void closeSpeechHosts() {
        speechClients.values().forEach(AlphaBrokerSpeech::close);
        speechClients.clear();
        if (savedNoteHost != null) savedNoteHost.close();
        savedNoteHost = null;
    }

    private String invokeSpeechPluginSync(AlphaBrokerSpeech client, String pluginName, String method, String argsJson) {
        JSONObject options;
        try {
            options = argsJson == null || argsJson.isBlank() ? new JSONObject() : new JSONObject(argsJson);
        } catch (JSONException malformed) {
            return pluginErrorEnvelope("INVALID", "Invalid speech request");
        }
        var visit = client.open();
        AlphaCoreSpeechHost host = visit == null ? null : visit.host(this);
        String retired = pluginErrorEnvelope("RETIRED", "The speech session changed");
        if (host == null || !visit.current()) return retired;
        try (var capture = visit.capture(pluginName)) {
            if (capture == null) return retired;
            var pending = capture.response;
            host.dispatch(pluginName, method, "broker-" + System.nanoTime(), options, data -> {
                try {
                    pending.complete(capture.reply(data));
                } catch (JSONException invalid) {
                    pending.complete(pluginErrorEnvelope("INVALID", "Invalid speech response"));
                }
            }, (code, message) -> pending.complete(pluginErrorEnvelope(code, message)));
            String reply = pending.get(CORE_SPEECH_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return reply != null && visit.current() ? reply : retired;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return retired;
        } catch (Exception unavailable) {
            return pluginErrorEnvelope("TIMEOUT", "Core speech request timed out");
        }
    }

    private String recognizeSavedNoteWindow(String request, ParcelFileDescriptor audio, int bytes, IAlphaSavedNoteVisit visit) {
        var pending = new CompletableFuture<String>();
        BooleanSupplier current = () -> {
            try {
                return !pending.isDone() && visit.current();
            } catch (RemoteException lost) {
                return false;
            }
        };
        try {
            if (!current.getAsBoolean()) return pluginErrorEnvelope("RETIRED", "The Notes view changed");
            var notes = savedNoteHost();
            if (notes == null) return pluginErrorEnvelope("RETIRED", "The Notes view changed");
            notes.transcribeSavedNoteWindow(request, cancelled -> {
                if (cancelled.getAsBoolean() || !current.getAsBoolean()) throw new IOException();
                try (var input = new ParcelFileDescriptor.AutoCloseInputStream(audio)) {
                    byte[] wav = input.readNBytes(bytes);
                    if (wav.length == bytes && !cancelled.getAsBoolean() && current.getAsBoolean()) return wav;
                    Arrays.fill(wav, (byte) 0);
                    throw new IOException();
                }
            }, data -> {
                if (!current.getAsBoolean()) {
                    pending.complete(pluginErrorEnvelope("RETIRED", "The Notes view changed"));
                    return;
                }
                try {
                    pending.complete(new JSONObject().put("ok", true).put("result", data).toString());
                } catch (JSONException invalid) {
                    pending.complete(pluginErrorEnvelope("INVALID", "The transcript was unavailable"));
                }
            }, (code, reason) -> pending.complete(pluginErrorEnvelope(code, reason)));
            return pending.get(SavedNoteSpeech.TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return pluginErrorEnvelope("RETIRED", "The Notes request was interrupted");
        } catch (Exception unavailable) {
            return pluginErrorEnvelope("UNAVAILABLE", "The Notes transcript was unavailable");
        } finally {
            pending.cancel(false);
        }
    }

    private void broadcastSignInSettled(JSONObject receipt) {
        broadcastSignInEvent("signInSettled", receipt);
    }

    private void broadcastBillingReturn(String sessionId) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("session", sessionId == null ? JSONObject.NULL : sessionId);
        } catch (JSONException ignored) {
        }
        broadcastSignInEvent("billingReturned", payload);
    }

    private void broadcastSignInEvent(String eventName, JSONObject data) {
        if (destroyed) return;
        String name = eventName == null || eventName.isBlank() ? "signInSettled" : eventName;
        String payload = data == null ? "{}" : data.toString();
        platformEvents.post(() -> deliverPlatformEvent(name, payload));
    }

    private void deliverPlatformEvent(String name, String payload) {
        if (destroyed) return;
        long seq = ++signInEventSeq;
        int count = signInObservers.beginBroadcast();
        try {
            for (int index = 0; index < count && !destroyed; index++) {
                try {
                    signInObservers.getBroadcastItem(index).onEvent(name, seq, payload);
                } catch (RemoteException | RuntimeException ignored) {
                }
            }
        } finally {
            signInObservers.finishBroadcast();
        }
    }

    private static void closeAutoQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static String pluginErrorEnvelope(String code, String message) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false)
                .put("error", code == null ? "ERROR" : code)
                .put("message", message == null ? "Plugin call failed" : message);
        } catch (JSONException ignored) {
        }
        return out.toString();
    }

    private String handleSecureStoreStatus() {
        JSONObject out = new JSONObject();
        try {
            SecureSlots slots = SecureSlots.forHost(this);
            slots.ensureAvailable();
            out.put("ok", true)
                .put("available", true)
                .put("backend", "android_keystore")
                .put("accessibility", "credential_encrypted_device_only")
                .put("synchronized", false)
                .put("accessGroup", "app_only");
        } catch (Exception unavailable) {
            try {
                out.put("ok", false)
                    .put("available", false)
                    .put("error", AlphaIpcContract.SECURE_UNAVAILABLE)
                    .put("backend", "unavailable")
                    .put("accessibility", "unavailable")
                    .put("synchronized", false)
                    .put("accessGroup", "app_only");
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
        return out.toString();
    }

    private String handleSecureStoreOp(String op, String key, String expected, String value) {
        SecureSlots slots;
        try {
            slots = SecureSlots.forHost(this);
        } catch (Exception unavailable) {
            return secureStoreFailure(AlphaIpcContract.SECURE_UNAVAILABLE, null);
        }
        if ("get".equals(op)) {
            SecureSlots.Reading reading = slots.read(Caller.RendererCaller, key);
            if (reading instanceof SecureSlots.Present present) {
                try {
                    return new JSONObject().put("ok", true).put("value", present.value()).toString();
                } catch (JSONException impossible) {
                    throw new IllegalStateException(impossible);
                }
            }
            if (reading instanceof SecureSlots.Absent) return secureStoreFailure("not_found", null);
            if (reading instanceof SecureSlots.Unreadable) return secureStoreFailure("unreadable", null);
            return secureStoreFailure(AlphaIpcContract.SECURE_DENIED, null);
        }
        ExchangeOutcome outcome = switch (op == null ? "" : op) {
            case "set" -> slots.write(Caller.RendererCaller, key, value == null ? "" : value);
            case "remove" -> slots.remove(Caller.RendererCaller, key);
            case "compareAndExchange" -> slots.compareAndExchange(Caller.RendererCaller, key, expected, value);
            default -> ExchangeOutcome.Refused;
        };
        return encodeExchangeOutcome(outcome);
    }

    private boolean googleConsentCallerCurrent() {
        return !destroyed && android.os.Process.myUserHandle().equals(android.os.UserHandle.getUserHandleForUid(Binder.getCallingUid()));
    }

    boolean keepGoogleConsent(boolean gmailChanges, boolean calendarEdits) {
        return AlphaAgentService.keep(this, new AgentConfig.GoogleConsent(gmailChanges, calendarEdits));
    }

    private String loadCloudRoutesJson() {
        try (InputStream in = getAssets().open(CAPACITOR_CONFIG)) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            for (int n; (n = in.read(chunk)) != -1; ) {
                buffer.write(chunk, 0, n);
            }
            JSONObject root = new JSONObject(buffer.toString(StandardCharsets.UTF_8.name()));
            JSONObject plugins = root.optJSONObject("plugins");
            JSONObject cloud = plugins == null ? null : plugins.optJSONObject("ElizaCloud");
            JSONArray routes = cloud == null ? null : cloud.optJSONArray("routes");
            return routes == null ? null : DriveCloudRequest.brokerRoutes(routes, plugins.optJSONObject("AlphaDriveBroker"));
        } catch (IOException | JSONException unavailable) {
            return null;
        }
    }

    private static String readBrowserDraft(String ticket, IAlphaBrowserDraftSource source) {
        try {
            return source.takeDraft(ticket);
        } catch (android.os.RemoteException | RuntimeException unavailable) {
            return null;
        }
    }

    private boolean browserCaller() {
        return BuildConfig.ALPHA_CORE_HEADLESS && !destroyed &&
            AlphaCameraCaptureHandoff.signedOnlyPackage(this, Binder.getCallingUid(), AlphaIpcContract.NATIVE_BROWSER_PACKAGE);
    }

    private <T> T onOverlayMain(java.util.concurrent.Callable<T> action) {
        var loop = android.os.Looper.getMainLooper();
        if (android.os.Looper.myLooper() == loop) return null;
        var request = new java.util.concurrent.FutureTask<>(() -> destroyed ? null : action.call());
        if (!new android.os.Handler(loop).post(request)) return null;
        try {
            return request.get(1_500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failed) {
            return null;
        } finally {
            request.cancel(false);
        }
    }

    private String verifyPackageOrNull() {
        return AlphaIpcContract.verifySameSignaturePackage(this, Binder.getCallingUid(), policy);
    }

    private String requireAuthorizedPackage() {
        String pkg = verifyPackageOrNull();
        if (pkg == null) {
            throw new SecurityException("Unauthorized IPC caller UID " + Binder.getCallingUid());
        }
        return pkg;
    }

    static byte[] normalizeCloudRequestBody(byte[] body) {
        return body == null || body.length == 0 ? null : body;
    }

    static String buildTarget(String path, String queryJson) {
        if (path == null || path.contains("?") || path.contains("#")) return null;
        String normalized = AlphaSuitePolicy.normalizePath(path);
        if (normalized == null || !normalized.equals(path)) return null;
        if (queryJson == null || queryJson.isBlank() || "{}".equals(queryJson.trim())) return normalized;
        try {
            JSONObject query = new JSONObject(queryJson);
            StringBuilder builder = new StringBuilder(normalized);
            char separator = '?';
            for (Iterator<String> keys = query.keys(); keys.hasNext(); ) {
                String key = keys.next();
                Object raw = query.opt(key);
                if (raw == null || raw == JSONObject.NULL || raw instanceof JSONObject || raw instanceof JSONArray) {
                    return null;
                }
                String val = String.valueOf(raw);
                builder.append(separator)
                    .append(URLEncoder.encode(key, StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(val, StandardCharsets.UTF_8));
                separator = '&';
            }
            return builder.toString();
        } catch (JSONException malformed) {
            return null;
        }
    }

    private static Map<String, String> parseStringMap(String json) {
        Map<String, String> map = new LinkedHashMap<>();
        if (json == null || json.isBlank()) return map;
        try {
            JSONObject obj = new JSONObject(json);
            for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
                String key = keys.next();
                Object value = obj.opt(key);
                if (value instanceof String text) {
                    map.put(key, text);
                }
            }
        } catch (JSONException ignored) {
        }
        return map;
    }

    static String encodeCloudHeaders(CloudRequests.Answered answered) {
        JSONObject headers = new JSONObject();
        try {
            if (answered.etag() != null) headers.put("etag", answered.etag());
            if (answered.contentType() != null) headers.put("contentType", answered.contentType());
            if (answered.retryAfter() != null) headers.put("retryAfter", answered.retryAfter());
            if (answered.cacheControl() != null) headers.put("cacheControl", answered.cacheControl());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return headers.toString();
    }

    private static String encodeExchangeOutcome(ExchangeOutcome outcome) {
        return switch (outcome) {
            case Written, Removed -> {
                try {
                    yield new JSONObject().put("ok", true).put("outcome", outcome.name()).toString();
                } catch (JSONException impossible) {
                    throw new IllegalStateException(impossible);
                }
            }
            case Conflict -> secureStoreFailure("conflict", outcome);
            case CapacityRefused -> secureStoreFailure("storage_full", outcome);
            case Refused -> secureStoreFailure(AlphaIpcContract.SECURE_DENIED, outcome);
            case Failed -> secureStoreFailure("native_error", outcome);
            case Unconfirmed -> secureStoreFailure("unconfirmed", outcome);
        };
    }

    private static String secureStoreFailure(String code, ExchangeOutcome outcome) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false).put("error", code);
            if (outcome != null) out.put("outcome", outcome.name());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return out.toString();
    }

    private static String signInError(String code, String message) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false).put("error", code).put("message", message);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return out.toString();
    }

    private static void notifyCloudError(IAlphaCloudCallback cb, String callId, String code, String message) {
        try {
            cb.onError(callId, code, message == null ? code : message);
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
