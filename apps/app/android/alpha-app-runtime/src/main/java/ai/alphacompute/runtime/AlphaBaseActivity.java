package ai.alphacompute.runtime;

import ai.alphacompute.alphaphone.AlphaCallStatePlugin;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.ForegroundAppBar;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.SuiteScreenObservation;
import android.app.Activity;
import android.app.DirectAction;
import android.app.VoiceInteractor;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.LocusId;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.PatternMatcher;
import android.os.PowerManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.core.content.ContextCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
import com.getcapacitor.BridgeWebViewClient;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginHandle;
import com.getcapacitor.WebViewListener;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.json.JSONException;
import org.json.JSONObject;

/** Base Capacitor activity for every standalone Alpha suite app, wiring IPC proxies, shared theme/textScale, and signed agent intents. */
public abstract class AlphaBaseActivity extends BridgeActivity {
    private static final String TAG = "AlphaSuiteApp";
    private static final String BACK_EVENT = "window.dispatchEvent(new Event('alpha-back'))";
    private static final long SCREEN_READBACK_DURATION_MS = 1_200;
    private static final long SCREEN_FOCUSED_READBACK_DURATION_MS = SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS;
    private static final long SCREEN_READBACK_INTERVAL_MS = 40;

    private final Map<String, IAlphaActionCallback> pendingActions = new ConcurrentHashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService diagnosticWorker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaSuiteAppDiag");
        thread.setDaemon(true);
        return thread;
    });

    private ContentObserver preferencesObserver;
    private ContentObserver themeObserver;
    private BroadcastReceiver imageChanges;
    private InsetsState insets;
    private JSONObject bufferedIntent;
    private JSONObject bufferedViewIntent;
    private volatile boolean pageLoaded;
    private volatile boolean topResumed;
    private volatile long cameraTopLoss;
    private ForegroundAppBar foregroundAppBar;
    private long documentVisit;
    private long suiteScreenRequest;
    private SuiteScreenOffer suiteScreenOffer;
    private SuiteScreenReview suiteScreenReview;
    private ScreenFocus screenFocus;
    private volatile boolean volumeShutterEnabled;
    private volatile boolean resumed;
    private volatile boolean windowFocused;
    private volatile long foregroundVisit;
    private volatile BorrowedCameraCapture borrowedCapture;
    private volatile boolean localPage;
    private volatile boolean captureSourceRead;
    private CameraReturn cameraReturn;

    private record CameraReturn(BorrowedCameraCapture capture, String nonce, IAlphaActionCallback callback,
        CancellationSignal signal, long expires) {}

    private record SuiteScreenOffer(SuiteScreenObservation.Profile profile, VoiceInteractor assistant, WebView page, long visit,
        long expiry, SuiteScreenObservation.Offer offer, Map<String, String> reviews, BorrowedCameraCapture capture) {}

    private record SuiteScreenReview(SuiteScreenOffer offer, String nonce) {}

    private record ScreenFocus(Runnable ready, Consumer<Bundle> complete, Runnable timeout) {}

    private record InsetsState(int top, int bottom, boolean keyboard) {
        void publish(WebView page) {
            page.evaluateJavascript("(() => { const root = document.documentElement; if (!root) return;"
                + " const detail = { top:" + top + ", bottom:" + bottom + ", keyboard:" + keyboard + " };"
                + " root.style.setProperty('--alpha-native-inset-top', detail.top + 'px');"
                + " root.style.setProperty('--alpha-native-inset-bottom', detail.bottom + 'px');"
                + " root.dataset.alphaNativeKeyboard = String(detail.keyboard);"
                + " window.dispatchEvent(new CustomEvent('alpha-insets', { detail })); })()", null);
        }
    }

    /** Lowercase suite id from {@code apps.json}, e.g. {@code "notes"}. */
    protected abstract String alphaAppId();

    /** Capitalized Quint {@code View} name, e.g. {@code "Notes"}. */
    protected abstract String alphaViewName();

    /** Surface mode string for this host, typically {@code "app"}. */
    protected String alphaSurfaceMode() {
        return "app";
    }

    /** Hook for suite app subclasses to register additional app-specific Capacitor plugins. */
    protected void registerAppPlugins() {}

    protected boolean isCameraCaptureTask() { return false; }

    @Override public void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        if (AlphaSuitePolicy.isStandaloneCamera(getPackageName())
            || AlphaSuitePolicy.defaults().ownsCommunicationsBar(getPackageName())) {
            foregroundAppBar = new ForegroundAppBar(this);
        }
        registerPlugin(RemoteAgentPlugin.class);
        registerPlugin(RemoteCloudPlugin.class);
        registerPlugin(RemoteSignInPlugin.class);
        registerPlugin(RemoteSecureStorePlugin.class);
        registerPlugin(AlphaPreferencesPlugin.class);
        registerPlugin(AlphaContextPlugin.class);
        registerPlugin(RemoteDevicePlugin.class);
        registerPlugin(RemoteVoiceCloudPlugin.class);
        registerPlugin(RemoteCloudSpeechPlugin.class);
        registerPlugin(RemoteNotificationsPlugin.class);
        registerPlugin(RemotePasswordsPlugin.class);
        registerPlugin(RemoteActionJournalPlugin.class);
        registerPlugin(RemoteConnectionPlugin.class);
        if ("workflows".equals(alphaAppId())) registerPlugin(RemoteHostedDigestPlugin.class);
        registerPlugin(RemoteInboxNoticesPlugin.class);
        registerPlugin(RemoteResetPlugin.class);
        registerPlugin(RemoteLocalLlmPlugin.class);
        registerPlugin(RemoteAssistantDraftPlugin.class);
        registerPlugin("phone".equals(alphaAppId()) ? AlphaCallStatePlugin.class : RemoteCallStatePlugin.class);
        registerPlugin(RemoteCarrierSetupPlugin.class);
        registerPlugin(RemoteNetworkPolicyPlugin.class);
        registerAppPlugins();
        super.onCreate(savedInstanceState);

        if (getBridge() == null) return;
        WebView page = getBridge().getWebView();
        if (page == null) return;
        if (isCameraCaptureTask()) installCaptureStream(page);

        boolean debuggable = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        WebView.setWebContentsDebuggingEnabled(debuggable);
        page.setFilterTouchesWhenObscured(true);
        page.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, false);
        page.setWebChromeClient(new BridgeWebChromeClient(getBridge()) {
            @Override public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(new int[] { Color.BLACK }, 1, 1, Bitmap.Config.ARGB_8888);
            }
        });

        syncSharedAppearanceAndTextScale();
        registerPreferencesObserver();
        registerThemeObserver();
        followImageProvisioning();
        followWindowInsets();
        registerBackDispatcher();
        if (savedInstanceState == null) {
            captureAgentIntent(getIntent());
            captureViewIntent(getIntent());
        }
        logLaunchDiagnostics(getIntent());
    }

    @Override public void onTopResumedActivityChanged(boolean top) {
        super.onTopResumedActivityChanged(top);
        if (topResumed && !top && "camera".equals(alphaAppId())) cameraTopLoss += 1;
        topResumed = top;
        if (foregroundAppBar != null) foregroundAppBar.setTopResumed(top);
        leaveScreenVisit();
        workflowFocused();
        deliverPendingCaptureIntent();
    }

    @Override public void onMultiWindowModeChanged(boolean multiWindow, Configuration config) {
        super.onMultiWindowModeChanged(multiWindow, config);
        if (foregroundAppBar != null) foregroundAppBar.setTopResumed(topResumed);
    }

    private void leaveScreenVisit() {
        documentVisit += 1;
        foregroundVisit += 1;
        suiteScreenOffer = null;
        suiteScreenReview = null;
        finishScreenFocus(false);
    }

    private enum ScreenRead { NOT_CURRENT, SUPERSEDED, EMPTY, INVALID, NO_OFFER, REJECTED, LAYER_CHANGED, CURRENT }

    private void traceScreenRead(ScreenRead reason, long started) {
        if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            Log.d(TAG, "event=screen_read reason=" + reason + " elapsedMs=" + (SystemClock.elapsedRealtime() - started));
        }
    }

    @Override public void onGetDirectActions(CancellationSignal signal, Consumer<List<DirectAction>> complete) {
        long started = SystemClock.elapsedRealtime();
        var profile = SuiteScreenObservation.profileFor(getComponentName());
        var bridge = getBridge();
        VoiceInteractor assistant = getVoiceInteractor();
        WebView page = bridge == null ? null : bridge.getWebView();
        BorrowedCameraCapture capture = borrowedCapture;
        long visit = documentVisit;
        long request = ++suiteScreenRequest;
        suiteScreenOffer = null;
        suiteScreenReview = null;
        if (!observationCurrent(profile, assistant, page, visit, capture, signal)) {
            traceScreenRead(ScreenRead.NOT_CURRENT, started);
            complete.accept(List.of());
            return;
        }
        page.evaluateJavascript("window.alphaSuiteScreen?.read() ?? null", result -> {
            if (request != suiteScreenRequest || !observationCurrent(profile, assistant, page, visit, capture, signal)) {
                traceScreenRead(ScreenRead.SUPERSEDED, started);
                complete.accept(List.of());
                return;
            }
            if (result == null || "null".equals(result) || result.length() > SuiteScreenObservation.MAX_OFFER_BYTES + 768) {
                traceScreenRead(result == null || "null".equals(result) ? ScreenRead.EMPTY : ScreenRead.INVALID, started);
                complete.accept(List.of());
                return;
            }
            JSONObject description;
            try {
                description = new JSONObject(result);
            } catch (JSONException invalid) {
                traceScreenRead(ScreenRead.INVALID, started);
                complete.accept(List.of());
                return;
            }
            var labels = description.optJSONArray(SuiteScreenObservation.LABELS);
            var payload = description.optJSONObject(SuiteScreenObservation.OFFER);
            Bundle extras = new Bundle();
            if (SuiteScreenObservation.ACTION.equals(profile.carrier()) && labels != null
                && SuiteScreenObservation.labels(labels.toString()) != null) {
                extras.putString(SuiteScreenObservation.LABELS, labels.toString());
            }
            var offered = payload == null ? null : SuiteScreenObservation.offer(profile, payload.toString());
            if (offered != null && suiteLayerCurrent(offered) && (capture == null || capture.screenLayer().equals(offered.layer()))) {
                extras.putString(SuiteScreenObservation.OFFER, payload.toString());
                var review = description.optJSONObject(SuiteScreenObservation.REVIEW_OFFER);
                var reviews = SuiteScreenObservation.reviewOffer(profile, offered, review == null ? null : review.toString());
                if (!reviews.isEmpty()) extras.putString(SuiteScreenObservation.REVIEW_OFFER, review.toString());
                suiteScreenOffer = new SuiteScreenOffer(profile, assistant, page, visit,
                    SystemClock.elapsedRealtime() + SuiteScreenObservation.ACTION_TURN_LIMIT_MS, offered, reviews, capture);
            }
            traceScreenRead(payload == null ? ScreenRead.NO_OFFER : offered == null ? ScreenRead.REJECTED
                : extras.containsKey(SuiteScreenObservation.OFFER) ? ScreenRead.CURRENT : ScreenRead.LAYER_CHANGED, started);
            if (extras.isEmpty()) {
                complete.accept(List.of());
                return;
            }
            complete.accept(List.of(new DirectAction.Builder(profile.carrier())
                .setLocusId(new LocusId(profile.carrier())).setExtras(extras).build()));
        });
    }

    @Override public void onPerformDirectAction(String actionId, Bundle arguments, CancellationSignal signal, Consumer<Bundle> complete) {
        if (arguments == null) {
            complete.accept(screenResult("refused"));
            return;
        }
        String prepare;
        String commit;
        try {
            prepare = arguments.getString(SuiteScreenObservation.PREPARE);
            commit = arguments.getString(SuiteScreenObservation.COMMIT);
            if ((prepare != null || commit != null) && arguments.size() != 1) {
                complete.accept(screenResult("refused"));
                return;
            }
        } catch (RuntimeException invalid) {
            complete.accept(screenResult("refused"));
            return;
        }
        if (commit != null) {
            commitThinReview(actionId, commit, signal, complete);
            return;
        }
        var offered = suiteScreenOffer;
        if (offered == null || !offered.profile().carrier().equals(actionId) || !suiteOfferCurrent(offered, signal)) {
            complete.accept(screenResult("refused"));
            return;
        }
        if (prepare != null) {
            if (!offered.reviews().containsValue(prepare)) {
                complete.accept(screenResult("refused"));
                return;
            }
            suiteScreenOffer = null;
            String handle = JSONObject.quote(prepare);
            long request = suiteScreenRequest;
            long expires = SystemClock.uptimeMillis() + SCREEN_FOCUSED_READBACK_DURATION_MS;
            whenScreenFocused(offered, signal, expires, () -> checkSuitePreparation(offered, request,
                "window.alphaSuiteScreen?.prepare(" + handle + ") ?? null",
                "window.alphaSuiteScreen?.reviewStatus(" + handle + ") ?? null", expires, signal, complete), complete);
            return;
        }
        String id;
        String value;
        String captureClaim;
        String returnNonce;
        IAlphaActionCallback returnCallback;
        boolean reviewed;
        try {
            id = arguments.getString(SuiteScreenObservation.ID);
            value = arguments.getString(SuiteScreenObservation.VALUE);
            captureClaim = arguments.getString(AlphaCameraCaptureHandoff.CLAIM);
            returnNonce = arguments.getString(AlphaCameraCaptureHandoff.RETURN_NONCE);
            returnCallback = IAlphaActionCallback.Stub.asInterface(arguments.getBinder(AlphaCameraCaptureHandoff.RETURN_CALLBACK));
            reviewed = Boolean.TRUE.equals(arguments.get(SuiteScreenObservation.REVIEWED));
            if (arguments.size() != 1 + (value == null ? 0 : 1) + (reviewed ? 1 : 0) + (captureClaim == null ? 0 : 1)
                + (returnNonce == null ? 0 : 1) + (returnCallback == null ? 0 : 1)) {
                complete.accept(screenResult("refused"));
                return;
            }
        } catch (RuntimeException invalid) {
            complete.accept(screenResult("refused"));
            return;
        }
        var target = id == null ? null : offered.offer().controls().stream().filter(control -> id.equals(control.id())).findFirst().orElse(null);
        if (target == null || "field".equals(target.role()) != (value != null)
            || reviewed != (SuiteScreenObservation.ownerReviewConsequence(
                offered.profile(), offered.offer().layer(), target.role(), target.label()) != null)
            || (value != null && !SuiteScreenObservation.acceptsInput(
                offered.profile(), offered.offer().layer(), target.role(), target.label(), value))) {
            complete.accept(screenResult("refused"));
            return;
        }
        boolean returns = SuiteScreenObservation.returnsToCamera(offered.profile(), offered.offer().layer(), target.role(), target.label());
        if (returns || returnNonce != null || returnCallback != null) {
            if (!returns || !AlphaCameraCaptureHandoff.validClaim(returnNonce) || returnCallback == null || target.disabled()
                || target.consequence() != null || value != null || reviewed || captureClaim != null) {
                complete.accept(screenResult("refused"));
                return;
            }
            suiteScreenOffer = null;
            dispatchCameraReturn(offered, id, returnNonce, returnCallback, signal, complete);
            return;
        }
        String captureKind = AlphaCameraCaptureHandoff.kindFor(offered.profile(), offered.offer().layer(), target.role(), target.label());
        if (captureKind != null || captureClaim != null) {
            if (captureKind == null || target.disabled() || target.consequence() != null
                || !AlphaCameraCaptureHandoff.validClaim(captureClaim) || value != null || reviewed) {
                complete.accept(screenResult("refused"));
                return;
            }
            suiteScreenOffer = null;
            prepareCameraCapture(offered, id, captureClaim, captureKind, signal, complete);
            return;
        }
        suiteScreenOffer = null;
        String handle = JSONObject.quote(id);
        String input = value == null ? (reviewed ? ", undefined" : "") : ", " + JSONObject.quote(value);
        if (reviewed) input += ", true";
        String dispatch = "window.alphaSuiteScreen?.perform(" + handle + input + ") ?? null";
        String readback = "window.alphaSuiteScreen?.status(" + handle + ") ?? null";
        boolean needsFocus = SuiteScreenObservation.needsActionFocus(offered.profile(), offered.offer().layer(), target.role(), target.label());
        long expires = SystemClock.uptimeMillis() + screenReadbackDuration(offered.profile(), offered.offer(), target, needsFocus, reviewed);
        if (needsFocus) {
            long request = suiteScreenRequest;
            boolean startsMedia = SuiteScreenObservation.startsMediaPlayback(offered.profile(), offered.offer().layer(),
                target.role(), target.label());
            whenScreenFocused(offered, signal, expires, () -> {
                if (request != suiteScreenRequest) {
                    complete.accept(screenResult("refused"));
                    return;
                }
                long readbackExpires = startsMedia ? SystemClock.uptimeMillis() + SuiteScreenObservation.MEDIA_START_READBACK_LIMIT_MS : expires;
                checkSuiteScreenResult(offered, dispatch, readback, readbackExpires, signal, true, complete);
            }, complete);
        } else {
            checkSuiteScreenResult(offered, dispatch, readback, expires, signal, false, complete);
        }
    }

    private void dispatchCameraReturn(SuiteScreenOffer offered, String id, String nonce, IAlphaActionCallback callback,
        CancellationSignal signal, Consumer<Bundle> complete) {
        long request = suiteScreenRequest;
        long expires = SystemClock.uptimeMillis() + SCREEN_FOCUSED_READBACK_DURATION_MS;
        whenScreenFocused(offered, signal, expires, () -> {
            if (request != suiteScreenRequest || offered.capture() == null || !suiteOfferCurrent(offered, signal)) {
                complete.accept(screenResult("refused"));
                return;
            }
            CameraReturn pending = new CameraReturn(offered.capture(), nonce, callback, signal, expires);
            cameraReturn = pending;
            String handle = JSONObject.quote(id);
            String witness = JSONObject.quote(nonce);
            offered.page().evaluateJavascript(
                "window.alphaSuiteScreen?.performCameraReturn(" + handle + ", " + witness + ") === 'pending'", sent -> {
                    if (!"true".equals(sent)) {
                        if (cameraReturn == pending) cameraReturn = null;
                        complete.accept(screenResult("refused"));
                    } else complete.accept(screenResult("pending"));
                });
        }, complete);
    }

    private void prepareCameraCapture(SuiteScreenOffer offered, String id, String claim, String kind, CancellationSignal signal,
        Consumer<Bundle> complete) {
        String handle = JSONObject.quote(id);
        long request = suiteScreenRequest;
        long expires = SystemClock.uptimeMillis() + SCREEN_FOCUSED_READBACK_DURATION_MS;
        BooleanSupplier current = () -> request == suiteScreenRequest && SystemClock.uptimeMillis() < expires
            && suiteOfferCurrent(offered, signal) && windowFocused && hasWindowFocus();
        whenScreenFocused(offered, signal, expires, () -> offered.page().evaluateJavascript(
            "window.alphaSuiteScreen?.prepareCameraCapture(" + handle + ") ?? null", selected -> {
                if (!current.getAsBoolean() || selected == null || "null".equals(selected)) {
                    complete.accept(screenResult("refused"));
                    return;
                }
                var origin = new CameraCaptureSource.Origin(this, offered.page(), cameraTopLoss);
                try {
                    diagnosticWorker.execute(() -> {
                        var source = CameraCaptureSource.open(this, origin, claim, kind, selected);
                        mainHandler.post(() -> verifyCameraCapture(offered.page(), handle, claim, kind, source, current, complete));
                    });
                } catch (RejectedExecutionException unavailable) {
                    complete.accept(screenResult("refused"));
                }
            }), complete);
    }

    private static void verifyCameraCapture(WebView page, String handle, String claim, String kind, CameraCaptureSource source,
        BooleanSupplier current, Consumer<Bundle> complete) {
        if (source == null || !current.getAsBoolean()) {
            if (source != null) source.close();
            complete.accept(screenResult("refused"));
            return;
        }
        page.evaluateJavascript("window.alphaSuiteScreen?.cameraCaptureCurrent(" + handle + ") === true", ready -> {
            if (!"true".equals(ready) || !current.getAsBoolean()) {
                source.close();
                complete.accept(screenResult("refused"));
                return;
            }
            Bundle result = screenResult(AlphaCameraCaptureHandoff.READY);
            result.putString(AlphaCameraCaptureHandoff.CLAIM, claim);
            result.putString(AlphaCameraCaptureHandoff.KIND, kind);
            result.putBinder(AlphaCameraCaptureHandoff.SOURCE, source.asBinder());
            complete.accept(result);
        });
    }

    static long screenReadbackDuration(SuiteScreenObservation.Profile profile, SuiteScreenObservation.Offer offer,
        SuiteScreenObservation.Control target, boolean needsFocus, boolean reviewed) {
        String layer = offer.layer();
        String role = target.role();
        String label = target.label();
        boolean longerReadback = needsFocus || "camera".equals(profile.app().id())
            || SuiteScreenObservation.waitsForDraftReadback(profile, layer, role, label)
            || SuiteScreenObservation.fillsWalletPassField(profile, layer, role, label)
            || SuiteScreenObservation.handlesFilesScan(profile, layer, role, label)
            || SuiteScreenObservation.opensNotePosition(profile, layer, role, label)
            || SuiteScreenObservation.opensVoicemail(profile, layer, role, label)
            || (reviewed && SuiteScreenObservation.finishesNotesEditor(profile, layer, role, label))
            || (reviewed && SuiteScreenObservation.ticksNotesChecklistItem(profile, layer, role, label))
            || SuiteScreenObservation.stopsNotesRecording(profile, layer, role, label)
            || SuiteScreenObservation.opensLocalMessageDraft(profile, layer, role, label)
            || SuiteScreenObservation.savesNewMessageBody(profile, layer, role, label)
            || SuiteScreenObservation.loadsMoreMessageContacts(profile, layer, role, label)
            || SuiteScreenObservation.loadsOlderConversations(profile, layer, role, label)
            || SuiteScreenObservation.clearsMessagesSearch(profile, layer, role, label)
            || SuiteScreenObservation.filtersMessagesThreads(profile, layer, role, label)
            || SuiteScreenObservation.retriesMessagesThreads(profile, layer, role, label)
            || SuiteScreenObservation.loadsMoreInbox(profile, layer, role, label)
            || SuiteScreenObservation.readsInboxFolder(profile, layer, role, label)
            || SuiteScreenObservation.opensInboxResponse(profile, layer, role, label)
            || (reviewed && SuiteScreenObservation.opensInboxEmail(profile, layer, role, label))
            || (reviewed && SuiteScreenObservation.editsInboxResponse(profile, layer, role, label))
            || SuiteScreenObservation.refreshesInbox(profile, layer, role, label)
            || SuiteScreenObservation.retriesCalendarDay(profile, layer, role, label)
            || SuiteScreenObservation.waitsForCalendarTool(profile, layer, role, label)
            || SuiteScreenObservation.resumesCalendarEventDraft(profile, layer, role, label)
            || SuiteScreenObservation.opensClockCityPicker(profile, layer, role, label)
            || SuiteScreenObservation.opensClockOptions(profile, layer, role, label)
            || SuiteScreenObservation.waitsForMapsSheet(profile, layer, role, label)
            || SuiteScreenObservation.opensReminderPosition(profile, layer, role, label)
            || SuiteScreenObservation.returnsFromReminderEditor(profile, layer, role, label)
            || SuiteScreenObservation.waitsForReminderPreset(profile, layer, role, label)
            || SuiteScreenObservation.readsContactsList(profile, layer, role, label)
            || SuiteScreenObservation.readsWorkflowRunPosition(profile, layer, role, label)
            || SuiteScreenObservation.retriesWorkflowRun(profile, layer, role, label)
            || SuiteScreenObservation.clearsPhotoFilter(profile, layer, role, label)
            || SuiteScreenObservation.opensBuiltInPhotoAlbum(profile, layer, role, label)
            || SuiteScreenObservation.opensPhotoGridMedia(profile, layer, role, label)
            || (SuiteScreenObservation.APP_ACTION.equals(profile.carrier()) && "photos".equals(profile.app().id())
                && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId())
                && "photos-album-grid".equals(layer) && "button".equals(role) && "Back to albums".equals(label))
            || SuiteScreenObservation.stepsBrowserFind(profile, layer, role, label)
            || SuiteScreenObservation.changesBrowserFindBar(profile, layer, role, label)
            || SuiteScreenObservation.changesPageAddressEditor(profile, layer, role, label)
            || SuiteScreenObservation.opensBrowserTabPosition(profile, layer, role, label)
            || SuiteScreenObservation.readsSlackSearch(profile, layer, role, label)
            || SuiteScreenObservation.readsTelegramList(profile, layer, role, label)
            || SuiteScreenObservation.retriesListRead(profile, layer, role, label)
            || SuiteScreenObservation.refreshesFiles(profile, layer, role, label)
            || SuiteScreenObservation.readsFilesLibraryPosition(profile, layer, role, label)
            || SuiteScreenObservation.readsFilesDestinationParent(profile, layer, role, label);
        return longerReadback ? SCREEN_FOCUSED_READBACK_DURATION_MS : SCREEN_READBACK_DURATION_MS;
    }

    private boolean suiteOfferCurrent(SuiteScreenOffer offered, CancellationSignal signal) {
        return SystemClock.elapsedRealtime() < offered.expiry()
            && observationCurrent(offered.profile(), offered.assistant(), offered.page(), offered.visit(), offered.capture(), signal)
            && suiteLayerCurrent(offered.offer());
    }

    private boolean borrowedOfferCurrent(SuiteScreenObservation.Profile profile, BorrowedCameraCapture capture) {
        return profile.cameraCapture() == isCameraCaptureTask()
            && (!profile.cameraCapture() || captureSourceRead && cameraCaptureCurrent(capture));
    }

    private boolean suiteLayerCurrent(SuiteScreenObservation.Offer offer) {
        return !"phone-keypad".equals(offer.layer())
            || ("phone".equals(alphaAppId()) && AlphaCallStatePlugin.confirmedIdle(this));
    }

    private void checkSuitePreparation(SuiteScreenOffer offered, long request, String script, String readback, long expires,
        CancellationSignal signal, Consumer<Bundle> complete) {
        if (request != suiteScreenRequest || !suiteOfferCurrent(offered, signal)) {
            complete.accept(screenResult("refused"));
            return;
        }
        offered.page().evaluateJavascript(script, result -> {
            if (request != suiteScreenRequest || !suiteOfferCurrent(offered, signal)) {
                complete.accept(screenResult("refused"));
                return;
            }
            if ("\"pending\"".equals(result) && SystemClock.uptimeMillis() < expires) {
                mainHandler.postDelayed(() -> checkSuitePreparation(offered, request, readback, readback, expires, signal, complete),
                    SCREEN_READBACK_INTERVAL_MS);
                return;
            }
            var reviewed = SuiteScreenObservation.preparedReview(offered.profile(), offered.offer(), result);
            if (reviewed == null) {
                complete.accept(screenResult("refused"));
                return;
            }
            suiteScreenReview = new SuiteScreenReview(offered, reviewed.nonce());
            var reply = screenResult("prepared");
            reply.putString(SuiteScreenObservation.REVIEW_NONCE, reviewed.nonce());
            reply.putString(SuiteScreenObservation.REVIEW_TITLE, reviewed.title());
            reply.putString(SuiteScreenObservation.REVIEW_DETAIL, reviewed.detail());
            complete.accept(reply);
        });
    }

    private void commitThinReview(String actionId, String nonce, CancellationSignal signal, Consumer<Bundle> complete) {
        var reviewed = suiteScreenReview;
        if (reviewed == null || !reviewed.nonce().equals(nonce) || !reviewed.offer().profile().carrier().equals(actionId)
            || !suiteOfferCurrent(reviewed.offer(), signal)) {
            complete.accept(screenResult("refused"));
            return;
        }
        suiteScreenReview = null;
        String handle = JSONObject.quote(nonce);
        long expires = SystemClock.uptimeMillis() + SCREEN_FOCUSED_READBACK_DURATION_MS;
        whenScreenFocused(reviewed.offer(), signal, expires, () -> checkSuiteScreenResult(reviewed.offer(),
            "window.alphaSuiteScreen?.commit(" + handle + ") ?? null",
            "window.alphaSuiteScreen?.status(" + handle + ") ?? null", expires, signal, false, complete), complete);
    }

    private void whenScreenFocused(SuiteScreenOffer offered, CancellationSignal signal, long expires,
        Runnable dispatch, Consumer<Bundle> complete) {
        Runnable ready = () -> {
            if (windowFocused && hasWindowFocus() && SystemClock.uptimeMillis() < expires && suiteOfferCurrent(offered, signal)) {
                dispatch.run();
            } else complete.accept(screenResult("refused"));
        };
        if (windowFocused && hasWindowFocus()) {
            ready.run();
        } else if (screenFocus != null) {
            complete.accept(screenResult("refused"));
        } else {
            Runnable timeout = () -> finishScreenFocus(false);
            screenFocus = new ScreenFocus(ready, complete, timeout);
            mainHandler.postAtTime(timeout, expires);
        }
    }

    private void finishScreenFocus(boolean focused) {
        var waiting = screenFocus;
        if (waiting == null) return;
        screenFocus = null;
        mainHandler.removeCallbacks(waiting.timeout());
        if (focused) waiting.ready().run();
        else waiting.complete().accept(screenResult("refused"));
    }

    private void checkSuiteScreenResult(SuiteScreenOffer offered, String script, String readback, long expires,
        CancellationSignal signal, boolean needsFocus, Consumer<Bundle> complete) {
        long request = suiteScreenRequest;
        BooleanSupplier current = () -> request == suiteScreenRequest
            && observationCurrent(offered.profile(), offered.assistant(), offered.page(), offered.visit(), offered.capture(), signal)
            && (!needsFocus || windowFocused && hasWindowFocus());
        SuiteScreenResult.waitFor(script, readback, expires, new SuiteScreenResult.Schedule(
            SystemClock::uptimeMillis, mainHandler::postAtTime, mainHandler::removeCallbacks), current,
            (javascript, reply) -> offered.page().evaluateJavascript(javascript, reply::accept),
            result -> {
                if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                    Log.d(TAG, "event=screen_action status=" + result + " expired=" + (SystemClock.uptimeMillis() >= expires));
                }
                complete.accept(screenResult(result));
            });
    }

    private static Bundle screenResult(String status) {
        Bundle result = new Bundle();
        result.putString(SuiteScreenObservation.STATUS, status);
        return result;
    }

    private boolean observationCurrent(SuiteScreenObservation.Profile profile, VoiceInteractor assistant, WebView page, long visit,
        BorrowedCameraCapture capture, CancellationSignal signal) {
        if (profile == null || !profile.app().id().equals(alphaAppId()) || !profile.app().view().equals(alphaViewName())
            || !profile.app().surface().equals(alphaSurfaceMode()) || Build.VERSION.SDK_INT < 33 || signal.isCanceled()
            || assistant == null || assistant != getVoiceInteractor() || assistant.isDestroyed()
            || !AlphaIpcContract.CORE_PACKAGE.equals(assistant.getPackageName())
            || !AlphaIpcContract.hasCoreSignature(this, assistant.getPackageName())) return false;
        return screenPageCurrent(page, visit) && borrowedOfferCurrent(profile, capture);
    }

    private boolean screenPageCurrent(WebView page, long visit) {
        if (!topResumed || !resumed || documentVisit != visit || !pageLoaded || isFinishing() || isDestroyed()) return false;
        var bridge = getBridge();
        var window = getWindow();
        if (page == null || bridge == null || bridge.getWebView() != page || bridge.getServerUrl() != null || window == null
            || !page.isAttachedToWindow() || !page.isShown() || page.getRootView() != window.getDecorView()
            || (window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0) return false;
        String local = bridge.getLocalUrl();
        String url = page.getUrl();
        if (local == null || url == null) return false;
        Uri origin = Uri.parse(local);
        Uri current = Uri.parse(url);
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        UserManager users = getSystemService(UserManager.class);
        PowerManager power = getSystemService(PowerManager.class);
        return webIsLocal(origin) && webIsLocal(current)
            && lock != null && !lock.isKeyguardLocked() && !lock.isDeviceLocked()
            && users != null && users.isSystemUser() && users.isUserUnlocked() && power != null && power.isInteractive();
    }

    long cameraReturnEpoch(long previousLoss) {
        if (topResumed) return 0;
        long loss = cameraTopLoss;
        return loss > previousLoss ? loss : 0;
    }

    void readCameraReturn(WebView page, long loss, Consumer<Boolean> complete) {
        long visit = documentVisit;
        if (cameraTopLoss != loss || !screenPageCurrent(page, visit)) {
            complete.accept(false);
            return;
        }
        page.evaluateJavascript("(() => {"
            + " const viewfinder = document.querySelector('[data-alpha-surface=app][data-alpha-view=Camera]"
            + " [data-alpha-camera-root][data-alpha-camera-native] [data-alpha-camera=viewfinder]');"
            + " const bounds = viewfinder?.getBoundingClientRect();"
            + " return document.visibilityState === 'visible' && bounds?.width > 0 && bounds.height > 0"
            + " && !viewfinder.closest('[hidden], [inert]');"
            + " })()", visible -> complete.accept("true".equals(visible) && cameraTopLoss == loss && screenPageCurrent(page, visit)));
    }

    void prepareOwnerCameraCapture(String claim, String kind, String selected, Consumer<CameraCaptureSource> complete) {
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        long visit = documentVisit;
        if (!AlphaCameraCaptureHandoff.CAMERA_PACKAGE.equals(getPackageName()) || !"camera".equals(alphaAppId())
            || !hasWindowFocus() || !screenPageCurrent(page, visit)) {
            complete.accept(null);
            return;
        }
        var origin = new CameraCaptureSource.Origin(this, page, cameraTopLoss);
        try {
            diagnosticWorker.execute(() -> {
                var source = CameraCaptureSource.open(this, origin, claim, kind, selected);
                mainHandler.post(() -> {
                    if (source == null || hasWindowFocus() && screenPageCurrent(page, visit)) complete.accept(source);
                    else {
                        source.close();
                        complete.accept(null);
                    }
                });
            });
        } catch (RejectedExecutionException unavailable) {
            complete.accept(null);
        }
    }

    @Override public void onResume() {
        super.onResume();
        resumed = true;
        registerPreferencesObserver();
        registerThemeObserver();
        syncSharedAppearanceAndTextScale();
        deliverPendingCaptureIntent();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        syncSharedAppearanceAndTextScale();
    }

    @Override public void onPause() {
        resumed = false;
        if (foregroundAppBar != null) foregroundAppBar.setTopResumed(false);
        leaveScreenVisit();
        windowFocused = false;
        clearForegroundContext();
        super.onPause();
    }

    @Override public void onStop() {
        if (isCameraCaptureTask()) finishCameraCapture();
        super.onStop();
    }

    @Override public void onDestroy() {
        closeCameraCapture();
        if (imageChanges != null) {
            unregisterReceiver(imageChanges);
            imageChanges = null;
        }
        if (foregroundAppBar != null) foregroundAppBar.setTopResumed(false);
        leaveScreenVisit();
        mainHandler.removeCallbacksAndMessages(null);
        clearForegroundContext();
        unregisterPreferencesObserver();
        unregisterThemeObserver();
        bufferedIntent = null;
        bufferedViewIntent = null;
        failPendingActions("ActivityDestroyed");
        diagnosticWorker.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (isCameraCaptureTask()) {
            if (borrowedCapture != null && intent != null) {
                var other = AlphaAgentOpenActivity.consumeHandoff(intent.getStringExtra(AlphaAgentOpenActivity.EXTRA_INTERNAL_HANDOFF));
                if (other != null) AlphaAgentOpenActivity.reject(other, AlphaIpcContract.FAIL_NOT_READY);
            }
            return;
        }
        setIntent(intent);
        leaveScreenVisit();
        captureAgentIntent(intent);
        captureViewIntent(intent);
        workflowFocused();
        logLaunchDiagnostics(intent);
    }

    // spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"
    long workflowVisit() {
        return "workflows".equals(alphaAppId()) && topResumed && isForegroundFocused() ? foregroundVisit : -1;
    }

    // spec/app/settings/carrier.md, "Opening the page reads nothing; leaving it, the phone locking or Alpha going to the background forgets everything it read, and an answer that comes later is refused"
    long carrierVisit() {
        return "settings".equals(alphaAppId()) && pageLoaded && localPage && topResumed && isForegroundFocused()
            ? foregroundVisit : -1;
    }

    private void workflowFocused() {
        if (workflowVisit() < 0 || getBridge() == null) return;
        PluginHandle handle = getBridge().getPlugin("ElizaNotifications");
        if (handle != null && handle.getInstance() instanceof RemoteNotificationsPlugin plugin) plugin.workflowFocused();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        if (!hasFocus) foregroundVisit += 1;
        else workflowFocused();
        if (hasFocus) finishScreenFocus(true);
        if (!hasFocus || !pageLoaded) return;
        deliverPendingCaptureIntent();
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        if (page != null) {
            page.evaluateJavascript("window.dispatchEvent(new Event('focus'))", null);
        }
    }

    /** True while this activity is resumed, focused, and the user device is unlocked. */
    public boolean isForegroundFocused() {
        return resumed && windowFocused && !isFinishing() && !isDestroyed();
    }

    /** Checks whether {@code activity} is foreground-focused on an unlocked device. */
    public static boolean shareForeground(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        if (activity instanceof AlphaBaseActivity alpha) {
            if (!alpha.isForegroundFocused()) return false;
        } else if (Looper.myLooper() == Looper.getMainLooper()) {
            if (!activity.hasWindowFocus()) return false;
        } else {
            return false;
        }
        KeyguardManager lock = activity.getSystemService(KeyguardManager.class);
        UserManager users = activity.getSystemService(UserManager.class);
        return lock != null && users != null && !lock.isDeviceLocked() && users.isUserUnlocked();
    }

    /** Enables or disables capturing hardware volume keys as Camera shutter triggers. */
    public void setVolumeShutter(boolean enabled) {
        volumeShutterEnabled = enabled;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (volumeShutterEnabled && event != null) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    var bridge = getBridge();
                    WebView page = bridge == null ? null : bridge.getWebView();
                    if (page != null) {
                        page.evaluateJavascript("window.dispatchEvent(new Event('alpha:volume-shutter'))", null);
                    }
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /** Resolves a pending signed cross-app agent action callback identified by {@code claimId}. */
    public boolean replyAction(String claimId, boolean switched, String resultJson, String errorCode) {
        if (claimId == null || claimId.isEmpty()) return false;
        if (isCameraCaptureTask()) {
            BorrowedCameraCapture current = borrowedCapture;
            if (current == null || !current.matches(claimId) || !pendingActions.containsKey(claimId)) return false;
            var bridge = getBridge();
            WebView page = bridge == null ? null : bridge.getWebView();
            boolean drawn = switched && cameraCaptureCurrent(current) && captureSourceRead
                && screenPageCurrent(page, documentVisit)
                && AlphaCameraCaptureHandoff.DRAWN_RESULT.equals(resultJson) && (errorCode == null || errorCode.isEmpty());
            boolean delivered = deliverAction(claimId, drawn, drawn ? AlphaCameraCaptureHandoff.DRAWN_RESULT : null,
                drawn ? null : AlphaIpcContract.FAIL_NOT_READY);
            if (!drawn) finishCameraCapture();
            return delivered;
        }
        return deliverAction(claimId, switched, resultJson, errorCode);
    }

    private boolean deliverAction(String claimId, boolean switched, String resultJson, String errorCode) {
        IAlphaActionCallback callback = pendingActions.remove(claimId);
        if (callback == null) return false;
        try {
            callback.onResult(claimId, switched, resultJson, errorCode);
            return true;
        } catch (RemoteException dead) {
            return false;
        }
    }

    private void installCaptureStream(WebView page) {
        var bridge = getBridge();
        BridgeWebViewClient prior = bridge.getWebViewClient();
        bridge.setWebViewClient(new BridgeWebViewClient(bridge) {
            @Override public WebResourceResponse shouldInterceptRequest(WebView web, WebResourceRequest request) {
                Uri url = request.getUrl();
                String path = url.getPath();
                if (path == null || !path.startsWith(BorrowedCameraCapture.PATH)) return prior.shouldInterceptRequest(web, request);
                BorrowedCameraCapture current = borrowedCapture;
                return web == page && captureSourceRead && cameraCaptureCurrent(current)
                    ? current.serve(request) : BorrowedCameraCapture.missing();
            }
        });
    }

    private boolean cameraCaptureCurrent(BorrowedCameraCapture capture) {
        if (capture == null || borrowedCapture != capture || !localPage || !topResumed || !resumed
            || isFinishing() || isDestroyed()) {
            return false;
        }
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        UserManager users = getSystemService(UserManager.class);
        PowerManager power = getSystemService(PowerManager.class);
        return lock != null && !lock.isKeyguardLocked() && !lock.isDeviceLocked()
            && users != null && users.isSystemUser() && users.isUserUnlocked() && power != null && power.isInteractive();
    }

    public JSObject readCameraCapture(String claim) {
        BorrowedCameraCapture capture = borrowedCapture;
        if (!cameraCaptureCurrent(capture) || !capture.matches(claim)) return null;
        captureSourceRead = true;
        return capture.read();
    }

    public boolean releaseCameraCapture(String claim, String returnNonce) {
        BorrowedCameraCapture capture = borrowedCapture;
        if (capture == null || !capture.matches(claim)) return false;
        if (returnNonce != null) {
            CameraReturn pending = cameraReturn;
            if (pending == null || pending.capture() != capture || !pending.nonce().equals(returnNonce)
                || pending.signal().isCanceled() || SystemClock.uptimeMillis() >= pending.expires() || !captureSourceRead
                || !cameraCaptureCurrent(capture)) return false;
            cameraReturn = null;
            if (!capture.armReturn(returnNonce, pending.callback())) return false;
        }
        finishCameraCapture();
        return true;
    }

    private void finishCameraCapture() {
        closeCameraCapture();
        failPendingActions(AlphaIpcContract.FAIL_NOT_READY);
        if (!isFinishing() && !isDestroyed()) finishAndRemoveTask();
    }

    private void closeCameraCapture() {
        BorrowedCameraCapture capture = borrowedCapture;
        borrowedCapture = null;
        cameraReturn = null;
        captureSourceRead = false;
        if (capture != null) capture.close();
    }

    final boolean leaveAppTask() {
        if (!isCameraCaptureTask()) return moveTaskToBack(true);
        finishCameraCapture();
        return true;
    }

    private void registerBackDispatcher() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                var bridge = getBridge();
                WebView view = bridge == null ? null : bridge.getWebView();
                if (view == null) {
                    leaveAppTask();
                    return;
                }
                String script = "(() => { if (document.documentElement?.dataset.alphaCanGoBack === 'true'"
                    + " || document.querySelector('[data-alpha-app-back]')) { "
                    + BACK_EVENT + "; return true; } return false; })()";
                view.evaluateJavascript(script, handled -> {
                    if (!"true".equals(handled) && getBridge() == bridge && bridge.getWebView() == view && isForegroundFocused()) {
                        leaveAppTask();
                    }
                });
            }
        });
    }

    private void followWindowInsets() {
        var bridge = getBridge();
        if (bridge == null) return;
        bridge.addWebViewListener(new WebViewListener() {
            @Override public void onPageStarted(WebView page) {
                pageLoaded = false;
                if (isCameraCaptureTask() && localPage) {
                    localPage = false;
                    finishCameraCapture();
                }
                leaveScreenVisit();
            }

            @Override public void onPageLoaded(WebView page) {
                if (isCameraCaptureTask() || "settings".equals(alphaAppId())) {
                    String url = page.getUrl();
                    Uri origin = url == null ? Uri.EMPTY : Uri.parse(url);
                    localPage = bridge.getServerUrl() == null && webIsLocal(origin);
                    if (!localPage && isCameraCaptureTask()) {
                        finishCameraCapture();
                        return;
                    }
                }
                pageLoaded = true;
                if (insets != null) insets.publish(page);
                syncSharedAppearanceAndTextScale();
                if (isCameraCaptureTask()) {
                    deliverPendingCaptureIntent();
                } else if (bufferedIntent != null) {
                    JSONObject pending = bufferedIntent;
                    bufferedIntent = null;
                    dispatchIntentToPage(page, pending);
                }
                JSONObject pendingView = bufferedViewIntent;
                if (pendingView != null) {
                    bufferedViewIntent = null;
                    dispatchViewIntentToPage(page, pendingView);
                }
            }
        });
        View decor = getWindow().getDecorView();
        ViewCompat.setOnApplyWindowInsetsListener(decor, (view, incoming) -> {
            var bars = incoming.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            float density = getResources().getDisplayMetrics().density;
            InsetsState measured = new InsetsState(
                Math.round(bars.top / density),
                Math.round(bars.bottom / density),
                incoming.isVisible(WindowInsetsCompat.Type.ime())
            );
            if (!measured.equals(insets)) {
                insets = measured;
                var currentBridge = getBridge();
                WebView webView = currentBridge == null ? null : currentBridge.getWebView();
                if (webView != null) measured.publish(webView);
            }
            return ViewCompat.onApplyWindowInsets(view, incoming);
        });
        ViewCompat.requestApplyInsets(decor);
    }

    private boolean webIsLocal(Uri uri) {
        String host = isCameraCaptureTask() ? AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_HOST : "localhost";
        return "https".equals(uri.getScheme()) && host.equals(uri.getEncodedAuthority());
    }

    // spec/app/shell/index.md, "The phone says what it admits, and an app it no longer admits leaves the trail"
    private void followImageProvisioning() {
        var rule = AlphaSuitePolicy.defaults().ruleForPackage(getPackageName());
        if (rule == null || !rule.imageOnly() || !"app".equals(rule.surface())) return;
        IntentFilter changes = new IntentFilter("android.intent.action.OVERLAY_CHANGED");
        changes.addAction(Intent.ACTION_PACKAGE_ADDED);
        changes.addAction(Intent.ACTION_PACKAGE_REMOVED);
        changes.addAction(Intent.ACTION_PACKAGE_REPLACED);
        changes.addAction(Intent.ACTION_PACKAGE_CHANGED);
        changes.addDataScheme("package");
        changes.addDataSchemeSpecificPart(AlphaIpcContract.CORE_PACKAGE, PatternMatcher.PATTERN_LITERAL);
        imageChanges = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                refreshImageProvisioning();
            }
        };
        ContextCompat.registerReceiver(this, imageChanges, changes, ContextCompat.RECEIVER_NOT_EXPORTED);
        PluginHandle handle = getBridge().getPlugin("AlphaDevice");
        if (handle != null && handle.getInstance() instanceof RemoteDevicePlugin device) {
            device.followBrokerAvailability(() -> mainHandler.post(this::refreshImageProvisioning));
        }
    }

    private void refreshImageProvisioning() {
        if (imageChanges == null || isFinishing() || isDestroyed()) return;
        leaveScreenVisit();
        var bridge = getBridge();
        if (bridge != null && bridge.getServerUrl() == null) bridge.triggerWindowJSEvent("alpha-image-provisioning");
    }

    private void registerPreferencesObserver() {
        if (preferencesObserver != null || !AlphaIpcContract.hasSameSignatureAsCore(this)) return;
        preferencesObserver = new ContentObserver(mainHandler) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                syncSharedAppearanceAndTextScale();
            }
        };
        try {
            getContentResolver().registerContentObserver(
                Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING),
                true,
                preferencesObserver
            );
        } catch (RuntimeException ignored) {
            preferencesObserver = null;
        }
    }

    private void unregisterPreferencesObserver() {
        if (preferencesObserver == null) return;
        try {
            getContentResolver().unregisterContentObserver(preferencesObserver);
        } catch (RuntimeException ignored) {
        }
        preferencesObserver = null;
    }

    private void registerThemeObserver() {
        if (themeObserver != null || !AlphaIpcContract.hasCoreSignature(this, AlphaSuiteThemeSync.SETTINGS_PACKAGE)) return;
        themeObserver = new ContentObserver(mainHandler) {
            @Override public void onChange(boolean selfChange) {
                syncSharedAppearanceAndTextScale();
            }

            @Override public void onChange(boolean selfChange, Uri uri) {
                syncSharedAppearanceAndTextScale();
            }
        };
        try {
            getContentResolver().registerContentObserver(
                AlphaSuiteThemeSync.activeThemeUri(),
                false,
                themeObserver
            );
        } catch (RuntimeException ignored) {
            themeObserver = null;
        }
    }

    private void unregisterThemeObserver() {
        if (themeObserver == null) return;
        try {
            getContentResolver().unregisterContentObserver(themeObserver);
        } catch (RuntimeException ignored) {
        }
        themeObserver = null;
    }

    private String readSharedAppearancePreference() {
        if (!AlphaIpcContract.hasSameSignatureAsCore(this)) return null;
        try {
            Bundle snapshot = getContentResolver().call(
                Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING),
                AlphaIpcContract.PREF_METHOD_SNAPSHOT,
                null,
                null
            );
            if (snapshot == null) return null;
            Bundle values = snapshot.getBundle(AlphaIpcContract.PREF_RESULT_SNAPSHOT);
            if (values == null) values = snapshot;
            return values.getString(AlphaIpcContract.KEY_APPEARANCE);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private void syncSharedAppearanceAndTextScale() {
        if (isFinishing() || isDestroyed()) return;
        float fontScale = getResources().getConfiguration().fontScale;
        if (!Float.isFinite(fontScale) || fontScale <= 0f) fontScale = 1f;
        int zoom = Math.max(1, Math.round(100f * fontScale));
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        if (page != null) {
            page.getSettings().setTextZoom(zoom);
        }

        boolean systemDark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
        String rawThemeMode = AlphaSuiteThemeSync.queryActiveThemeMode(this);
        String rawAppearance = readSharedAppearancePreference();
        AlphaSuiteThemeSync.Palette palette = AlphaSuiteThemeSync.resolve(rawThemeMode, rawAppearance, systemDark);
        AlphaSuiteThemeSync.applyToWindow(this, page, palette, pageLoaded);
    }

    private void captureAgentIntent(Intent intent) {
        boolean captureTask = isCameraCaptureTask() && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(getPackageName());
        if (intent == null || !AlphaIpcContract.ACTION_AGENT_OPEN.equals(intent.getAction())) {
            if (captureTask) finishCameraCapture();
            return;
        }
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
            if (captureTask) finishCameraCapture();
            return;
        }
        String handoffToken = intent.getStringExtra(AlphaAgentOpenActivity.EXTRA_INTERNAL_HANDOFF);
        intent.removeExtra(AlphaAgentOpenActivity.EXTRA_INTERNAL_HANDOFF);
        AlphaAgentOpenActivity.VerifiedOpen handoff = AlphaAgentOpenActivity.consumeHandoff(handoffToken);
        boolean captureRoute = AlphaCameraCaptureHandoff.URI.equals(intent.getDataString())
            || handoff != null && AlphaCameraCaptureHandoff.URI.equals(handoff.uri());
        if (captureTask || captureRoute) {
            BorrowedCameraCapture capture = handoff == null ? null : handoff.cameraCapture();
            if (!captureTask || !captureRoute || capture == null || borrowedCapture != null) {
                if (handoff != null) AlphaAgentOpenActivity.reject(handoff, AlphaIpcContract.FAIL_UNAUTHORIZED);
                if (captureTask) finishCameraCapture();
                return;
            }
            borrowedCapture = capture;
        }
        String uriString;
        String claimId;
        int ticket;
        String nonce;
        String payload;
        IAlphaActionCallback callback;
        if (handoff != null) {
            uriString = handoff.uri();
            claimId = handoff.claimId();
            ticket = handoff.ticket();
            nonce = handoff.nonce();
            payload = handoff.payload();
            callback = handoff.callback();
        } else {
            if (!isVerifiedCoreCaller()) {
                Log.w(TAG, "event=agent_open_rejected app=" + alphaAppId() + " view=" + alphaViewName() + " reason=unverified_caller");
                rejectUnverifiedCallback(intent);
                return;
            }
            uriString = intent.getDataString();
            claimId = intent.getStringExtra(AlphaIpcContract.EXTRA_CLAIM_ID);
            ticket = intent.getIntExtra(AlphaIpcContract.EXTRA_TICKET, 0);
            nonce = intent.getStringExtra(AlphaIpcContract.EXTRA_NONCE);
            payload = intent.getStringExtra(AlphaIpcContract.EXTRA_PAYLOAD);
            if (payload != null && payload.getBytes(StandardCharsets.UTF_8).length > AlphaIpcContract.MAX_INTENT_PAYLOAD_BYTES) {
                Log.w(TAG, "event=agent_open_rejected app=" + alphaAppId() + " view=" + alphaViewName() + " reason=payload_too_large");
                rejectCallbackFromExtras(intent.getExtras(), claimId, AlphaIpcContract.FAIL_TOO_LARGE);
                return;
            }
            Bundle extras = intent.getExtras();
            IBinder binder = extras == null ? null : extras.getBinder(AlphaIpcContract.EXTRA_CALLBACK);
            callback = binder == null ? null : IAlphaActionCallback.Stub.asInterface(binder);
        }
        Log.i(TAG, "event=agent_open app=" + alphaAppId() + " view=" + alphaViewName() + " verified=true claimId=" + (claimId == null ? "" : claimId));
        if (callback != null && claimId != null && !claimId.isEmpty()) {
            IAlphaActionCallback replaced = pendingActions.put(claimId, callback);
            if (replaced != null && replaced != callback) {
                try {
                    replaced.onResult(claimId, false, null, "Superseded");
                } catch (RemoteException ignored) {
                }
            }
        }
        JSONObject detail = new JSONObject();
        try {
            detail.put("action", AlphaIpcContract.ACTION_AGENT_OPEN);
            detail.put("appId", alphaAppId());
            detail.put("view", alphaViewName());
            detail.put("uri", uriString == null ? JSONObject.NULL : uriString);
            detail.put("claimId", claimId == null ? JSONObject.NULL : claimId);
            detail.put("ticket", ticket);
            detail.put("nonce", nonce == null ? JSONObject.NULL : nonce);
            detail.put("payload", payload == null ? JSONObject.NULL : payload);
        } catch (JSONException impossible) {
            return;
        }
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        if (captureTask) {
            bufferedIntent = detail;
            deliverPendingCaptureIntent();
        } else if (page != null && pageLoaded) {
            dispatchIntentToPage(page, detail);
        } else {
            JSONObject superseded = bufferedIntent;
            bufferedIntent = detail;
            if (superseded != null) {
                String supersededClaimId = superseded.optString("claimId", "");
                if (!supersededClaimId.isEmpty() && !supersededClaimId.equals(claimId)) {
                    replyAction(supersededClaimId, false, null, "Superseded");
                }
            }
        }
    }

    private boolean isVerifiedCoreCaller() {
        if (!AlphaIpcContract.hasSameSignatureAsCore(this)) return false;
        if (Build.VERSION.SDK_INT >= 34) {
            return AlphaIpcContract.CORE_PACKAGE.equals(getLaunchedFromPackage());
        }
        return false;
    }

    private void rejectUnverifiedCallback(Intent intent) {
        rejectCallbackFromExtras(intent.getExtras(), intent.getStringExtra(AlphaIpcContract.EXTRA_CLAIM_ID), AlphaIpcContract.FAIL_UNAUTHORIZED);
    }

    private void rejectCallbackFromExtras(Bundle extras, String claimId, String errorCode) {
        if (extras == null) return;
        IBinder binder = extras.getBinder(AlphaIpcContract.EXTRA_CALLBACK);
        if (binder == null) return;
        IAlphaActionCallback callback = IAlphaActionCallback.Stub.asInterface(binder);
        if (callback == null) return;
        try {
            callback.onResult(claimId == null ? "" : claimId, false, null, errorCode);
        } catch (RemoteException ignored) {
        }
    }

    private void deliverPendingCaptureIntent() {
        if (!isCameraCaptureTask() || bufferedIntent == null || !cameraCaptureCurrent(borrowedCapture)) return;
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        if (!screenPageCurrent(page, documentVisit)) return;
        JSONObject pending = bufferedIntent;
        bufferedIntent = null;
        dispatchIntentToPage(page, pending);
    }

    private void dispatchIntentToPage(WebView page, JSONObject detail) {
        String encoded = JSONObject.quote(detail.toString());
        page.evaluateJavascript(
            "(() => { const detail = JSON.parse(" + encoded + ");"
                + " window.__alphaPendingAppIntent = detail;"
                + " window.dispatchEvent(new CustomEvent('alpha-intent', { detail })); })()",
            null
        );
    }

    private void captureViewIntent(Intent intent) {
        if (intent == null || !"browser".equals(alphaAppId())) return;
        if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        String action = intent.getAction();
        JSONObject detail = new JSONObject();
        try {
            if (Intent.ACTION_VIEW.equals(action)) {
                Uri data = intent.getData();
                if (data == null) return;
                String scheme = data.getScheme();
                String host = data.getHost();
                String rawUrl = data.toString();
                if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) return;
                if (host == null || host.isBlank() || data.getUserInfo() != null || rawUrl.length() > 8192) return;
                detail.put("action", action);
                detail.put("url", rawUrl);
            } else if (Intent.ACTION_WEB_SEARCH.equals(action)) {
                String query = intent.getStringExtra("query");
                if (query == null || query.isBlank() || query.length() > 2048) return;
                detail.put("action", action);
                detail.put("query", query.trim());
            } else {
                return;
            }
        } catch (JSONException impossible) {
            return;
        }
        Log.i(TAG, "event=browser_view_intent app=" + alphaAppId() + " action=" + action);
        var bridge = getBridge();
        WebView page = bridge == null ? null : bridge.getWebView();
        if (page != null && pageLoaded) {
            dispatchViewIntentToPage(page, detail);
        } else {
            bufferedViewIntent = detail;
        }
    }

    private void dispatchViewIntentToPage(WebView page, JSONObject detail) {
        String encoded = JSONObject.quote(detail.toString());
        page.evaluateJavascript(
            "(() => { const detail = JSON.parse(" + encoded + ");"
                + " window.__alphaPendingBrowserIntent = detail;"
                + " window.dispatchEvent(new CustomEvent('alpha-browser-view-intent', { detail })); })()",
            null
        );
    }

    private void clearForegroundContext() {
        var bridge = getBridge();
        if (bridge == null) return;
        PluginHandle handle = bridge.getPlugin("AlphaContext");
        if (handle != null && handle.getInstance() instanceof AlphaContextPlugin contextPlugin) {
            contextPlugin.clearViewContext(alphaViewName());
        }
    }

    private void logLaunchDiagnostics(Intent intent) {
        String action = intent == null || intent.getAction() == null ? "none" : intent.getAction();
        Uri data = intent == null ? null : intent.getData();
        String uriSummary = data == null ? "none" : (data.getScheme() + "://" + data.getHost() + (data.getPath() == null ? "" : data.getPath()));
        try {
            diagnosticWorker.execute(() -> {
            boolean coreSignature = AlphaIpcContract.hasSameSignatureAsCore(this);
            boolean prefsConnected = false;
            int prefsKeys = 0;
            String aiMode = "unset";
            if (coreSignature) {
                try {
                    Bundle snapshot = getContentResolver().call(
                        Uri.parse(AlphaIpcContract.PREFERENCES_URI_STRING),
                        AlphaIpcContract.PREF_METHOD_SNAPSHOT,
                        null,
                        null
                    );
                    if (snapshot != null) {
                        prefsConnected = true;
                        Bundle values = snapshot.getBundle(AlphaIpcContract.PREF_RESULT_SNAPSHOT);
                        Bundle resolved = values == null ? snapshot : values;
                        prefsKeys = resolved.keySet().size();
                        String modeValue = resolved.getString(AlphaIpcContract.KEY_AI_MODE);
                        if (modeValue != null && !modeValue.isBlank()) aiMode = modeValue;
                    }
                } catch (RuntimeException ignored) {
                }
            }
            boolean brokerBound = false;
            String agentState = "unavailable";
            var bridge = getBridge();
            if (bridge != null) {
                PluginHandle handle = bridge.getPlugin("ElizaAgent");
                if (handle != null && handle.getInstance() instanceof RemoteAgentPlugin agentPlugin) {
                    RemoteAgentPlugin.BrokerProbe probe = agentPlugin.probeBroker();
                    brokerBound = probe.bound();
                    agentState = probe.state();
                }
            }
            Log.i(TAG, "event=launch app=" + alphaAppId()
                + " view=" + alphaViewName()
                + " surface=" + alphaSurfaceMode()
                + " action=" + action
                + " uri=" + uriSummary
                + " coreSignatureMatch=" + coreSignature
                + " prefsConnected=" + prefsConnected
                + " prefsKeys=" + prefsKeys
                + " aiMode=" + aiMode
                + " agentBrokerBound=" + brokerBound
                + " agentState=" + agentState);
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private void failPendingActions(String errorCode) {
        for (Map.Entry<String, IAlphaActionCallback> entry : pendingActions.entrySet()) {
            IAlphaActionCallback callback = pendingActions.remove(entry.getKey());
            if (callback == null) continue;
            try {
                callback.onResult(entry.getKey(), false, null, errorCode);
            } catch (RemoteException ignored) {
            }
        }
    }
}
