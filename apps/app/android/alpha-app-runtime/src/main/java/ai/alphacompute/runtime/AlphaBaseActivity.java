package ai.alphacompute.runtime;

import ai.alphacompute.alphaphone.AlphaCallStatePlugin;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.ForegroundAppBar;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.ThinNotesObservation;
import android.app.Activity;
import android.app.DirectAction;
import android.app.VoiceInteractor;
import android.app.KeyguardManager;
import android.content.Intent;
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
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebChromeClient;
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

/** Base Capacitor activity for every standalone thin Alpha app, wiring IPC proxies, shared theme/textScale, and signed agent intents. */
public abstract class AlphaBaseActivity extends BridgeActivity {
    private static final String TAG = "AlphaThinApp";
    private static final String BACK_EVENT = "window.dispatchEvent(new Event('alpha-back'))";
    private static final long SCREEN_READBACK_DURATION_MS = 1_200;
    private static final long SCREEN_FOCUSED_READBACK_DURATION_MS = ThinNotesObservation.FOCUSED_ACTION_LIMIT_MS;
    private static final long SCREEN_READBACK_INTERVAL_MS = 40;

    private final Map<String, IAlphaActionCallback> pendingActions = new ConcurrentHashMap<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService diagnosticWorker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "AlphaThinAppDiag");
        thread.setDaemon(true);
        return thread;
    });

    private ContentObserver preferencesObserver;
    private ContentObserver themeObserver;
    private InsetsState insets;
    private JSONObject bufferedIntent;
    private JSONObject bufferedViewIntent;
    private volatile boolean pageLoaded;
    private boolean topResumed;
    private ForegroundAppBar foregroundAppBar;
    private long documentVisit;
    private long thinScreenRequest;
    private ThinScreenOffer thinScreenOffer;
    private ThinScreenReview thinScreenReview;
    private ScreenFocus screenFocus;
    private volatile boolean volumeShutterEnabled;
    private volatile boolean resumed;
    private volatile boolean windowFocused;

    private record ThinScreenOffer(ThinNotesObservation.Profile profile, VoiceInteractor assistant, WebView page, long visit,
        long expiry, ThinNotesObservation.Offer offer, Map<String, String> reviews) {}

    private record ThinScreenReview(ThinScreenOffer offer, String nonce) {}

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

    /** Hook for thin app subclasses to register additional app-specific Capacitor plugins. */
    protected void registerAppPlugins() {}

    @Override public void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        if (AlphaSuitePolicy.defaults().ownsCommunicationsBar(getPackageName())) {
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
        registerPlugin(RemoteHostedDigestPlugin.class);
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
        followWindowInsets();
        registerBackDispatcher();
        captureAgentIntent(getIntent());
        captureViewIntent(getIntent());
        logLaunchDiagnostics(getIntent());
    }

    @Override public void onTopResumedActivityChanged(boolean top) {
        super.onTopResumedActivityChanged(top);
        topResumed = top;
        if (foregroundAppBar != null) foregroundAppBar.setTopResumed(top);
        leaveScreenVisit();
    }

    @Override public void onMultiWindowModeChanged(boolean multiWindow, Configuration config) {
        super.onMultiWindowModeChanged(multiWindow, config);
        if (foregroundAppBar != null) foregroundAppBar.setTopResumed(topResumed);
    }

    private void leaveScreenVisit() {
        documentVisit += 1;
        thinScreenOffer = null;
        thinScreenReview = null;
        finishScreenFocus(false);
    }

    @Override public void onGetDirectActions(CancellationSignal signal, Consumer<List<DirectAction>> complete) {
        var profile = ThinNotesObservation.profileFor(getComponentName());
        var bridge = getBridge();
        VoiceInteractor assistant = getVoiceInteractor();
        WebView page = bridge == null ? null : bridge.getWebView();
        long visit = documentVisit;
        long request = ++thinScreenRequest;
        thinScreenOffer = null;
        thinScreenReview = null;
        if (!observationCurrent(profile, assistant, page, visit, signal)) {
            complete.accept(List.of());
            return;
        }
        page.evaluateJavascript("window.alphaThinScreen?.read() ?? null", result -> {
            if (request != thinScreenRequest || !observationCurrent(profile, assistant, page, visit, signal)
                || result == null || result.length() > ThinNotesObservation.MAX_OFFER_BYTES + 768) {
                complete.accept(List.of());
                return;
            }
            JSONObject description;
            try {
                description = new JSONObject(result);
            } catch (JSONException invalid) {
                complete.accept(List.of());
                return;
            }
            var labels = description.optJSONArray(ThinNotesObservation.LABELS);
            var payload = description.optJSONObject(ThinNotesObservation.OFFER);
            Bundle extras = new Bundle();
            if (ThinNotesObservation.ACTION.equals(profile.carrier()) && labels != null
                && ThinNotesObservation.labels(labels.toString()) != null) {
                extras.putString(ThinNotesObservation.LABELS, labels.toString());
            }
            var offered = payload == null ? null : ThinNotesObservation.offer(profile, payload.toString());
            if (offered != null && thinLayerCurrent(offered)) {
                extras.putString(ThinNotesObservation.OFFER, payload.toString());
                var review = description.optJSONObject(ThinNotesObservation.REVIEW_OFFER);
                var reviews = ThinNotesObservation.reviewOffer(profile, offered, review == null ? null : review.toString());
                if (!reviews.isEmpty()) extras.putString(ThinNotesObservation.REVIEW_OFFER, review.toString());
                thinScreenOffer = new ThinScreenOffer(profile, assistant, page, visit,
                    SystemClock.elapsedRealtime() + ThinNotesObservation.ACTION_TURN_LIMIT_MS, offered, reviews);
            }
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
            prepare = arguments.getString(ThinNotesObservation.PREPARE);
            commit = arguments.getString(ThinNotesObservation.COMMIT);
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
        var offered = thinScreenOffer;
        if (offered == null || !offered.profile().carrier().equals(actionId) || !thinOfferCurrent(offered, signal)) {
            complete.accept(screenResult("refused"));
            return;
        }
        if (prepare != null) {
            if (!offered.reviews().containsValue(prepare)) {
                complete.accept(screenResult("refused"));
                return;
            }
            thinScreenOffer = null;
            String handle = JSONObject.quote(prepare);
            long request = thinScreenRequest;
            long expires = SystemClock.uptimeMillis() + SCREEN_FOCUSED_READBACK_DURATION_MS;
            whenScreenFocused(offered, signal, expires, () -> checkThinPreparation(offered, request,
                "window.alphaThinScreen?.prepare(" + handle + ") ?? null",
                "window.alphaThinScreen?.reviewStatus(" + handle + ") ?? null", expires, signal, complete), complete);
            return;
        }
        String id;
        String value;
        boolean reviewed;
        try {
            id = arguments.getString(ThinNotesObservation.ID);
            value = arguments.getString(ThinNotesObservation.VALUE);
            reviewed = Boolean.TRUE.equals(arguments.get(ThinNotesObservation.REVIEWED));
            if (arguments.size() != 1 + (value == null ? 0 : 1) + (reviewed ? 1 : 0)) {
                complete.accept(screenResult("refused"));
                return;
            }
        } catch (RuntimeException invalid) {
            complete.accept(screenResult("refused"));
            return;
        }
        var target = id == null ? null : offered.offer().controls().stream().filter(control -> id.equals(control.id())).findFirst().orElse(null);
        if (target == null || "field".equals(target.role()) != (value != null)
            || reviewed != (ThinNotesObservation.ownerReviewConsequence(
                offered.profile(), offered.offer().layer(), target.role(), target.label()) != null)
            || (value != null && !ThinNotesObservation.acceptsInput(
                offered.profile(), offered.offer().layer(), target.role(), target.label(), value))) {
            complete.accept(screenResult("refused"));
            return;
        }
        thinScreenOffer = null;
        String handle = JSONObject.quote(id);
        String input = value == null ? (reviewed ? ", undefined" : "") : ", " + JSONObject.quote(value);
        if (reviewed) input += ", true";
        String dispatch = "window.alphaThinScreen?.perform(" + handle + input + ") ?? null";
        String readback = "window.alphaThinScreen?.status(" + handle + ") ?? null";
        boolean needsFocus = ThinNotesObservation.needsActionFocus(offered.profile(), offered.offer().layer(), target.role(), target.label());
        long expires = SystemClock.uptimeMillis() + screenReadbackDuration(offered.profile(), offered.offer(), target, needsFocus, reviewed);
        if (needsFocus) {
            long request = thinScreenRequest;
            boolean startsMedia = ThinNotesObservation.startsMediaPlayback(offered.profile(), offered.offer().layer(),
                target.role(), target.label());
            whenScreenFocused(offered, signal, expires, () -> {
                if (request != thinScreenRequest) {
                    complete.accept(screenResult("refused"));
                    return;
                }
                long readbackExpires = startsMedia ? SystemClock.uptimeMillis() + ThinNotesObservation.MEDIA_START_READBACK_LIMIT_MS : expires;
                checkThinScreenResult(offered, dispatch, readback, readbackExpires, signal, true, complete);
            }, complete);
        } else {
            checkThinScreenResult(offered, dispatch, readback, expires, signal, false, complete);
        }
    }

    static long screenReadbackDuration(ThinNotesObservation.Profile profile, ThinNotesObservation.Offer offer,
        ThinNotesObservation.Control target, boolean needsFocus, boolean reviewed) {
        String layer = offer.layer();
        String role = target.role();
        String label = target.label();
        boolean longerReadback = needsFocus || "camera".equals(profile.app().id())
            || ThinNotesObservation.fillsWalletPassField(profile, layer, role, label)
            || ThinNotesObservation.handlesFilesScan(profile, layer, role, label)
            || (reviewed && ThinNotesObservation.finishesNotesEditor(profile, layer, role, label))
            || (reviewed && ThinNotesObservation.ticksNotesChecklistItem(profile, layer, role, label))
            || ThinNotesObservation.stopsNotesRecording(profile, layer, role, label)
            || ThinNotesObservation.opensLocalMessageDraft(profile, layer, role, label)
            || ThinNotesObservation.savesNewMessageBody(profile, layer, role, label)
            || ThinNotesObservation.loadsMoreMessageContacts(profile, layer, role, label)
            || ThinNotesObservation.loadsOlderConversations(profile, layer, role, label)
            || ThinNotesObservation.clearsMessagesSearch(profile, layer, role, label)
            || ThinNotesObservation.retriesMessagesThreads(profile, layer, role, label)
            || ThinNotesObservation.loadsMoreInbox(profile, layer, role, label)
            || ThinNotesObservation.readsInboxFolder(profile, layer, role, label)
            || ThinNotesObservation.refreshesInbox(profile, layer, role, label)
            || ThinNotesObservation.retriesCalendarDay(profile, layer, role, label)
            || ThinNotesObservation.readsContactsList(profile, layer, role, label)
            || ThinNotesObservation.retriesWorkflowRun(profile, layer, role, label)
            || ThinNotesObservation.clearsPhotoFilter(profile, layer, role, label)
            || ThinNotesObservation.stepsBrowserFind(profile, layer, role, label)
            || ThinNotesObservation.readsSlackSearch(profile, layer, role, label)
            || ThinNotesObservation.readsTelegramList(profile, layer, role, label)
            || ThinNotesObservation.refreshesFiles(profile, layer, role, label)
            || ThinNotesObservation.readsFilesLibraryPosition(profile, layer, role, label)
            || ThinNotesObservation.readsFilesDestinationParent(profile, layer, role, label);
        return longerReadback ? SCREEN_FOCUSED_READBACK_DURATION_MS : SCREEN_READBACK_DURATION_MS;
    }

    private boolean thinOfferCurrent(ThinScreenOffer offered, CancellationSignal signal) {
        return SystemClock.elapsedRealtime() < offered.expiry()
            && observationCurrent(offered.profile(), offered.assistant(), offered.page(), offered.visit(), signal)
            && thinLayerCurrent(offered.offer());
    }

    private boolean thinLayerCurrent(ThinNotesObservation.Offer offer) {
        return !"phone-keypad".equals(offer.layer())
            || ("phone".equals(alphaAppId()) && AlphaCallStatePlugin.confirmedIdle(this));
    }

    private void checkThinPreparation(ThinScreenOffer offered, long request, String script, String readback, long expires,
        CancellationSignal signal, Consumer<Bundle> complete) {
        if (request != thinScreenRequest || !thinOfferCurrent(offered, signal)) {
            complete.accept(screenResult("refused"));
            return;
        }
        offered.page().evaluateJavascript(script, result -> {
            if (request != thinScreenRequest || !thinOfferCurrent(offered, signal)) {
                complete.accept(screenResult("refused"));
                return;
            }
            if ("\"pending\"".equals(result) && SystemClock.uptimeMillis() < expires) {
                mainHandler.postDelayed(() -> checkThinPreparation(offered, request, readback, readback, expires, signal, complete),
                    SCREEN_READBACK_INTERVAL_MS);
                return;
            }
            var reviewed = ThinNotesObservation.preparedReview(offered.profile(), offered.offer(), result);
            if (reviewed == null) {
                complete.accept(screenResult("refused"));
                return;
            }
            thinScreenReview = new ThinScreenReview(offered, reviewed.nonce());
            var reply = screenResult("prepared");
            reply.putString(ThinNotesObservation.REVIEW_NONCE, reviewed.nonce());
            reply.putString(ThinNotesObservation.REVIEW_TITLE, reviewed.title());
            reply.putString(ThinNotesObservation.REVIEW_DETAIL, reviewed.detail());
            complete.accept(reply);
        });
    }

    private void commitThinReview(String actionId, String nonce, CancellationSignal signal, Consumer<Bundle> complete) {
        var reviewed = thinScreenReview;
        if (reviewed == null || !reviewed.nonce().equals(nonce) || !reviewed.offer().profile().carrier().equals(actionId)
            || !thinOfferCurrent(reviewed.offer(), signal)) {
            complete.accept(screenResult("refused"));
            return;
        }
        thinScreenReview = null;
        String handle = JSONObject.quote(nonce);
        long expires = SystemClock.uptimeMillis() + SCREEN_FOCUSED_READBACK_DURATION_MS;
        whenScreenFocused(reviewed.offer(), signal, expires, () -> checkThinScreenResult(reviewed.offer(),
            "window.alphaThinScreen?.commit(" + handle + ") ?? null",
            "window.alphaThinScreen?.status(" + handle + ") ?? null", expires, signal, false, complete), complete);
    }

    private void whenScreenFocused(ThinScreenOffer offered, CancellationSignal signal, long expires,
        Runnable dispatch, Consumer<Bundle> complete) {
        Runnable ready = () -> {
            if (windowFocused && hasWindowFocus() && SystemClock.uptimeMillis() < expires && thinOfferCurrent(offered, signal)) {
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

    private void checkThinScreenResult(ThinScreenOffer offered, String script, String readback, long expires,
        CancellationSignal signal, boolean needsFocus, Consumer<Bundle> complete) {
        long request = thinScreenRequest;
        BooleanSupplier current = () -> request == thinScreenRequest
            && observationCurrent(offered.profile(), offered.assistant(), offered.page(), offered.visit(), signal)
            && (!needsFocus || windowFocused && hasWindowFocus());
        ThinScreenResult.waitFor(script, readback, expires, new ThinScreenResult.Schedule(
            SystemClock::uptimeMillis, mainHandler::postAtTime, mainHandler::removeCallbacks), current,
            (javascript, reply) -> offered.page().evaluateJavascript(javascript, reply::accept),
            result -> complete.accept(screenResult(result)));
    }

    private static Bundle screenResult(String status) {
        Bundle result = new Bundle();
        result.putString(ThinNotesObservation.STATUS, status);
        return result;
    }

    private boolean observationCurrent(ThinNotesObservation.Profile profile, VoiceInteractor assistant, WebView page, long visit,
        CancellationSignal signal) {
        if (profile == null || !profile.app().id().equals(alphaAppId()) || !profile.app().view().equals(alphaViewName())
            || !profile.app().surface().equals(alphaSurfaceMode()) || Build.VERSION.SDK_INT < 33 || signal.isCanceled()
            || !topResumed || !resumed || documentVisit != visit || !pageLoaded || isFinishing() || isDestroyed()
            || assistant == null || assistant != getVoiceInteractor() || assistant.isDestroyed()
            || !AlphaIpcContract.CORE_PACKAGE.equals(assistant.getPackageName())
            || !AlphaIpcContract.hasCoreSignature(this, assistant.getPackageName())) return false;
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
        return "https".equals(origin.getScheme()) && "localhost".equals(origin.getEncodedAuthority())
            && "https".equals(current.getScheme()) && "localhost".equals(current.getEncodedAuthority())
            && lock != null && !lock.isKeyguardLocked() && !lock.isDeviceLocked()
            && users != null && users.isSystemUser() && users.isUserUnlocked() && power != null && power.isInteractive();
    }

    @Override public void onResume() {
        super.onResume();
        resumed = true;
        registerPreferencesObserver();
        registerThemeObserver();
        syncSharedAppearanceAndTextScale();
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

    @Override public void onDestroy() {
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
        setIntent(intent);
        leaveScreenVisit();
        captureAgentIntent(intent);
        captureViewIntent(intent);
        logLaunchDiagnostics(intent);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        windowFocused = hasFocus;
        if (hasFocus) finishScreenFocus(true);
        if (!hasFocus || !pageLoaded) return;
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
        IAlphaActionCallback callback = pendingActions.remove(claimId);
        if (callback == null) return false;
        try {
            callback.onResult(claimId, switched, resultJson, errorCode);
            return true;
        } catch (RemoteException dead) {
            return false;
        }
    }

    private void registerBackDispatcher() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                var bridge = getBridge();
                WebView view = bridge == null ? null : bridge.getWebView();
                if (view == null) {
                    moveTaskToBack(true);
                    return;
                }
                String script = "(() => { if (document.documentElement?.dataset.alphaCanGoBack === 'true') { "
                    + BACK_EVENT + "; return true; } return false; })()";
                view.evaluateJavascript(script, handled -> {
                    if (!"true".equals(handled) && !isFinishing() && !isDestroyed()) {
                        moveTaskToBack(true);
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
                leaveScreenVisit();
            }

            @Override public void onPageLoaded(WebView page) {
                pageLoaded = true;
                if (insets != null) insets.publish(page);
                syncSharedAppearanceAndTextScale();
                JSONObject pending = bufferedIntent;
                if (pending != null) {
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
        if (themeObserver != null || !AlphaIpcContract.hasCoreSignature(this, AlphaThinThemeSync.SETTINGS_PACKAGE)) return;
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
                AlphaThinThemeSync.activeThemeUri(),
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
        String rawThemeMode = AlphaThinThemeSync.queryActiveThemeMode(this);
        String rawAppearance = readSharedAppearancePreference();
        AlphaThinThemeSync.Palette palette = AlphaThinThemeSync.resolve(rawThemeMode, rawAppearance, systemDark);
        AlphaThinThemeSync.applyToWindow(this, page, palette, pageLoaded);
    }

    private void captureAgentIntent(Intent intent) {
        if (intent == null || !AlphaIpcContract.ACTION_AGENT_OPEN.equals(intent.getAction())) return;
        AlphaAgentOpenActivity.VerifiedOpen handoff = AlphaAgentOpenActivity.consumeHandoff(
            intent.getStringExtra(AlphaAgentOpenActivity.EXTRA_INTERNAL_HANDOFF)
        );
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
        if (page != null && pageLoaded) {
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
