package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.widget.AlphaWidgetTheme;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaUiControlExecutor;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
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
import android.graphics.Outline;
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
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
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
import java.util.function.Consumer;

/**
 * Pure native always-floating OG Alpha dock bar and assistant sheet controller for Alpha NEXT.
 * Attaches via {@code TYPE_APPLICATION_OVERLAY} via {@link AlphaFloatingOverlayService} with
 * {@code TYPE_ACCESSIBILITY_OVERLAY} fallback when {@link AlphaAccessibilityService} is connected.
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
    private static final int COLOR_SCRIM_DARK = 0x80000000;
    private static final int COLOR_SCRIM_LIGHT = 0x26000000;
    private static final int PILL_SHADOW_INSET_H_DP = 10;
    private static final int PILL_SHADOW_INSET_TOP_DP = 8;
    private static final int PILL_SHADOW_INSET_BOTTOM_DP = 10;
    private static final int FALLBACK_NAV_BAR_HEIGHT_DP = 24;
    private static final int FALLBACK_STATUS_BAR_HEIGHT_DP = 32;
    private static final int WIDE_DOCK_MIN_WIDTH_DP = 296;
    private static final int WIDE_DOCK_MAX_WIDTH_DP = 388;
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
        int sheetSurface,
        int subtle,
        int accent,
        int alphaBlue,
        int onAlphaBlue,
        int accentTint,
        int onAccent,
        int ink,
        int secondary,
        int border,
        int danger,
        int dangerTint,
        int voicePaused,
        int voiceProcessing,
        int voiceSpeaking
    ) {}

    private static final OverlayPalette LIGHT_PALETTE = new OverlayPalette(
        false,
        0xFFFFFFFF,
        0xFFFFFFFF,
        0xFFF3F3F3,
        0xFF0000FF,
        0xFF0000FF,
        0xFFFFFFFF,
        0xFFEEF0FF,
        0xFFFFFFFF,
        0xFF000000,
        0xFF666666,
        0xFFE3E3E3,
        0xFFC5221F,
        0xFFFEF2F2,
        0xFF3B3BAE,
        0xFF0000B8,
        0xFF0719FF
    );

    private static final OverlayPalette DARK_PALETTE = new OverlayPalette(
        true,
        0xFF111114,
        0xFF0B0B0B,
        0xFF151515,
        0xFF8A93FF,
        0xFF0000FF,
        0xFFFFFFFF,
        0xFF171929,
        0xFF000000,
        0xFFFFFFFF,
        0xFF8F8F8F,
        0xFF262626,
        0xFFFF6B60,
        0xFF2B1414,
        0xFF4F4FC1,
        0xFF4747FF,
        0xFF0719FF
    );

    private static final OverlayPalette TOKYO_NIGHT_PALETTE = new OverlayPalette(
        true,
        0xFF1C2131,
        0xFF161925,
        0xFF242B3E,
        0xFF7AA2F7,
        0xFF0000FF,
        0xFFFFFFFF,
        0xFF24304D,
        0xFF10141F,
        0xFFE6ECFF,
        0xFF9AA5CE,
        0xFF333C57,
        0xFFF7768E,
        0xFF3B1E28,
        0xFF5D69B8,
        0xFF6482FF,
        0xFF0719FF
    );

    private static final OverlayPalette GRUVBOX_PALETTE = new OverlayPalette(
        true,
        0xFF2D2925,
        0xFF23201C,
        0xFF3B3631,
        0xFFF1BA44,
        0xFF0000FF,
        0xFFFFFFFF,
        0xFF3A3222,
        0xFF1B1814,
        0xFFEADBBE,
        0xFFBAAE9C,
        0xFF504942,
        0xFFFF7262,
        0xFF3D221E,
        0xFF7A6D53,
        0xFFD49D3A,
        0xFF0719FF
    );

    private static final OverlayPalette CATPPUCCIN_PALETTE = new OverlayPalette(
        true,
        0xFF262735,
        0xFF1C1D29,
        0xFF313343,
        0xFFCCA6FC,
        0xFF0000FF,
        0xFFFFFFFF,
        0xFF2D2842,
        0xFF12131D,
        0xFFCED7F0,
        0xFFAAAFC2,
        0xFF46495B,
        0xFFF68199,
        0xFF3B202A,
        0xFF6E629C,
        0xFF9C7BF5,
        0xFF0719FF
    );

    private static final OverlayPalette EVERFOREST_PALETTE = new OverlayPalette(
        true,
        0xFF232F31,
        0xFF1B2527,
        0xFF2E3C3E,
        0xFFA7C788,
        0xFF0000FF,
        0xFFFFFFFF,
        0xFF263830,
        0xFF101A1D,
        0xFFD9D1BA,
        0xFFADB2A2,
        0xFF425252,
        0xFFED878B,
        0xFF3A2225,
        0xFF5C7564,
        0xFF7CA870,
        0xFF0719FF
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

    private static final Set<String> SETUP_WIZARD_PACKAGES = Set.of(
        "com.google.android.setupwizard",
        "com.android.setupwizard",
        "com.android.provision",
        "com.google.android.apps.restore",
        "com.android.managedprovisioning",
        "com.google.android.onetimeinitializer"
    );

    private static final Set<String> NATIVE_ALPHA_APPS = Set.of(
        "ai.alphacompute.os.settings",
        "ai.alphacompute.native.phone",
        "ai.alphacompute.native.messages",
        "ai.alphacompute.native.notes",
        "ai.alphacompute.native.contacts",
        "ai.alphacompute.native.calendar",
        "ai.alphacompute.native.clock",
        "ai.alphacompute.native.reminders",
        "ai.alphacompute.native.inbox",
        "ai.alphacompute.native.workflows",
        "ai.alphacompute.native.telegram",
        "ai.alphacompute.native.slack",
        "ai.alphacompute.native.signal",
        "ai.alphacompute.native.photos",
        "ai.alphacompute.native.files",
        "ai.alphacompute.native.browser",
        "ai.alphacompute.native.wallet"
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
        if ("ai.alphacompute.native.camera".equals(pkg)
            || "ai.alphacompute.camera".equals(pkg)
            || pkg.contains(".camera")
            || act.contains("camera")) {
            return AppMode.CAMERA;
        }
        if ("ai.alphacompute.native.maps".equals(pkg)
            || "ai.alphacompute.maps".equals(pkg)
            || pkg.contains(".maps")
            || act.contains("navigation")) {
            return AppMode.NAVIGATION;
        }
        if (NATIVE_ALPHA_APPS.contains(pkg)) return AppMode.NATIVE_APP;
        return AppMode.STANDARD;
    }

    static boolean isPermissionController(String packageName) {
        return packageName != null && PERMISSION_CONTROLLERS.contains(packageName);
    }

    static boolean isOnboardingOrSetupSurface(String packageName, String activityName) {
        String pkg = packageName == null ? "" : packageName.trim().toLowerCase(Locale.ROOT);
        String act = activityName == null ? "" : activityName.trim().toLowerCase(Locale.ROOT);
        if (!pkg.isEmpty()) {
            if (SETUP_WIZARD_PACKAGES.contains(pkg) || pkg.contains(".setupwizard")) {
                return true;
            }
        }
        if (!act.isEmpty()) {
            if (act.endsWith("alphawelcomeactivity")
                || act.contains("setupwizard")
                || act.contains("oobeactivity")
                || act.contains("welcomeoobe")) {
                return true;
            }
        }
        return false;
    }

    static OverlayPalette resolvePalette(String rawThemeId, boolean systemNightMode) {
        String normalized = rawThemeId == null ? "" : rawThemeId.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "tokyo-night" -> TOKYO_NIGHT_PALETTE;
            case "gruvbox" -> GRUVBOX_PALETTE;
            case "catppuccin" -> CATPPUCCIN_PALETTE;
            case "everforest" -> EVERFOREST_PALETTE;
            case "ink-dark" -> DARK_PALETTE;
            case "crisp-light" -> LIGHT_PALETTE;
            default -> systemNightMode ? DARK_PALETTE : LIGHT_PALETTE;
        };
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

    record AssistEntry(String token, AssistSource source, PillAction action, long expires) {}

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
        AlphaVoiceInteractionSession.CoreAssistVisit visit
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

    private FrameLayout pillRingFrame;
    private LinearLayout pillContainer;
    private FrameLayout pillMarkBadge;
    private ImageView pillMarkIcon;
    private View pillActiveDot;
    private AlphaDockWaveformView pillWaveform;
    private AlphaShimmerLabelView pillLabel;
    private ImageButton pillKeyboardButton;
    private ImageButton pillMuteButton;
    private ImageButton pillPauseButton;
    private ImageButton pillMicButton;
    private View pillCancelButton;
    private TextView pillCancelText;
    private ImageView pillCancelIcon;
    private ObjectAnimator breathingRingAnimator;

    private FrameLayout sheetScrim;
    private LinearLayout sheetCard;
    private View sheetGrabberBar;
    private View hideSheetControl;
    private ImageButton sheetCollapseButton;
    private FrameLayout sheetHeaderMarkBadge;
    private TextView sheetTitleView;
    private LinearLayout composerBar;
    private TextView leaseDenyButton;
    private TextView leaseAllowButton;
    private TextView seeScreenChip;
    private LinearLayout screenPreviewChipRow;
    private TextView screenPreviewChipLabel;
    private ImageButton screenPreviewDismissBtn;
    private AlphaShimmerLabelView voiceStatusView;
    private LinearLayout leaseBar;
    private TextView leasePromptText;
    private ScrollView messagesScroll;
    private LinearLayout messagesList;
    private EditText inputField;
    private ImageButton sheetMicButton;
    private ImageButton sendButton;

    private AlphaShimmerLabelView activeAssistantBubble;
    private AlphaOverlayChatClient.ScreenSnapshot capturedScreen;
    private volatile AlphaVoiceInteractionSession.CoreAssistVisit coreAssistVisit;
    private AssistEntry assistEntry;
    private LinearLayout screenReviewRow;
    private Consumer<Boolean> pendingScreenReview;
    private Object screenFocusYield;
    private Mode mode = Mode.HIDDEN;
    private Object sheetPresentation;
    private AppMode foregroundAppMode = AppMode.STANDARD;
    private String foregroundPackage = "";
    private String foregroundActivity = "";
    private AlphaDockLayoutPolicy.PersistedPosition customPosition = AlphaDockLayoutPolicy.PersistedPosition.DEFAULT;
    private AlphaDockLayoutPolicy.ResolvedPlacement activePlacement = AlphaDockLayoutPolicy.resolvePlacement(
        AppMode.STANDARD,
        "",
        false,
        AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
    );
    private OverlayPalette activePalette = DARK_PALETTE;
    private boolean voiceListening;
    private boolean voicePaused;
    private boolean voiceTranscribing;
    private boolean voiceSpeaking;
    private String voicePartialText = "";
    private long composerRevision;
    private volatile boolean seeScreenEnabled = true;
    private boolean keyguardHidden;
    private boolean sensitiveHidden;
    private boolean foregroundConfirmed;
    private boolean pendingTransientSurface;
    private boolean dodging;
    private boolean turnInFlight;
    private int navBottomInsetPx;
    private int statusTopInsetPx;
    private int imeBottomInsetPx;
    private String pendingLeasePackage = "";
    private String controlAppLabel = "";
    private boolean controlActive;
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
        this.customPosition = AlphaDockLayoutPolicy.load(this.appContext);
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
        return (mode == Mode.PILL || mode == Mode.VOICE_ACTIVE) && rootView != null && rootView.isShown() && !isDeviceLocked();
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
        AssistEntry opening = new AssistEntry(UUID.randomUUID().toString(), source, action, expires);
        assistEntry = opening;
        if (AlphaVoiceInteractionService.showScreenEntry(appContext, opening.token())) {
            mainHandler.postAtTime(() -> {
                if (assistEntry != opening) return;
                cancelAssistEntry();
                if (source == AssistSource.PILL && pillVisible()) expandFromAssist(null, action, null);
            }, opening.expires());
        } else {
            cancelAssistEntry();
            if (source == AssistSource.PILL) expandFromAssist(null, action, null);
        }
    }

    void expandFromAssist(String initialQuery, PillAction action, AlphaVoiceInteractionSession.CoreAssistVisit visit) {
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
                queuePendingExpand(new PendingExpand(initialQuery, action, visit));
                if (serviceComing && !AlphaFloatingOverlayService.start(appContext)
                    && AlphaAccessibilityService.live() == null) {
                    clearPendingExpand();
                }
                return;
            }
            expandSheet(initialQuery, action);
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
        expandSheet(queued.initialQuery(), queued.action());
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

    int currentWindowGravity() {
        return layoutParams == null ? 0 : layoutParams.gravity;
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

    AlphaDockLayoutPolicy.ResolvedPlacement currentPlacement() {
        return activePlacement;
    }

    AlphaDockWaveformView.Phase currentWaveformPhase() {
        return pillWaveform == null ? AlphaDockWaveformView.Phase.IDLE : pillWaveform.currentPhase();
    }

    boolean isVoicePaused() {
        return voicePaused;
    }

    boolean isThinkingOrTranscribing() {
        return voiceTranscribing || turnInFlight;
    }

    boolean isTurnInFlight() {
        return turnInFlight;
    }

    boolean isBreathingRingRunning() {
        return breathingRingAnimator != null && breathingRingAnimator.isRunning();
    }

    boolean isPillShimmerActive() {
        return pillLabel != null && pillLabel.isShimmerActive();
    }

    boolean isActiveAssistantShimmerActive() {
        return activeAssistantBubble != null && activeAssistantBubble.isShimmerActive();
    }

    View debugRootView() {
        return rootView;
    }

    void saveCustomPosition(AlphaDockLayoutPolicy.PersistedPosition position) {
        customPosition = position == null ? AlphaDockLayoutPolicy.PersistedPosition.DEFAULT : position;
        AlphaDockLayoutPolicy.save(appContext, customPosition);
        updatePillAppearance();
        updateWindowParamsForCurrentMode();
    }

    void resetCustomPosition() {
        saveCustomPosition(AlphaDockLayoutPolicy.PersistedPosition.DEFAULT);
    }

    private void endAssist() {
        cancelAssistEntry();
        chatClient.retireSheetVoiceCapture();
        if (screenFocusYield != null) {
            screenFocusYield = null;
            updateWindowParamsForCurrentMode(false);
        }
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        coreAssistVisit = null;
        if (visit != null) visit.dismiss();
    }

    /** Collapses an open sheet back down to the persistent floating dock. */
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

    /** Continues an active voice session handed off from a native Activity without tearing down the dock. */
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

    void collapseSheet() {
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
        return voiceListening || voicePaused || voiceTranscribing || voiceSpeaking || chatClient.isVoiceActivityActive();
    }

    private void stopVoiceForProtectedOrLockedState() {
        if (!isVoiceSessionActive()) {
            stopBreathingRingAnimator();
            return;
        }
        voiceListening = false;
        voicePaused = false;
        voiceTranscribing = false;
        voiceSpeaking = false;
        voicePartialText = "";
        stopBreathingRingAnimator();
        chatClient.stopActiveVoiceSession();
        AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, false, false);
        if (mode == Mode.VOICE_ACTIVE) {
            mode = controlActive ? Mode.CONTROL_ACTIVE : Mode.PILL;
        }
        updatePillAppearance();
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
        String currentPkg = service.currentForegroundPackage();
        String currentAct = service.currentForegroundActivity();
        mainHandler.post(() -> {
            accessibilityHost = service;
            if (isOnboardingOrSetupSurface(currentPkg, currentAct)
                || isOnboardingOrSetupSurface(foregroundPackage, foregroundActivity)) {
                sensitiveHidden = true;
            }
            if (rootView == null && !sensitiveHidden) {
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
        String cleanPkg = hasPackage ? packageName.trim() : "";
        String cleanAct = activityName == null ? "" : activityName.trim();
        mainHandler.post(() -> {
            String effectiveAct = !cleanAct.isEmpty()
                ? cleanAct
                : (cleanPkg.equals(foregroundPackage) ? foregroundActivity : "");
            AppMode nextAppMode = resolveAppMode(cleanPkg, effectiveAct);
            keyguardHidden = isDeviceLocked();
            foregroundConfirmed = hasPackage;
            foregroundPackage = cleanPkg;
            foregroundActivity = effectiveAct;
            foregroundAppMode = nextAppMode;
            chatClient.setForegroundAppMode(nextAppMode.wireName());
            boolean ownerSheet = mode == Mode.SHEET && coreAssistVisit != null
                && coreAssistVisit.currentLocalAssistant(packageName);
            boolean shouldHide = protectedWindow
                || isOnboardingOrSetupSurface(cleanPkg, effectiveAct)
                || (hiddenAmbient && !ownerSheet);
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
                activeAssistantBubble = appendMessageBubble(false, accumulatedText, false);
            } else {
                activeAssistantBubble.setShimmerActive(false, false);
                activeAssistantBubble.setTextColor(activePalette.ink());
                activeAssistantBubble.setText(accumulatedText);
            }
            scrollToLatestMessage();
        });
    }

    @Override public void onAssistantDone(String finalText, boolean spoken) {
        mainHandler.post(() -> {
            finishScreenReview(false);
            turnInFlight = false;
            if (finalText != null && !finalText.isEmpty()) {
                if (activeAssistantBubble == null) {
                    appendMessageBubble(false, finalText, false);
                } else {
                    activeAssistantBubble.setShimmerActive(false, false);
                    activeAssistantBubble.setTextColor(activePalette.ink());
                    activeAssistantBubble.setText(finalText);
                }
            } else if (activeAssistantBubble != null && messagesList != null) {
                activeAssistantBubble.setShimmerActive(false, false);
                View row = activeAssistantBubble.getParent() instanceof View parent && parent.getParent() == messagesList
                    ? parent
                    : activeAssistantBubble;
                messagesList.removeView(row);
            }
            activeAssistantBubble = null;
            updateComposerActionButton();
            updatePillAppearance();
            scrollToLatestMessage();
        });
    }

    @Override public void onAssistantError(String message) {
        mainHandler.post(() -> {
            finishScreenReview(false);
            turnInFlight = false;
            if (activeAssistantBubble == null) {
                appendMessageBubble(false, message, false);
            } else {
                activeAssistantBubble.setShimmerActive(false, false);
                activeAssistantBubble.setTextColor(activePalette.danger());
                activeAssistantBubble.setText(message);
            }
            activeAssistantBubble = null;
            updateComposerActionButton();
            updatePillAppearance();
            scrollToLatestMessage();
        });
    }

    @Override public void onScreenReview(String title, String detail, Consumer<Boolean> choose) {
        mainHandler.post(() -> {
            if (mode != Mode.SHEET || coreAssistVisit == null || !seeScreenEnabled || messagesList == null) {
                choose.accept(false);
                return;
            }
            finishScreenReview(false);
            pendingScreenReview = choose;
            Context ctx = messagesList.getContext();
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            card.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(20)));
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            cardLp.bottomMargin = dp(10);

            LinearLayout headerRow = new LinearLayout(ctx);
            headerRow.setOrientation(LinearLayout.HORIZONTAL);
            headerRow.setGravity(Gravity.CENTER_VERTICAL);
            ImageView shield = new ImageView(ctx);
            shield.setImageResource(R.drawable.ic_alpha_lucide_shield_alert);
            shield.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
            LinearLayout.LayoutParams shieldLp = new LinearLayout.LayoutParams(dp(18), dp(18));
            shieldLp.setMarginEnd(dp(8));
            headerRow.addView(shield, shieldLp);

            TextView titleView = new TextView(ctx);
            titleView.setText(title);
            titleView.setTextColor(activePalette.ink());
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            titleView.setTypeface(Typeface.DEFAULT_BOLD);
            headerRow.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            card.addView(headerRow);

            if (detail != null && !detail.isBlank()) {
                TextView detailView = new TextView(ctx);
                detailView.setText(detail);
                detailView.setTextColor(activePalette.secondary());
                detailView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
                LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                );
                detailLp.topMargin = dp(6);
                card.addView(detailView, detailLp);
            }

            LinearLayout choices = new LinearLayout(ctx);
            choices.setOrientation(LinearLayout.HORIZONTAL);
            choices.setGravity(Gravity.END);
            LinearLayout.LayoutParams choicesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            choicesLp.topMargin = dp(10);

            TextView decline = new TextView(ctx);
            decline.setText("Decline");
            decline.setTextColor(activePalette.secondary());
            decline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            decline.setTypeface(Typeface.DEFAULT_BOLD);
            decline.setGravity(Gravity.CENTER);
            decline.setPadding(dp(14), dp(8), dp(14), dp(8));
            decline.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(18)));
            decline.setOnClickListener(view -> finishScreenReview(false));
            LinearLayout.LayoutParams declineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            declineLp.setMarginEnd(dp(8));
            choices.addView(decline, declineLp);

            TextView approve = new TextView(ctx);
            approve.setText("Approve");
            approve.setTextColor(activePalette.onAlphaBlue());
            approve.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            approve.setTypeface(Typeface.DEFAULT_BOLD);
            approve.setGravity(Gravity.CENTER);
            approve.setPadding(dp(16), dp(8), dp(16), dp(8));
            approve.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(18)));
            approve.setOnClickListener(view -> finishScreenReview(true));
            choices.addView(approve);

            card.addView(choices, choicesLp);
            screenReviewRow = card;
            messagesList.addView(card, cardLp);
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

    private void runOnMain(Runnable task) {
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else mainHandler.post(task);
    }

    @Override public void onVoiceState(boolean listening, String statusText) {
        runOnMain(() -> {
            voiceListening = listening;
            String normalizedStatus = statusText == null ? "" : statusText.trim();
            voiceTranscribing = !listening && normalizedStatus.toLowerCase(Locale.ROOT).contains("transcrib");
            if (listening) {
                voicePaused = false;
            } else if (!normalizedStatus.equalsIgnoreCase("Paused")) {
                voicePaused = false;
            }
            if (!listening && !voiceTranscribing && !voicePaused) {
                voicePartialText = "";
            }
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            if (voiceStatusView != null) {
                voiceStatusView.setText(normalizedStatus);
                voiceStatusView.setShimmerActive(voiceTranscribing, voiceTranscribing);
                voiceStatusView.setVisibility(normalizedStatus.isEmpty() ? View.GONE : View.VISIBLE);
            }
            updateMicTint();
            if (rootView != null && mode != Mode.SHEET) {
                if ((listening || voicePaused || voiceTranscribing) && !controlActive) {
                    setMode(Mode.VOICE_ACTIVE);
                } else if (!isVoiceSessionActive() && mode == Mode.VOICE_ACTIVE) {
                    setMode(restingMode());
                } else {
                    updatePillAppearance();
                }
            } else if (listening && rootView == null) {
                ensureWindowAttached(true);
            }
        });
    }

    @Override public void onVoicePausedChanged(boolean paused) {
        mainHandler.post(() -> {
            voicePaused = paused;
            if (paused) {
                voiceListening = false;
                voiceTranscribing = false;
            }
            if (rootView != null && mode != Mode.SHEET) {
                if (paused && !controlActive) {
                    setMode(Mode.VOICE_ACTIVE);
                } else if (!isVoiceSessionActive() && mode == Mode.VOICE_ACTIVE) {
                    setMode(restingMode());
                } else {
                    updatePillAppearance();
                }
            }
        });
    }

    @Override public void onVoicePartialTranscript(String partial) {
        mainHandler.post(() -> {
            voicePartialText = partial == null ? "" : partial.trim();
            if (mode == Mode.SHEET && inputField != null && voiceListening && !voicePartialText.isEmpty()) {
                inputField.setText(voicePartialText);
                inputField.setSelection(voicePartialText.length());
            } else if (mode != Mode.SHEET) {
                updatePillAppearance();
            }
        });
    }

    @Override public void onVoiceLevelChanged(float normalizedLevel) {
        mainHandler.post(() -> {
            if (pillWaveform != null) {
                pillWaveform.setVoiceLevel(normalizedLevel);
            }
        });
    }

    @Override public void onVoicePlaybackState(boolean speaking) {
        runOnMain(() -> {
            voiceSpeaking = speaking;
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            if (rootView != null && mode != Mode.SHEET) {
                if (speaking && !controlActive && mode == Mode.PILL) {
                    setMode(Mode.VOICE_ACTIVE);
                } else if (!speaking && !isVoiceSessionActive() && mode == Mode.VOICE_ACTIVE) {
                    setMode(restingMode());
                } else {
                    updatePillAppearance();
                }
            } else if (speaking && rootView == null && AlphaContextRegistryService.hasForegroundAppBarOwner()) {
                ensureWindowAttached();
            }
        });
    }

    @Override public void onVoiceTranscript(String transcript) {
        mainHandler.post(() -> {
            voiceTranscribing = false;
            voicePartialText = "";
            if (transcript == null || transcript.isBlank()) return;
            if (mode != Mode.SHEET) {
                expandSheet(transcript, PillAction.OPEN);
            } else if (inputField != null) {
                inputField.setText(transcript);
                inputField.setSelection(transcript.length());
            }
            submitCurrentInput(true);
        });
    }

    private void deliverAmbientVoice(String transcript) {
        voiceTranscribing = false;
        voicePartialText = "";
        if (sensitiveHidden || isDeviceLocked() || turnInFlight || pendingScreenReview != null
            || transcript == null || transcript.isBlank() || inputField == null || inputField.length() != 0) return;
        if (mode != Mode.SHEET) expandSheet(null, PillAction.OPEN);
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (!currentComposer(visit)) return;
        visit.field().setText(transcript);
        visit.field().setSelection(visit.field().length());
        submitCurrentInput(true);
    }

    @Override public void onLeaseRequested(String packageName, String appLabel) {
        mainHandler.post(() -> {
            pendingLeasePackage = packageName == null ? "" : packageName;
            if (!pendingLeasePackage.isEmpty() && rootView == null) {
                ensureWindowAttached(true);
            }
            if (leaseBar != null && leasePromptText != null && !pendingLeasePackage.isEmpty()) {
                String label = appLabel == null || appLabel.isBlank() ? pendingLeasePackage : appLabel;
                leasePromptText.setText("Allow Alpha in " + label + "?");
                leaseBar.setVisibility(View.VISIBLE);
                if (mode == Mode.PILL) {
                    setMode(Mode.LEASE_PROMPT);
                } else {
                    pendingTransientSurface = false;
                }
            } else if (pendingTransientSurface) {
                pendingTransientSurface = false;
                applyVisibilityState();
            }
        });
    }

    @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {
        mainHandler.post(() -> {
            controlActive = active;
            controlUsedOps = usedOps;
            controlMaxOps = maxOps;
            controlAppLabel = label == null || label.isBlank() ? (packageName == null ? "" : packageName) : label;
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
        statusTopInsetPx = measureStatusTopInset(wm);
        activePlacement = resolveCurrentPlacement();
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
            updatePillAppearance();
            if (!forceAttach) {
                applyVisibilityState();
            }
            Log.i(TAG, "Attached OG Ask Alpha overlay (windowType=" + windowType + ", navBottomPx=" + navBottomInsetPx + ")");
        } catch (RuntimeException failed) {
            pendingTransientSurface = false;
            Log.w(TAG, "Failed to attach floating overlay (windowType=" + windowType + "): " + failed.getMessage());
            clearPendingExpand();
        }
    }

    private void detachWindow() {
        pendingTransientSurface = false;
        clearPendingExpand();
        endAssist();
        unregisterBackCallback();
        stopBreathingRingAnimator();
        if (pillLabel != null) {
            pillLabel.setShimmerActive(false, false);
        }
        if (pillWaveform != null) {
            pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
        }
        if (activeAssistantBubble != null) {
            activeAssistantBubble.setShimmerActive(false, false);
        }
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
        pillRingFrame = null;
        pillContainer = null;
        pillMarkBadge = null;
        pillMarkIcon = null;
        pillActiveDot = null;
        pillWaveform = null;
        pillLabel = null;
        pillKeyboardButton = null;
        pillMuteButton = null;
        pillPauseButton = null;
        pillMicButton = null;
        pillCancelButton = null;
        pillCancelText = null;
        pillCancelIcon = null;
        sheetScrim = null;
        sheetCard = null;
        sheetGrabberBar = null;
        hideSheetControl = null;
        sheetHeaderMarkBadge = null;
        sheetTitleView = null;
        sheetCollapseButton = null;
        composerBar = null;
        leaseDenyButton = null;
        leaseAllowButton = null;
        seeScreenChip = null;
        screenPreviewChipRow = null;
        screenPreviewChipLabel = null;
        screenPreviewDismissBtn = null;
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
            var status = insets.getInsets(WindowInsetsCompat.Type.statusBars());
            var ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int measuredNav = Math.max(measureNavBottomInset(activeWindowManager), nav.bottom);
            int measuredStatus = Math.max(measureStatusTopInset(activeWindowManager), status.top);
            boolean insetsChanged = measuredNav != navBottomInsetPx || measuredStatus != statusTopInsetPx;
            navBottomInsetPx = measuredNav;
            statusTopInsetPx = measuredStatus;
            imeBottomInsetPx = ime.bottom;
            if (sheetCard != null) {
                int targetBottom = Math.max(navBottomInsetPx, imeBottomInsetPx) + dp(12);
                if (sheetCard.getPaddingBottom() != targetBottom) {
                    sheetCard.setPadding(dp(16), dp(8), dp(16), targetBottom);
                }
            }
            if (insetsChanged && mode != Mode.SHEET) {
                updateWindowParamsForCurrentMode();
            }
            applyVisibilityState();
            return insets;
        });

        pillRingFrame = buildDockView(hostContext);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        pillLp.setMargins(
            dp(PILL_SHADOW_INSET_H_DP),
            dp(PILL_SHADOW_INSET_TOP_DP),
            dp(PILL_SHADOW_INSET_H_DP),
            dp(PILL_SHADOW_INSET_BOTTOM_DP)
        );
        root.addView(pillRingFrame, pillLp);

        sheetScrim = buildSheetView(hostContext);
        sheetScrim.setVisibility(View.GONE);
        root.addView(sheetScrim, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        return root;
    }

    private FrameLayout buildDockView(Context hostContext) {
        FrameLayout ringFrame = new FrameLayout(hostContext);
        ringFrame.setClipChildren(false);
        ringFrame.setClipToPadding(false);
        ringFrame.setPadding(dp(2), dp(2), dp(2), dp(2));
        ringFrame.setBackground(roundedRect(Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(33)));

        LinearLayout pill = new LinearLayout(hostContext);
        pill.setId(R.id.alpha_floating_pill);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(dp(56));
        pill.setPadding(dp(8), dp(6), dp(8), dp(6));
        pill.setElevation(dp(10));
        pill.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(31)));
        pill.setClickable(true);
        pill.setOnClickListener(view -> {
            if (voiceSpeaking) {
                chatClient.interruptSpeechAndListen();
            } else {
                openPill(controlActive ? PillAction.TYPE : PillAction.OPEN);
            }
        });
        attachDockTouchGestureHandler(pill);

        FrameLayout markBadge = createCircularMarkBadge(hostContext, 42);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        markLp.setMarginEnd(dp(10));
        pill.addView(markBadge, markLp);
        pillMarkBadge = markBadge;
        pillMarkIcon = (ImageView) markBadge.getChildAt(0);

        View activeDot = new View(hostContext);
        activeDot.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(4)));
        activeDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(8));
        pill.addView(activeDot, dotLp);
        pillActiveDot = activeDot;

        AlphaDockWaveformView waveform = new AlphaDockWaveformView(hostContext);
        waveform.setId(R.id.alpha_overlay_waveform);
        waveform.setContentDescription("Voice waveform");
        waveform.setBarColor(activePalette.alphaBlue());
        waveform.setVisibility(View.GONE);
        waveform.setOnClickListener(view -> {
            if (voiceSpeaking) {
                chatClient.interruptSpeechAndListen();
            } else if (voiceListening) {
                if (!chatClient.finishAmbientRecording()) chatClient.toggleVoiceInput();
            }
        });
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(dp(72), dp(28));
        waveLp.setMarginEnd(dp(8));
        pill.addView(waveform, waveLp);
        pillWaveform = waveform;

        AlphaShimmerLabelView label = new AlphaShimmerLabelView(hostContext);
        label.setText("Ask Alpha");
        label.setTextColor(activePalette.secondary());
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        label.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.setMarginEnd(dp(8));
        pill.addView(label, labelLp);
        pillLabel = label;

        ImageButton keyboardBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_keyboard,
            "Type to Alpha",
            R.drawable.ic_alpha_lucide_keyboard,
            40
        );
        keyboardBtn.setVisibility(View.GONE);
        keyboardBtn.setOnClickListener(view -> openPill(PillAction.TYPE));
        LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        kbLp.setMarginEnd(dp(4));
        pill.addView(keyboardBtn, kbLp);
        pillKeyboardButton = keyboardBtn;

        ImageButton muteBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_mute,
            "Toggle speaker",
            R.drawable.ic_alpha_lucide_volume_2,
            40
        );
        muteBtn.setVisibility(View.GONE);
        muteBtn.setOnClickListener(view -> {
            boolean muted = chatClient.toggleSpeakerMuted();
            muteBtn.setImageResource(muted ? R.drawable.ic_alpha_lucide_volume_x : R.drawable.ic_alpha_lucide_volume_2);
            muteBtn.setContentDescription(muted ? "Unmute speaker" : "Mute speaker");
            updatePillAppearance();
        });
        LinearLayout.LayoutParams muteLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        muteLp.setMarginEnd(dp(4));
        pill.addView(muteBtn, muteLp);
        pillMuteButton = muteBtn;

        ImageButton pauseBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_pause,
            "Pause voice",
            R.drawable.ic_alpha_lucide_pause,
            40
        );
        pauseBtn.setVisibility(View.GONE);
        pauseBtn.setOnClickListener(view -> {
            if (voicePaused) {
                chatClient.resumeVoiceCapture();
            } else if (voiceListening) {
                chatClient.pauseVoiceCapture();
            }
        });
        LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        pauseLp.setMarginEnd(dp(6));
        pill.addView(pauseBtn, pauseLp);
        pillPauseButton = pauseBtn;

        ImageButton mic = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_mic,
            "Talk",
            R.drawable.ic_alpha_lucide_mic,
            42
        );
        mic.setOnClickListener(view -> {
            if (chatClient.finishAmbientRecording()) return;
            if (voiceListening) {
                chatClient.toggleVoiceInput();
            } else if (voicePaused) {
                chatClient.resumeVoiceCapture();
            } else if (voiceSpeaking) {
                chatClient.interruptSpeechAndListen();
            } else {
                openPill(PillAction.TALK);
            }
        });
        pill.addView(mic, new LinearLayout.LayoutParams(dp(42), dp(42)));
        pillMicButton = mic;

        LinearLayout cancelWrap = new LinearLayout(hostContext);
        cancelWrap.setId(R.id.alpha_overlay_cancel_control);
        cancelWrap.setContentDescription("Cancel control");
        cancelWrap.setOrientation(LinearLayout.HORIZONTAL);
        cancelWrap.setGravity(Gravity.CENTER);
        cancelWrap.setMinimumWidth(dp(42));
        cancelWrap.setMinimumHeight(dp(42));
        cancelWrap.setPadding(dp(10), dp(8), dp(10), dp(8));
        cancelWrap.setVisibility(View.GONE);
        cancelWrap.setOnClickListener(view -> handleDockStopClicked());

        ImageView cancelIcon = new ImageView(hostContext);
        cancelIcon.setImageResource(R.drawable.ic_alpha_lucide_square);
        cancelIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        cancelWrap.addView(cancelIcon, new LinearLayout.LayoutParams(dp(14), dp(14)));
        pillCancelIcon = cancelIcon;

        TextView cancelText = new TextView(hostContext);
        cancelText.setText("Stop");
        cancelText.setTextColor(activePalette.onAlphaBlue());
        cancelText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cancelText.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams cancelTextLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cancelTextLp.setMarginStart(dp(5));
        cancelWrap.addView(cancelText, cancelTextLp);
        pillCancelText = cancelText;

        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(42)
        );
        cancelLp.setMarginStart(dp(6));
        pill.addView(cancelWrap, cancelLp);
        pillCancelButton = cancelWrap;

        pillContainer = pill;
        ringFrame.addView(pill, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return ringFrame;
    }

    private void attachDockTouchGestureHandler(View dockView) {
        dockView.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private int startParamX;
            private int startParamY;
            private boolean dragging;
            private boolean swipeHandled;

            @Override public boolean onTouch(View v, MotionEvent event) {
                if (mode == Mode.SHEET || layoutParams == null || activeWindowManager == null) {
                    return false;
                }
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        startParamX = layoutParams.x;
                        startParamY = layoutParams.y;
                        dragging = false;
                        swipeHandled = false;
                        return false;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = event.getRawX() - downRawX;
                        float dy = event.getRawY() - downRawY;
                        if (!dragging && !swipeHandled && AlphaDockLayoutPolicy.isSwipeUpToOpenSheet(dx, dy, dp(AlphaDockLayoutPolicy.SWIPE_UP_THRESHOLD_DP))) {
                            swipeHandled = true;
                            openPill(PillAction.OPEN);
                            return true;
                        }
                        if (!dragging && Math.hypot(dx, dy) >= dp(AlphaDockLayoutPolicy.DRAG_SLOP_DP)
                            && Math.abs(dx) >= Math.abs(dy) * 0.7f
                            && !controlActive
                            && !isVoiceSessionActive()
                            && foregroundAppMode != AppMode.CAMERA) {
                            dragging = true;
                        }
                        if (dragging) {
                            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
                            int nextY = Math.max(
                                navBottomInsetPx + dp(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP),
                                Math.min(startParamY - Math.round(dy), Math.max(navBottomInsetPx + dp(120), dm.heightPixels - statusTopInsetPx - dp(120)))
                            );
                            int horizontalDir = (layoutParams.gravity & Gravity.END) == Gravity.END ? -1 : 1;
                            layoutParams.x = startParamX + Math.round(dx) * horizontalDir;
                            layoutParams.y = nextY;
                            try {
                                activeWindowManager.updateViewLayout(rootView, layoutParams);
                            } catch (RuntimeException ignored) {
                            }
                            return true;
                        }
                        return false;
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (swipeHandled) {
                            swipeHandled = false;
                            return true;
                        }
                        if (dragging) {
                            dragging = false;
                            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
                            float density = dm.density > 0f ? dm.density : 1f;
                            int yFromBottomDp = Math.round(Math.max(0, layoutParams.y - navBottomInsetPx) / density);
                            AlphaDockLayoutPolicy.SnappedEdge edge = AlphaDockLayoutPolicy.resolveSnappedEdge(
                                event.getRawX(),
                                dm.widthPixels,
                                yFromBottomDp
                            );
                            AlphaDockLayoutPolicy.PersistedPosition nextPos = edge == AlphaDockLayoutPolicy.SnappedEdge.BOTTOM_CENTER
                                ? AlphaDockLayoutPolicy.PersistedPosition.DEFAULT
                                : new AlphaDockLayoutPolicy.PersistedPosition(true, edge, yFromBottomDp);
                            saveCustomPosition(nextPos);
                            return true;
                        }
                        return false;
                    }
                    default -> {
                        return false;
                    }
                }
            }
        });
    }

    private FrameLayout createCircularMarkBadge(Context ctx, int sizeDp) {
        FrameLayout badge = new FrameLayout(ctx);
        badge.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(sizeDp / 2)));
        badge.setClipToOutline(true);
        badge.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        ImageView mark = new ImageView(ctx);
        mark.setImageResource(R.drawable.ic_alpha_starburst_mark);
        mark.setImageTintList(ColorStateList.valueOf(activePalette.onAlphaBlue()));
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        badge.addView(mark, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        return badge;
    }

    private ImageButton createDockIconButton(Context ctx, int id, String desc, int drawableRes, int sizeDp) {
        ImageButton btn = new ImageButton(ctx);
        btn.setId(id);
        btn.setContentDescription(desc);
        btn.setImageResource(drawableRes);
        btn.setImageTintList(ColorStateList.valueOf(activePalette.ink()));
        btn.setBackground(roundedRect(Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(sizeDp / 2)));
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp(9);
        btn.setPadding(pad, pad, pad, pad);
        return btn;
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
        scrim.setBackgroundColor(activePalette.isDark() ? COLOR_SCRIM_DARK : COLOR_SCRIM_LIGHT);
        scrim.setClickable(true);
        scrim.setOnClickListener(view -> collapseToPill());

        DisplayMetrics metrics = appContext.getResources().getDisplayMetrics();
        int maxSheetHeight = Math.round(metrics.heightPixels * 0.64f);

        LinearLayout card = new LinearLayout(hostContext);
        card.setId(R.id.alpha_floating_sheet);
        card.setContentDescription("Ask Alpha sheet");
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(topRoundedRect(activePalette.sheetSurface(), activePalette.border(), dp(1), dp(30)));
        card.setPadding(dp(16), dp(8), dp(16), dp(14));
        card.setElevation(dp(18));
        card.setClickable(true);
        sheetCard = card;

        FrameLayout grabberWrap = new FrameLayout(hostContext);
        grabberWrap.setPadding(0, dp(2), 0, dp(10));
        View grabber = new View(hostContext);
        grabber.setBackground(roundedRect(activePalette.border(), activePalette.border(), 0, dp(2)));
        FrameLayout.LayoutParams grabberLp = new FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER);
        grabberWrap.addView(grabber, grabberLp);
        sheetGrabberBar = grabber;
        card.addView(grabberWrap, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout header = new LinearLayout(hostContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(10));

        FrameLayout mark = createCircularMarkBadge(hostContext, 28);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        markLp.setMarginEnd(dp(10));
        header.addView(mark, markLp);
        sheetHeaderMarkBadge = mark;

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
        seeChip.setPadding(dp(12), dp(6), dp(12), dp(6));
        seeChip.setOnClickListener(view -> {
            if (coreAssistVisit == null && capturedScreen != null && !capturedScreen.canShare()) return;
            seeScreenEnabled = !seeScreenEnabled;
            if (!seeScreenEnabled) {
                if (coreAssistVisit != null) coreAssistVisit.cancelCameraRetarget();
                finishScreenReview(false);
            }
            updateSeeScreenChip();
        });
        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        chipLp.setMarginEnd(dp(6));
        header.addView(seeChip, chipLp);
        seeScreenChip = seeChip;

        ImageButton collapseBtn = createDockIconButton(
            hostContext,
            View.NO_ID,
            "Hide Ask Alpha",
            R.drawable.ic_alpha_lucide_x,
            38
        );
        collapseBtn.setOnClickListener(view -> collapseSheet());
        header.addView(collapseBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
        hideSheetControl = collapseBtn;
        sheetCollapseButton = collapseBtn;
        card.addView(header);

        LinearLayout lease = new LinearLayout(hostContext);
        lease.setOrientation(LinearLayout.HORIZONTAL);
        lease.setGravity(Gravity.CENTER_VERTICAL);
        lease.setPadding(dp(12), dp(10), dp(12), dp(10));
        lease.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
        lease.setVisibility(View.GONE);
        ImageView leaseIcon = new ImageView(hostContext);
        leaseIcon.setImageResource(R.drawable.ic_alpha_lucide_shield_alert);
        leaseIcon.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        LinearLayout.LayoutParams leaseIconLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        leaseIconLp.setMarginEnd(dp(8));
        lease.addView(leaseIcon, leaseIconLp);

        TextView leaseText = new TextView(hostContext);
        leaseText.setTextColor(activePalette.ink());
        leaseText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lease.addView(leaseText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView denyBtn = new TextView(hostContext);
        denyBtn.setText("Deny");
        denyBtn.setTextColor(activePalette.secondary());
        denyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        denyBtn.setTypeface(Typeface.DEFAULT_BOLD);
        denyBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        denyBtn.setOnClickListener(view -> {
            pendingLeasePackage = "";
            lease.setVisibility(View.GONE);
        });
        lease.addView(denyBtn);
        leaseDenyButton = denyBtn;
        TextView allowBtn = new TextView(hostContext);
        allowBtn.setText("Allow");
        allowBtn.setTextColor(activePalette.onAlphaBlue());
        allowBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        allowBtn.setTypeface(Typeface.DEFAULT_BOLD);
        allowBtn.setPadding(dp(14), dp(7), dp(14), dp(7));
        allowBtn.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(16)));
        allowBtn.setOnClickListener(view -> {
            String pkg = pendingLeasePackage;
            pendingLeasePackage = "";
            lease.setVisibility(View.GONE);
            chatClient.approveControlLease(pkg);
            collapseToPill();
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
        list.setPadding(0, dp(4), 0, dp(10));
        scroll.addView(list, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            Math.max(dp(160), maxSheetHeight - dp(168))
        );
        scrollLp.weight = 1f;
        card.addView(scroll, scrollLp);
        messagesScroll = scroll;
        messagesList = list;

        LinearLayout previewChip = new LinearLayout(hostContext);
        previewChip.setId(R.id.alpha_overlay_screen_chip);
        previewChip.setOrientation(LinearLayout.HORIZONTAL);
        previewChip.setGravity(Gravity.CENTER_VERTICAL);
        previewChip.setPadding(dp(12), dp(6), dp(6), dp(6));
        previewChip.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
        previewChip.setVisibility(View.GONE);
        ImageView camIcon = new ImageView(hostContext);
        camIcon.setImageResource(R.drawable.ic_alpha_lucide_camera);
        camIcon.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        LinearLayout.LayoutParams camLp = new LinearLayout.LayoutParams(dp(15), dp(15));
        camLp.setMarginEnd(dp(6));
        previewChip.addView(camIcon, camLp);
        TextView previewLabel = new TextView(hostContext);
        previewLabel.setTextColor(activePalette.ink());
        previewLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        previewLabel.setSingleLine(true);
        previewLabel.setEllipsize(TextUtils.TruncateAt.END);
        previewChip.addView(previewLabel, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        ImageButton dismissPreview = createDockIconButton(
            hostContext,
            View.NO_ID,
            "Remove screen attachment",
            R.drawable.ic_alpha_lucide_x,
            26
        );
        dismissPreview.setPadding(dp(5), dp(5), dp(5), dp(5));
        dismissPreview.setOnClickListener(view -> {
            seeScreenEnabled = false;
            finishScreenReview(false);
            updateSeeScreenChip();
        });
        LinearLayout.LayoutParams dismissPreviewLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        dismissPreviewLp.setMarginStart(dp(6));
        previewChip.addView(dismissPreview, dismissPreviewLp);
        LinearLayout.LayoutParams previewWrapLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        previewWrapLp.bottomMargin = dp(8);
        card.addView(previewChip, previewWrapLp);
        screenPreviewChipRow = previewChip;
        screenPreviewChipLabel = previewLabel;
        screenPreviewDismissBtn = dismissPreview;

        AlphaShimmerLabelView voiceStatus = new AlphaShimmerLabelView(hostContext);
        voiceStatus.setShimmerColors(activePalette.secondary(), activePalette.ink(), activePalette.accent());
        voiceStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        voiceStatus.setPadding(dp(4), 0, dp(4), dp(6));
        voiceStatus.setVisibility(View.GONE);
        card.addView(voiceStatus);
        voiceStatusView = voiceStatus;

        LinearLayout composer = new LinearLayout(hostContext);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setMinimumHeight(dp(54));
        composer.setPadding(dp(14), dp(6), dp(6), dp(6));
        composer.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(28)));
        composerBar = composer;

        EditText input = new EditText(hostContext);
        input.setId(R.id.alpha_overlay_input);
        input.setContentDescription("Message Alpha");
        input.setHint("Ask Alpha");
        input.setHintTextColor(activePalette.secondary());
        input.setTextColor(activePalette.ink());
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setMaxLines(3);
        input.setPadding(dp(4), dp(6), dp(6), dp(6));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateComposerActionButton();
            }
        });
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

        ImageButton mic = createDockIconButton(
            hostContext,
            View.NO_ID,
            VOICE_DICTATION,
            R.drawable.ic_alpha_lucide_mic,
            40
        );
        mic.setOnClickListener(view -> toggleCurrentVoice());
        composer.addView(mic, new LinearLayout.LayoutParams(dp(40), dp(40)));
        sheetMicButton = mic;

        ImageButton send = new ImageButton(hostContext);
        send.setId(R.id.alpha_overlay_send);
        send.setContentDescription("Send");
        send.setImageResource(R.drawable.ic_alpha_lucide_arrow_up);
        send.setImageTintList(ColorStateList.valueOf(activePalette.onAlphaBlue()));
        send.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        send.setPadding(dp(10), dp(10), dp(10), dp(10));
        send.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(20)));
        send.setOnClickListener(view -> {
            if (turnInFlight) {
                cancelActiveTurnAndResetUi();
            } else {
                submitCurrentInput(false);
            }
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(40), dp(40));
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

    private void expandSheet(String initialQuery, PillAction action) {
        if (rootView == null) return;
        refreshThemePalette();
        capturedScreen = chatClient.captureUnderlyingScreen();
        setMode(Mode.SHEET, action == PillAction.TYPE);
        animateSheetRise();
        updateSeeScreenChip();
        updateComposerActionButton();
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

    private void animateSheetRise() {
        if (sheetCard == null) return;
        long duration = AlphaOverlayMotion.resolveDuration(appContext, AlphaOverlayMotion.DURATION_RISE_MS);
        sheetCard.animate().cancel();
        if (duration <= 0L) {
            sheetCard.setTranslationY(0f);
            sheetCard.setAlpha(1f);
            return;
        }
        sheetCard.setTranslationY(dp(Math.round(AlphaOverlayMotion.RISE_OFFSET_DP)));
        sheetCard.setAlpha(0f);
        sheetCard.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(duration)
            .setInterpolator(AlphaOverlayMotion.standardInterpolator())
            .start();
    }

    private void updateComposerActionButton() {
        if (sendButton == null) return;
        boolean hasText = inputField != null && inputField.getText() != null && !inputField.getText().toString().trim().isEmpty();
        if (turnInFlight) {
            sendButton.setImageResource(R.drawable.ic_alpha_lucide_square);
            sendButton.setContentDescription("Stop");
            sendButton.setEnabled(true);
            sendButton.setAlpha(1f);
            sendButton.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(20)));
        } else {
            sendButton.setImageResource(R.drawable.ic_alpha_lucide_arrow_up);
            sendButton.setContentDescription("Send");
            sendButton.setEnabled(true);
            sendButton.setAlpha(hasText ? 1f : 0.45f);
            sendButton.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(20)));
        }
    }

    private void handleDockStopClicked() {
        if (controlActive) {
            chatClient.cancelControl();
            return;
        }
        boolean cancelledTurn = false;
        if (turnInFlight) {
            cancelActiveTurnAndResetUi();
            cancelledTurn = true;
        }
        if (isVoiceSessionActive() || !cancelledTurn) {
            chatClient.stopActiveVoiceSession();
        }
    }

    private void cancelActiveTurnAndResetUi() {
        chatClient.cancelActiveTurn();
        turnInFlight = false;
        finishScreenReview(false);
        if (activeAssistantBubble != null) {
            activeAssistantBubble.setShimmerActive(false, false);
            activeAssistantBubble.setText("Stopped.");
            activeAssistantBubble.setTextColor(activePalette.secondary());
            activeAssistantBubble = null;
        }
        updateComposerActionButton();
        updatePillAppearance();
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
        turnInFlight = true;
        inputField.setText("");
        appendMessageBubble(true, text, false);
        activeAssistantBubble = appendMessageBubble(false, "Thinking", true);
        updateComposerActionButton();
        updatePillAppearance();
        scrollToLatestMessage();
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        AlphaOverlayChatClient.NotesReader notes = visit == null ? null : reply ->
            mainHandler.post(() -> {
                if (coreAssistVisit != visit || mode != Mode.SHEET || !seeScreenEnabled || rootView == null || !rootView.isShown()) {
                    reply.accept(null);
                    return;
                }
                visit.describe(description -> reply.accept(description == null ? null
                    : new AlphaNativeScreen.Description(description.metadata(), description.summary(),
                        () -> seeScreenEnabled && coreAssistVisit == visit && description.current().getAsBoolean())));
            });
        AlphaOverlayChatClient.CoreScreenAccess core = visit == null ? null
            : new AlphaOverlayChatClient.CoreScreenAccess(() -> seeScreenEnabled && coreAssistVisit == visit,
                visit::hasAdmittedOwnedApp, visit::hasUnsupportedAospHome, visit::run,
                () -> yieldScreenFocus(visit));
        chatClient.sendPrompt(text, capturedScreen, seeScreenEnabled, speakReply, notes, core);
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
            && pendingLeasePackage.isEmpty() && !keyguardHidden && !sensitiveHidden && !isDeviceLocked()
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
        appendMessageBubble(true, request, false);
        appendMessageBubble(false, controls.toString(), false);
        scrollToLatestMessage();
        return true;
    }

    private static boolean shownOnSheet(View control) {
        return control != null && control.isAttachedToWindow() && control.isShown();
    }

    private AlphaShimmerLabelView appendMessageBubble(boolean user, String text, boolean thinking) {
        if (messagesList == null) return null;
        Context ctx = messagesList.getContext();
        AlphaShimmerLabelView bubble = new AlphaShimmerLabelView(ctx);
        bubble.setText(text);
        bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        bubble.setShimmerColors(activePalette.secondary(), activePalette.ink(), activePalette.accent());

        if (user) {
            bubble.setTextColor(activePalette.onAlphaBlue());
            bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
            bubble.setBackground(userBubbleRect(activePalette.alphaBlue(), dp(20), dp(6)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.gravity = Gravity.END;
            lp.bottomMargin = dp(10);
            lp.leftMargin = dp(48);
            messagesList.addView(bubble, lp);
            return bubble;
        }

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        rowLp.bottomMargin = dp(12);
        rowLp.rightMargin = dp(24);

        FrameLayout mark = createCircularMarkBadge(ctx, 20);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        markLp.topMargin = dp(2);
        markLp.setMarginEnd(dp(10));
        row.addView(mark, markLp);

        bubble.setTextColor(thinking ? activePalette.secondary() : activePalette.ink());
        bubble.setShimmerActive(thinking, thinking);
        bubble.setPadding(0, 0, dp(4), 0);
        row.addView(bubble, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        messagesList.addView(row, rowLp);
        return bubble;
    }

    private void scrollToLatestMessage() {
        ScrollView scroll = messagesScroll;
        if (scroll == null) return;
        scroll.post(() -> {
            if (messagesScroll == scroll) {
                scroll.fullScroll(View.FOCUS_DOWN);
            }
        });
    }

    private void setMode(Mode next) {
        setMode(next, false);
    }

    private void setMode(Mode next, boolean showKeyboard) {
        pendingTransientSurface = false;
        if (mode == Mode.SHEET && next != Mode.SHEET) endAssist();
        mode = next;
        sheetPresentation = next == Mode.SHEET ? new Object() : null;
        if (pillRingFrame != null) {
            pillRingFrame.setVisibility(next == Mode.SHEET ? View.GONE : View.VISIBLE);
        }
        if (sheetScrim != null) {
            sheetScrim.setVisibility(next == Mode.SHEET ? View.VISIBLE : View.GONE);
        }
        if (next == Mode.SHEET) {
            registerBackCallback();
        } else {
            unregisterBackCallback();
        }
        updatePillAppearance();
        updateWindowParamsForCurrentMode(showKeyboard);
        applyVisibilityState();
    }

    private AlphaDockLayoutPolicy.ResolvedPlacement resolveCurrentPlacement() {
        boolean activeStrip = controlActive || isVoiceSessionActive() || mode == Mode.VOICE_ACTIVE || mode == Mode.CONTROL_ACTIVE;
        return AlphaDockLayoutPolicy.resolvePlacement(
            foregroundAppMode,
            foregroundPackage,
            activeStrip,
            customPosition
        );
    }

    private void updatePillAppearance() {
        if (pillContainer == null || pillLabel == null || pillActiveDot == null || pillCancelButton == null || pillMicButton == null) {
            return;
        }
        activePlacement = resolveCurrentPlacement();
        animateDockMorphIfReady();

        boolean cameraBubble = activePlacement.cameraBubble();
        boolean compactCenter = activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.COMPACT_CENTER_PILL;
        boolean edgeTucked = activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.BOTTOM_NAV_EDGE_PILL
            || activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE;
        int dockRadiusPx = dp(activePlacement.wideBar()
            ? Math.round(AlphaOverlayMotion.DOCK_RADIUS_DP)
            : Math.round(AlphaOverlayMotion.DOCK_COMPACT_RADIUS_DP));
        pillContainer.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dockRadiusPx));

        if (pillMarkBadge != null) {
            LinearLayout.LayoutParams markLp = (LinearLayout.LayoutParams) pillMarkBadge.getLayoutParams();
            int markSize = cameraBubble ? dp(44) : dp(42);
            markLp.width = markSize;
            markLp.height = markSize;
            markLp.setMarginEnd(cameraBubble ? 0 : dp(10));
            pillMarkBadge.setLayoutParams(markLp);
        }

        if (cameraBubble) {
            pillContainer.setMinimumWidth(0);
            pillContainer.setMinimumHeight(dp(48));
            pillContainer.setPadding(dp(2), dp(2), dp(2), dp(2));
        } else if (activePlacement.wideBar()) {
            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
            int targetWidth = Math.max(dp(WIDE_DOCK_MIN_WIDTH_DP), Math.min(dp(WIDE_DOCK_MAX_WIDTH_DP), dm.widthPixels - dp(32)));
            pillContainer.setMinimumWidth(targetWidth);
            pillContainer.setMinimumHeight(dp(58));
            pillContainer.setPadding(dp(8), dp(6), dp(8), dp(6));
        } else {
            pillContainer.setMinimumWidth(0);
            pillContainer.setMinimumHeight(dp(52));
            pillContainer.setPadding(dp(6), dp(5), dp(6), dp(5));
        }
        pillMicButton.setContentDescription(!controlActive && voiceListening ? "Finish recording" : "Talk");
        if (controlActive) {
            stopBreathingRingAnimator();
            String target = controlAppLabel.isEmpty() ? "app" : controlAppLabel;
            String progress = controlMaxOps > 0 ? " (" + controlUsedOps + "/" + controlMaxOps + ")" : "";
            pillLabel.setText("Acting in " + target + progress);
            pillLabel.setShimmerColors(activePalette.ink(), activePalette.accent(), activePalette.alphaBlue());
            pillLabel.setShimmerActive(true, false);
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.VISIBLE);
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
                pillWaveform.setVisibility(View.GONE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.GONE);
            configureCancelPill("Stop", R.drawable.ic_alpha_lucide_square, true);
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (voiceListening) {
            startBreathingRingAnimator();
            String text = voicePartialText.isEmpty() ? "Listening" : voicePartialText;
            pillLabel.setText(text);
            pillLabel.setShimmerActive(false, false);
            pillLabel.setTextColor(activePalette.ink());
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setBarColor(activePalette.alphaBlue());
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.LISTENING);
                pillWaveform.setVisibility(View.VISIBLE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) {
                pillPauseButton.setImageResource(R.drawable.ic_alpha_lucide_pause);
                pillPauseButton.setContentDescription("Pause voice");
                pillPauseButton.setVisibility(View.VISIBLE);
            }
            pillMicButton.setVisibility(View.GONE);
            configureCancelPill("", R.drawable.ic_alpha_lucide_square, false);
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (voicePaused) {
            stopBreathingRingAnimator();
            pillLabel.setText("Paused");
            pillLabel.setShimmerActive(false, false);
            pillLabel.setTextColor(activePalette.voicePaused());
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setBarColor(activePalette.voicePaused());
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.PAUSED);
                pillWaveform.setVisibility(View.VISIBLE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) {
                pillPauseButton.setImageResource(R.drawable.ic_alpha_lucide_play);
                pillPauseButton.setContentDescription("Resume voice");
                pillPauseButton.setVisibility(View.VISIBLE);
            }
            pillMicButton.setVisibility(View.GONE);
            configureCancelPill("", R.drawable.ic_alpha_lucide_x, false);
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (voiceTranscribing || turnInFlight) {
            stopBreathingRingAnimator();
            String labelText = voiceTranscribing ? "Transcribing" : "Thinking";
            pillLabel.setText(labelText);
            pillLabel.setShimmerColors(activePalette.secondary(), activePalette.ink(), activePalette.voiceProcessing());
            pillLabel.setShimmerActive(true, true);
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setBarColor(activePalette.voiceProcessing());
                pillWaveform.setPhase(voiceTranscribing
                    ? AlphaDockWaveformView.Phase.TRANSCRIBING
                    : AlphaDockWaveformView.Phase.THINKING);
                pillWaveform.setVisibility(View.VISIBLE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.GONE);
            configureCancelPill("", R.drawable.ic_alpha_lucide_square, false);
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (voiceSpeaking) {
            stopBreathingRingAnimator();
            pillLabel.setText("Speaking");
            pillLabel.setShimmerActive(false, false);
            pillLabel.setTextColor(activePalette.ink());
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setBarColor(activePalette.voiceSpeaking());
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.SPEAKING);
                pillWaveform.setVisibility(View.VISIBLE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) {
                boolean muted = chatClient.isSpeakerMuted();
                pillMuteButton.setImageResource(muted ? R.drawable.ic_alpha_lucide_volume_x : R.drawable.ic_alpha_lucide_volume_2);
                pillMuteButton.setVisibility(View.VISIBLE);
            }
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.GONE);
            configureCancelPill("", R.drawable.ic_alpha_lucide_square, false);
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (cameraBubble) {
            stopBreathingRingAnimator();
            pillLabel.setShimmerActive(false, false);
            pillLabel.setVisibility(View.GONE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
                pillWaveform.setVisibility(View.GONE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.GONE);
            pillCancelButton.setVisibility(View.GONE);
        } else if (compactCenter || edgeTucked) {
            stopBreathingRingAnimator();
            pillLabel.setShimmerActive(false, false);
            pillLabel.setVisibility(View.GONE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
                pillWaveform.setVisibility(View.GONE);
            }
            if (pillKeyboardButton != null) {
                pillKeyboardButton.setVisibility(compactCenter ? View.VISIBLE : View.GONE);
            }
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.VISIBLE);
            pillCancelButton.setVisibility(View.GONE);
        } else {
            stopBreathingRingAnimator();
            pillLabel.setText("Ask Alpha");
            pillLabel.setShimmerActive(false, false);
            pillLabel.setTextColor(activePalette.secondary());
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
                pillWaveform.setVisibility(View.GONE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.VISIBLE);
            pillCancelButton.setVisibility(View.GONE);
        }
        updateMicTint();
    }

    private void configureCancelPill(String text, int iconRes, boolean dangerStyle) {
        if (pillCancelButton == null || pillCancelIcon == null || pillCancelText == null) return;
        pillCancelIcon.setImageResource(iconRes);
        boolean showLabel = text != null && !text.isEmpty();
        pillCancelText.setText(showLabel ? text : "");
        pillCancelText.setVisibility(showLabel ? View.VISIBLE : View.GONE);
        if (dangerStyle) {
            pillCancelButton.setBackground(roundedRect(activePalette.dangerTint(), activePalette.danger(), dp(1), dp(21)));
            pillCancelIcon.setImageTintList(ColorStateList.valueOf(activePalette.danger()));
            pillCancelText.setTextColor(activePalette.danger());
            pillCancelButton.setPadding(dp(12), dp(8), dp(12), dp(8));
        } else if (iconRes == R.drawable.ic_alpha_lucide_x) {
            pillCancelButton.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(21)));
            pillCancelIcon.setImageTintList(ColorStateList.valueOf(activePalette.ink()));
            pillCancelButton.setPadding(dp(10), dp(8), dp(10), dp(8));
        } else {
            pillCancelButton.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(21)));
            pillCancelIcon.setImageTintList(ColorStateList.valueOf(activePalette.onAlphaBlue()));
            pillCancelText.setTextColor(activePalette.onAlphaBlue());
            pillCancelButton.setPadding(dp(10), dp(8), dp(10), dp(8));
        }
    }

    private void animateDockMorphIfReady() {
        if (pillContainer == null || !pillContainer.isLaidOut() || AlphaOverlayMotion.isReducedMotion(appContext)) {
            return;
        }
        AutoTransition transition = new AutoTransition();
        transition.setDuration(AlphaOverlayMotion.DURATION_BASE_MS);
        transition.setInterpolator(AlphaOverlayMotion.standardInterpolator());
        TransitionManager.beginDelayedTransition(pillContainer, transition);
    }

    private boolean canAnimateBreathingRing() {
        return pillRingFrame != null
            && voiceListening
            && !controlActive
            && mode != Mode.SHEET
            && !isWindowHiddenPassThrough()
            && rootView != null
            && rootView.getVisibility() == View.VISIBLE;
    }

    private void startBreathingRingAnimator() {
        if (pillRingFrame == null) return;
        if (!canAnimateBreathingRing()) {
            stopBreathingRingAnimator();
            return;
        }
        pillRingFrame.setBackground(roundedRect(Color.TRANSPARENT, activePalette.alphaBlue(), dp(2), dp(33)));
        if (AlphaOverlayMotion.isReducedMotion(appContext)) {
            stopBreathingRingAnimator();
            pillRingFrame.setBackground(roundedRect(Color.TRANSPARENT, activePalette.alphaBlue(), dp(2), dp(33)));
            return;
        }
        if (breathingRingAnimator != null && breathingRingAnimator.isRunning()) return;
        GradientDrawable ringBg = roundedRect(Color.TRANSPARENT, activePalette.alphaBlue(), dp(2), dp(33));
        pillRingFrame.setBackground(ringBg);
        ObjectAnimator anim = ObjectAnimator.ofInt(ringBg, "alpha", 95, 255);
        anim.setDuration(AlphaOverlayMotion.BREATHING_RING_DURATION_MS);
        anim.setRepeatCount(ValueAnimator.INFINITE);
        anim.setRepeatMode(ValueAnimator.REVERSE);
        anim.setInterpolator(AlphaOverlayMotion.emphasizedInterpolator());
        breathingRingAnimator = anim;
        anim.start();
    }

    private void stopBreathingRingAnimator() {
        if (breathingRingAnimator != null) {
            breathingRingAnimator.cancel();
            breathingRingAnimator = null;
        }
        if (pillRingFrame != null) {
            pillRingFrame.setBackground(roundedRect(Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(33)));
        }
    }

    private void updateMicTint() {
        int micTint = voiceListening ? activePalette.alphaBlue() : activePalette.ink();
        if (pillMicButton != null) {
            pillMicButton.setImageResource(voicePaused ? R.drawable.ic_alpha_lucide_mic_off : R.drawable.ic_alpha_lucide_mic);
            pillMicButton.setImageTintList(ColorStateList.valueOf(micTint));
            pillMicButton.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(21)));
        }
        if (sheetMicButton != null) {
            sheetMicButton.setImageResource(voiceListening ? R.drawable.ic_alpha_lucide_audio_lines : R.drawable.ic_alpha_lucide_mic);
            sheetMicButton.setImageTintList(ColorStateList.valueOf(voiceListening ? activePalette.alphaBlue() : activePalette.secondary()));
        }
    }

    private void updateSeeScreenChip() {
        if (seeScreenChip == null) return;
        if (coreAssistVisit == null && capturedScreen != null && !capturedScreen.canShare()) {
            seeScreenChip.setText("Screen hidden");
            seeScreenChip.setTextColor(activePalette.secondary());
            seeScreenChip.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(16)));
            if (screenPreviewChipRow != null) screenPreviewChipRow.setVisibility(View.GONE);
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
            dp(16)
        ));
        if (screenPreviewChipRow != null) {
            screenPreviewChipRow.setVisibility(View.GONE);
        }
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
        if (rootView == null) return;
        keyguardHidden = isDeviceLocked();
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
        boolean hidden = isWindowHiddenPassThrough();
        int targetVisibility = hidden ? View.INVISIBLE : View.VISIBLE;
        if (hidden) {
            stopBreathingRingAnimator();
            if (pillLabel != null) {
                pillLabel.setShimmerActive(false, false);
            }
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
            }
        }
        updateWindowParamsForCurrentMode();
        boolean visibilityChanged = rootView != null && rootView.getVisibility() != targetVisibility;
        if (visibilityChanged) {
            rootView.setVisibility(targetVisibility);
        }
        if (!hidden && visibilityChanged && mode != Mode.SHEET) {
            updatePillAppearance();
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
        if (pillMarkBadge != null) {
            pillMarkBadge.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(22)));
        }
        if (pillMarkIcon != null) {
            pillMarkIcon.setImageTintList(ColorStateList.valueOf(palette.onAlphaBlue()));
        }
        if (pillActiveDot != null) {
            pillActiveDot.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(4)));
        }
        if (pillKeyboardButton != null) {
            pillKeyboardButton.setImageTintList(ColorStateList.valueOf(palette.ink()));
            pillKeyboardButton.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(20)));
        }
        if (pillMuteButton != null) {
            pillMuteButton.setImageTintList(ColorStateList.valueOf(palette.ink()));
            pillMuteButton.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(20)));
        }
        if (pillPauseButton != null) {
            pillPauseButton.setImageTintList(ColorStateList.valueOf(palette.ink()));
            pillPauseButton.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(20)));
        }
        if (sheetScrim != null) {
            sheetScrim.setBackgroundColor(palette.isDark() ? COLOR_SCRIM_DARK : COLOR_SCRIM_LIGHT);
        }
        if (sheetCard != null) {
            sheetCard.setBackground(topRoundedRect(palette.sheetSurface(), palette.border(), dp(1), dp(30)));
        }
        if (sheetGrabberBar != null) {
            sheetGrabberBar.setBackground(roundedRect(palette.border(), palette.border(), 0, dp(2)));
        }
        if (sheetHeaderMarkBadge != null) {
            sheetHeaderMarkBadge.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(14)));
        }
        if (sheetTitleView != null) {
            sheetTitleView.setTextColor(palette.ink());
        }
        if (sheetCollapseButton != null) {
            sheetCollapseButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (leaseBar != null) {
            leaseBar.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(18)));
        }
        if (leasePromptText != null) {
            leasePromptText.setTextColor(palette.ink());
        }
        if (leaseDenyButton != null) {
            leaseDenyButton.setTextColor(palette.secondary());
        }
        if (leaseAllowButton != null) {
            leaseAllowButton.setTextColor(palette.onAlphaBlue());
            leaseAllowButton.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(16)));
        }
        if (screenPreviewChipRow != null) {
            screenPreviewChipRow.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(18)));
        }
        if (screenPreviewChipLabel != null) {
            screenPreviewChipLabel.setTextColor(palette.ink());
        }
        if (screenPreviewDismissBtn != null) {
            screenPreviewDismissBtn.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (voiceStatusView != null) {
            voiceStatusView.setShimmerColors(palette.secondary(), palette.ink(), palette.accent());
        }
        if (composerBar != null) {
            composerBar.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(28)));
        }
        if (inputField != null) {
            inputField.setHintTextColor(palette.secondary());
            inputField.setTextColor(palette.ink());
        }
        if (sendButton != null) {
            sendButton.setImageTintList(ColorStateList.valueOf(palette.onAlphaBlue()));
            sendButton.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(20)));
        }
        updatePillAppearance();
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
            AlphaWidgetTheme.refreshAllWidgets(appContext);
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

    private int measureStatusTopInset(WindowManager wm) {
        int fallback = dp(FALLBACK_STATUS_BAR_HEIGHT_DP);
        if (wm == null || Build.VERSION.SDK_INT < 30) return fallback;
        try {
            int top = wm.getCurrentWindowMetrics()
                .getWindowInsets()
                .getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
                .top;
            return Math.max(top, fallback);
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
        applyPlacementToLayoutParams(params, activePlacement);
        if (Build.VERSION.SDK_INT >= 30) {
            params.setFitInsetsTypes(0);
        }
        params.setTitle("AskAlphaOverlay");
        return params;
    }

    private void applyPlacementToLayoutParams(
        WindowManager.LayoutParams params,
        AlphaDockLayoutPolicy.ResolvedPlacement placement
    ) {
        params.gravity = placement.gravity();
        params.x = dp(placement.xMarginDp());
        if ((placement.gravity() & Gravity.TOP) == Gravity.TOP) {
            params.y = statusTopInsetPx + dp(placement.yMarginDp());
        } else {
            params.y = navBottomInsetPx + dp(placement.yMarginDp());
        }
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
        int x;
        int y;
        int flags;
        int softInputMode;
        if (mode == Mode.SHEET) {
            width = ViewGroup.LayoutParams.MATCH_PARENT;
            height = ViewGroup.LayoutParams.MATCH_PARENT;
            gravity = Gravity.FILL;
            x = 0;
            y = 0;
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            if (screenFocusYield != null) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (screenFocusYield != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    : showKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        } else {
            activePlacement = resolveCurrentPlacement();
            width = ViewGroup.LayoutParams.WRAP_CONTENT;
            height = ViewGroup.LayoutParams.WRAP_CONTENT;
            gravity = activePlacement.gravity();
            x = dp(activePlacement.xMarginDp());
            y = (gravity & Gravity.TOP) == Gravity.TOP
                ? statusTopInsetPx + dp(activePlacement.yMarginDp())
                : navBottomInsetPx + dp(activePlacement.yMarginDp());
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
            || layoutParams.x != x
            || layoutParams.y != y
            || layoutParams.flags != flags
            || layoutParams.softInputMode != softInputMode;
        if (!changed) return;
        layoutParams.width = width;
        layoutParams.height = height;
        layoutParams.gravity = gravity;
        layoutParams.x = x;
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

    private static GradientDrawable userBubbleRect(int fillColor, int mainRadiusPx, int cornerRadiusPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setCornerRadii(new float[] {
            mainRadiusPx, mainRadiusPx,
            mainRadiusPx, mainRadiusPx,
            cornerRadiusPx, cornerRadiusPx,
            mainRadiusPx, mainRadiusPx
        });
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
