package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaPageInsets;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaActionCallback;
import android.app.ActivityOptions;
import android.app.assist.AssistContent;
import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.voice.VoiceInteractionSession;
import android.text.InputType;
import android.view.ActionMode;
import android.view.KeyEvent;
import android.view.KeyboardShortcutGroup;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.SearchEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.InputMethodManager;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** System-wide Ask Alpha {@link VoiceInteractionSession} providing region-based touch passthrough, IME focus control, and Assist capture. */
public final class AlphaVoiceInteractionSession extends VoiceInteractionSession implements AlphaOverlayHostPlugin.HostDelegate {
    private static final int MAX_ASSIST_TEXT_CHARS = 4_096;
    private static final int MAX_ASSIST_NODES = 256;
    private static final int FALLBACK_BAR_HEIGHT_DP = 88;
    private static final String SCREEN_REFRESH = "ai.alphacompute.screenRefresh";
    private static final String SCREEN_SCREENSHOT = "ai.alphacompute.screenScreenshot";
    private static final String CAMERA_RETARGET = "ai.alphacompute.cameraRetarget";
    private static final long CAMERA_RETARGET_MS = 2_000;
    private static final long SCREEN_SCREENSHOT_MS = 2_500;

    private final AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool webViewPool;
    private final AlphaSuitePolicy suitePolicy;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AlphaNativeScreen nativeScreen;
    private final Object regionsLock = new Object();
    private final List<Rect> touchableRects = new ArrayList<>();

    private record InsetsSnapshot(int top, int bottom, boolean keyboard) {}

    private enum RetargetPhase { REQUESTED, AWAITING_ASSIST, AWAITING_VISIBILITY }

    private record CameraRetarget(String nonce, AlphaNativeScreen.CameraArrival arrival, ActivityId expectedActivity,
        long requestedAt, RetargetPhase phase) {
        boolean live(long now) {
            return now >= requestedAt && now - requestedAt < CAMERA_RETARGET_MS;
        }

        boolean acquired(long start, long end, long now) {
            return phase == RetargetPhase.AWAITING_ASSIST && live(now) && start > 0
                && start >= requestedAt && end >= start && now >= end;
        }

        CameraRetarget awaiting(RetargetPhase next) {
            return new CameraRetarget(nonce, arrival, expectedActivity, requestedAt, next);
        }
    }

    record ScreenRefresh(String nonce, String owner, long requestedAt, BooleanSupplier current, boolean shown,
                         ComponentName appControls) {
        boolean live(long now) {
            return now >= requestedAt && now - requestedAt < 2000 && current.getAsBoolean();
        }

        boolean accepts(long start, long end, long now, ComponentName component) {
            return shown && live(now) && start > 0 && start >= requestedAt && end >= start && now >= end
                && component != null && owner.equals(component.getPackageName())
                && (appControls == null ? !AlphaControlPolicy.isBlockedTarget(owner, component.getClassName())
                    : appControls.equals(component) && AlphaNativeScreen.requiresAppControls(component));
        }
    }

    private static final class ScreenScreenshot {
        final String nonce;
        final long requestedAt;
        final BooleanSupplier current;
        final Consumer<Bitmap> callback;
        boolean shown;
        boolean assistVerified;
        boolean screenshotReceived;
        Bitmap copiedBitmap;

        ScreenScreenshot(String nonce, long requestedAt, BooleanSupplier current, Consumer<Bitmap> callback) {
            this.nonce = nonce;
            this.requestedAt = requestedAt;
            this.current = current;
            this.callback = callback;
        }

        boolean live(long now) {
            return now >= requestedAt && now - requestedAt < SCREEN_SCREENSHOT_MS && current.getAsBoolean();
        }

        boolean acquired(long start, long end, long now) {
            return shown && live(now) && start > 0 && start >= requestedAt && end >= start && now >= end;
        }

        Bitmap takeCopy() {
            Bitmap bitmap = copiedBitmap;
            copiedBitmap = null;
            return bitmap;
        }

        void recycleCopy() {
            Bitmap bitmap = takeCopy();
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    private record CameraOrigin(ActivityId camera, ActivityId borrowedPhotos) {}

    private static boolean hasUnprotectedWindow(AssistStructure structure) {
        int windows = structure.getWindowNodeCount();
        if (windows == 0) return false;
        for (int index = 0; index < windows; index++) {
            AssistStructure.ViewNode root = structure.getWindowNodeAt(index).getRootViewNode();
            if (root == null || root.isAssistBlocked()) return false;
        }
        return true;
    }

    private FrameLayout container;
    private WebView attachedWebView;
    private AlphaOverlayChatClient.ScreenSnapshot preparedExternalScreen;
    private OnBackInvokedCallback backInvokedCallback;
    private volatile InsetsSnapshot lastInsets;
    private volatile boolean overlayFocusable;
    private volatile CoreAssistVisit coreAssistVisit;
    volatile BiConsumer<Bundle, Integer> screenshotShowDispatchForTest;

    public AlphaVoiceInteractionSession(Context context, AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool webViewPool) {
        super(context);
        this.webViewPool = webViewPool;
        this.suitePolicy = AlphaSuitePolicyLoader.load(context);
        this.nativeScreen = new AlphaNativeScreen(this, context, mainHandler, arrival -> {
            CoreAssistVisit visit = coreAssistVisit;
            if (visit != null) visit.retargetCamera(arrival);
        });
    }

    @Override public View onCreateContentView() {
        FrameLayout root = new FrameLayout(getContext());
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setLayoutParams(new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        container = root;
        configureOverlayWindow();
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            return root;
        }
        attachedWebView = webViewPool.acquire();
        root.addView(attachedWebView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, incoming) -> {
            var bars = incoming.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            float density = getContext().getResources().getDisplayMetrics().density;
            if (!Float.isFinite(density) || density <= 0f) density = 1f;
            boolean keyboard = incoming.isVisible(WindowInsetsCompat.Type.ime());
            InsetsSnapshot measured = new InsetsSnapshot(
                Math.round(bars.top / density),
                keyboard ? 0 : Math.round(bars.bottom / density),
                keyboard
            );
            if (!measured.equals(lastInsets)) {
                lastInsets = measured;
                webViewPool.publishInsets(measured.top(), measured.bottom(), measured.keyboard());
            }
            return AlphaPageInsets.fitKeyboard(view, incoming);
        });
        ViewCompat.requestApplyInsets(root);
        return root;
    }

    AlphaNativeScreen nativeScreen() {
        return nativeScreen;
    }

    void cancelCameraScreenAction() {
        CoreAssistVisit visit = coreAssistVisit;
        if (visit != null) visit.cancelCameraRetarget();
        nativeScreen.cancelCameraTransition();
    }

    static boolean admitsAssist(boolean admittedEntry, int flags) {
        return (flags & SHOW_WITH_ASSIST) != 0 && (admittedEntry || (flags & SHOW_SOURCE_ASSIST_GESTURE) != 0);
    }

    static AlphaFloatingOverlayController.PillAction activation(AlphaFloatingOverlayController.AssistEntry entry) {
        return entry == null ? AlphaFloatingOverlayController.PillAction.TYPE : entry.action();
    }

    @Override public void onPrepareShow(Bundle args, int showFlags) {
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            preparedExternalScreen = null;
            setUiEnabled(false);
            if (args != null && (args.containsKey(CAMERA_RETARGET) || args.containsKey(SCREEN_REFRESH)
                || args.containsKey(SCREEN_SCREENSHOT))) {
                super.onPrepareShow(args, showFlags);
                return;
            }
            String token = AlphaVoiceInteractionService.screenEntry(args);
            AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(getContext());
            if (token == null) {
                controller.cancelAssistEntry();
                if (admitsAssist(false, showFlags) && AlphaFloatingOverlayService.isForegroundPrimaryUser(getContext())) {
                    preparedExternalScreen = controller.prepareExternalScreen();
                }
            } else if (!controller.hasAssistEntry(token)) {
                super.onPrepareShow(args, showFlags);
                return;
            }
        }
        endCoreAssistVisit();
        nativeScreen.close();
        super.onPrepareShow(args, showFlags);
    }

    @Override public void onShow(Bundle args, int showFlags) {
        super.onShow(args, showFlags);
        if (isDeviceLocked()) {
            preparedExternalScreen = null;
            hide();
            return;
        }
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            if (args != null && args.containsKey(SCREEN_REFRESH)) {
                CoreAssistVisit visit = coreAssistVisit;
                if (visit != null) visit.refreshShown(args, showFlags);
                return;
            }
            if (args != null && args.containsKey(SCREEN_SCREENSHOT)) {
                CoreAssistVisit visit = coreAssistVisit;
                if (visit != null) visit.screenshotShown(args, showFlags);
                return;
            }
            if (args != null && args.containsKey(CAMERA_RETARGET)) {
                CoreAssistVisit visit = coreAssistVisit;
                if (visit != null) visit.retargetShown(args, showFlags);
                return;
            }
            AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(getContext());
            String token = AlphaVoiceInteractionService.screenEntry(args);
            AlphaFloatingOverlayController.AssistEntry entry = token == null ? null : controller.takeAssistEntry(token);
            var openingScreen = entry == null ? preparedExternalScreen : entry.openingScreen();
            preparedExternalScreen = null;
            if (token != null && entry == null) {
                if (coreAssistVisit == null && !controller.hasPendingAssistEntry()) hide();
                return;
            }
            if (isDeviceLocked() || !AlphaFloatingOverlayService.isForegroundPrimaryUser(getContext())) {
                hide();
                return;
            }
            String query = entry == null ? null : entry.initialQuery();
            var appAsk = entry == null ? null : entry.appAsk();
            AlphaFloatingOverlayController.PillAction action = activation(entry);
            AlphaFloatingOverlayService.start(getContext());
            if (Build.VERSION.SDK_INT >= 33 && admitsAssist(entry != null, showFlags)) {
                if (entry != null && entry.source() == AlphaFloatingOverlayController.AssistSource.QUICK_SETTINGS) {
                    closeSystemDialogs();
                }
                nativeScreen.show(showFlags);
                coreAssistVisit = new CoreAssistVisit();
                controller.expandFromAssist(query, action, coreAssistVisit, openingScreen, appAsk);
            } else {
                controller.expandFromAssist(query, action, null, openingScreen, appAsk);
                hide();
            }
            return;
        }
        AlphaOverlayHostPlugin.attachHost(this);
        configureOverlayWindow();
        registerBackInvokedCallback();
        applyFocusableFlag(overlayFocusable);
        nativeScreen.show(showFlags);
        webViewPool.onSessionShow(this);
        InsetsSnapshot snapshot = lastInsets;
        if (snapshot != null) {
            webViewPool.publishInsets(snapshot.top(), snapshot.bottom(), snapshot.keyboard());
        }

        JSONObject showDetail = new JSONObject();
        try {
            showDetail.put("showFlags", showFlags);
            if (args != null) {
                String source = args.getString(AlphaVoiceInteractionService.EXTRA_ENTRY_SOURCE);
                String query = args.getString(AlphaVoiceInteractionService.EXTRA_INITIAL_QUERY);
                if (source != null) showDetail.put("entrySource", source);
                if (query != null) showDetail.put("initialQuery", query);
                showDetail.put("startVoice", args.getBoolean(AlphaVoiceInteractionService.EXTRA_START_VOICE, false));
            }
            String activeContext = AlphaContextRegistryService.currentActiveContextJson();
            if (activeContext != null) {
                showDetail.put("activeContext", new JSONTokener(activeContext).nextValue());
            }
            AlphaOverlayIntakeActivity.StagedAttachment staged = AlphaOverlayIntakeActivity.takePendingAttachment();
            if (staged != null) {
                showDetail.put("stagedAttachment", staged.toJson());
            }
        } catch (JSONException ignored) {
        }
        webViewPool.dispatchWindowEvent("alpha-overlay-show", showDetail);
    }

    @Override public void onBackPressed() {
        hide();
    }

    @Override public void onCloseSystemDialogs() {
        hide();
    }

    @Override public void onHide() {
        preparedExternalScreen = null;
        endCoreAssistVisit();
        nativeScreen.close();
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            webViewPool.onSessionHide(this);
            super.onHide();
            return;
        }
        unregisterBackInvokedCallback();
        overlayFocusable = false;
        applyFocusableFlag(false);
        AlphaOverlayHostPlugin.detachHost(this);
        webViewPool.onSessionHide(this);
        webViewPool.dispatchWindowEvent("alpha-overlay-hide", new JSONObject());
        super.onHide();
    }

    @Override public void onDestroy() {
        preparedExternalScreen = null;
        endCoreAssistVisit();
        nativeScreen.close();
        webViewPool.onSessionHide(this);
        unregisterBackInvokedCallback();
        AlphaOverlayHostPlugin.detachHost(this);
        if (attachedWebView != null) {
            webViewPool.release(attachedWebView);
            attachedWebView = null;
        }
        container = null;
        super.onDestroy();
    }

    @Override public void onComputeInsets(Insets outInsets) {
        super.onComputeInsets(outInsets);
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION;
        outInsets.touchableRegion.setEmpty();
        synchronized (regionsLock) {
            if (!touchableRects.isEmpty()) {
                for (Rect rect : touchableRects) {
                    outInsets.touchableRegion.op(rect, Region.Op.UNION);
                }
                return;
            }
        }
        View root = container;
        if (root != null && root.getWidth() > 0 && root.getHeight() > 0) {
            float density = getContext().getResources().getDisplayMetrics().density;
            int barPx = Math.round(FALLBACK_BAR_HEIGHT_DP * density);
            int top = Math.max(0, root.getHeight() - barPx);
            outInsets.touchableRegion.set(0, top, root.getWidth(), root.getHeight());
        }
    }

    @Override public void onLockscreenShown() {
        if (coreAssistVisit != null) coreAssistVisit.dismiss();
        nativeScreen.forgetForeground();
        super.onLockscreenShown();
    }

    private void endCoreAssistVisit() {
        CoreAssistVisit visit = coreAssistVisit;
        coreAssistVisit = null;
        if (visit != null) {
            visit.finishControlCheck(false);
            visit.cancelCameraRetarget();
            visit.cancelAssistScreenshot();
            AlphaFloatingOverlayController.shared(getContext()).endAssist(visit);
        }
    }

    final class CoreAssistVisit {
        private volatile boolean admittedOwnedApp;
        private volatile boolean localAssistant;
        private boolean localBrowser;
        private boolean acceptsInitialAssist = true;
        private volatile boolean initialAssistObserved;
        private volatile boolean initialScreenBlocked;
        private volatile ActivityId initialActivity;
        private volatile ComponentName initialComponent;
        private volatile ScreenRefresh screenRefresh;
        private ScreenScreenshot screenScreenshot;
        private final Runnable expireScreenScreenshot = this::cancelAssistScreenshot;
        private AlphaNativeScreen.ControlInstance controlsToCheck;
        private Consumer<Boolean> waitingForControls;
        private final Runnable expireControlCheck = () -> finishControlCheck(false);
        private volatile CameraRetarget cameraRetarget;
        private CameraOrigin cameraOrigin;
        private AlphaNativeScreen.DescriptionRequest deferredDescription;
        private final Runnable expireCameraRetarget = this::cancelCameraRetarget;

        boolean open() {
            return coreAssistVisit == this;
        }

        AlphaScreenContextActivity.Access screenAccess() {
            return open() ? nativeScreen.screenAccess() : AlphaScreenContextActivity.Access.HIDDEN;
        }

        boolean hasAdmittedOwnedApp() {
            return admittedOwnedApp;
        }

        String admittedView() {
            return open() && admittedOwnedApp ? nativeScreen.targetView(controlsToCheck, initialComponent) : null;
        }

        boolean initialAssistOpen() {
            return open() && acceptsInitialAssist;
        }

        boolean hasUnsupportedAospHome() {
            return open() && nativeScreen.unsupportedAospHomeVisible();
        }

        boolean localAssistant() {
            return localAssistant;
        }

        boolean isInitialScreenBlocked() {
            return open() && initialScreenBlocked;
        }

        boolean ownsSavedScreenshot(String sourcePackage) {
            ComponentName component = initialComponent;
            if (!open() || localAssistant || initialScreenBlocked || cameraRetarget != null || screenRefresh != null
                || component == null || !component.getPackageName().equals(sourcePackage)) return false;
            try {
                return nativeScreen.isInitialActivitySoleVisible(initialActivity);
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        boolean canCaptureVerifiedScreen() {
            ActivityId target = initialActivity;
            return open()
                && !localAssistant
                && !initialScreenBlocked
                && cameraRetarget == null
                && screenRefresh == null
                && target != null
                && screenshotAllowed()
                && nativeScreen.isInitialCaptureTargetClear(target);
        }

        // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
        boolean isVerifiedAvailabilitySurface(Context context) {
            ActivityId target = initialActivity;
            ComponentName component = initialComponent;
            return open()
                && !localAssistant
                && !initialScreenBlocked
                && target != null
                && component != null
                && !AlphaAccessibilityService.isRecentsOrSystemUiActivity(component.getPackageName(), component.getClassName())
                && AlphaHeadlessViewOpenHandler.isAvailabilitySurface(context, component.getPackageName(), component.getClassName())
                && nativeScreen.isInitialActivitySoleVisible(target);
        }

        private boolean screenshotAllowed() {
            return open()
                && !isDeviceLocked()
                && AlphaFloatingOverlayService.isForegroundPrimaryUser(getContext())
                && AlphaFloatingOverlayController.shared(getContext()).allowsAssistScreenshot(this);
        }

        boolean hasShownScreenshot() {
            ScreenScreenshot pending = screenScreenshot;
            return pending != null && pending.shown;
        }

        /**
         * Requests a one-shot Assist screenshot strictly on explicit user tap ({@code + -> Screen}),
         * verifying both the live AssistStructure (single unprotected non-blocked activity) and the
         * returned screenshot bitmap before delivering a software copy. Never called on sheet open.
         */
        void captureAssistScreenshot(BooleanSupplier current, Consumer<Bitmap> callback) {
            if (callback == null) return;
            if (Build.VERSION.SDK_INT < 33 || !open() || current == null || !current.getAsBoolean()
                || !screenshotAllowed() || localAssistant || cameraRetarget != null || screenRefresh != null
                || screenScreenshot != null) {
                callback.accept(null);
                return;
            }
            ScreenScreenshot pending = new ScreenScreenshot(
                UUID.randomUUID().toString(),
                SystemClock.uptimeMillis(),
                current,
                callback
            );
            screenScreenshot = pending;
            mainHandler.postAtTime(expireScreenScreenshot, pending.requestedAt + SCREEN_SCREENSHOT_MS);
            try {
                Bundle args = new Bundle();
                args.putString(SCREEN_SCREENSHOT, pending.nonce);
                int flags = SHOW_WITH_ASSIST | SHOW_WITH_SCREENSHOT;
                BiConsumer<Bundle, Integer> override = screenshotShowDispatchForTest;
                if (override != null) override.accept(args, flags);
                else show(args, flags);
            } catch (RuntimeException unavailable) {
                cancelAssistScreenshot();
            }
        }

        void cancelAssistScreenshot() {
            ScreenScreenshot pending = screenScreenshot;
            if (pending == null) return;
            screenScreenshot = null;
            mainHandler.removeCallbacks(expireScreenScreenshot);
            pending.recycleCopy();
            pending.callback.accept(null);
        }

        private void screenshotShown(Bundle args, int flags) {
            ScreenScreenshot pending = screenScreenshot;
            if (pending == null || pending.shown || !pending.nonce.equals(args.getString(SCREEN_SCREENSHOT))) return;
            if (!screenshotAllowed() || !pending.live(SystemClock.uptimeMillis())
                || (flags & SHOW_WITH_ASSIST) == 0 || (flags & SHOW_WITH_SCREENSHOT) == 0) {
                cancelAssistScreenshot();
                return;
            }
            pending.shown = true;
        }

        private void acceptScreenshotAssist(AssistState state) {
            ScreenScreenshot pending = screenScreenshot;
            if (pending == null || !pending.shown || pending.assistVerified) return;
            long now = SystemClock.uptimeMillis();
            if (state == null || !state.isFocused() || !screenshotAllowed() || !pending.live(now)) {
                cancelAssistScreenshot();
                return;
            }
            AssistStructure structure = state.getAssistStructure();
            if (structure == null || state.getCount() != 1
                || !pending.acquired(structure.getAcquisitionStartTime(), structure.getAcquisitionEndTime(), now)) {
                cancelAssistScreenshot();
                return;
            }
            ComponentName component = structure.getActivityComponent();
            if (component == null
                || !hasUnprotectedWindow(structure)
                || AlphaControlPolicy.isBlockedTarget(component.getPackageName(), component.getClassName())
                || AlphaFloatingOverlayController.isPermissionController(component.getPackageName())
                || nativeScreen.isSignedLocalAssistant(component)) {
                cancelAssistScreenshot();
                return;
            }
            if (initialActivity != null && !initialActivity.equals(state.getActivityId())) {
                cancelAssistScreenshot();
                return;
            }
            pending.assistVerified = true;
            if (pending.screenshotReceived) {
                deliverAssistScreenshot(pending);
            }
        }

        private void acceptScreenshotBitmap(Bitmap screenshot) {
            ScreenScreenshot pending = screenScreenshot;
            if (pending == null || !pending.shown || pending.screenshotReceived) return;
            long now = SystemClock.uptimeMillis();
            if (!screenshotAllowed() || !pending.live(now) || screenshot == null || screenshot.isRecycled()
                || screenshot.getWidth() <= 0 || screenshot.getHeight() <= 0) {
                cancelAssistScreenshot();
                return;
            }
            Bitmap copy;
            try {
                copy = screenshot.copy(Bitmap.Config.ARGB_8888, false);
            } catch (RuntimeException | OutOfMemoryError failed) {
                cancelAssistScreenshot();
                return;
            }
            if (copy == null) {
                cancelAssistScreenshot();
                return;
            }
            pending.copiedBitmap = copy;
            pending.screenshotReceived = true;
            if (pending.assistVerified) {
                deliverAssistScreenshot(pending);
            }
        }

        private void deliverAssistScreenshot(ScreenScreenshot pending) {
            if (screenScreenshot != pending) {
                pending.recycleCopy();
                return;
            }
            screenScreenshot = null;
            mainHandler.removeCallbacks(expireScreenScreenshot);
            Bitmap bitmap = pending.takeCopy();
            if (bitmap != null && (!screenshotAllowed() || !pending.live(SystemClock.uptimeMillis()))) {
                bitmap.recycle();
                bitmap = null;
            }
            pending.callback.accept(bitmap);
        }

        /** An admitted, signed foreground target alone does not prove a control was offered or executed. */
        boolean debugControlTarget(ComponentName target) {
            if (!BuildConfig.DEBUG || !open() || !admittedOwnedApp) return false;
            try {
                return nativeScreen.hasControlTarget(target);
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        boolean deferredAssistantIdentity() {
            if (!BuildConfig.DEBUG || !open() || !localAssistant || controlsToCheck == null) return false;
            try {
                return controlsToCheck.current().getAsBoolean();
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        private boolean retargetAllowed() {
            return open() && nativeScreen.allowsForegroundObservation()
                && AlphaFloatingOverlayController.shared(getContext()).allowsCameraRetarget(this);
        }

        boolean retireUnderlyingScreen() {
            if (!open() || cameraRetarget != null || nativeScreen.cameraHandoffPending()) return false;
            finishControlCheck(false);
            cancelAssistScreenshot();
            screenRefresh = null;
            acceptsInitialAssist = false;
            initialActivity = null;
            initialComponent = null;
            initialScreenBlocked = false;
            cameraOrigin = null;
            admittedOwnedApp = false;
            localBrowser = false;
            localAssistant = false;
            nativeScreen.retireInitialCaptureTarget();
            nativeScreen.forgetForeground();
            return true;
        }

        /** Keep only the identity of a continuously visible activity, never an offer or a lease. */
        boolean deferControlCheck(ComponentName component, boolean composing, BooleanSupplier permitted) {
            if (!open() || !admittedOwnedApp || !permitted.getAsBoolean()) return false;
            try {
                if (controlsToCheck != null) return controlsToCheck.component().equals(component)
                    && controlsToCheck.current().getAsBoolean();
                if (!composing) return false;
                var instance = nativeScreen.controlInstance(component, permitted);
                boolean assistant = localAssistant;
                if (instance == null || assistant != nativeScreen.isSignedLocalAssistant(component) || !retireUnderlyingScreen()) return false;
                localAssistant = assistant;
                controlsToCheck = instance;
                admittedOwnedApp = true;
                return true;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        private void finishControlCheck(boolean observed) {
            if (controlsToCheck == null) return;
            controlsToCheck = null;
            screenRefresh = null;
            mainHandler.removeCallbacks(expireControlCheck);
            var waiting = waitingForControls;
            waitingForControls = null;
            if (!observed) {
                admittedOwnedApp = false;
                localAssistant = false;
                nativeScreen.forgetForeground();
            }
            if (waiting != null) waiting.accept(observed);
        }

        private void recheckControls(Consumer<Boolean> reply) {
            if (waitingForControls != null) {
                reply.accept(false);
                return;
            }
            waitingForControls = reply;
            var component = controlsToCheck.component();
            mainHandler.postDelayed(expireControlCheck, 2_000);
            refreshOwnedScreen(component.getPackageName(), component, controlsToCheck.current());
            if (screenRefresh == null) finishControlCheck(false);
        }

        void refreshOwnedScreen(String owner, ComponentName appControls, BooleanSupplier current) {
            try {
                if (!open() || !current.getAsBoolean() || !AlphaNativeScreen.isOwnedScreenPackage(owner)
                    || cameraRetarget != null || AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(owner) || !retargetAllowed()) return;
                if (appControls != null && (!owner.equals(appControls.getPackageName())
                    || !AlphaNativeScreen.requiresAppControls(appControls) || !nativeScreen.isSignedOwnedActivity(appControls))) return;
                ScreenRefresh pending = new ScreenRefresh(UUID.randomUUID().toString(), owner,
                    SystemClock.uptimeMillis(), current, false, appControls);
                screenRefresh = pending;
                Bundle args = new Bundle();
                args.putString(SCREEN_REFRESH, pending.nonce());
                show(args, SHOW_WITH_ASSIST);
            } catch (RuntimeException unavailable) {
                screenRefresh = null;
            }
        }

        private void refreshShown(Bundle args, int flags) {
            ScreenRefresh pending = screenRefresh;
            if (pending == null || pending.shown() || !pending.nonce().equals(args.getString(SCREEN_REFRESH))) return;
            screenRefresh = (flags & SHOW_WITH_ASSIST) != 0 && pending.live(SystemClock.uptimeMillis()) && retargetAllowed()
                ? new ScreenRefresh(pending.nonce(), pending.owner(), pending.requestedAt(), pending.current(), true, pending.appControls()) : null;
        }

        private void acceptRefresh(AssistState state) {
            ScreenRefresh pending = screenRefresh;
            if (pending == null || !pending.shown()) return;
            screenRefresh = null;
            boolean observed = false;
            try {
                observed = admitRefresh(pending, state);
            } catch (RuntimeException unavailable) {
                nativeScreen.forgetForeground();
            } finally {
                admittedOwnedApp = observed;
                finishControlCheck(observed);
            }
        }

        private boolean admitRefresh(ScreenRefresh pending, AssistState state) {
            AssistStructure structure = state.getAssistStructure();
            if (structure == null || state.getCount() != 1 || state.getActivityId() == null || !retargetAllowed()) return false;
            ComponentName component = structure.getActivityComponent();
            if (!pending.accepts(structure.getAcquisitionStartTime(), structure.getAcquisitionEndTime(),
                SystemClock.uptimeMillis(), component) || !nativeScreen.isSignedOwnedActivity(component)
                || !hasUnprotectedWindow(structure)
                || (controlsToCheck != null && !controlsToCheck.accepts(component, state.getActivityId()))) return false;
            ActivityId activity = state.getActivityId();
            if (!nativeScreen.soleVisible(activity)) {
                if (pending.appControls() == null && controlsToCheck == null) {
                    nativeScreen.awaitRefreshVisibility(activity, pending.requestedAt() + 2_000, () -> {
                        try {
                            if (screenRefresh == null && pending.live(SystemClock.uptimeMillis()) && retargetAllowed()) {
                                admittedOwnedApp = admitVisible(activity, component);
                            }
                        } catch (RuntimeException unavailable) {
                            nativeScreen.forgetForeground();
                        }
                    });
                }
                return false;
            }
            return admitVisible(activity, component);
        }

        private boolean admitVisible(ActivityId activity, ComponentName component) {
            return nativeScreen.seeForeground(activity, component, 1) != null && nativeScreen.foregroundAvailable();
        }

        private void retargetCamera(AlphaNativeScreen.CameraArrival arrival) {
            finishControlCheck(false);
            screenRefresh = null;
            try {
                if (!retargetAllowed()) return;
                ActivityId expected = arrival.destination() == AlphaNativeScreen.CameraDestination.CAMERA && cameraOrigin != null
                    && cameraOrigin.borrowedPhotos().equals(arrival.source()) ? cameraOrigin.camera() : null;
                cameraOrigin = null;
                acceptsInitialAssist = false;
                cameraRetarget = new CameraRetarget(UUID.randomUUID().toString(), arrival, expected, SystemClock.uptimeMillis(),
                    RetargetPhase.REQUESTED);
                nativeScreen.forgetForeground();
                mainHandler.postAtTime(expireCameraRetarget, cameraRetarget.requestedAt() + CAMERA_RETARGET_MS);
                Bundle args = new Bundle();
                args.putString(CAMERA_RETARGET, cameraRetarget.nonce());
                show(args, SHOW_WITH_ASSIST);
            } catch (RuntimeException unavailable) {
                cancelCameraRetarget();
            }
        }

        private void retargetShown(Bundle args, int flags) {
            CameraRetarget pending = cameraRetarget;
            if (pending == null || pending.phase() != RetargetPhase.REQUESTED
                || !pending.nonce().equals(args.getString(CAMERA_RETARGET))) return;
            if (!retargetAllowed() || !pending.live(SystemClock.uptimeMillis()) || (flags & SHOW_WITH_ASSIST) == 0
                || !expectedForeground(args, pending.arrival().destination().component)) {
                cancelCameraRetarget();
                return;
            }
            cameraRetarget = pending.awaiting(RetargetPhase.AWAITING_ASSIST);
        }

        private boolean expectedForeground(Bundle args, ComponentName component) {
            if (!args.containsKey(KEY_FOREGROUND_ACTIVITIES)) return true;
            try {
                return List.of(component).equals(args.getParcelableArrayList(KEY_FOREGROUND_ACTIVITIES, ComponentName.class));
            } catch (RuntimeException malformed) {
                return false;
            }
        }

        void cancelCameraRetarget() {
            finishCameraRetarget(false);
        }

        private void finishCameraRetarget(boolean observed) {
            boolean waiting = cameraRetarget != null;
            cameraRetarget = null;
            nativeScreen.cancelCameraVisibility();
            mainHandler.removeCallbacks(expireCameraRetarget);
            if (waiting) finishDeferredDescription(observed);
        }

        private void acceptCameraRetarget(AssistState state) {
            CameraRetarget pending = cameraRetarget;
            if (pending == null) return;
            long now = SystemClock.uptimeMillis();
            if (!retargetAllowed() || !pending.live(now)) {
                cancelCameraRetarget();
                return;
            }
            AssistStructure structure = state.getAssistStructure();
            if (structure == null || !pending.acquired(structure.getAcquisitionStartTime(), structure.getAcquisitionEndTime(), now)) return;
            ActivityId activity = state.getActivityId();
            ComponentName component = structure.getActivityComponent();
            if (state.getCount() != 1 || activity == null || activity.equals(pending.arrival().source())
                || !pending.arrival().destination().component.equals(component)
                || (pending.expectedActivity() != null && !pending.expectedActivity().equals(activity))
                || !hasUnprotectedWindow(structure)) {
                cancelCameraRetarget();
                return;
            }
            var verified = pending.awaiting(RetargetPhase.AWAITING_VISIBILITY);
            cameraRetarget = verified;
            nativeScreen.awaitCameraVisibility(verified.arrival().source(), activity, visible -> {
                if (cameraRetarget != verified) return;
                if (visible && retargetAllowed() && verified.live(SystemClock.uptimeMillis())) finishVisibleCamera(verified, activity);
                else cancelCameraRetarget();
            });
        }

        private void finishVisibleCamera(CameraRetarget pending, ActivityId activity) {
            ComponentName component = pending.arrival().destination().component;
            if (nativeScreen.seeForeground(activity, component, 1) == null || !nativeScreen.foregroundAvailable()) {
                cancelCameraRetarget();
                return;
            }
            if (pending.arrival().destination() == AlphaNativeScreen.CameraDestination.BORROWED_PHOTOS) {
                cameraOrigin = new CameraOrigin(pending.arrival().source(), activity);
            }
            finishCameraRetarget(true);
            webViewPool.prewarmCoreEngine();
        }

        boolean currentLocalAssistant(String packageName) {
            return open() && localAssistant && nativeScreen.currentLocalAssistant(packageName);
        }

        boolean localBrowser() {
            return open() && localBrowser;
        }

        void browserControl(AlphaNativeScreen.BrowserCommand command, BooleanSupplier live, Consumer<String> reply) {
            if (localBrowser()) nativeScreen.browserControl(command, live, reply);
        }

        void localAssistantControl(AlphaNativeScreen.AssistantCommand command, AlphaIpcContract.ScreenRead read,
            BooleanSupplier live, BiConsumer<String, BooleanSupplier> reply) {
            if (!open() || !localAssistant || !live.getAsBoolean()) return;
            if (controlsToCheck == null) {
                nativeScreen.localAssistantControl(command, read, live, reply);
                return;
            }
            recheckControls(observed -> {
                if (!open() || !live.getAsBoolean()) return;
                if (observed && localAssistant) nativeScreen.localAssistantControl(command, read, live, reply);
                else reply.accept(AlphaNativeScreen.ASSISTANT_UNSEEN, null);
            });
        }

        private void finishDeferredDescription(boolean observed) {
            var waiting = deferredDescription;
            deferredDescription = null;
            if (waiting == null) return;
            if (observed) nativeScreen.describe(waiting);
            else waiting.reply().accept(null);
        }

        void describe(AlphaIpcContract.ScreenRead read, BooleanSupplier current, Consumer<AlphaNativeScreen.Description> reply) {
            if (!open() || localAssistant || !current.getAsBoolean()) {
                reply.accept(null);
                return;
            }
            var request = new AlphaNativeScreen.DescriptionRequest(read, current, reply);
            if (deferredDescription != null) {
                if (deferredDescription.current().getAsBoolean()) reply.accept(null);
                else deferredDescription = request;
            } else if (controlsToCheck != null || cameraRetarget != null) {
                deferredDescription = request;
                if (controlsToCheck != null) recheckControls(this::finishDeferredDescription);
            } else nativeScreen.describe(request);
        }

        void run(AlphaCoreScreenTurn turn) {
            webViewPool.startCoreScreen(AlphaVoiceInteractionSession.this, turn);
        }

        void dismiss() {
            if (!open()) return;
            endCoreAssistVisit();
            nativeScreen.close();
            hide();
        }
    }

    @Override public void onDirectActionsInvalidated(ActivityId activity) {
        nativeScreen.invalidate(activity);
        super.onDirectActionsInvalidated(activity);
    }

    @Override public void onHandleScreenshot(Bitmap screenshot) {
        super.onHandleScreenshot(screenshot);
        if (!BuildConfig.ALPHA_CORE_HEADLESS) return;
        CoreAssistVisit visit = coreAssistVisit;
        if (visit == null || !visit.open()) return;
        visit.acceptScreenshotBitmap(screenshot);
    }

    @Override public void onHandleAssist(AssistState state) {
        super.onHandleAssist(state);
        CoreAssistVisit visit = coreAssistVisit;
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            AlphaAccessibilityService.clearAssistWebUri();
            if (visit == null || !visit.open() || !AlphaFloatingOverlayService.isForegroundPrimaryUser(getContext())
                || isDeviceLocked() || !AlphaFloatingOverlayController.shared(getContext()).isSeeScreenEnabled()) {
                if (visit != null) visit.cancelAssistScreenshot();
                nativeScreen.forgetForeground();
                return;
            }
            if (visit.hasShownScreenshot()) {
                visit.acceptScreenshotAssist(state);
                return;
            }
        }
        if (visit != null && !visit.acceptsInitialAssist) {
            if (state.isFocused()) {
                if (visit.screenRefresh != null) visit.acceptRefresh(state);
                else visit.acceptCameraRetarget(state);
            }
            return;
        }
        if (!state.isFocused()) {
            nativeScreen.noteNonFocusedActivity(state.getActivityId(), state.getCount());
            return;
        }
        if (isDeviceLocked()) {
            nativeScreen.forgetForeground();
            return;
        }
        AssistStructure structure = state.getAssistStructure();
        ComponentName component = structure == null ? null : structure.getActivityComponent();
        if (visit != null && AlphaNativeScreen.requiresAppControls(component)
            && (state.getCount() != 1 || !hasUnprotectedWindow(structure))) {
            boolean unprotected = structure != null && hasUnprotectedWindow(structure);
            boolean blocked = component != null && (AlphaControlPolicy.isBlockedTarget(component.getPackageName(), component.getClassName())
                || AlphaFloatingOverlayController.isPermissionController(component.getPackageName()));
            visit.retireUnderlyingScreen();
            visit.initialAssistObserved = true;
            visit.initialScreenBlocked = (structure != null && !unprotected) || blocked;
            AlphaFloatingOverlayController.shared(getContext()).onAssistScreenStateChanged(visit);
            return;
        }
        String ownedView = (!BuildConfig.ALPHA_CORE_HEADLESS || visit != null) && Build.VERSION.SDK_INT >= 33
            ? nativeScreen.seeForeground(state.getActivityId(), component, state.getCount()) : null;
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            if (visit != null && !visit.initialAssistObserved) {
                visit.initialAssistObserved = true;
                boolean unprotected = structure != null && hasUnprotectedWindow(structure);
                boolean blocked = component != null && (AlphaControlPolicy.isBlockedTarget(component.getPackageName(), component.getClassName())
                    || AlphaFloatingOverlayController.isPermissionController(component.getPackageName()));
                visit.initialScreenBlocked = (structure != null && !unprotected) || blocked;
                if (state.getCount() == 1 && unprotected && component != null && !blocked
                    && !nativeScreen.isSignedLocalAssistant(component) && state.getActivityId() != null) {
                    visit.initialActivity = state.getActivityId();
                    visit.initialComponent = component;
                    nativeScreen.watchInitialCaptureTarget(visit.initialActivity);
                } else {
                    visit.initialActivity = null;
                    visit.initialComponent = null;
                    nativeScreen.retireInitialCaptureTarget();
                }
                AlphaFloatingOverlayController.shared(getContext()).onAssistScreenStateChanged(visit);
            }
            if (visit != null && component != null && !AlphaFloatingOverlayController.isPermissionController(component.getPackageName())) {
                visit.localBrowser = AlphaNativeScreen.BROWSER_ACTIVITY.equals(component) && ownedView != null;
                visit.admittedOwnedApp = !AlphaNativeScreen.BROWSER_ACTIVITY.equals(component)
                    && (ownedView != null || nativeScreen.isSignedOwnedActivity(component));
                visit.localAssistant = nativeScreen.isSignedLocalAssistant(component);
            }
            if (state.getCount() == 1 && component != null
                && !AlphaFloatingOverlayController.isPermissionController(component.getPackageName())
                && !AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(component.getPackageName())
                && !AlphaNativeScreen.isOwnedScreenPackage(component.getPackageName())
                && !AlphaControlPolicy.isBlockedTarget(component.getPackageName(), component.getClassName())) {
                AssistContent content = state.getAssistContent();
                Uri headlessWebUri = content == null ? null : content.getWebUri();
                if (headlessWebUri != null) {
                    AlphaControlRuntimeBridge.forwardAssistWebUri(component.getPackageName(), headlessWebUri);
                }
            }
            if (ownedView != null && visit != null && !visit.localAssistant() && !visit.localBrowser()) {
                webViewPool.prewarmCoreEngine();
            }
            return;
        }
        String packageName = component == null ? null : component.getPackageName();
        if (AlphaNativeScreen.isOwnedScreenPackage(packageName)) {
            if (ownedView != null && component != null && !nativeScreen.isSignedLocalAssistant(component)) {
                JSONObject owned = new JSONObject();
                try {
                    owned.put("view", ownedView).put("packageName", packageName)
                        .put("activityName", component.getClassName());
                } catch (JSONException impossible) {
                    throw new IllegalStateException(impossible);
                }
                webViewPool.emitAssistContext(owned);
                webViewPool.dispatchWindowEvent("alpha-assist-context", owned);
            }
            return;
        }
        String activityName = component == null ? null : component.getClassName();
        if (packageName != null && AlphaControlPolicy.isBlockedTarget(packageName, activityName)) {
            return;
        }
        JSONObject payload = new JSONObject();
        Uri webUri = null;
        try {
            AssistContent content = state.getAssistContent();
            if (content != null) {
                webUri = content.getWebUri();
                if (webUri != null) {
                    payload.put("webUri", webUri.toString());
                }
                String structured = content.getStructuredData();
                if (structured != null && structured.length() <= MAX_ASSIST_TEXT_CHARS) {
                    payload.put("structuredData", structured);
                }
            }
            if (structure != null && component != null) {
                payload.put("packageName", packageName);
                payload.put("activityName", activityName);
                StringBuilder summary = new StringBuilder();
                int[] visited = new int[] { 0 };
                String title = extractAssistSummary(structure, summary, visited);
                if (title != null && !title.isBlank()) {
                    payload.put("title", title);
                }
                if (summary.length() > 0) {
                    payload.put("text", summary.toString());
                }
            }
            if (packageName != null && webUri != null) {
                AlphaControlRuntimeBridge.forwardAssistWebUri(packageName, webUri);
            }
            String activeContext = AlphaContextRegistryService.currentActiveContextJson();
            if (activeContext != null) {
                payload.put("activeContextJson", activeContext);
            }
        } catch (JSONException ignored) {
        }
        AlphaOverlayHostPlugin.emitAssistContext(payload);
        webViewPool.emitAssistContext(payload);
        webViewPool.dispatchWindowEvent("alpha-assist-context", payload);
    }

    @Override public void setTouchableRegions(List<Rect> rects) {
        synchronized (regionsLock) {
            touchableRects.clear();
            if (rects != null) {
                for (Rect rect : rects) {
                    if (rect != null && rect.width() > 0 && rect.height() > 0) {
                        touchableRects.add(new Rect(rect));
                    }
                }
            }
        }
        mainHandler.post(() -> {
            if (container != null) {
                container.requestLayout();
                container.invalidate();
            }
        });
    }

    @Override public void setFocusable(boolean focusable) {
        overlayFocusable = focusable;
        mainHandler.post(() -> applyFocusableFlag(focusable));
    }

    @Override public void dismiss() {
        mainHandler.post(this::hide);
    }

    @Override public boolean openAppIntent(String rawUri, String claimId, String payloadJson) {
        if (rawUri == null || rawUri.isBlank() || AlphaCameraCaptureHandoff.URI.equals(rawUri)) return false;
        Uri uri = Uri.parse(rawUri);
        if (!AlphaIpcContract.SCHEME_ALPHA.equals(uri.getScheme())) return false;
        String appId = uri.getHost();
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(suitePolicy, appId);
        if (candidates.isEmpty()) return false;
        if (payloadJson != null && payloadJson.getBytes(StandardCharsets.UTF_8).length > AlphaIpcContract.MAX_INTENT_PAYLOAD_BYTES) {
            return false;
        }
        Context ctx = getContext();
        AlphaAgentService.Session session = AlphaAgentService.servingSession(ctx);
        if (session == null) return false;
        IAlphaActionCallback.Stub callback = null;
        if (claimId != null && !claimId.isEmpty()) {
            callback = new IAlphaActionCallback.Stub() {
                @Override public void onResult(String id, boolean switched, String resultJson, String errorCode) {
                    if (id != null && !claimId.equals(id)) return;
                    JSONObject receipt = new JSONObject();
                    try {
                        receipt.put("claimId", id == null ? claimId : id)
                            .put("switched", switched)
                            .put("resultJson", resultJson == null ? JSONObject.NULL : resultJson)
                            .put("errorCode", errorCode == null ? "" : errorCode);
                    } catch (JSONException ignored) {
                        return;
                    }
                    mainHandler.post(() -> {
                        if (!session.equals(AlphaAgentService.servingSession(ctx))) return;
                        AlphaOverlayHostPlugin.emitActionResult(receipt);
                        webViewPool.emitActionResult(receipt);
                    });
                }
            };
        }
        android.content.pm.PackageManager packages = ctx.getPackageManager();
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!AlphaIpcContract.hasCoreSignature(ctx, pkg)) continue;
            Intent intent = new Intent(AlphaIpcContract.ACTION_AGENT_OPEN, uri)
                .setPackage(pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(AlphaIpcContract.EXTRA_NONCE, UUID.randomUUID().toString());
            if (callback != null) {
                intent.putExtra(AlphaIpcContract.EXTRA_CLAIM_ID, claimId);
                Bundle callbackExtras = new Bundle();
                callbackExtras.putBinder(AlphaIpcContract.EXTRA_CALLBACK, callback.asBinder());
                intent.putExtras(callbackExtras);
            }
            if (payloadJson != null && !payloadJson.isEmpty()) {
                intent.putExtra(AlphaIpcContract.EXTRA_PAYLOAD, payloadJson);
            }
            if (candidates.size() > 1 && packages != null && packages.resolveActivity(intent, 0) == null) {
                continue;
            }
            if (!AlphaCorePluginDispatch.scopeAgentOpen(ctx, intent, session)) return false;
            try {
                Bundle options = null;
                if (Build.VERSION.SDK_INT >= 34) {
                    options = ActivityOptions.makeBasic().setShareIdentityEnabled(true).toBundle();
                }
                ctx.startActivity(intent, options);
                return true;
            } catch (RuntimeException unavailable) {
            }
        }
        return false;
    }

    private void configureOverlayWindow() {
        if (getWindow() == null || getWindow().getWindow() == null) return;
        Window window = getWindow().getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        );
        window.addFlags(
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        );
        window.setDimAmount(0f);
        window.setFormat(PixelFormat.TRANSLUCENT);
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        );
        WindowCompat.setDecorFitsSystemWindows(window, false);
        window.getDecorView().setBackgroundColor(Color.TRANSPARENT);
        View current = container;
        while (current != null) {
            current.setBackgroundColor(Color.TRANSPARENT);
            if (!(current.getParent() instanceof View parentView)) break;
            current = parentView;
        }
        Window.Callback existing = window.getCallback();
        if (existing != null && !(existing instanceof OverlayWindowCallback)) {
            window.setCallback(new OverlayWindowCallback(existing));
        }
    }

    private void registerBackInvokedCallback() {
        if (Build.VERSION.SDK_INT < 33 || getWindow() == null || backInvokedCallback != null) return;
        OnBackInvokedCallback callback = this::hide;
        backInvokedCallback = callback;
        getWindow().getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            callback
        );
    }

    private void unregisterBackInvokedCallback() {
        if (Build.VERSION.SDK_INT < 33 || backInvokedCallback == null) return;
        OnBackInvokedCallback callback = backInvokedCallback;
        backInvokedCallback = null;
        if (getWindow() != null) {
            getWindow().getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
        }
    }

    private void applyFocusableFlag(boolean focusable) {
        if (getWindow() == null || getWindow().getWindow() == null) return;
        Window window = getWindow().getWindow();
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        );
        WebView webView = attachedWebView;
        if (webView == null) return;
        if (focusable) {
            webView.requestFocus();
        } else if (webView.getWindowToken() != null) {
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) {
                imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
            }
        }
    }

    /** Window callback wrapper dismissing the overlay on outside touches and Back key events. */
    private final class OverlayWindowCallback implements Window.Callback {
        private final Window.Callback delegate;

        OverlayWindowCallback(Window.Callback delegate) {
            this.delegate = delegate;
        }

        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    return true;
                }
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    hide();
                    return true;
                }
            }
            return delegate.dispatchKeyEvent(event);
        }

        @Override public boolean dispatchKeyShortcutEvent(KeyEvent event) {
            return delegate.dispatchKeyShortcutEvent(event);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event != null && event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                hide();
                return true;
            }
            return delegate.dispatchTouchEvent(event);
        }

        @Override public boolean dispatchTrackballEvent(MotionEvent event) {
            return delegate.dispatchTrackballEvent(event);
        }

        @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return delegate.dispatchGenericMotionEvent(event);
        }

        @Override public boolean dispatchPopulateAccessibilityEvent(AccessibilityEvent event) {
            return delegate.dispatchPopulateAccessibilityEvent(event);
        }

        @Override public View onCreatePanelView(int featureId) {
            return delegate.onCreatePanelView(featureId);
        }

        @Override public boolean onCreatePanelMenu(int featureId, Menu menu) {
            return delegate.onCreatePanelMenu(featureId, menu);
        }

        @Override public boolean onPreparePanel(int featureId, View view, Menu menu) {
            return delegate.onPreparePanel(featureId, view, menu);
        }

        @Override public boolean onMenuOpened(int featureId, Menu menu) {
            return delegate.onMenuOpened(featureId, menu);
        }

        @Override public boolean onMenuItemSelected(int featureId, MenuItem item) {
            return delegate.onMenuItemSelected(featureId, item);
        }

        @Override public void onWindowAttributesChanged(WindowManager.LayoutParams attrs) {
            delegate.onWindowAttributesChanged(attrs);
        }

        @Override public void onContentChanged() {
            delegate.onContentChanged();
        }

        @Override public void onWindowFocusChanged(boolean hasFocus) {
            delegate.onWindowFocusChanged(hasFocus);
        }

        @Override public void onAttachedToWindow() {
            delegate.onAttachedToWindow();
        }

        @Override public void onDetachedFromWindow() {
            delegate.onDetachedFromWindow();
        }

        @Override public void onPanelClosed(int featureId, Menu menu) {
            delegate.onPanelClosed(featureId, menu);
        }

        @Override public boolean onSearchRequested() {
            return delegate.onSearchRequested();
        }

        @Override public boolean onSearchRequested(SearchEvent searchEvent) {
            return delegate.onSearchRequested(searchEvent);
        }

        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback) {
            return delegate.onWindowStartingActionMode(callback);
        }

        @Override public ActionMode onWindowStartingActionMode(ActionMode.Callback callback, int type) {
            return delegate.onWindowStartingActionMode(callback, type);
        }

        @Override public void onActionModeStarted(ActionMode mode) {
            delegate.onActionModeStarted(mode);
        }

        @Override public void onActionModeFinished(ActionMode mode) {
            delegate.onActionModeFinished(mode);
        }

        @Override public void onProvideKeyboardShortcuts(List<KeyboardShortcutGroup> data, Menu menu, int deviceId) {
            delegate.onProvideKeyboardShortcuts(data, menu, deviceId);
        }

        @Override public void onPointerCaptureChanged(boolean hasCapture) {
            delegate.onPointerCaptureChanged(hasCapture);
        }
    }

    private boolean isDeviceLocked() {
        return !AlphaIpcContract.isInteractiveAndUnlocked(getContext());
    }

    private static String extractAssistSummary(AssistStructure structure, StringBuilder out, int[] visited) {
        String title = null;
        int windows = structure.getWindowNodeCount();
        for (int index = 0; index < windows; index++) {
            AssistStructure.WindowNode window = structure.getWindowNodeAt(index);
            if (window == null) continue;
            if (title == null && window.getTitle() != null) {
                title = window.getTitle().toString();
            }
            AssistStructure.ViewNode root = window.getRootViewNode();
            if (root != null) {
                walkViewNode(root, out, visited);
            }
        }
        return title;
    }

    private static void walkViewNode(AssistStructure.ViewNode node, StringBuilder out, int[] visited) {
        if (node == null || visited[0] >= MAX_ASSIST_NODES || out.length() >= MAX_ASSIST_TEXT_CHARS) return;
        visited[0]++;
        if (node.getVisibility() != View.VISIBLE || isSensitiveInput(node)) return;
        CharSequence text = node.getText();
        if (text != null && text.length() > 0) {
            appendBounded(out, text.toString().trim());
        } else {
            CharSequence desc = node.getContentDescription();
            if (desc != null && desc.length() > 0) {
                appendBounded(out, desc.toString().trim());
            }
        }
        int children = node.getChildCount();
        for (int index = 0; index < children; index++) {
            walkViewNode(node.getChildAt(index), out, visited);
        }
    }

    private static boolean isSensitiveInput(AssistStructure.ViewNode node) {
        int inputType = node.getInputType();
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        int clazz = inputType & InputType.TYPE_MASK_CLASS;
        if (clazz == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        if (clazz == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return false;
    }

    private static void appendBounded(StringBuilder out, String segment) {
        if (segment.isEmpty() || out.length() >= MAX_ASSIST_TEXT_CHARS) return;
        if (out.length() > 0) out.append('\n');
        int remaining = MAX_ASSIST_TEXT_CHARS - out.length();
        out.append(segment.length() <= remaining ? segment : segment.substring(0, remaining));
    }
}
