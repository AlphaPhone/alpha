package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider;
import ai.alphacompute.alphaphone.widget.AlphaSearchWidgetProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaUiControlExecutor;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Pure native always-floating Ask Alpha overlay controller for Alpha NEXT.
 * Attaches via {@code TYPE_ACCESSIBILITY_OVERLAY} when {@link AlphaAccessibilityService} is connected
 * and falls back cleanly to {@code TYPE_APPLICATION_OVERLAY} via {@link AlphaFloatingOverlayService}.
 */
public final class AlphaFloatingOverlayController implements
    AlphaAccessibilityService.OverlayLifecycleListener,
    AlphaUiControlExecutor.OverlayBridge,
    AlphaOverlayChatClient.Listener {

    private static final String TAG = "AlphaFloatingOverlay";
    private static final String LOCAL_COMPOSER_FILL = "Fill Message Alpha with";
    private static final String VOICE_DICTATION = "Voice dictation";
    static final String NATIVE_OVERLAY_PACKAGE = AlphaIpcContract.OS_OVERLAY_PACKAGE;
    private static final String NATIVE_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    private static final Uri ACTIVE_THEME_URI = Uri.parse("content://ai.alphacompute.os.settings.theme/active");
    private static final String COLUMN_THEME_MODE = "active_theme_mode";
    private static final int COLOR_SCRIM = 0x4D000000;
    private static final int PILL_MARGIN_ABOVE_NAV_DP = 14;
    private static final int PILL_CONTROL_DP = 44;
    private static final int PILL_INSET_DP = 5;
    private static final int PILL_GAP_DP = 2;
    private static final int PILL_RADIUS_DP = 30;
    private static final int FALLBACK_NAV_BAR_HEIGHT_DP = 24;
    private static final long KEYGUARD_POLL_MS = 1_000L;
    static final long PENDING_EXPAND_TTL_MS = 5_000L;
    static final long ASSIST_ENTRY_TTL_MS = 1_500L;

    private static final Set<String> PERMISSION_CONTROLLERS = Set.of(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller"
    );

    record OverlayPalette(
        boolean isDark,
        int surface,
        int subtle,
        int accent,
        int accentTint,
        int onAccent,
        int ink,
        int secondary,
        int border,
        int danger,
        int dangerTint
    ) {}

    private static final OverlayPalette LIGHT_PALETTE = new OverlayPalette(
        false,
        0xFFFFFFFF,
        0xFFF3F4F6,
        0xFF0000FF,
        0xFFEEF2FF,
        0xFFFFFFFF,
        0xFF111111,
        0xFF6B7280,
        0xFFE5E7EB,
        0xFFDC2626,
        0xFFFEF2F2
    );

    private static final OverlayPalette DARK_PALETTE = new OverlayPalette(
        true,
        0xFF181A20,
        0xFF23262F,
        0xFF6B8CFF,
        0xFF1E2942,
        0xFF0E1117,
        0xFFF5F7FA,
        0xFFA1A7B5,
        0xFF343845,
        0xFFF87171,
        0xFF3B1D20
    );

    private static final OverlayPalette TOKYO_NIGHT_PALETTE = new OverlayPalette(
        true,
        0xFF1C2131,
        0xFF242B3E,
        0xFF7AA2F7,
        0xFF24304D,
        0xFF10141F,
        0xFFE6ECFF,
        0xFF9AA5CE,
        0xFF333C57,
        0xFFF7768E,
        0xFF3B1E28
    );

    private static final Set<String> DARK_THEME_IDS = Set.of(
        "ink-dark",
        "tokyo-night",
        "gruvbox",
        "catppuccin",
        "everforest"
    );
    private static final Set<String> ALWAYS_HIDE_PACKAGES = Set.of(
        "ai.alphacompute.os.overlay",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
        "proton.android.pass",
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.agilebits.onepassword",
        "keepass2android.keepass2android",
        "com.google.android.apps.authenticator2",
        "com.authy.authy"
    );

    private static final Set<String> NATIVE_ALPHA_APPS = Set.of(
        "ai.alphacompute.os.settings",
        "ai.alphacompute.native.phone",
        "ai.alphacompute.native.messages",
        "ai.alphacompute.native.notes"
    );

    /** Presentation mode for the foreground app so the floating overlay adapts without disappearing. */
    public enum AppMode {
        STANDARD("standard", false),
        NATIVE_APP("native", false),
        ASSISTANT("assistant", true),
        CALL("call", true),
        CAMERA("camera", true),
        NAVIGATION("navigation", true);

        private final String wireName;
        private final boolean compactPill;

        AppMode(String wireName, boolean compactPill) {
            this.wireName = wireName;
            this.compactPill = compactPill;
        }

        public String wireName() {
            return wireName;
        }

        public boolean compactPill() {
            return compactPill;
        }
    }

    /** Classifies the foreground app window into a presentation mode for overlay integration. */
    static AppMode resolveAppMode(String packageName, String activityName) {
        String pkg = packageName == null ? "" : packageName.trim().toLowerCase(Locale.ROOT);
        String act = activityName == null ? "" : activityName.trim().toLowerCase(Locale.ROOT);
        if (pkg.isEmpty()) return AppMode.STANDARD;
        if ("ai.alphacompute.native.assistant".equals(pkg)) return AppMode.ASSISTANT;
        if (act.contains("incall") || act.contains("callactivity") || "com.android.dialer".equals(pkg)) {
            return AppMode.CALL;
        }
        if ("ai.alphacompute.camera".equals(pkg) || pkg.contains(".camera") || act.contains("camera")) {
            return AppMode.CAMERA;
        }
        if ("ai.alphacompute.maps".equals(pkg) || pkg.contains(".maps") || act.contains("navigation")) {
            return AppMode.NAVIGATION;
        }
        if (NATIVE_ALPHA_APPS.contains(pkg)) return AppMode.NATIVE_APP;
        return AppMode.STANDARD;
    }

    static boolean isPermissionController(String packageName) {
        return packageName != null && PERMISSION_CONTROLLERS.contains(packageName);
    }

    static OverlayPalette resolvePalette(String rawThemeId, boolean systemNightMode) {
        String normalized = rawThemeId == null ? "" : rawThemeId.trim().toLowerCase(Locale.ROOT);
        if ("tokyo-night".equals(normalized)) return TOKYO_NIGHT_PALETTE;
        if (DARK_THEME_IDS.contains(normalized)) return DARK_PALETTE;
        if ("crisp-light".equals(normalized)) return LIGHT_PALETTE;
        return systemNightMode ? DARK_PALETTE : LIGHT_PALETTE;
    }

    static boolean shouldHideAmbientPill(
        boolean nativeOverlayInstalled,
        boolean accessibilityConnected,
        boolean foregroundConfirmed,
        boolean sensitiveHidden,
        boolean controlActive,
        Mode mode
    ) {
        return shouldHideAmbientPill(
            accessibilityConnected && foregroundConfirmed,
            sensitiveHidden,
            controlActive,
            mode == Mode.VOICE_ACTIVE,
            mode
        );
    }

    static boolean shouldHideAmbientPill(
        boolean overlayWindowReady,
        boolean sensitiveHidden,
        boolean controlActive,
        boolean voiceActive,
        Mode mode
    ) {
        if (mode == Mode.SHEET) return false;
        if (mode == Mode.HIDDEN) return true;
        if (sensitiveHidden) return true;
        if (controlActive || voiceActive || mode == Mode.LEASE_PROMPT || mode == Mode.VOICE_ACTIVE || mode == Mode.CONTROL_ACTIVE) {
            return false;
        }
        return !overlayWindowReady;
    }

    /** Explicit mode of the floating Ask Alpha surface. */
    public enum Mode {
        HIDDEN,
        PILL,
        VOICE_ACTIVE,
        SHEET,
        LEASE_PROMPT,
        CONTROL_ACTIVE
    }

    enum PillAction { OPEN, TYPE, TALK }

    enum AssistSource { PILL, QUICK_SETTINGS }

    record AssistEntry(String token, AssistSource source, PillAction action, long expires, AlphaOverlayChatClient.ScreenSnapshot openingScreen) {}

    private record ComposerVisit(Object presentation, AlphaVoiceInteractionSession.CoreAssistVisit assist,
                                 LinearLayout sheet, EditText field) {}

    private static final Object INSTANCE_LOCK = new Object();
    private static volatile AlphaFloatingOverlayController instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AlphaOverlayChatClient chatClient;
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                keyguardHidden = true;
                mainHandler.post(() -> {
                    clearPendingExpand();
                    stopVoiceForProtectedOrLockedState();
                    if (mode == Mode.SHEET) collapseSheet();
                    else endAssist();
                    applyVisibilityState();
                });
            } else if (Intent.ACTION_USER_PRESENT.equals(action) || Intent.ACTION_SCREEN_ON.equals(action)) {
                keyguardHidden = isDeviceLocked();
                mainHandler.post(() -> {
                    if (rootView == null && !keyguardHidden) {
                        ensureWindowAttached();
                    } else {
                        applyVisibilityState();
                    }
                });
            }
        }
    };

    private record PendingExpand(
        String initialQuery,
        PillAction action,
        AlphaVoiceInteractionSession.CoreAssistVisit visit,
        AlphaOverlayChatClient.ScreenSnapshot openingScreen
    ) {}

    private AlphaAccessibilityService accessibilityHost;
    private Context fallbackServiceHost;
    private WindowManager activeWindowManager;
    private int activeWindowType;
    private View rootView;
    private WindowManager.LayoutParams layoutParams;
    private OnBackInvokedCallback backInvokedCallback;
    private PendingExpand pendingExpand;
    private final Runnable expirePendingExpand = this::clearPendingExpand;

    private LinearLayout pillContainer;
    private TextView pillLabel;
    private View pillActiveDot;
    private ImageButton pillTypeButton;
    private ImageButton pillMicButton;
    private TextView pillCancelButton;

    private FrameLayout sheetScrim;
    private LinearLayout sheetCard;
    private TextView hideSheetControl;
    private TextView sheetTitleView;
    private TextView sheetCollapseButton;
    private LinearLayout composerBar;
    private TextView leaseDenyButton;
    private TextView leaseAllowButton;
    private TextView seeScreenChip;
    private TextView voiceStatusView;
    private LinearLayout leaseBar;
    private TextView leasePromptText;
    private ScrollView messagesScroll;
    private LinearLayout messagesList;
    private EditText inputField;
    private ImageButton sheetMicButton;
    private TextView sendButton;

    private TextView activeAssistantBubble;
    private volatile AlphaOverlayChatClient.ScreenSnapshot capturedScreen;
    private volatile AlphaVoiceInteractionSession.CoreAssistVisit coreAssistVisit;
    private AssistEntry assistEntry;
    private LinearLayout screenReviewRow;
    private Consumer<Boolean> pendingScreenReview;
    private Object screenFocusYield;
    private Object externalScreenReveal;
    private Mode mode = Mode.HIDDEN;
    private volatile Object sheetPresentation;
    private AppMode foregroundAppMode = AppMode.STANDARD;
    private OverlayPalette activePalette = LIGHT_PALETTE;
    private boolean voiceListening;
    private boolean voiceSpeaking;
    private long composerRevision;
    private volatile boolean seeScreenEnabled = true;
    private volatile boolean keyguardHidden;
    private volatile boolean sensitiveHidden;
    private boolean foregroundConfirmed;
    private boolean pendingTransientSurface;
    private boolean dodging;
    private boolean turnInFlight;
    private int navBottomInsetPx;
    private int imeBottomInsetPx;
    private volatile AlphaOverlayChatClient.LeaseConsent pendingLease;
    private boolean approvingLease;
    private String controlAppLabel = "";
    private boolean controlActive;
    private boolean stoppingControl;
    private AlphaOverlayChatClient.ControlStopOutcome controlStopOutcome;
    private int controlUsedOps;
    private int controlMaxOps;
    private boolean screenReceiverRegistered;
    private boolean themeObserverRegistered;
    private final ContentObserver themeObserver = new ContentObserver(mainHandler) {
        @Override public void onChange(boolean selfChange) {
            refreshThemePalette();
            refreshHomeWidgets();
        }

        @Override public void onChange(boolean selfChange, Uri uri) {
            refreshThemePalette();
            refreshHomeWidgets();
        }
    };
    private Runnable restoreDodgeTask;
    private Runnable keyguardPollTask;

    private AlphaFloatingOverlayController(Context context) {
        this.appContext = context.getApplicationContext();
        this.chatClient = new AlphaOverlayChatClient(this.appContext, this);
        this.keyguardHidden = isDeviceLocked();
        AlphaAccessibilityService.setOverlayLifecycleListener(this);
        AlphaUiControlExecutor.setOverlayBridge(this);
        registerScreenReceiver();
        registerThemeObserver();
    }

    /** Returns the process-wide floating Ask Alpha overlay controller singleton. */
    public static AlphaFloatingOverlayController shared(Context context) {
        AlphaFloatingOverlayController existing = instance;
        if (existing != null) return existing;
        synchronized (INSTANCE_LOCK) {
            if (instance == null) {
                instance = new AlphaFloatingOverlayController(context);
            }
            return instance;
        }
    }

    /** Attaches {@link AlphaFloatingOverlayService} as primary {@code TYPE_APPLICATION_OVERLAY} host. */
    public void attachFallbackService(Context serviceContext) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || serviceContext == null) return;
        mainHandler.post(() -> {
            fallbackServiceHost = serviceContext;
            if (activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                && mode != Mode.SHEET
                && Settings.canDrawOverlays(appContext)) {
                detachWindow();
            }
            ensureWindowAttached(pendingExpand != null);
            flushPendingExpandIfAttached();
        });
    }

    /** Detaches {@link AlphaFloatingOverlayService} when the service stops. */
    public void detachFallbackService(Context serviceContext) {
        mainHandler.post(() -> {
            if (fallbackServiceHost == serviceContext) {
                fallbackServiceHost = null;
                if (activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
                    detachWindow();
                }
                ensureWindowAttached();
            }
        });
    }

    /** Expands the Ask Alpha sheet from {@code ROLE_ASSISTANT}, voice trigger, or external assist gesture. */
    public void expandFromAssist(String entrySource, String initialQuery, boolean startVoice) {
        expandFromAssist(initialQuery, startVoice ? PillAction.TALK : PillAction.TYPE, null);
    }

    private boolean pillVisible() {
        return mode == Mode.PILL && rootView != null && rootView.isShown() && !isDeviceLocked();
    }

    boolean hasAssistEntry(String token) {
        return assistEntry != null && assistEntry.token().equals(token)
            && SystemClock.uptimeMillis() < assistEntry.expires() && !isDeviceLocked()
            && (assistEntry.source() == AssistSource.QUICK_SETTINGS || pillVisible());
    }

    AssistEntry takeAssistEntry(String token) {
        if (!hasAssistEntry(token)) return null;
        AssistEntry opening = assistEntry;
        assistEntry = null;
        return opening;
    }

    void cancelAssistEntry() {
        assistEntry = null;
    }

    void openQuickSettingsAssist(long expires) {
        long now = SystemClock.uptimeMillis();
        if (now >= expires || isDeviceLocked()
            || (assistEntry != null && assistEntry.source() == AssistSource.QUICK_SETTINGS && now < assistEntry.expires())) return;
        requestAssistEntry(AssistSource.QUICK_SETTINGS, PillAction.OPEN, expires);
    }

    private void openPill(PillAction action) {
        if (Build.VERSION.SDK_INT < 33 || !pillVisible()) {
            expandFromAssist(null, action, null);
            return;
        }
        requestAssistEntry(AssistSource.PILL, action, SystemClock.uptimeMillis() + ASSIST_ENTRY_TTL_MS);
    }

    private void requestAssistEntry(AssistSource source, PillAction action, long expires) {
        var openingScreen = source == AssistSource.PILL ? prepareExternalScreen() : null;
        AssistEntry opening = new AssistEntry(UUID.randomUUID().toString(), source, action, expires, openingScreen);
        assistEntry = opening;
        if (AlphaVoiceInteractionService.showScreenEntry(appContext, opening.token())) {
            mainHandler.postAtTime(() -> {
                if (assistEntry != opening) return;
                cancelAssistEntry();
                if (source == AssistSource.PILL && pillVisible()) expandFromAssist(null, action, null, opening.openingScreen());
            }, opening.expires());
        } else {
            cancelAssistEntry();
            if (source == AssistSource.PILL) expandFromAssist(null, action, null, opening.openingScreen());
        }
    }

    AlphaOverlayChatClient.ScreenSnapshot prepareExternalScreen() {
        return seeScreenEnabled && mode != Mode.SHEET && !isDeviceLocked() ? chatClient.captureUnderlyingScreen(true) : null;
    }

    void expandFromAssist(String initialQuery, PillAction action, AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        expandFromAssist(initialQuery, action, visit, null);
    }

    void expandFromAssist(String initialQuery, PillAction action, AlphaVoiceInteractionSession.CoreAssistVisit visit,
        AlphaOverlayChatClient.ScreenSnapshot openingScreen) {
        mainHandler.post(() -> {
            if (visit != null && !visit.open()) return;
            clearPendingExpand();
            endAssist();
            coreAssistVisit = visit;
            keyguardHidden = isDeviceLocked();
            if (!keyguardHidden) {
                sensitiveHidden = false;
            }
            if (keyguardHidden) {
                endAssist();
                applyVisibilityState();
                return;
            }
            ensureWindowAttached(true);
            if (rootView == null) {
                pendingTransientSurface = false;
                boolean serviceComing = fallbackServiceHost == null && Settings.canDrawOverlays(appContext);
                boolean hostComing = BuildConfig.ALPHA_CORE_HEADLESS && accessibilityHost == null
                    && (serviceComing || AlphaAccessibilityService.live() != null);
                if (!hostComing) {
                    endAssist();
                    return;
                }
                coreAssistVisit = null;
                queuePendingExpand(new PendingExpand(initialQuery, action, visit, openingScreen));
                if (serviceComing && !AlphaFloatingOverlayService.start(appContext)
                    && AlphaAccessibilityService.live() == null) {
                    clearPendingExpand();
                }
                return;
            }
            expandSheet(initialQuery, action, openingScreen);
        });
    }

    private void queuePendingExpand(PendingExpand request) {
        pendingExpand = request;
        mainHandler.postDelayed(expirePendingExpand, PENDING_EXPAND_TTL_MS);
    }

    private PendingExpand takePendingExpand() {
        PendingExpand queued = pendingExpand;
        pendingExpand = null;
        mainHandler.removeCallbacks(expirePendingExpand);
        return queued;
    }

    void flushPendingExpandIfAttached() {
        if (rootView == null) {
            pendingTransientSurface = false;
            return;
        }
        PendingExpand queued = takePendingExpand();
        if (queued == null) {
            if (pendingTransientSurface) {
                pendingTransientSurface = false;
                applyVisibilityState();
            }
            return;
        }
        if (queued.visit() != null && !queued.visit().open()) {
            pendingTransientSurface = false;
            applyVisibilityState();
            return;
        }
        keyguardHidden = isDeviceLocked();
        if (keyguardHidden) {
            if (queued.visit() != null) queued.visit().dismiss();
            pendingTransientSurface = false;
            applyVisibilityState();
            return;
        }
        sensitiveHidden = false;
        endAssist();
        coreAssistVisit = queued.visit();
        expandSheet(queued.initialQuery(), queued.action(), queued.openingScreen());
    }

    private void clearPendingExpand() {
        PendingExpand queued = takePendingExpand();
        if (queued != null && queued.visit() != null) {
            queued.visit().dismiss();
        }
    }

    void endAssist(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        if (pendingExpand != null && pendingExpand.visit() == visit) {
            takePendingExpand();
            return;
        }
        if (coreAssistVisit != visit) return;
        coreAssistVisit = null;
        collapseSheet();
    }

    boolean hasPendingExpand() {
        return pendingExpand != null;
    }

    boolean isSheetExpanded() {
        return mode == Mode.SHEET;
    }

    boolean allowsCameraRetarget(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        return coreAssistVisit == visit && isSheetExpanded() && seeScreenEnabled && isRootVisible();
    }

    boolean isSensitiveHidden() {
        return sensitiveHidden;
    }

    boolean isRootVisible() {
        return rootView != null && rootView.getVisibility() == View.VISIBLE;
    }

    int currentWindowFlags() {
        return layoutParams == null ? 0 : layoutParams.flags;
    }

    Rect rootScreenBounds() {
        if (rootView == null) return new Rect();
        int[] loc = new int[2];
        rootView.getLocationOnScreen(loc);
        return new Rect(loc[0], loc[1], loc[0] + rootView.getWidth(), loc[1] + rootView.getHeight());
    }

    OverlayPalette currentPalette() {
        return activePalette;
    }

    private void endAssist() {
        cancelAssistEntry();
        chatClient.retireSheetVoiceCapture();
        externalScreenReveal = null;
        if (screenFocusYield != null) {
            screenFocusYield = null;
            updateWindowParamsForCurrentMode(false);
        }
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        coreAssistVisit = null;
        if (visit != null) visit.dismiss();
    }

    /** Collapses an open sheet back down to the persistent floating pill. */
    public void collapseToPill() {
        mainHandler.post(this::collapseSheet);
    }

    /** Returns the classified presentation mode for the current foreground app window. */
    public AppMode currentAppMode() {
        return foregroundAppMode;
    }

    /** Returns the active overlay surface mode for diagnostics and unit tests. */
    public Mode currentMode() {
        return mode;
    }

    /** Continues an active voice session handed off from a native Activity without tearing down the pill. */
    public void continueVoiceFromHandoff(String source) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS) return;
        mainHandler.post(() -> {
            if (isDeviceLocked() || sensitiveHidden) return;
            if (rootView == null) {
                ensureWindowAttached(true);
            }
            if (rootView != null && mode != Mode.SHEET) {
                setMode(Mode.VOICE_ACTIVE);
            }
            if (!voiceListening) {
                chatClient.toggleAmbientVoiceInput(this::deliverAmbientVoice);
            }
        });
    }

    private void collapseSheet() {
        if (mode != Mode.SHEET) return;
        finishScreenReview(false);
        hideSoftKeyboard();
        if (coreAssistVisit != null && coreAssistVisit.localAssistant()) sensitiveHidden = true;
        if (sensitiveHidden || keyguardHidden) stopVoiceForProtectedOrLockedState();
        boolean preserveVoice = !sensitiveHidden && !keyguardHidden && isVoiceSessionActive();
        chatClient.onSheetCollapsed(preserveVoice);
        setMode(restingMode());
    }

    private boolean isVoiceSessionActive() {
        return voiceListening || voiceSpeaking || chatClient.isVoiceActivityActive();
    }

    private void stopVoiceForProtectedOrLockedState() {
        if (!isVoiceSessionActive()) return;
        voiceListening = false;
        voiceSpeaking = false;
        chatClient.stopActiveVoiceSession();
        AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, false, false);
        if (mode == Mode.VOICE_ACTIVE) {
            mode = controlActive ? Mode.CONTROL_ACTIVE : Mode.PILL;
            updatePillAppearance();
        }
    }

    private Mode restingMode() {
        if (controlActive) return Mode.CONTROL_ACTIVE;
        if (isVoiceSessionActive()) return Mode.VOICE_ACTIVE;
        return Mode.PILL;
    }

    private boolean isOverlayWindowReady() {
        return (fallbackServiceHost != null && Settings.canDrawOverlays(appContext))
            || (isAccessibilityConnected() && foregroundConfirmed);
    }

    @Override public void onAccessibilityConnected(AlphaAccessibilityService service) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || service == null) return;
        mainHandler.post(() -> {
            accessibilityHost = service;
            if (rootView == null) {
                ensureWindowAttached(pendingExpand != null);
            } else {
                applyVisibilityState();
            }
            flushPendingExpandIfAttached();
        });
    }

    @Override public void onAccessibilityDisconnected() {
        mainHandler.post(() -> {
            accessibilityHost = null;
            foregroundConfirmed = false;
            if (activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                detachWindow();
                ensureWindowAttached();
            } else {
                applyVisibilityState();
            }
        });
    }

    @Override public void onForegroundWindowChanged(
        String packageName,
        String activityName,
        boolean protectedScreen,
        boolean blockedTarget
    ) {
        boolean hasPackage = packageName != null && !packageName.isBlank();
        boolean protectedWindow = protectedScreen || isPermissionController(packageName);
        boolean hiddenAmbient = hasPackage && ALWAYS_HIDE_PACKAGES.contains(packageName);
        AppMode nextAppMode = resolveAppMode(packageName, activityName);
        mainHandler.post(() -> {
            keyguardHidden = isDeviceLocked();
            foregroundConfirmed = hasPackage;
            foregroundAppMode = nextAppMode;
            chatClient.setForegroundAppMode(nextAppMode.wireName());
            boolean ownerSheet = mode == Mode.SHEET && coreAssistVisit != null
                && coreAssistVisit.currentLocalAssistant(packageName);
            boolean shouldHide = protectedWindow || hiddenAmbient && !ownerSheet;
            sensitiveHidden = shouldHide;
            if (shouldHide) {
                stopVoiceForProtectedOrLockedState();
                if (mode == Mode.SHEET) {
                    collapseSheet();
                }
            }
            if (rootView == null && !shouldHide) {
                ensureWindowAttached();
            } else {
                updatePillAppearance();
                applyVisibilityState();
            }
        });
    }

    /** Reconciles the ambient window with the foreground communications app's signed lifecycle report. */
    public void onForegroundAppBarChanged() {
        if (!BuildConfig.ALPHA_CORE_HEADLESS) return;
        mainHandler.post(() -> {
            if (rootView == null) ensureWindowAttached(pendingExpand != null);
            else applyVisibilityState();
            flushPendingExpandIfAttached();
        });
    }

    @Override public void onControlStep(String packageName, String opType, boolean active) {
        String label = chatClient.resolveAppLabel(packageName);
        mainHandler.post(() -> {
            controlActive = active;
            if (active) {
                controlAppLabel = label.isEmpty() ? packageName : label;
                if (rootView == null) {
                    ensureWindowAttached();
                }
                if (mode == Mode.SHEET) {
                    hideSoftKeyboard();
                    chatClient.onSheetCollapsed(true);
                }
                if (rootView != null) {
                    setMode(Mode.CONTROL_ACTIVE);
                    updatePillAppearance();
                }
            } else {
                chatClient.refreshControlState();
            }
        });
    }

    @Override public void onDodgeCoordinates(float x, float y, long durationMs) {
        mainHandler.post(() -> {
            if (rootView == null || mode == Mode.SHEET || mode == Mode.HIDDEN) return;
            int[] loc = new int[2];
            rootView.getLocationOnScreen(loc);
            Rect rect = new Rect(loc[0], loc[1], loc[0] + rootView.getWidth(), loc[1] + rootView.getHeight());
            int pad = dp(12);
            rect.inset(-pad, -pad);
            if (!rect.contains(Math.round(x), Math.round(y))) return;
            dodging = true;
            applyVisibilityState();
            if (restoreDodgeTask != null) mainHandler.removeCallbacks(restoreDodgeTask);
            restoreDodgeTask = () -> {
                dodging = false;
                applyVisibilityState();
            };
            mainHandler.postDelayed(restoreDodgeTask, Math.max(150L, durationMs));
        });
    }

    @Override public void onAssistantDelta(String accumulatedText) {
        mainHandler.post(() -> {
            if (activeAssistantBubble == null) {
                activeAssistantBubble = appendMessageBubble(false, accumulatedText);
            } else {
                activeAssistantBubble.setText(accumulatedText);
            }
            scrollToLatestMessage();
        });
    }

    @Override public void onAssistantDone(String finalText, boolean spoken) {
        mainHandler.post(() -> {
            finishScreenReview(false);
            if (finalText != null && !finalText.isEmpty()) {
                if (activeAssistantBubble == null) {
                    appendMessageBubble(false, finalText);
                } else {
                    activeAssistantBubble.setText(finalText);
                }
            } else if (activeAssistantBubble != null && messagesList != null) {
                messagesList.removeView(activeAssistantBubble);
            }
            finishAssistantInput();
            scrollToLatestMessage();
        });
    }

    @Override public void onAssistantError(String message) {
        mainHandler.post(() -> {
            finishScreenReview(false);
            if (activeAssistantBubble == null) {
                appendMessageBubble(false, message);
            } else {
                activeAssistantBubble.setText(message);
            }
            finishAssistantInput();
            scrollToLatestMessage();
        });
    }

    private void finishAssistantInput() {
        turnInFlight = false;
        activeAssistantBubble = null;
        if (sendButton != null) {
            sendButton.setEnabled(true);
            sendButton.setAlpha(1f);
        }
    }

    @Override public void onScreenReview(String title, String detail, Consumer<Boolean> choose) {
        mainHandler.post(() -> {
            if (mode != Mode.SHEET || coreAssistVisit == null || !seeScreenEnabled || messagesList == null) {
                choose.accept(false);
                return;
            }
            finishScreenReview(false);
            pendingScreenReview = choose;
            screenReviewRow = new LinearLayout(messagesList.getContext());
            screenReviewRow.setOrientation(LinearLayout.VERTICAL);
            TextView summary = new TextView(messagesList.getContext());
            summary.setText(detail.isBlank() ? title : title + "\n" + detail);
            summary.setTextColor(activePalette.ink());
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            screenReviewRow.addView(summary);
            LinearLayout choices = new LinearLayout(messagesList.getContext());
            Button decline = new Button(messagesList.getContext());
            decline.setText("Decline");
            decline.setOnClickListener(view -> finishScreenReview(false));
            Button approve = new Button(messagesList.getContext());
            approve.setText("Approve");
            approve.setOnClickListener(view -> finishScreenReview(true));
            choices.addView(decline);
            choices.addView(approve);
            screenReviewRow.addView(choices);
            messagesList.addView(screenReviewRow);
            scrollToLatestMessage();
        });
    }

    private void finishScreenReview(boolean approved) {
        Consumer<Boolean> choose = pendingScreenReview;
        pendingScreenReview = null;
        if (screenReviewRow != null && messagesList != null) messagesList.removeView(screenReviewRow);
        screenReviewRow = null;
        if (choose != null) choose.accept(approved && seeScreenEnabled && coreAssistVisit != null);
    }

    @Override public void onVoiceState(boolean listening, String statusText) {
        mainHandler.post(() -> {
            voiceListening = listening;
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            if (voiceStatusView != null) {
                voiceStatusView.setText(statusText == null ? "" : statusText);
                voiceStatusView.setVisibility(statusText == null || statusText.isEmpty() ? View.GONE : View.VISIBLE);
            }
            int tint = listening ? activePalette.danger() : activePalette.accent();
            if (pillMicButton != null) {
                pillMicButton.setImageTintList(ColorStateList.valueOf(listening ? activePalette.danger() : activePalette.ink()));
            }
            if (sheetMicButton != null) sheetMicButton.setImageTintList(ColorStateList.valueOf(tint));
            if (rootView != null && mode != Mode.SHEET) {
                if (listening && !controlActive) {
                    setMode(Mode.VOICE_ACTIVE);
                } else if (!listening && !voiceSpeaking && mode == Mode.VOICE_ACTIVE) {
                    setMode(restingMode());
                } else {
                    updatePillAppearance();
                }
            } else if (listening && rootView == null) {
                ensureWindowAttached(true);
            }
        });
    }

    @Override public void onVoicePlaybackState(boolean speaking) {
        mainHandler.post(() -> {
            voiceSpeaking = speaking;
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            if (rootView != null && mode != Mode.SHEET) {
                if (speaking && !controlActive && mode == Mode.PILL) {
                    setMode(Mode.VOICE_ACTIVE);
                } else if (!speaking && !voiceListening && mode == Mode.VOICE_ACTIVE) {
                    setMode(restingMode());
                } else {
                    updatePillAppearance();
                }
            } else if (speaking && rootView == null && AlphaContextRegistryService.hasForegroundAppBarOwner()) {
                ensureWindowAttached();
            }
        });
    }

    private void deliverAmbientVoice(String transcript) {
        if (sensitiveHidden || isDeviceLocked() || turnInFlight || pendingScreenReview != null
            || transcript == null || transcript.isBlank() || inputField == null || inputField.length() != 0) return;
        if (mode != Mode.SHEET) expandSheet(null, PillAction.OPEN, null);
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (!currentComposer(visit)) return;
        visit.field().setText(transcript);
        visit.field().setSelection(visit.field().length());
        submitCurrentInput(true);
    }

    @Override public void onLeaseRequested(AlphaOverlayChatClient.LeaseConsent consent, String appLabel) {
        mainHandler.post(() -> {
            if (pendingLease == consent || leaseBar == null || leasePromptText == null
                || (!isRootVisible() && externalScreenReveal == null)
                || !consent.sourceCurrent().getAsBoolean()) return;
            pendingLease = consent;
            approvingLease = false;
            String label = appLabel == null || appLabel.isBlank() ? consent.request().packageName() : appLabel;
            leasePromptText.setText("Allow Alpha up to 6 steps in " + label + " for 1 minute?");
            leaseAllowButton.setEnabled(true);
            leaseDenyButton.setEnabled(true);
            leaseBar.setVisibility(View.VISIBLE);
        });
    }

    @Override public void onLeaseApproval(AlphaOverlayChatClient.LeaseConsent consent, AlphaOverlayChatClient.LeaseOutcome outcome) {
        mainHandler.post(() -> {
            if (pendingLease != consent) return;
            clearLeasePrompt();
            if (outcome == AlphaOverlayChatClient.LeaseOutcome.GRANTED) {
                collapseSheet();
            } else if (messagesList != null) {
                appendMessageBubble(false, outcome == AlphaOverlayChatClient.LeaseOutcome.REFUSED
                    ? "Alpha couldn’t start Phone Use." : "Alpha couldn’t confirm Phone Use started.");
                scrollToLatestMessage();
            }
        });
    }

    private boolean currentLeaseSource(Object presentation, AlphaOverlayChatClient.ScreenSnapshot source) {
        return presentation != null && presentation == sheetPresentation && source != null && source == capturedScreen
            && source.canShare() && seeScreenEnabled && !keyguardHidden && !sensitiveHidden && !isDeviceLocked();
    }

    private void clearLeasePrompt() {
        pendingLease = null;
        approvingLease = false;
        if (leaseBar != null) leaseBar.setVisibility(View.GONE);
    }

    @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {
        mainHandler.post(() -> {
            String target = label == null || label.isBlank() ? (packageName == null ? "" : packageName) : label;
            if (!active || !controlActive || !target.equals(controlAppLabel)) controlStopOutcome = null;
            controlActive = active;
            controlUsedOps = usedOps;
            controlMaxOps = maxOps;
            controlAppLabel = target;
            if (active && rootView == null) {
                ensureWindowAttached();
            }
            if (rootView != null) {
                if (active && mode != Mode.SHEET) {
                    setMode(Mode.CONTROL_ACTIVE);
                } else if (!active && mode == Mode.CONTROL_ACTIVE) {
                    setMode(restingMode());
                }
                updatePillAppearance();
            }
        });
    }

    @Override public void onControlStop(AlphaOverlayChatClient.ControlStopOutcome outcome) {
        mainHandler.post(() -> {
            stoppingControl = false;
            controlStopOutcome = outcome;
            if (outcome == AlphaOverlayChatClient.ControlStopOutcome.STOPPED) {
                controlActive = false;
                if (mode == Mode.CONTROL_ACTIVE) {
                    setMode(restingMode());
                    return;
                }
            }
            updatePillAppearance();
        });
    }

    private boolean isAccessibilityConnected() {
        return accessibilityHost != null || AlphaAccessibilityService.live() != null;
    }

    private void ensureWindowAttached() {
        ensureWindowAttached(false);
    }

    void ensureWindowAttached(boolean forceAttach) {
        if (rootView != null) {
            if (forceAttach) {
                pendingTransientSurface = true;
            } else {
                applyVisibilityState();
            }
            return;
        }
        Context hostContext;
        int windowType;
        if (fallbackServiceHost != null && Settings.canDrawOverlays(appContext)) {
            hostContext = fallbackServiceHost;
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else if (accessibilityHost != null) {
            hostContext = accessibilityHost;
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else {
            return;
        }
        Mode initialMode = restingMode();
        if (!forceAttach && hidesAmbientPill(initialMode)) {
            return;
        }
        WindowManager wm = hostContext.getSystemService(WindowManager.class);
        if (wm == null) return;
        keyguardHidden = isDeviceLocked();
        activePalette = readCurrentPalette();
        navBottomInsetPx = measureNavBottomInset(wm);
        View built = buildRootHierarchy(hostContext);
        WindowManager.LayoutParams params = createPillLayoutParams(windowType);
        if (restsBehindAppBar(initialMode)) {
            built.setVisibility(View.INVISIBLE);
            params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        pendingTransientSurface = forceAttach;
        try {
            wm.addView(built, params);
            activeWindowManager = wm;
            activeWindowType = windowType;
            rootView = built;
            layoutParams = params;
            mode = initialMode;
            registerThemeObserver();
            applyThemePalette();
            if (!forceAttach) {
                applyVisibilityState();
            }
            Log.i(TAG, "Attached native Ask Alpha overlay (windowType=" + windowType + ", navBottomPx=" + navBottomInsetPx + ")");
        } catch (RuntimeException failed) {
            pendingTransientSurface = false;
            Log.w(TAG, "Failed to attach floating overlay (windowType=" + windowType + "): " + failed.getMessage());
            clearPendingExpand();
        }
    }

    private void detachWindow() {
        clearLeasePrompt();
        pendingTransientSurface = false;
        clearPendingExpand();
        endAssist();
        unregisterBackCallback();
        if (restoreDodgeTask != null) {
            mainHandler.removeCallbacks(restoreDodgeTask);
            restoreDodgeTask = null;
        }
        if (keyguardPollTask != null) {
            mainHandler.removeCallbacks(keyguardPollTask);
            keyguardPollTask = null;
        }
        dodging = false;
        if (activeWindowManager != null && rootView != null) {
            try {
                activeWindowManager.removeViewImmediate(rootView);
            } catch (RuntimeException ignored) {
            }
        }
        activeWindowManager = null;
        activeWindowType = 0;
        rootView = null;
        layoutParams = null;
        pillContainer = null;
        pillLabel = null;
        pillActiveDot = null;
        pillTypeButton = null;
        pillMicButton = null;
        pillCancelButton = null;
        sheetScrim = null;
        sheetCard = null;
        hideSheetControl = null;
        sheetTitleView = null;
        sheetCollapseButton = null;
        composerBar = null;
        leaseDenyButton = null;
        leaseAllowButton = null;
        seeScreenChip = null;
        voiceStatusView = null;
        leaseBar = null;
        leasePromptText = null;
        messagesScroll = null;
        messagesList = null;
        inputField = null;
        sheetMicButton = null;
        sendButton = null;
        activeAssistantBubble = null;
        mode = Mode.HIDDEN;
        sheetPresentation = null;
    }

    private View buildRootHierarchy(Context hostContext) {
        FrameLayout root = new FrameLayout(hostContext) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (mode == Mode.SHEET && event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) return true;
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                        collapseToPill();
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
        };
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            var nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            var ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int measuredNav = Math.max(measureNavBottomInset(activeWindowManager), nav.bottom);
            boolean navChanged = measuredNav != navBottomInsetPx;
            navBottomInsetPx = measuredNav;
            imeBottomInsetPx = ime.bottom;
            if (sheetCard != null) {
                int targetBottom = Math.max(navBottomInsetPx, imeBottomInsetPx) + dp(12);
                if (sheetCard.getPaddingBottom() != targetBottom) {
                    sheetCard.setPadding(dp(16), dp(12), dp(16), targetBottom);
                }
            }
            if (navChanged && mode != Mode.SHEET) {
                updateWindowParamsForCurrentMode();
            }
            applyVisibilityState();
            return insets;
        });

        pillContainer = buildPillView(hostContext);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        root.addView(pillContainer, pillLp);

        sheetScrim = buildSheetView(hostContext);
        sheetScrim.setVisibility(View.GONE);
        root.addView(sheetScrim, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        return root;
    }

    private LinearLayout buildPillView(Context hostContext) {
        LinearLayout pill = new LinearLayout(hostContext);
        pill.setId(R.id.alpha_floating_pill);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        int inset = dp(PILL_INSET_DP);
        pill.setPadding(inset, inset, inset, inset);
        pill.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(PILL_RADIUS_DP)));
        pill.setClipToOutline(true);
        pill.setOnClickListener(view -> openPill(controlActive ? PillAction.TYPE : PillAction.OPEN));

        ImageButton mark = new ImageButton(hostContext);
        mark.setContentDescription("Open conversation");
        mark.setImageResource(R.drawable.app_icon);
        mark.setPadding(0, 0, 0, 0);
        mark.setBackground(roundedRect(LIGHT_PALETTE.accent(), LIGHT_PALETTE.accent(), 0, dp(PILL_CONTROL_DP / 2)));
        mark.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mark.setClipToOutline(true);
        mark.setOnClickListener(view -> openPill(controlActive ? PillAction.TYPE : PillAction.OPEN));
        addPillControl(pill, mark, false);

        View activeDot = new View(hostContext);
        activeDot.setBackground(roundedRect(activePalette.accent(), activePalette.accent(), 0, dp(4)));
        activeDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(6));
        pill.addView(activeDot, dotLp);
        pillActiveDot = activeDot;

        TextView label = new TextView(hostContext);
        label.setVisibility(View.GONE);
        label.setTextColor(activePalette.ink());
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setSingleLine(true);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        labelLp.setMarginEnd(dp(12));
        pill.addView(label, labelLp);
        pillLabel = label;

        ImageButton type = pillControl(hostContext, "Type", R.drawable.alpha_overlay_keyboard);
        type.setId(R.id.alpha_overlay_type);
        type.setOnClickListener(view -> openPill(PillAction.TYPE));
        addPillControl(pill, type, true);
        pillTypeButton = type;

        ImageButton mic = pillControl(hostContext, "Talk", R.drawable.alpha_widget_mic);
        mic.setId(R.id.alpha_overlay_mic);
        mic.setOnClickListener(view -> {
            if (!chatClient.finishAmbientRecording()) openPill(PillAction.TALK);
        });
        addPillControl(pill, mic, true);
        pillMicButton = mic;

        TextView cancel = new TextView(hostContext);
        cancel.setId(R.id.alpha_overlay_cancel_control);
        cancel.setContentDescription("Cancel control");
        cancel.setText("Cancel");
        cancel.setTextColor(activePalette.danger());
        cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cancel.setTypeface(Typeface.DEFAULT_BOLD);
        cancel.setPadding(dp(10), dp(6), dp(10), dp(6));
        cancel.setBackground(roundedRect(activePalette.dangerTint(), activePalette.danger(), dp(1), dp(16)));
        cancel.setVisibility(View.GONE);
        cancel.setOnClickListener(view -> {
            if (controlActive) {
                if (stoppingControl) return;
                stoppingControl = true;
                controlStopOutcome = null;
                updatePillAppearance();
                chatClient.cancelControl();
                if (turnInFlight) {
                    finishScreenReview(false);
                    if (activeAssistantBubble != null && messagesList != null) messagesList.removeView(activeAssistantBubble);
                    finishAssistantInput();
                }
            } else {
                chatClient.stopActiveVoiceSession();
            }
        });
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cancelLp.setMarginStart(dp(8));
        pill.addView(cancel, cancelLp);
        pillCancelButton = cancel;
        return pill;
    }

    private ImageButton pillControl(Context context, String label, int icon) {
        ImageButton button = new ImageButton(context);
        button.setContentDescription(label);
        button.setImageResource(icon);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int inset = dp(PILL_CONTROL_DP / 4);
        button.setPadding(inset, inset, inset, inset);
        stylePillControl(button, activePalette.ink());
        return button;
    }

    private void stylePillControl(ImageButton button, int tint) {
        int ink = activePalette.ink();
        button.setImageTintList(ColorStateList.valueOf(tint));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf((ink & 0x00FFFFFF) | 0x20000000),
            null, roundedRect(Color.WHITE, Color.WHITE, 0, dp(PILL_CONTROL_DP / 2))));
    }

    private void addPillControl(LinearLayout pill, ImageButton button, boolean gap) {
        int size = dp(PILL_CONTROL_DP);
        LinearLayout.LayoutParams control = new LinearLayout.LayoutParams(size, size);
        if (gap) control.setMarginStart(dp(PILL_GAP_DP));
        pill.addView(button, control);
    }

    private FrameLayout buildSheetView(Context hostContext) {
        FrameLayout scrim = new FrameLayout(hostContext);
        scrim.setBackgroundColor(COLOR_SCRIM);
        scrim.setClickable(true);
        scrim.setOnClickListener(view -> collapseToPill());

        DisplayMetrics metrics = appContext.getResources().getDisplayMetrics();
        int maxSheetHeight = Math.round(metrics.heightPixels * 0.62f);

        LinearLayout card = new LinearLayout(hostContext);
        card.setId(R.id.alpha_floating_sheet);
        card.setContentDescription("Ask Alpha sheet");
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(topRoundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(24)));
        card.setPadding(dp(16), dp(12), dp(16), dp(16));
        card.setClickable(true);
        sheetCard = card;

        LinearLayout header = new LinearLayout(hostContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(10));

        ImageView mark = new ImageView(hostContext);
        mark.setImageResource(R.drawable.app_icon);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        markLp.setMarginEnd(dp(8));
        header.addView(mark, markLp);

        TextView title = new TextView(hostContext);
        title.setText("Ask Alpha");
        title.setTextColor(activePalette.ink());
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleLp);
        sheetTitleView = title;

        TextView seeChip = new TextView(hostContext);
        seeChip.setId(R.id.alpha_overlay_see_screen);
        seeChip.setContentDescription("See screen");
        seeChip.setText("See screen");
        seeChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        seeChip.setTypeface(Typeface.DEFAULT_BOLD);
        seeChip.setPadding(dp(10), dp(5), dp(10), dp(5));
        seeChip.setOnClickListener(view -> {
            if (coreAssistVisit == null && capturedScreen != null && !capturedScreen.canShare()) return;
            seeScreenEnabled = !seeScreenEnabled;
            if (!seeScreenEnabled) {
                if (capturedScreen != null) capturedScreen = capturedScreen.withoutContent();
                if (coreAssistVisit != null) coreAssistVisit.cancelCameraRetarget();
                finishScreenReview(false);
                clearLeasePrompt();
            }
            updateSeeScreenChip();
        });
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        chipLp.setMarginEnd(dp(8));
        header.addView(seeChip, chipLp);
        seeScreenChip = seeChip;

        TextView collapseBtn = new TextView(hostContext);
        collapseBtn.setContentDescription("Hide Ask Alpha");
        collapseBtn.setText("Hide");
        collapseBtn.setTextColor(activePalette.secondary());
        collapseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        collapseBtn.setPadding(dp(10), dp(6), dp(6), dp(6));
        collapseBtn.setOnClickListener(view -> collapseSheet());
        header.addView(collapseBtn);
        hideSheetControl = collapseBtn;
        sheetCollapseButton = collapseBtn;
        card.addView(header);

        LinearLayout lease = new LinearLayout(hostContext);
        lease.setOrientation(LinearLayout.HORIZONTAL);
        lease.setGravity(Gravity.CENTER_VERTICAL);
        lease.setPadding(dp(12), dp(8), dp(12), dp(8));
        lease.setBackground(roundedRect(activePalette.accentTint(), activePalette.border(), dp(1), dp(14)));
        lease.setVisibility(View.GONE);
        TextView leaseText = new TextView(hostContext);
        leaseText.setTextColor(activePalette.ink());
        leaseText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lease.addView(leaseText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView denyBtn = new TextView(hostContext);
        denyBtn.setText("Deny");
        denyBtn.setTextColor(activePalette.secondary());
        denyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        denyBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        denyBtn.setOnClickListener(view -> clearLeasePrompt());
        lease.addView(denyBtn);
        leaseDenyButton = denyBtn;
        TextView allowBtn = new TextView(hostContext);
        allowBtn.setText("Allow");
        allowBtn.setTextColor(activePalette.onAccent());
        allowBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        allowBtn.setTypeface(Typeface.DEFAULT_BOLD);
        allowBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        allowBtn.setBackground(roundedRect(activePalette.accent(), activePalette.accent(), 0, dp(12)));
        allowBtn.setOnClickListener(view -> {
            var consent = pendingLease;
            Object presentation = sheetPresentation;
            if (consent == null || approvingLease) return;
            if (!consent.sourceCurrent().getAsBoolean()) {
                clearLeasePrompt();
                return;
            }
            approvingLease = true;
            allowBtn.setEnabled(false);
            denyBtn.setEnabled(false);
            chatClient.approveControlLease(consent, () -> pendingLease == consent && currentLeaseSource(presentation, consent.source()));
        });
        lease.addView(allowBtn);
        leaseAllowButton = allowBtn;
        LinearLayout.LayoutParams leaseLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        leaseLp.bottomMargin = dp(8);
        card.addView(lease, leaseLp);
        leaseBar = lease;
        leasePromptText = leaseText;

        ScrollView scroll = new ScrollView(hostContext);
        scroll.setId(R.id.alpha_overlay_messages);
        scroll.setContentDescription("Ask Alpha messages");
        scroll.setFillViewport(true);
        LinearLayout list = new LinearLayout(hostContext);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(4), 0, dp(8));
        scroll.addView(list, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            Math.max(dp(160), maxSheetHeight - dp(156))
        );
        scrollLp.weight = 1f;
        card.addView(scroll, scrollLp);
        messagesScroll = scroll;
        messagesList = list;

        TextView voiceStatus = new TextView(hostContext);
        voiceStatus.setTextColor(activePalette.accent());
        voiceStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        voiceStatus.setPadding(dp(4), 0, dp(4), dp(6));
        voiceStatus.setVisibility(View.GONE);
        card.addView(voiceStatus);
        voiceStatusView = voiceStatus;

        LinearLayout composer = new LinearLayout(hostContext);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(10), dp(6), dp(6), dp(6));
        composer.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(24)));
        composerBar = composer;

        EditText input = new EditText(hostContext);
        input.setId(R.id.alpha_overlay_input);
        input.setContentDescription("Message Alpha");
        input.setHint("Message Alpha");
        input.setHintTextColor(activePalette.secondary());
        input.setTextColor(activePalette.ink());
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setMaxLines(3);
        input.setPadding(dp(6), dp(6), dp(6), dp(6));
        input.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitCurrentInput(false);
                return true;
            }
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) return true;
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    submitCurrentInput(false);
                    return true;
                }
            }
            return false;
        });
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { composerRevision++; }
            @Override public void afterTextChanged(Editable text) {}
        });
        composer.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inputField = input;

        ImageButton mic = new ImageButton(hostContext);
        mic.setContentDescription(VOICE_DICTATION);
        mic.setImageResource(R.drawable.alpha_widget_mic);
        mic.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        mic.setBackgroundColor(Color.TRANSPARENT);
        mic.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        mic.setPadding(dp(6), dp(6), dp(6), dp(6));
        mic.setOnClickListener(view -> toggleCurrentVoice());
        composer.addView(mic, new LinearLayout.LayoutParams(dp(36), dp(36)));
        sheetMicButton = mic;

        TextView send = new TextView(hostContext);
        send.setId(R.id.alpha_overlay_send);
        send.setContentDescription("Send");
        send.setText("Send");
        send.setTextColor(activePalette.onAccent());
        send.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        send.setGravity(Gravity.CENTER);
        send.setPadding(dp(14), dp(8), dp(14), dp(8));
        send.setBackground(roundedRect(activePalette.accent(), activePalette.accent(), 0, dp(18)));
        send.setOnClickListener(view -> submitCurrentInput(false));
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        sendLp.setMarginStart(dp(6));
        composer.addView(send, sendLp);
        sendButton = send;

        card.addView(composer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        );
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void expandSheet(String initialQuery, PillAction action, AlphaOverlayChatClient.ScreenSnapshot openingScreen) {
        if (rootView == null) return;
        refreshThemePalette();
        capturedScreen = seeScreenEnabled && openingScreen != null && openingScreen.prepared != null
            ? openingScreen : chatClient.captureUnderlyingScreen(seeScreenEnabled);
        setMode(Mode.SHEET, action == PillAction.TYPE);
        updateSeeScreenChip();
        chatClient.onSheetVisible();
        chatClient.refreshControlState();
        if (initialQuery != null && !initialQuery.isBlank() && inputField != null) {
            inputField.setText(initialQuery);
            inputField.setSelection(initialQuery.length());
        }
        if (action == PillAction.TYPE && inputField != null) {
            inputField.requestFocus();
            showSoftKeyboard(inputField);
        } else if (sheetCard != null) {
            sheetCard.setFocusableInTouchMode(true);
            sheetCard.requestFocus();
        }
        if (action == PillAction.TALK) toggleCurrentVoice();
    }

    private void toggleCurrentVoice() {
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (!currentComposer(visit)) return;
        EditText composer = visit.field();
        var window = composer.getWindowToken();
        long revision = composerRevision;
        chatClient.toggleVoiceInput(transcript -> {
            if (!currentComposer(visit) || composer.getWindowToken() != window
                || composerRevision != revision || composer.length() != 0) return;
            composer.setText(transcript);
            composer.setSelection(composer.length());
            submitCurrentInput(true);
        });
    }

    private void submitCurrentInput(boolean speakReply) {
        if (inputField == null || turnInFlight) return;
        String request = inputField.getText() == null ? "" : inputField.getText().toString();
        String text = request.trim();
        if (text.isEmpty()) return;
        if (("Press " + VOICE_DICTATION).equalsIgnoreCase(text)) {
            if (!speakReply) pressVoiceDictation(request);
            return;
        }
        if (!speakReply) {
            chatClient.retireVoiceCapture();
            if (handleLocalComposerFill(request)) return;
        }
        if (handleLocalSheetRequest(text, !speakReply)) return;
        if (handleLocalAssistantRequest(request, speakReply)) return;
        clearLeasePrompt();
        turnInFlight = true;
        inputField.setText("");
        appendMessageBubble(true, text);
        activeAssistantBubble = appendMessageBubble(false, "Thinking...");
        if (sendButton != null) {
            sendButton.setEnabled(false);
            sendButton.setAlpha(0.55f);
        }
        scrollToLatestMessage();
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        AlphaOverlayChatClient.NotesReader notes = visit == null ? null : (current, reply) ->
            mainHandler.post(() -> {
                if (!current.getAsBoolean() || coreAssistVisit != visit || mode != Mode.SHEET
                    || !seeScreenEnabled || rootView == null || !rootView.isShown()) {
                    reply.accept(null);
                    return;
                }
                visit.describe(description -> reply.accept(description == null ? null
                    : new AlphaNativeScreen.Description(description.metadata(), description.summary(),
                        () -> current.getAsBoolean() && seeScreenEnabled && coreAssistVisit == visit && description.current().getAsBoolean())));
            });
        AlphaOverlayChatClient.CoreScreenAccess core = visit == null ? null
            : new AlphaOverlayChatClient.CoreScreenAccess(() -> seeScreenEnabled && coreAssistVisit == visit,
                visit::hasAdmittedOwnedApp, visit::hasUnsupportedAospHome, visit::run,
                () -> yieldScreenFocus(visit));
        var leaseSource = capturedScreen;
        Object leasePresentation = sheetPresentation;
        chatClient.sendPrompt(text, leaseSource, seeScreenEnabled, speakReply, notes, core,
            () -> currentLeaseSource(leasePresentation, leaseSource),
            () -> revealExternalScreen(leasePresentation, leaseSource));
    }

    private boolean handleLocalAssistantRequest(String request, boolean speakReply) {
        var command = AlphaNativeScreen.AssistantCommand.parse(request);
        if (command == null) return false;
        var assist = coreAssistVisit;
        boolean localAssistant = assist != null && assist.localAssistant();
        boolean fill = command instanceof AlphaNativeScreen.AssistantFill;
        if (!fill && !localAssistant) return false;
        var visit = new ComposerVisit(sheetPresentation, assist, sheetCard, inputField);
        if (!currentComposer(visit)) return true;
        visit.field().setText("");
        if (!fill) appendMessageBubble(true, request.trim());
        if (!seeScreenEnabled) {
            showLocalAssistantReply("Turn on See screen to use the app’s controls.", speakReply);
        } else if (!localAssistant) {
            showLocalAssistantReply("Open the Assistant app and ask from there to fill its draft.", speakReply);
        } else if (command instanceof AlphaNativeScreen.AssistantFill draft && !draft.valid()) {
            showLocalAssistantReply("Enter a draft between 1 and 4,000 characters.", speakReply);
        } else {
            long revision = composerRevision;
            assist.localAssistantControl(command,
                () -> currentComposer(visit) && seeScreenEnabled && revision == composerRevision,
                text -> showLocalAssistantReply(text, speakReply));
        }
        return true;
    }

    private void showLocalAssistantReply(String text, boolean speakReply) {
        appendMessageBubble(false, text);
        scrollToLatestMessage();
        if (speakReply) chatClient.speakText(text);
    }

    private boolean handleLocalComposerFill(String request) {
        int separator = LOCAL_COMPOSER_FILL.length();
        if (!request.regionMatches(true, 0, LOCAL_COMPOSER_FILL, 0, separator)) return false;
        if (request.length() == separator) return true;
        if (request.charAt(separator) != ' ') return false;
        String literal = request.substring(separator + 1);
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        EditText composer = visit.field();
        if (literal.isBlank() || !seeScreenEnabled || !currentComposer(visit) || !TextUtils.equals(composer.getText(), request)) return true;
        var window = composer.getWindowToken();
        composer.setText(literal);
        if (!seeScreenEnabled || !currentComposer(visit) || composer.getWindowToken() != window) return true;
        if (!TextUtils.equals(composer.getText(), literal)) {
            composer.setText(request);
            composer.setSelection(composer.length());
            return true;
        }
        composer.setSelection(composer.length());
        appendMessageBubble(false, "Filled Message Alpha.");
        scrollToLatestMessage();
        return true;
    }

    private boolean currentComposer(ComposerVisit visit) {
        var composer = visit.field();
        var sheet = visit.sheet();
        var assist = visit.assist();
        return mode == Mode.SHEET && !turnInFlight && pendingScreenReview == null && screenFocusYield == null
            && pendingLease == null && !keyguardHidden && !sensitiveHidden && !isDeviceLocked()
            && visit.presentation() != null && visit.presentation() == sheetPresentation
            && assist == coreAssistVisit && (assist == null || assist.open()) && sheet == sheetCard && composer == inputField
            && shownOnSheet(sheet) && shownOnSheet(composer) && composer.isEnabled()
            && sheet.getWindowToken() != null && sheet.getWindowToken() == composer.getWindowToken();
    }

    private boolean currentComposerControl(ComposerVisit visit, View control) {
        return currentComposer(visit) && shownOnSheet(control) && control.isEnabled()
            && control.getWindowToken() == visit.field().getWindowToken();
    }

    private void pressVoiceDictation(String command) {
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        ImageButton mic = sheetMicButton;
        if (!currentComposerControl(visit, mic) || !TextUtils.equals(visit.field().getText(), command)) return;
        EditText composer = visit.field();
        composer.setText("");
        if (mic != sheetMicButton || !currentComposerControl(visit, mic) || composer.length() != 0) return;
        if (!mic.performClick() && currentComposer(visit) && composer.length() == 0) {
            composer.setText(command);
            composer.setSelection(composer.length());
        }
    }

    private boolean handleLocalSheetRequest(String request, boolean typed) {
        boolean hide = "Hide Ask Alpha".equalsIgnoreCase(request) || "Press Hide Ask Alpha".equalsIgnoreCase(request);
        boolean read = "What controls are on the Ask Alpha sheet?".equalsIgnoreCase(request)
            || "What controls are on the Ask Alpha sheet".equalsIgnoreCase(request);
        boolean pressSharing = "Press See screen".equalsIgnoreCase(request);
        if (!hide && !read && !pressSharing) return false;
        if (mode != Mode.SHEET || pendingScreenReview != null || screenFocusYield != null || keyguardHidden
            || sensitiveHidden || isDeviceLocked() || !shownOnSheet(inputField)) return true;
        if (hide) {
            if (shownOnSheet(hideSheetControl) && hideSheetControl.isEnabled()) {
                inputField.setText("");
                hideSheetControl.performClick();
            }
            return true;
        }
        if (pressSharing) {
            if (!typed) return true;
            var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
            TextView chip = seeScreenChip;
            if (!currentComposerControl(visit, chip)) return true;
            boolean shared = seeScreenEnabled;
            chip.performClick();
            if (!currentComposer(visit) || chip != seeScreenChip || shared == seeScreenEnabled) return true;
            visit.field().setText("");
            appendMessageBubble(false, seeScreenEnabled ? "See screen is on." : "See screen is off.");
            scrollToLatestMessage();
            return true;
        }
        var controls = new StringJoiner(", ", "The Ask Alpha sheet shows ", ".");
        if (shownOnSheet(seeScreenChip)) {
            controls.add("Screen hidden".contentEquals(seeScreenChip.getText()) ? "Screen hidden"
                : seeScreenEnabled ? "See screen (on)" : "See screen (off)");
        }
        if (shownOnSheet(hideSheetControl)) controls.add("Hide Ask Alpha");
        controls.add("Message Alpha");
        if (shownOnSheet(sheetMicButton)) controls.add(VOICE_DICTATION);
        if (shownOnSheet(sendButton)) controls.add("Send");
        inputField.setText("");
        appendMessageBubble(true, request);
        appendMessageBubble(false, controls.toString());
        scrollToLatestMessage();
        return true;
    }

    private static boolean shownOnSheet(View control) {
        return control != null && control.isAttachedToWindow() && control.isShown();
    }

    private TextView appendMessageBubble(boolean user, String text) {
        if (messagesList == null) return null;
        TextView bubble = new TextView(messagesList.getContext());
        bubble.setText(text);
        bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        bubble.setTextColor(user ? activePalette.onAccent() : activePalette.ink());
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        bubble.setBackground(roundedRect(
            user ? activePalette.accent() : activePalette.subtle(),
            user ? activePalette.accent() : activePalette.border(),
            user ? 0 : dp(1),
            dp(16)
        ));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.gravity = user ? Gravity.END : Gravity.START;
        lp.bottomMargin = dp(8);
        if (user) lp.leftMargin = dp(40);
        else lp.rightMargin = dp(40);
        messagesList.addView(bubble, lp);
        return bubble;
    }

    private void scrollToLatestMessage() {
        if (messagesScroll == null) return;
        messagesScroll.post(() -> messagesScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void setMode(Mode next) {
        setMode(next, false);
    }

    private void setMode(Mode next, boolean showKeyboard) {
        clearLeasePrompt();
        pendingTransientSurface = false;
        if (mode == Mode.SHEET && next != Mode.SHEET) {
            capturedScreen = null;
            endAssist();
        }
        mode = next;
        sheetPresentation = next == Mode.SHEET ? new Object() : null;
        if (pillContainer != null) {
            pillContainer.setVisibility(next == Mode.SHEET ? View.GONE : View.VISIBLE);
        }
        if (sheetScrim != null) {
            sheetScrim.setVisibility(next == Mode.SHEET ? View.VISIBLE : View.GONE);
        }
        if (next == Mode.SHEET) {
            registerBackCallback();
        } else {
            unregisterBackCallback();
        }
        updateWindowParamsForCurrentMode(showKeyboard);
        updatePillAppearance();
        applyVisibilityState();
    }

    private void updatePillAppearance() {
        if (pillLabel == null || pillActiveDot == null || pillCancelButton == null || pillTypeButton == null || pillMicButton == null) return;
        boolean showingVoice = !controlActive && (voiceListening || voiceSpeaking || mode == Mode.VOICE_ACTIVE);
        int progressVisibility = controlActive || showingVoice ? View.VISIBLE : View.GONE;
        pillLabel.setVisibility(progressVisibility);
        pillActiveDot.setVisibility(progressVisibility);
        pillCancelButton.setVisibility(progressVisibility);
        pillCancelButton.setEnabled(!controlActive || !stoppingControl);
        pillCancelButton.setText(showingVoice ? "Stop" : "Cancel");
        pillCancelButton.setContentDescription(showingVoice ? "Stop voice session" : "Cancel control");
        pillTypeButton.setVisibility(progressVisibility == View.GONE ? View.VISIBLE : View.GONE);
        pillMicButton.setVisibility(!controlActive && (!showingVoice || voiceListening) ? View.VISIBLE : View.GONE);
        pillMicButton.setContentDescription(showingVoice && voiceListening ? "Finish recording" : "Talk");
        if (controlActive) {
            String target = controlAppLabel.isEmpty() ? "app" : controlAppLabel;
            String progress = controlMaxOps > 0 ? " (" + controlUsedOps + "/" + controlMaxOps + ")" : "";
            if (stoppingControl) {
                pillLabel.setText("Stopping Phone Use…");
            } else if (controlStopOutcome == AlphaOverlayChatClient.ControlStopOutcome.REFUSED) {
                pillLabel.setText("Couldn’t stop Phone Use.");
            } else if (controlStopOutcome == AlphaOverlayChatClient.ControlStopOutcome.UNKNOWN) {
                pillLabel.setText("Couldn’t confirm Phone Use stopped.");
            } else {
                pillLabel.setText("Acting in " + target + progress);
            }
        } else if (showingVoice) {
            pillLabel.setText(voiceListening ? "Listening..." : voiceSpeaking ? "Speaking..." : "Transcribing...");
        }
    }

    private void updateSeeScreenChip() {
        if (seeScreenChip == null) return;
        if (coreAssistVisit == null && capturedScreen != null && !capturedScreen.canShare()) {
            seeScreenChip.setText("Screen hidden");
            seeScreenChip.setTextColor(activePalette.secondary());
            seeScreenChip.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));
            return;
        }
        String label = capturedScreen != null && !capturedScreen.appLabel.isEmpty()
            ? "See " + capturedScreen.appLabel
            : "See screen";
        seeScreenChip.setText(seeScreenEnabled ? label : "Screen off");
        seeScreenChip.setTextColor(seeScreenEnabled ? activePalette.accent() : activePalette.secondary());
        seeScreenChip.setBackground(roundedRect(
            seeScreenEnabled ? activePalette.accentTint() : activePalette.subtle(),
            seeScreenEnabled ? activePalette.accent() : activePalette.border(),
            dp(1),
            dp(14)
        ));
    }

    private boolean restsBehindAppBar(Mode candidate) {
        return candidate == Mode.PILL && !controlActive && !isVoiceSessionActive()
            && AlphaContextRegistryService.hasForegroundAppBarOwner();
    }

    private boolean hidesAmbientPill(Mode candidate) {
        return restsBehindAppBar(candidate) || shouldHideAmbientPill(
            isOverlayWindowReady() && !keyguardHidden, sensitiveHidden, controlActive, isVoiceSessionActive(), candidate
        );
    }

    private boolean isWindowHiddenPassThrough() {
        return keyguardHidden || sensitiveHidden || dodging || restsBehindAppBar(mode);
    }

    void applyVisibilityState() {
        applyVisibilityState(true);
    }

    private void applyVisibilityState(boolean showKeyboard) {
        if (rootView == null) return;
        keyguardHidden = isDeviceLocked();
        if (keyguardHidden || sensitiveHidden) clearLeasePrompt();
        if (keyguardHidden) {
            stopVoiceForProtectedOrLockedState();
            if (mode == Mode.SHEET) {
                collapseSheet();
                if (rootView == null) return;
            } else {
                endAssist();
            }
            scheduleKeyguardPoll();
        } else if (keyguardPollTask != null) {
            mainHandler.removeCallbacks(keyguardPollTask);
            keyguardPollTask = null;
        }
        if (hidesAmbientPill(mode) && mode != Mode.SHEET && !pendingTransientSurface && pendingExpand == null) {
            detachWindow();
            return;
        }
        boolean hidden = isWindowHiddenPassThrough() || externalScreenReveal != null;
        int targetVisibility = hidden ? View.INVISIBLE : View.VISIBLE;
        updateWindowParamsForCurrentMode(showKeyboard);
        if (rootView != null && rootView.getVisibility() != targetVisibility) {
            rootView.setVisibility(targetVisibility);
        }
    }

    private void refreshThemePalette() {
        OverlayPalette next = readCurrentPalette();
        if (next.equals(activePalette)) return;
        activePalette = next;
        applyThemePalette();
    }

    private void applyThemePalette() {
        OverlayPalette palette = activePalette;
        if (pillContainer != null) {
            pillContainer.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(PILL_RADIUS_DP)));
        }
        if (pillActiveDot != null) {
            pillActiveDot.setBackground(roundedRect(palette.accent(), palette.accent(), 0, dp(4)));
        }
        if (pillLabel != null) {
            pillLabel.setTextColor(palette.ink());
        }
        int micTint = voiceListening ? palette.danger() : palette.accent();
        if (pillTypeButton != null) {
            stylePillControl(pillTypeButton, palette.ink());
        }
        if (pillMicButton != null) {
            stylePillControl(pillMicButton, voiceListening ? palette.danger() : palette.ink());
        }
        if (pillCancelButton != null) {
            pillCancelButton.setTextColor(palette.danger());
            pillCancelButton.setBackground(roundedRect(palette.dangerTint(), palette.danger(), dp(1), dp(16)));
        }
        if (sheetCard != null) {
            sheetCard.setBackground(topRoundedRect(palette.surface(), palette.border(), dp(1), dp(24)));
        }
        if (sheetTitleView != null) {
            sheetTitleView.setTextColor(palette.ink());
        }
        if (sheetCollapseButton != null) {
            sheetCollapseButton.setTextColor(palette.secondary());
        }
        if (leaseBar != null) {
            leaseBar.setBackground(roundedRect(palette.accentTint(), palette.border(), dp(1), dp(14)));
        }
        if (leasePromptText != null) {
            leasePromptText.setTextColor(palette.ink());
        }
        if (leaseDenyButton != null) {
            leaseDenyButton.setTextColor(palette.secondary());
        }
        if (leaseAllowButton != null) {
            leaseAllowButton.setTextColor(palette.onAccent());
            leaseAllowButton.setBackground(roundedRect(palette.accent(), palette.accent(), 0, dp(12)));
        }
        if (voiceStatusView != null) {
            voiceStatusView.setTextColor(palette.accent());
        }
        if (composerBar != null) {
            composerBar.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(24)));
        }
        if (inputField != null) {
            inputField.setHintTextColor(palette.secondary());
            inputField.setTextColor(palette.ink());
        }
        if (sheetMicButton != null) {
            sheetMicButton.setImageTintList(ColorStateList.valueOf(micTint));
        }
        if (sendButton != null) {
            sendButton.setTextColor(palette.onAccent());
            sendButton.setBackground(roundedRect(palette.accent(), palette.accent(), 0, dp(18)));
        }
        updateSeeScreenChip();
    }

    private OverlayPalette readCurrentPalette() {
        String rawThemeId = queryActiveThemeModeId();
        int uiMode = appContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean systemNight = uiMode == Configuration.UI_MODE_NIGHT_YES;
        return resolvePalette(rawThemeId, systemNight);
    }

    private String queryActiveThemeModeId() {
        if (!AlphaIpcContract.hasCoreSignature(appContext, NATIVE_SETTINGS_PACKAGE)) return null;
        try (Cursor cursor = appContext.getContentResolver().query(
            ACTIVE_THEME_URI,
            new String[] { COLUMN_THEME_MODE },
            null,
            null,
            null
        )) {
            if (cursor == null || !cursor.moveToFirst()) return null;
            int col = cursor.getColumnIndex(COLUMN_THEME_MODE);
            return cursor.getString(col >= 0 ? col : 0);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private void refreshHomeWidgets() {
        try {
            AlphaDayWidgetProvider.refreshAll(appContext);
            AlphaSearchWidgetProvider.refreshAll(appContext);
        } catch (RuntimeException ignored) {
        }
    }

    private void registerThemeObserver() {
        if (themeObserverRegistered) return;
        if (!AlphaIpcContract.hasCoreSignature(appContext, NATIVE_SETTINGS_PACKAGE)) return;
        try {
            appContext.getContentResolver().registerContentObserver(ACTIVE_THEME_URI, false, themeObserver);
            themeObserverRegistered = true;
        } catch (RuntimeException ignored) {
        }
    }

    private void scheduleKeyguardPoll() {
        if (keyguardPollTask != null) return;
        keyguardPollTask = () -> {
            keyguardPollTask = null;
            applyVisibilityState();
        };
        mainHandler.postDelayed(keyguardPollTask, KEYGUARD_POLL_MS);
    }

    private int measureNavBottomInset(WindowManager wm) {
        int fallback = dp(FALLBACK_NAV_BAR_HEIGHT_DP);
        if (wm == null || Build.VERSION.SDK_INT < 30) return fallback;
        try {
            int bottom = wm.getCurrentWindowMetrics()
                .getWindowInsets()
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
                .bottom;
            return Math.max(bottom, fallback);
        } catch (RuntimeException unavailable) {
            return fallback;
        }
    }

    private WindowManager.LayoutParams createPillLayoutParams(int windowType) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.y = navBottomInsetPx + dp(PILL_MARGIN_ABOVE_NAV_DP);
        if (Build.VERSION.SDK_INT >= 30) {
            params.setFitInsetsTypes(0);
        }
        params.setTitle("AskAlphaOverlay");
        return params;
    }

    private Runnable revealExternalScreen(Object presentation, AlphaOverlayChatClient.ScreenSnapshot source) {
        var requested = new CompletableFuture<Runnable>();
        mainHandler.post(() -> {
            if (requested.isDone()) return;
            if (!currentLeaseSource(presentation, source) || mode != Mode.SHEET || rootView == null
                || activeWindowManager == null || layoutParams == null || externalScreenReveal != null || screenFocusYield != null) {
                requested.complete(null);
                return;
            }
            var permit = new Object();
            externalScreenReveal = permit;
            hideSoftKeyboard();
            applyVisibilityState(false);
            Runnable restore = () -> mainHandler.post(() -> {
                if (externalScreenReveal != permit) return;
                externalScreenReveal = null;
                applyVisibilityState(false);
            });
            if (!requested.complete(restore)) restore.run();
        });
        try {
            return requested.get(1, TimeUnit.SECONDS);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException unavailable) {
        }
        requested.thenAccept(restore -> { if (restore != null) restore.run(); });
        requested.cancel(false);
        return null;
    }

    private Runnable yieldScreenFocus(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        if (mode != Mode.SHEET || visit != coreAssistVisit || !seeScreenEnabled || rootView == null
            || layoutParams == null || activeWindowManager == null || screenFocusYield != null) return null;
        var window = rootView;
        var permit = new Object();
        screenFocusYield = permit;
        updateWindowParamsForCurrentMode(false);
        return () -> {
            if (screenFocusYield != permit) return;
            screenFocusYield = null;
            if (mode == Mode.SHEET && rootView == window) updateWindowParamsForCurrentMode(false);
        };
    }

    private void updateWindowParamsForCurrentMode() {
        updateWindowParamsForCurrentMode(true);
    }

    private void updateWindowParamsForCurrentMode(boolean showKeyboard) {
        if (activeWindowManager == null || rootView == null || layoutParams == null) return;
        int width;
        int height;
        int gravity;
        int y;
        int flags;
        int softInputMode;
        if (externalScreenReveal != null) {
            width = 1;
            height = 1;
            gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            y = 0;
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        } else if (mode == Mode.SHEET) {
            width = ViewGroup.LayoutParams.MATCH_PARENT;
            height = ViewGroup.LayoutParams.MATCH_PARENT;
            gravity = Gravity.FILL;
            y = 0;
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            if (screenFocusYield != null) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (screenFocusYield != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    : showKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        } else {
            width = ViewGroup.LayoutParams.WRAP_CONTENT;
            height = ViewGroup.LayoutParams.WRAP_CONTENT;
            gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            y = navBottomInsetPx + dp(PILL_MARGIN_ABOVE_NAV_DP);
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
        }
        if (isWindowHiddenPassThrough()) {
            flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        }
        boolean changed = layoutParams.width != width
            || layoutParams.height != height
            || layoutParams.gravity != gravity
            || layoutParams.y != y
            || layoutParams.flags != flags
            || layoutParams.softInputMode != softInputMode;
        if (!changed) return;
        layoutParams.width = width;
        layoutParams.height = height;
        layoutParams.gravity = gravity;
        layoutParams.y = y;
        layoutParams.flags = flags;
        layoutParams.softInputMode = softInputMode;
        if (Build.VERSION.SDK_INT >= 30) {
            layoutParams.setFitInsetsTypes(0);
        }
        try {
            activeWindowManager.updateViewLayout(rootView, layoutParams);
        } catch (RuntimeException ignored) {
        }
    }

    private void registerBackCallback() {
        if (Build.VERSION.SDK_INT < 33 || rootView == null || backInvokedCallback != null) return;
        OnBackInvokedDispatcher dispatcher = rootView.findOnBackInvokedDispatcher();
        if (dispatcher == null) return;
        OnBackInvokedCallback callback = this::collapseToPill;
        backInvokedCallback = callback;
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
    }

    private void unregisterBackCallback() {
        if (Build.VERSION.SDK_INT < 33 || backInvokedCallback == null) return;
        OnBackInvokedCallback callback = backInvokedCallback;
        backInvokedCallback = null;
        if (rootView != null) {
            OnBackInvokedDispatcher dispatcher = rootView.findOnBackInvokedDispatcher();
            if (dispatcher != null) {
                dispatcher.unregisterOnBackInvokedCallback(callback);
            }
        }
    }

    private void showSoftKeyboard(View target) {
        InputMethodManager imm = appContext.getSystemService(InputMethodManager.class);
        if (imm != null) {
            target.post(() -> imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT));
        }
    }

    private void hideSoftKeyboard() {
        if (inputField == null || inputField.getWindowToken() == null) return;
        InputMethodManager imm = appContext.getSystemService(InputMethodManager.class);
        if (imm != null) {
            imm.hideSoftInputFromWindow(inputField.getWindowToken(), 0);
        }
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            appContext.registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            screenReceiverRegistered = true;
        } catch (RuntimeException ignored) {
        }
    }

    private boolean isDeviceLocked() {
        KeyguardManager keyguard = appContext.getSystemService(KeyguardManager.class);
        return keyguard != null && (keyguard.isKeyguardLocked() || keyguard.isDeviceLocked());
    }

    private int dp(int value) {
        float density = appContext.getResources().getDisplayMetrics().density;
        return Math.round(value * (Float.isFinite(density) && density > 0f ? density : 1f));
    }

    private static GradientDrawable roundedRect(int fillColor, int strokeColor, int strokeWidthPx, int radiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadius(radiusPx);
        if (strokeWidthPx > 0) bg.setStroke(strokeWidthPx, strokeColor);
        return bg;
    }

    private static GradientDrawable topRoundedRect(int fillColor, int strokeColor, int strokeWidthPx, int radiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadii(new float[] { radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f });
        if (strokeWidthPx > 0) bg.setStroke(strokeWidthPx, strokeColor);
        return bg;
    }
}
