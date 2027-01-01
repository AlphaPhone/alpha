package ai.alphacompute.alphaphone.overlay;

import static ai.alphacompute.ipc.AlphaIpcContract.SHEET_SUFFIX;

import ai.alphacompute.ipc.AlphaVoiceContinuation;
import ai.alphacompute.alphaphone.overlay.AlphaOverlayDraftStore.Slot;
import android.os.ResultReceiver;
import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService.AppAsk;
import ai.alphacompute.alphaphone.AlphaApplication;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.widget.AlphaWidgetTheme;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.control.AlphaUiControlExecutor;
import ai.alphacompute.ipc.AlphaClipboard;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.BroadcastReceiver;
import android.content.ClipboardManager;
import android.content.ComponentCallbacks;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Region;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import androidx.annotation.MainThread;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import java.io.PrintWriter;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.Consumer;

/**
 * Pure native always-floating Alpha dock bar and assistant sheet controller.
 * Attaches as {@code TYPE_ACCESSIBILITY_OVERLAY} while {@link AlphaAccessibilityService} is connected, so Android
 * neither hides it over apps that hide app overlays (Settings, Files) nor hides the app under the open sheet from
 * accessibility, and as {@code TYPE_APPLICATION_OVERLAY} through {@link AlphaFloatingOverlayService} otherwise.
 */
public final class AlphaFloatingOverlayController implements
    AlphaAccessibilityService.OverlayLifecycleListener,
    AlphaUiControlExecutor.OverlayBridge,
    AlphaOverlayChatClient.Listener {

    private static final String TAG = "AlphaFloatingOverlay";
    private static final int INLINE_EDITOR = EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI;
    private static final float COMPOSER_SP = 15f;
    private static final int COMPOSER_LINES = 4;
    private static final float SEARCH_SP = 14f;
    private static final String VOICE_DICTATION = "Voice dictation";
    private static final long ENV_RESTORE_DEBOUNCE_MS = 80L;
    private static final long PLACEMENT_SETTLE_DEBOUNCE_MS = 110L;
    private static final long PILL_MORPH_DURATION_MS = AlphaOverlayMotion.DURATION_DYNAMIC_MORPH_MS;
    private static final long VOICE_CROSSFADE_DURATION_MS = AlphaOverlayMotion.DURATION_INNER_CROSSFADE_MS;
    private static final long ENV_HIDE_DURATION_MS = 120L;
    private static final long ENV_SHOW_DURATION_MS = 160L;
    private static final long ANCHOR_EXIT_DURATION_MS = 90L;
    private static final long ANCHOR_ENTER_DURATION_MS = 160L;
    private static final long PANEL_TRANSITION_DURATION_MS = 150L;
    private static final long SHEET_RISE_DURATION_MS = AlphaOverlayMotion.DURATION_SHEET_RISE_MS;
    private static final long WINDOW_HANDOVER_FALLBACK_MS = 48L;
    /** Allow the host to regain focus from child popups before checking the original window. */
    private static final long SCREENSHOT_SETTLE_MS = 230L;
    private static final int TUCKED_PILL_WIDTH_DP = 156;
    private static final int STOWED_PILL_WIDTH_DP = 64;
    private static final int STOWED_PILL_HEIGHT_DP = 20;
    private static final int STOWED_PILL_TOUCH_WIDTH_DP = 88;
    private static final int STOWED_PILL_TOUCH_HEIGHT_DP = AlphaIpcContract.DOCK_STOWED_TOUCH_HEIGHT_DP;
    private static final int STOWED_PILL_BORDER = 0x26000000;
    private static final int STOWED_CENTER_KIND = 6;
    private static final int DOCK_WINDOW_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
    private static final int CAMERA_BUBBLE_WIDTH_DP = 48;
    static final String NATIVE_OVERLAY_PACKAGE = AlphaIpcContract.OS_OVERLAY_PACKAGE;
    public static final String NATIVE_ASSISTANT_PACKAGE = "ai.alphacompute.native.assistant";
    private static final String NATIVE_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    private static final Uri ACTIVE_THEME_URI = Uri.parse("content://ai.alphacompute.os.settings.theme/active");
    private static final Uri OOBE_STATUS_URI = Uri.parse("content://ai.alphacompute.os.settings.oobe/status");
    private static final String COLUMN_THEME_MODE = "active_theme_mode";
    static final String COLUMN_SEE_SCREEN_ENABLED = "see_screen_enabled";
    static final String SETTING_USER_SETUP_COMPLETE = "user_setup_complete";
    private static final String COLUMN_OOBE_COMPLETED = "oobe_completed";
    private static final String COLUMN_OOBE_CONFIGURED = "configured";
    private static final int COLOR_SCRIM_DARK = 0x80000000;
    private static final int COLOR_SCRIM_LIGHT = 0x26000000;
    private static final int PILL_SHADOW_INSET_H_DP = 10;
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
        "com.android.credentialmanager",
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
        if (NATIVE_ASSISTANT_PACKAGE.equals(pkg)) return AppMode.ASSISTANT;
        if (act.contains("incall") || act.contains("callactivity") || "com.android.dialer".equals(pkg)) {
            return AppMode.CALL;
        }
        if (AlphaIpcContract.NATIVE_CAMERA_PACKAGE.equals(pkg)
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

    static boolean isFullScreenAssistantSurface(String packageName) {
        if (packageName == null) return false;
        return NATIVE_ASSISTANT_PACKAGE.equals(packageName.trim().toLowerCase(Locale.ROOT));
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

    static boolean isOnboardingOrSetupSurface(
        String packageName,
        String activityName,
        boolean userSetupIncomplete,
        boolean oobeIncomplete
    ) {
        if (userSetupIncomplete) return true;
        if (isOnboardingOrSetupSurface(packageName, activityName)) return true;
        if (!oobeIncomplete) return false;
        String pkg = packageName == null ? "" : packageName.trim().toLowerCase(Locale.ROOT);
        String act = activityName == null ? "" : activityName.trim().toLowerCase(Locale.ROOT);
        if (pkg.isEmpty()) return true;
        return NATIVE_SETTINGS_PACKAGE.equals(pkg)
            && (act.isEmpty() || !act.endsWith("alphasettingshubactivity"));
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
        return shouldHideAmbientPillForSurface(
            overlayWindowReady,
            sensitiveHidden,
            false,
            controlActive,
            voiceActive,
            mode
        );
    }

    static boolean shouldHideAmbientPillForSurface(
        boolean overlayWindowReady,
        boolean sensitiveHidden,
        boolean assistantForegroundHidden,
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
        if (assistantForegroundHidden) return true;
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

    enum PillAction { OPEN, ACTIONS, TYPE, TALK, SEND }

    enum AssistSource { PILL, QUICK_SETTINGS, TRUSTED }

    record AssistEntry(String token, AssistSource source, PillAction action, long expires,
        AlphaOverlayChatClient.ScreenSnapshot openingScreen, String initialQuery, AppAsk appAsk) {}

    private enum Submission { TYPED, SPOKEN, SUGGESTED }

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
                AlphaAccessibilityService.interruptForScreenOff();
                cancelAssistEntry();
                keyguardHidden = true;
                interactionGeneration.incrementAndGet();
                brokerForegroundVisit.incrementAndGet();
                mainHandler.post(() -> {
                    AlphaVoiceContinuation.abort(takePendingVoiceHandoff());
                    pickerHidden = false;
                    if (screenConsentHidden) AlphaScreenContextActivity.cancel();
                    AlphaOverlayAttachments.clearPickerSession();
                    clearPendingExpand();
                    stopVoiceForProtectedOrLockedState();
                    dismissStandaloneReviewCards();
                    if (mode == Mode.SHEET) collapseSheet();
                    else endAssist();
                    applyVisibilityState();
                });
            } else if (Intent.ACTION_USER_PRESENT.equals(action) || Intent.ACTION_USER_UNLOCKED.equals(action)
                    || Intent.ACTION_SCREEN_ON.equals(action)) {
                mainHandler.post(() -> {
                    restoreAwakeSurface();
                    if (rootView == null && keyguardHidden) scheduleKeyguardPoll();
                    if (!keyguardHidden && Intent.ACTION_USER_PRESENT.equals(action)) chatClient.warmResident();
                });
            }
        }
    };

    private record DraftBinding(AlphaAgentService.Session owner, AlphaOverlayChatClient.DraftRoute route) {
        Slot slot() {
            if (!route.handed().isEmpty() || route.forked()) return null;
            if (route.conversation().isEmpty()) return route.fresh() ? new Slot(owner, "", "") : null;
            return route.room().isEmpty() || route.epoch() != owner.epoch() ? null
                : new Slot(owner, route.conversation(), route.room());
        }
    }

    private record ChatOrigin(long generation, Object presentation, long revision, DraftBinding binding) {}
    private record BrowserTicket(String token, ChatOrigin origin, long startedAt, boolean claimed) {}
    private BrowserTicket browserTicket;
    private record ResetTicket(String token, ChatOrigin origin, long expires) {}
    private ResetTicket resetTicket;
    private static final int HISTORY_LIMIT = 25;
    private static final int SAVED_TEXT_LIMIT = 65_536;
    private final java.util.Map<Slot, RehostDraft> conversationDrafts = new java.util.HashMap<>();
    private long pickerGeneration;

    private record RehostDraft(DraftBinding binding, String text, int start, int end, AlphaOverlayDraftStore.Copy backup) {}
    private final AlphaOverlayDraftStore secureDrafts;
    private AlphaOverlayDraftStore.Copy activeBackup;

    private record PendingExpand(
        String initialQuery,
        PillAction action,
        AlphaVoiceInteractionSession.CoreAssistVisit visit,
        AlphaOverlayChatClient.ScreenSnapshot openingScreen,
        long expires,
        long generation,
        RehostDraft draft,
        AppAsk appAsk
    ) {}

    private final Supplier<AlphaAgentService.Session> servingSession;
    private DraftBinding draftBinding;
    private AlphaAccessibilityService accessibilityHost;
    private Context fallbackServiceHost;
    private WindowManager activeWindowManager;
    private int activeWindowType;
    private View rootView;
    private WindowManager.LayoutParams layoutParams;
    private FrameLayout sheetWindowRoot;
    private WindowManager.LayoutParams sheetLayoutParams;
    private boolean retrySheetLayout;
    private volatile boolean sheetWindowAttached;
    private long windowHandoverGeneration;
    private View pendingWindowHandoverTarget;
    private ViewTreeObserver.OnPreDrawListener pendingWindowHandoverPreDraw;
    private Runnable pendingWindowHandoverFallback;
    private OnBackInvokedCallback backInvokedCallback;
    private View backCallbackHostView;
    private PendingExpand pendingExpand;
    private final Runnable expirePendingExpand = this::clearPendingExpand;
    private Runnable pendingVoiceHandoff;
    private ResultReceiver pendingFinalWords;
    private final Runnable expireVoiceHandoff = this::clearPendingVoiceHandoff;

    private FrameLayout pillRingFrame;
    private LinearLayout pillContainer;
    private FrameLayout pillCenterSlot;
    private LinearLayout pillContentRow;
    private FrameLayout pillMarkBadge;
    private ImageView pillMarkIcon;
    private View pillActiveDot;
    private AlphaDockWaveformView pillWaveform;
    private AlphaShimmerLabelView pillLabel;
    private ImageButton pillChatActions;
    private ImageButton pillKeyboardButton;
    private ImageButton pillMuteButton;
    private ImageButton pillPauseButton;
    private ImageButton pillMicButton;
    private View pillCancelButton;
    private TextView pillCancelText;
    private ImageView pillCancelIcon;
    private ObjectAnimator breathingRingAnimator;
    private ValueAnimator pillWidthAnimator;
    private ValueAnimator dockYAnimator;
    private float pendingMorphStartTranslationY;
    private int pendingMorphStartHeightPx;
    private int pendingMorphStartVisualHeightPx;
    private int pendingMorphTargetHeightPx;
    private int pendingMorphTargetBorderColor;
    private int pendingMorphTargetBorderStrokePx;
    private Drawable pendingMorphFinalBackground;
    private int lastPillTargetWidthPx;
    private int lastPillCenterKind = -1;

    private static final class MessageEntry {
        final String id;
        final boolean user;
        final long turn;
        String text;
        final ViewGroup container;
        final AlphaShimmerLabelView bubble;
        LinearLayout progressContainer;
        String progressCue = "";
        boolean hasReplyText;
        boolean isErrorNotice;
        boolean calendarAnswered;
        LinearLayout cardsContainer;
        LinearLayout actionsBar;
        TextView readAloudAction;
        ImageView readAloudIcon;

        MessageEntry(String id, boolean user, String text, ViewGroup container, AlphaShimmerLabelView bubble, long turn) {
            this.turn = turn;
            this.id = id;
            this.user = user;
            this.text = text;
            this.container = container;
            this.bubble = bubble;
        }

        void showReplyText(boolean show) {
            int visibility = show ? View.VISIBLE : View.GONE;
            bubble.setVisibility(visibility);
            if (!user && bubble.getParent() instanceof View row && row != container) row.setVisibility(visibility);
        }
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    private record RetryScope(long generation, AlphaAgentService.Session owner, AlphaOverlayChatClient.DraftRoute route) {
        boolean owns(DraftBinding binding) {
            return binding == null ? owner == null : binding.owner().equals(owner) && binding.route().turn() == route.turn();
        }

        boolean follows(RetryScope sent) {
            return sent != null && generation == sent.generation && (sent.owner == null || sent.owner.equals(owner))
                && (sent.route.conversation().isEmpty() || (sent.route.conversation().equals(route.conversation())
                    && sent.route.room().equals(route.room())));
        }
    }

    private record TurnDraft(
        String prompt,
        String quote,
        List<AlphaOverlayAttachments.AttachmentItem> attachments,
        RetryScope sent
    ) {}

    private FrameLayout sheetScrim;
    private LinearLayout sheetCard;
    private LinearLayout sheetFooterContainer;
    private boolean compactKeyboard;
    private int sheetLayoutParamsUpdateCount;
    private boolean sheetRising;
    private FrameLayout sheetHeaderRow;
    private FrameLayout sheetGrabberWrap;
    private View sheetGrabberBar;
    private View hideSheetControl;
    private ImageButton sheetHistoryButton;
    private ImageButton sheetExpandButton;
    private ImageButton sheetCollapseButton;
    private FrameLayout sheetHeaderMarkBadge;
    private TextView sheetPrivacyBadge;
    private LinearLayout attachMediaSheet;
    private List<LinearLayout> ownerAttachmentTiles = List.of();
    private LinearLayout attachScreenshotTile;
    private Button screenContextButton;
    private Button screenshotChoice;
    private boolean screenConsentHidden;
    private LinearLayout attachSearchTile;
    private TextView historyNewChat;
    private ImageButton historyClose;
    private LinearLayout sheetSearchBar;
    private EditText sheetSearchInput;
    private TextView sheetSearchCount;
    private ImageButton sheetSearchPrevButton;
    private ImageButton sheetSearchNextButton;
    private ImageButton sheetSearchCloseButton;
    private LinearLayout sheetHistoryPanel;
    private TextView sheetHistoryStatus;
    private LinearLayout sheetHistoryList;
    private long sheetHistoryGeneration;
    private long historyNoticeRevision;
    private int pendingHistoryPosition = -1;
    private HorizontalScrollView pendingAttachmentsScroll;
    private LinearLayout pendingAttachmentsRow;
    private LinearLayout quoteEditBar;
    private View quoteEditAccent;
    private TextView quoteEditLabel;
    private ImageButton quoteEditDismiss;
    private LinearLayout composerBar;
    private ImageButton attachButton;
    private LinearLayout sheetVoiceBar;
    private AlphaDockWaveformView sheetVoiceWaveform;
    private TextView sheetVoiceLabel;
    private boolean voiceConnecting;
    private ImageButton sheetVoiceMuteButton;
    private ImageButton sheetVoicePauseButton;
    private ImageButton sheetVoiceStopButton;
    private TextView leaseDenyButton;
    private TextView leaseAllowButton;
    private LinearLayout screenPreviewChipRow;
    private TextView screenPreviewChipLabel;
    private ImageButton screenPreviewDismissBtn;
    private AlphaShimmerLabelView voiceStatusView;
    private LinearLayout leaseBar;
    private LinearLayout leaseActions;
    private TextView leasePromptText;
    private TranscriptScroll messagesScroll;
    private LinearLayout messagesList;
    private EditText inputField;
    private HorizontalScrollView editActions;
    private ImageButton sendButton;

    private AlphaShimmerLabelView activeAssistantBubble;
    private MessageEntry activeAssistantEntry;
    private TurnDraft activeTurnDraft;
    private record TypedTurn(RetryScope sent, long turn, String prompt, AlphaOverlayChatClient.TurnError notice) {
        boolean matches(RetryScope current) {
            return current != null && current.follows(sent) && current.route().turn() == turn
                && !current.route().conversation().isEmpty() && new DraftBinding(current.owner(), current.route()).slot() != null;
        }
    }
    private TypedTurn typedTurn;
    private RetryScope recoveredDraft;
    private RetryScope completedTypedChat;
    private TextView voiceInterimBubble;
    private TextView stopNotice;
    private final List<MessageEntry> messageEntries = new ArrayList<>();

    // spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"
    private record Question(AlphaAgentService.Session owner, String id) {}
    private record ChoiceRow(LinearLayout view, AlphaOverlayRichText.ShareChoice choice) {}
    private record ReplyChoices(MessageEntry entry, RetryScope scope, ComposerVisit visit, List<ChoiceRow> rows) {}
    private record ChoiceAnswer(ReplyChoices offer, ChoiceRow row, String value, View button) {}
    private final Set<Question> answeredQuestions = new java.util.HashSet<>();
    private ReplyChoices replyChoices;
    private final List<AlphaOverlayAttachments.AttachmentItem> pendingAttachments = new ArrayList<>();
    private String quotedMessageText = "";
    private String editingMessageId = "";
    private String expandedActionsMessageId = "";
    private String readingAloudMessageId = "";
    private String sheetSearchQuery = "";
    private final List<MessageEntry> sheetSearchMatches = new ArrayList<>();
    private int sheetSearchMatchIndex = -1;
    private volatile AlphaOverlaySheetPhysics.SheetDetent sheetDetent = AlphaOverlaySheetPhysics.SheetDetent.HALF;
    private float rememberedSheetShare = 0f;
    private int currentSheetHeightPx = 0;
    private boolean sheetDragging;
    private boolean sheetDismissing;
    private float currentScrimAlphaFraction = 1f;
    private GradientDrawable sheetCardBg;
    private int lastSheetBgRadiusPx = -1;
    private int lastSheetBgStrokePx = -1;
    private int lastSheetBgFillColor;
    private int lastSheetBgBorderColor;
    private ValueAnimator sheetHeightAnimator;
    private final SheetDragController sheetDragController = new SheetDragController();
    private boolean pickerHidden;
    private boolean screenshotHidOverlay;
    private volatile Object screenshotRequest;
    private long screenshotDraftStarted;
    private long lastSavedCapture = -1;
    private volatile AlphaOverlayChatClient.ScreenSnapshot capturedScreen;
    private volatile AlphaVoiceInteractionSession.CoreAssistVisit coreAssistVisit;
    private AssistEntry assistEntry;
    private LinearLayout screenReviewRow;
    private TextView screenReviewQueueBadge;
    private Consumer<Boolean> pendingScreenReview;
    private String pendingReviewId;
    private boolean pendingScreenReviewRequiresCoreVisit;
    private ReviewRequest presentedReview;
    private View standaloneReviewWindow;
    private WindowManager standaloneReviewWindowManager;
    private TextView standaloneReviewQueueBadge;
    private ReviewRequest presentedStandaloneReview;
    private Consumer<Boolean> pendingStandaloneReview;
    private String pendingStandaloneReviewId;
    private final ArrayDeque<ReviewRequest> queuedStandaloneReviews = new ArrayDeque<>();
    private final ArrayDeque<ReviewRequest> queuedReviews = new ArrayDeque<>();
    private static final int MAX_PREVIOUSLY_PRESENTED_REVIEWS = 128;
    private final Set<String> previouslyPresentedReviewIds = new java.util.LinkedHashSet<>();
    private final java.util.Map<String, String> suppressedReviewOwnerConversations = new java.util.LinkedHashMap<>();
    private volatile java.util.concurrent.CountDownLatch pendingBackCollapseLatch;
    private Object screenFocusYield;
    private Object externalScreenReveal;
    private volatile Mode mode = Mode.HIDDEN;
    private volatile Object sheetPresentation;
    private volatile WindowRead pendingScreenRefresh;
    /** Retains only the presentation token across an unavailable window. */
    private Object followingPresentation;
    private AppMode foregroundAppMode = AppMode.STANDARD;
    private volatile String foregroundPackage = "";
    private volatile String foregroundActivity = "";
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
    private record VoicePreview(DraftBinding binding, String words) {}
    private VoicePreview voicePreview;
    private long composerRevision;
    private volatile boolean seeScreenEnabled;
    private volatile Object screenConsent = new Object();
    private volatile boolean keyguardHidden;
    private volatile boolean sensitiveHidden;
    private volatile boolean setupHidden;
    private volatile boolean protectedForeground;
    private boolean systemOverlayHidden;
    private boolean recentsSystemUiHidden;
    private boolean intentResolverHidden;
    private boolean envSystemOverlayHidden;
    private AlphaAccessibilityService.VolumeRail volumeRail;
    private Region sheetTouchRegion;
    private boolean envHideAnimating;
    private boolean externalImeVisible;
    private boolean bottomInteractiveControls;
    private AlphaAccessibilityService.BottomControls fixedControls;
    private boolean dockStowed;
    private long unstowedAppBarVisit;
    private SheetKeyboardRequest pendingKeyboard;
    private Runnable pendingEnvRestoreTask;
    private Runnable pendingPlacementSettleTask;
    private long dockAnchorTransitionGen;
    private boolean dockAnchorTransitionActive;
    private boolean lastRenderedWideBar = true;
    private boolean lastRenderedVoiceBar;
    private boolean pillMotionInitialized;
    private volatile boolean assistantForegroundHidden;
    private volatile boolean sheetOverAssistant;
    private volatile boolean foregroundConfirmed;
    private boolean pendingTransientSurface;
    private boolean dodging;
    private boolean turnInFlight;
    private final AtomicLong interactionGeneration = new AtomicLong();
    private final AtomicLong brokerForegroundVisit = new AtomicLong();
    private final AtomicLong uiTurnEpoch = new AtomicLong();
    private Insets displayBars = Insets.NONE;
    private int navBottomInsetPx;
    private int statusTopInsetPx;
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
    private boolean textObserverRegistered;
    private float textFactor = 1f;
    private final ContentObserver textObserver = new ContentObserver(mainHandler) {
        @Override public void onChange(boolean selfChange) {
            updateTextSize();
        }
    };

    private void updateTextSize() {
        int percent = AlphaDisplayRequest.readTextSize(appContext);
        textFactor = percent > 0 ? percent / 100f : 1f;
        if (inputField != null) inputField.setTextSize(TypedValue.COMPLEX_UNIT_SP, COMPOSER_SP * textFactor);
        if (sheetSearchInput != null) sheetSearchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, SEARCH_SP * textFactor);
        if (voiceInterimBubble != null) voiceInterimBubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textFactor);
        for (MessageEntry row : messageEntries) row.bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textFactor);
    }
    private final ContentObserver setupObserver = new ContentObserver(mainHandler) {
        @Override public void onChange(boolean selfChange) {
            if (fallbackServiceHost != null && accessibilityHost == null) refreshFallbackSurface();
        }
    };
    private final ContentObserver themeObserver = new ContentObserver(mainHandler) {
        @Override public void onChange(boolean selfChange) {
            refreshThemePalette();
            refreshSeeScreenPreference();
            refreshHomeWidgets();
        }

        @Override public void onChange(boolean selfChange, Uri uri) {
            refreshThemePalette();
            refreshSeeScreenPreference();
            refreshHomeWidgets();
        }
    };
    private Runnable restoreDodgeTask;
    private Runnable keyguardPollTask;

    private AlphaFloatingOverlayController(Context context) {
        this(context, null);
    }

    AlphaFloatingOverlayController(Context context, Supplier<AlphaAgentService.Session> servingSession) {
        this.appContext = context.getApplicationContext();
        this.servingSession = servingSession != null ? servingSession : () -> AlphaAgentService.servingSession(appContext);
        this.chatClient = new AlphaOverlayChatClient(this.appContext, this, null, null, null, this.servingSession);
        this.secureDrafts = new AlphaOverlayDraftStore(appContext, chatClient);
        this.keyguardHidden = isDeviceLocked();
        this.customPosition = AlphaDockLayoutPolicy.load(this.appContext);
        AlphaAccessibilityService.setOverlayLifecycleListener(this);
        AlphaUiControlExecutor.setOverlayBridge(this);
        registerScreenReceiver();
        // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
        // Settings can finish its welcome flow before Android finishes provisioning.
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            try {
                appContext.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(SETTING_USER_SETUP_COMPLETE), false, setupObserver);
            } catch (RuntimeException unavailable) {
                // Screen wake and the next assist also recheck setup.
            }
        }
        registerThemeObserver();
        this.appContext.registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration changed) {
                mainHandler.post(AlphaFloatingOverlayController.this::onDisplayConfigurationChanged);
            }

            @Override public void onLowMemory() {
            }
        });
    }

    private void onDisplayConfigurationChanged() {
        refreshThemePalette();
        updateTextSize();
        if (rootView == null) return;
        displayBars = readDisplayBars(activeWindowManager);
        navBottomInsetPx = displayBars.bottom;
        statusTopInsetPx = displayBars.top;
        if (mode == Mode.SHEET) {
            activeSheetHostView().requestApplyInsets();
            return;
        }
        rootView.requestApplyInsets();
        updatePillAppearance(false);
        updateWindowParamsForCurrentMode(false);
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

    /** Attaches {@link AlphaFloatingOverlayService} as the {@code TYPE_APPLICATION_OVERLAY} host used while accessibility is off. */
    public void attachFallbackService(Context serviceContext) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || serviceContext == null) return;
        mainHandler.post(() -> {
            fallbackServiceHost = serviceContext;
            refreshFallbackSurface();
        });
    }

    private void restoreAwakeSurface() {
        if (fallbackServiceHost != null && accessibilityHost == null) {
            refreshFallbackSurface();
            return;
        }
        keyguardHidden = isDeviceLocked();
        if (!keyguardHidden && accessibilityHost != null) accessibilityHost.refreshOverlayForeground();
        if (rootView == null && !keyguardHidden) ensureWindowAttached();
        else applyVisibilityState();
    }

    private void refreshFallbackSurface() {
        keyguardHidden = isDeviceLocked();
        setupHidden = isCurrentSurfaceOnboarding(foregroundPackage, foregroundActivity);
        if (setupHidden) {
            AlphaVoiceContinuation.abort(takePendingVoiceHandoff());
            clearPendingExpand();
            stopVoiceForProtectedOrLockedState();
            if (mode == Mode.SHEET) collapseSheet();
        }
        if (rootView == null
            && !isSensitiveHidden()
            && (!isAssistantSurfaceActive() || pendingExpand != null || controlActive || isVoiceSessionActive())) {
            ensureWindowAttached(pendingExpand != null);
        } else {
            applyVisibilityState();
        }
        flushPendingExpandIfAttached();
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    void onVoiceHostDestroyed(AlphaFloatingOverlayService service) {
        AlphaVoiceContinuation.abort(takePendingVoiceHandoff());
        stopVoiceForProtectedOrLockedState();
        detachFallbackService(service);
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    void onVoiceCallStarted() {
        AlphaVoiceContinuation.abort(takePendingVoiceHandoff());
        if (assistEntry != null && assistEntry.action() == PillAction.TALK) cancelAssistEntry();
        if (pendingExpand != null && pendingExpand.action() == PillAction.TALK) clearPendingExpand();
        chatClient.interruptVoiceForCall();
        if (mode == Mode.VOICE_ACTIVE) setMode(restingMode(), false);
    }

    /** Detaches {@link AlphaFloatingOverlayService} when the service stops. */
    public void detachFallbackService(Context serviceContext) {
        mainHandler.post(() -> {
            if (fallbackServiceHost == serviceContext) {
                dismissStandaloneReviewCards();
                fallbackServiceHost = null;
                if (activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
                    if (accessibilityHost == null) detachWindow();
                    else detachForHostChange();
                }
                ensureWindowAttached(pendingExpand != null);
                flushPendingExpandIfAttached();
            }
        });
    }

    /** Expands the Ask Alpha sheet from {@code ROLE_ASSISTANT}, voice trigger, or external assist gesture. */
    public void expandFromAssist(String entrySource, String initialQuery, boolean startVoice) {
        expandFromAssist(initialQuery, startVoice ? PillAction.TALK : PillAction.TYPE, null);
    }

    /**
     * Prints what Ask Alpha shows, for {@code dumpsys}: its mode, placement, window and the screen bounds of the sheet
     * and its controls, never what the conversation says.
     */
    void dumpState(PrintWriter out) {
        out.println("mode=" + mode + " placement=" + (activePlacement == null ? "none" : activePlacement.placement())
            + " stowed=" + isDockStowed() + " windowType=" + activeWindowType + " sheetDetent=" + sheetDetent);
        out.println("turnInFlight=" + turnInFlight + " voiceListening=" + voiceListening + " voiceSpeaking=" + voiceSpeaking
            + " voicePaused=" + voicePaused + " controlActive=" + controlActive);
        out.println("dock=" + screenBounds(pillContainer) + " sheet=" + screenBounds(mode == Mode.SHEET ? sheetCard : null)
            + " composer=" + screenBounds(mode == Mode.SHEET ? inputField : null)
            + " expand=" + screenBounds(mode == Mode.SHEET ? sheetExpandButton : null));
        if (BuildConfig.DEBUG) {
            var screen = capturedScreen;
            boolean ready = mode == Mode.SHEET && canCaptureScreenshotNow();
            boolean active = ready && screen != null && screen.packageName.equals(foregroundPackage);
            boolean capturing = attachScreenshotTile != null && attachScreenshotTile.isShown() && attachScreenshotTile.isEnabled();
            var remove = pendingAttachments.size() == 1 && pendingAttachmentsRow != null
                ? pendingAttachmentsRow.findViewWithTag(AlphaOverlayAttachments.class) : null;
            out.println("fixedControls=" + (fixedControls != null && foregroundPackage.equals(fixedControls.owner()))
                + " dockMarginDp=" + (activePlacement != null ? activePlacement.yMarginDp() : -1));
            out.println("setupHidden=" + setupHidden + " keyguardHidden=" + keyguardHidden
                + " systemSheetHidden=" + AlphaContextRegistryService.hasForegroundSystemSheet()
                + " foregroundConfirmed=" + foregroundConfirmed
                + " signedForeground=" + AlphaContextRegistryService.hasSignedForegroundVisit()
                + " fallbackBound=" + (fallbackServiceHost != null)
                + " overlayPermission=" + Settings.canDrawOverlays(appContext));
            out.println("seeScreen=" + seeScreenEnabled + " screenReady=" + ready + " screenCurrent=" + active
                + " screenOwned=" + (active && screen.ownedDirectActionApp)
                + " accessibility=" + (AlphaAccessibilityService.live() != null)
                + " residentServing=" + (ai.eliza.os.agent.AgentService.channel().policy().servingEpoch() > 0L));
            boolean current = screen != null && screen.packageName.equals(foregroundPackage);
            out.println("screenMatched=" + current + " screenWindow=" + (current && screen.primaryWindowId >= 0)
                + " screenRestricted=" + (current && chatClient.isScreenProtectedOrBlocked(screen))
                + " screenPublished=" + (current && screen.browserPage != null && screen.browserPage.publication() > 0)
                + " screenFollowing=" + (sheetPresentation != null && followingPresentation == sheetPresentation));
            out.println("recorderStarted=" + chatClient.recorderStarted() + " recorderReleased=" + chatClient.recorderReleased()
                + " handoffConfirmed=" + chatClient.handoffConfirmed() + " voiceGeneration=" + chatClient.voiceGeneration()
                + " handoffHasWords=" + chatClient.handoffHasWords()
                + " handoffPending=" + chatClient.handoffPending() + " turnGeneration=" + uiTurnEpoch.get());
            if (BuildConfig.ALPHA_CORE_HEADLESS) {
                var tag = pillCancelButton == null ? null : pillCancelButton.getTag(R.id.alpha_overlay_cancel_control);
                out.println("dockStopPending=" + (tag instanceof DockVoiceStop stop
                    && stop.voice() == chatClient.voiceGeneration() && stop.interaction() == interactionGeneration.get()
                    ? Boolean.toString(stop.pending()) : "none"));
            }
            var visit = coreAssistVisit;
            var target = new ComponentName(foregroundPackage, foregroundActivity);
            var flags = AlphaOverlayChatClient.contextFlags(
                AlphaContextRegistryService.currentActiveContextJson(), target.getPackageName());
            out.println("screenActivityKnown=" + !target.getClassName().isBlank()
                + " screenPolicyBlocked=" + AlphaControlPolicy.isBlockedTarget(target.getPackageName(), target.getClassName())
                + " screenSnapshotBlocked=" + (current && screen.blockedTarget)
                + " screenSnapshotProtected=" + (current && screen.protectedScreen)
                + " screenContextPresent=" + flags.present() + " screenContextMatched=" + flags.matched()
                + " screenContextSensitive=" + flags.sensitive()
                + " screenNeedsControls=" + AlphaNativeScreen.requiresAppControls(target)
                + " screenControlTarget=" + (visit != null && visit.debugControlTarget(target)));
            out.println("assistVisit=" + (visit != null) + " admitted=" + (visit != null && visit.hasAdmittedOwnedApp())
                + " initialAssistOpen=" + (visit != null && visit.initialAssistOpen())
                + " refreshing=" + (pendingScreenRefresh != null));
            out.println("localAssistant=" + (visit != null && visit.open() && visit.localAssistant())
                + " assistantDeferred=" + (visit != null && visit.deferredAssistantIdentity()));
            boolean splitOwner = AlphaContextRegistryService.splitSheetOwnsRestingDock();
            out.println("splitDockOwner=" + splitOwner
                + " splitDockPolicyBlocked=" + (splitOwner && AlphaControlPolicy.isBlockedTarget(NATIVE_OVERLAY_PACKAGE, null)));
            out.println("composerBusy=" + composerBusy() + " attachments=" + pendingAttachments.size()
                + " attach=" + screenBounds(attachButton) + " capture=" + screenBounds(attachScreenshotTile)
                + " captureEnabled=" + capturing + " screenshotChoice=" + screenshotChoiceBounds(active)
                + " remove=" + screenBounds(remove));
            out.println("interactionGeneration=" + interactionGeneration.get() + " composerRevision=" + composerRevision
                + " servingEpoch=" + ai.eliza.os.agent.AgentService.channel().policy().servingEpoch());
            View talk = mode == Mode.SHEET ? sendButton : pillMicButton;
            out.println("talk=" + screenBounds(talk != null && talk.isEnabled() && "Talk".equals(talk.getContentDescription())
                ? talk : null) + " stop=" + screenBounds(isVoiceSessionActive() && !controlActive
                ? (mode == Mode.SHEET ? sheetVoiceStopButton : pillCancelButton) : null));
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    private record CalendarProbe(Object presentation, long visit, long epoch, long sampled, boolean current, boolean available) {}
    private CompletableFuture<CalendarProbe> calendarProbe;

    void dumpCalendarVisibility(PrintWriter out) {
        Object presentation = sheetPresentation;
        long visit = brokerForegroundVisit.get();
        long epoch = ai.eliza.os.agent.AgentService.channel().policy().servingEpoch();
        if (!BuildConfig.DEBUG || presentation == null || mode != Mode.SHEET || turnInFlight || epoch <= 0
            || !"ai.alphacompute.native.calendar".equals(foregroundPackage) || isDeviceLocked() || isSensitiveHidden()) return;
        out.println("calendarControlBlocked=" + AlphaControlPolicy.isBlockedTarget(foregroundPackage, foregroundActivity)
            + " calendarNoSnapshot=" + (capturedScreen == null));
        if (calendarProbe != null) {
            if (!calendarProbe.isDone()) return;
            var sample = calendarProbe.getNow(null);
            if (sample != null && sample.presentation() == presentation && sample.visit() == visit && sample.epoch() == epoch
                && SystemClock.elapsedRealtime() - sample.sampled() <= 5000L) {
                out.println("calendarCurrent=" + sample.current() + " calendarAvailable=" + sample.available()
                    + " calendarSample=" + sample.sampled());
            }
        }
        calendarProbe = CompletableFuture.supplyAsync(() -> {
            var source = captureCalendarRead();
            boolean current = source != null && source.current().getAsBoolean();
            boolean available = current && source.availability().getAsBoolean() && source.current().getAsBoolean();
            return new CalendarProbe(presentation, visit, epoch, SystemClock.elapsedRealtime(), current, available);
        }).exceptionally(unavailable -> null);
    }

    private String screenshotChoiceBounds(boolean active) {
        Button choice = screenshotChoice;
        if (!BuildConfig.DEBUG || !active || !currentLeaseSource(sheetPresentation, capturedScreen)
            || !isRootVisible() || sheetDismissing || sheetDragging || controlActive || pendingLease != null
            || approvingLease || pendingScreenReview != null || turnInFlight || isVoiceSessionActive()
            || composerBusy() || !pendingAttachments.isEmpty() || isScreenshotTileBlockedOrFull()
            || !shownOnSheet(choice) || !choice.isEnabled() || !choice.hasOnClickListeners()
            || !choice.hasWindowFocus() || !shownOnSheet(screenContextButton)
            || choice.getParent() != attachMediaSheet || screenContextButton.getParent() != attachMediaSheet
            || choice.getWindowToken() != sheetCard.getWindowToken()) return "none";
        Rect target = new Rect();
        Rect consent = new Rect();
        if (!choice.getGlobalVisibleRect(target) || target.width() != choice.getWidth() || target.height() != choice.getHeight()
            || !screenContextButton.getGlobalVisibleRect(consent) || Rect.intersects(target, consent)) return "none";
        return screenBounds(choice);
    }

    private static String screenBounds(View view) {
        if (view == null || !view.isShown()) return "none";
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        return "[" + at[0] + "," + at[1] + "][" + (at[0] + view.getWidth()) + "," + (at[1] + view.getHeight()) + "]";
    }

    /** Opens the sheet over an Alpha app that asked on the owner's behalf, sending its prompt, or starting voice when it has none. */
    void askFromApp(String prompt, boolean startVoice, AppAsk appAsk) {
        String cleaned = prompt == null ? "" : prompt.trim();
        PillAction action = !cleaned.isEmpty() ? PillAction.SEND : startVoice ? PillAction.TALK : PillAction.OPEN;
        String query = cleaned.isEmpty() ? null : cleaned;
        if (!requestTrustedAssist(query, action, appAsk)) expandFromAssist(query, action, null, null, appAsk);
    }

    boolean requestTrustedAssist(String query, PillAction action) {
        return requestTrustedAssist(query, action, null);
    }

    private boolean requestTrustedAssist(String query, PillAction action, AppAsk appAsk) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Build.VERSION.SDK_INT < 33 || Looper.myLooper() != Looper.getMainLooper()
            || !AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext) || isDeviceLocked()) return false;
        return requestAssistEntry(AssistSource.TRUSTED, action, SystemClock.uptimeMillis() + ASSIST_ENTRY_TTL_MS, query, appAsk);
    }

    private boolean pillVisible() {
        return (mode == Mode.PILL || mode == Mode.VOICE_ACTIVE) && rootView != null && rootView.isShown() && !isDeviceLocked();
    }

    boolean hasAssistEntry(String token) {
        return assistEntry != null && assistEntry.token().equals(token)
            && SystemClock.uptimeMillis() < assistEntry.expires() && !isDeviceLocked()
            && (assistEntry.appAsk() == null || assistEntry.appAsk().current(servingSession))
            && (assistEntry.source() != AssistSource.PILL || pillVisible());
    }

    boolean hasPendingAssistEntry() {
        return assistEntry != null && hasAssistEntry(assistEntry.token());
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
        cancelPendingPlacementSettle();
        dockStowed = false;
        if (Build.VERSION.SDK_INT < 33 || !pillVisible()) {
            expandFromAssist(null, action, null);
            return;
        }
        requestAssistEntry(AssistSource.PILL, action, SystemClock.uptimeMillis() + ASSIST_ENTRY_TTL_MS);
    }

    private void startInPlaceDockVoice() {
        if (isDeviceLocked() || isSensitiveHidden() || externalImeVisible) return;
        cancelPendingPlacementSettle();
        dockStowed = false;
        cancelDockAnchorTransition();
        if (rootView == null) {
            ensureWindowAttached(true);
        }
        chatClient.onSheetVisible();
        chatClient.toggleAmbientVoiceInput(this::deliverAmbientVoice);
        if (rootView != null && mode != Mode.SHEET && mode != Mode.VOICE_ACTIVE && isVoiceSessionActive()) {
            setMode(Mode.VOICE_ACTIVE, false);
        } else {
            updatePillAppearance();
        }
    }

    private boolean canStowDock() {
        return mode == Mode.PILL && !controlActive && !isVoiceSessionActive() && currentAppMode() != AppMode.CAMERA;
    }

    private boolean cameraHidesDock() {
        return mode == Mode.PILL && !controlActive && !isVoiceSessionActive() && currentAppMode() == AppMode.CAMERA;
    }

    /**
     * Whether Ask Alpha rests as the small white pill: stowed by the owner, or over an app that draws its own bottom bar.
     * Voice and control show their bar while they run and leave the pill stowed for after.
     */
    private boolean isDockStowed() {
        return isDockStowed(AlphaContextRegistryService.currentForegroundAppBarVisit());
    }

    private boolean isDockStowed(long visit) {
        return canStowDock() && (dockStowed || (visit > 0L && visit != unstowedAppBarVisit));
    }

    private void stowDock() {
        if (!canStowDock() || isDockStowed()) return;
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        float startTranslationY = 0f;
        if (pillRingFrame != null) {
            pillRingFrame.animate().cancel();
            pillRingFrame.animate().setListener(null);
            startTranslationY = pillRingFrame.getTranslationY();
        }
        pendingMorphStartTranslationY = startTranslationY;
        dockStowed = true;
        updatePillAppearance();
        long yDur = AlphaOverlayMotion.resolveDuration(appContext, PILL_MORPH_DURATION_MS);
        animateDockWindowYIfNeeded(computeTargetWindowY(activePlacement), yDur);
    }

    private void unstowDock() {
        long visit = AlphaContextRegistryService.currentForegroundAppBarVisit();
        if (!isDockStowed(visit)) return;
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        float startTranslationY = 0f;
        if (pillRingFrame != null) {
            pillRingFrame.animate().cancel();
            pillRingFrame.animate().setListener(null);
            startTranslationY = pillRingFrame.getTranslationY();
        }
        pendingMorphStartTranslationY = startTranslationY;
        dockStowed = false;
        unstowedAppBarVisit = visit;
        updatePillAppearance();
        long yDur = AlphaOverlayMotion.resolveDuration(appContext, PILL_MORPH_DURATION_MS);
        animateDockWindowYIfNeeded(computeTargetWindowY(activePlacement), yDur);
    }

    private void requestAssistEntry(AssistSource source, PillAction action, long expires) {
        requestAssistEntry(source, action, expires, null, null);
    }

    private boolean requestAssistEntry(AssistSource source, PillAction action, long expires, String query, AppAsk appAsk) {
        var openingScreen = prepareExternalScreen(source != AssistSource.QUICK_SETTINGS);
        AssistEntry opening = new AssistEntry(UUID.randomUUID().toString(), source, action, expires, openingScreen, query, appAsk);
        assistEntry = opening;
        if (AlphaVoiceInteractionService.showScreenEntry(appContext, opening.token())) {
            mainHandler.postAtTime(() -> {
                if (assistEntry != opening) return;
                cancelAssistEntry();
                if (source == AssistSource.PILL && pillVisible()) expandFromAssist(null, action, null, opening.openingScreen(), null);
            }, opening.expires());
            return true;
        }
        cancelAssistEntry();
        if (source == AssistSource.PILL) expandFromAssist(null, action, null, opening.openingScreen(), null);
        return false;
    }

    AlphaOverlayChatClient.ScreenSnapshot prepareExternalScreen() {
        return prepareExternalScreen(true);
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private AlphaOverlayChatClient.ScreenSnapshot prepareExternalScreen(boolean capture) {
        if (rootView == null && !isDeviceLocked()) refreshSeeScreenPreference();
        return capture && seeScreenEnabled && mode != Mode.SHEET && !isDeviceLocked()
            ? chatClient.captureUnderlyingScreen(true) : null;
    }

    void expandFromAssist(String initialQuery, PillAction action, AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        expandFromAssist(initialQuery, action, visit, null, null);
    }

    void expandFromAssist(String initialQuery, PillAction action, AlphaVoiceInteractionSession.CoreAssistVisit visit,
        AlphaOverlayChatClient.ScreenSnapshot openingScreen, AppAsk appAsk) {
        long generation = interactionGeneration.get();
        long expires = SystemClock.elapsedRealtime() + PENDING_EXPAND_TTL_MS;
        mainHandler.post(() -> {
            if (generation != interactionGeneration.get() || SystemClock.elapsedRealtime() >= expires
                || (appAsk != null && !appAsk.current(servingSession))
                || splitAlreadyComposing(action, initialQuery, appAsk)
                || !AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext)) {
                if (visit != null) visit.dismiss();
                return;
            }
            if (visit != null && !visit.open()) return;
            clearPendingVoiceHandoff();
            clearPendingExpand();
            endAssist();
            coreAssistVisit = visit;
            keyguardHidden = isDeviceLocked();
            if (keyguardHidden || !canOpenAssist(visit)) {
                endAssist();
                applyVisibilityState();
                return;
            }
            sensitiveHidden = false;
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
                queuePendingExpand(new PendingExpand(initialQuery, action, visit, openingScreen, expires, generation, null, appAsk));
                if (serviceComing && !AlphaFloatingOverlayService.start(appContext)
                    && AlphaAccessibilityService.live() == null) {
                    clearPendingExpand();
                }
                return;
            }
            expandSheet(initialQuery, action, openingScreen, false, appAsk);
        });
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private boolean splitHidesFallback() {
        return BuildConfig.ALPHA_CORE_HEADLESS && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
            && accessibilityHost == null && AlphaContextRegistryService.splitSheetOwnsRestingDock();
    }

    private boolean splitAlreadyComposing(PillAction action, String query, AppAsk appAsk) {
        return appAsk == null && (action == PillAction.TYPE || action == PillAction.OPEN)
            && (query == null || query.isBlank()) && splitHidesFallback();
    }

    private boolean canOpenAssist(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        setupHidden = isCurrentSurfaceOnboarding(foregroundPackage, foregroundActivity);
        return !setupHidden && (!sensitiveHidden
            || (!protectedForeground && visit != null && NATIVE_OVERLAY_PACKAGE.equals(foregroundPackage)));
    }

    private void queuePendingExpand(PendingExpand request) {
        pendingExpand = request;
        mainHandler.postDelayed(expirePendingExpand, Math.max(0L, request.expires() - SystemClock.elapsedRealtime()));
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
        RehostDraft draft = queued.draft();
        if (draft != null && (keyguardHidden || protectedForeground || isSensitiveHidden() || inputField == null || composerBusy()
            || AlphaControlPolicy.isBlockedTarget(foregroundPackage, foregroundActivity) || !draft.binding().equals(currentDraftBinding()))) {
            pendingTransientSurface = false;
            applyVisibilityState();
            return;
        }
        if (keyguardHidden || !canOpenAssist(queued.visit()) || queued.generation() != interactionGeneration.get()
            || (queued.appAsk() != null && !queued.appAsk().current(servingSession))
            || (draft == null && splitAlreadyComposing(queued.action(), queued.initialQuery(), queued.appAsk()))
            || SystemClock.elapsedRealtime() >= queued.expires() || !AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext)) {
            if (queued.visit() != null) queued.visit().dismiss();
            pendingTransientSurface = false;
            applyVisibilityState();
            return;
        }
        sensitiveHidden = false;
        endAssist();
        coreAssistVisit = queued.visit();
        if (draft != null) {
            EditText field = inputField;
            field.setText(draft.text());
            if (field != inputField || !draft.binding().equals(draftBinding) || queued.generation() != interactionGeneration.get()
                || isDeviceLocked()) {
                field.setText("");
                pendingTransientSurface = false;
                applyVisibilityState();
                return;
            }
            activeBackup = draft.backup();
            if (draft.start() >= 0 && draft.end() >= 0) field.setSelection(
                Math.min(field.length(), draft.start()), Math.min(field.length(), draft.end()));
        }
        expandSheet(queued.initialQuery(), queued.action(), queued.openingScreen(), draft != null, queued.appAsk());
    }

    private void clearPendingExpand() {
        PendingExpand queued = takePendingExpand();
        if (queued != null && queued.visit() != null) {
            queued.visit().dismiss();
        }
    }

    void endAssist(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        AlphaAccessibilityService.clearAssistWebUri();
        if (pendingExpand != null && pendingExpand.visit() == visit) {
            takePendingExpand();
            return;
        }
        if (coreAssistVisit != visit) return;
        if (visit != null && visit.localAssistant()) stopVoiceForProtectedOrLockedState();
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

    boolean allowsAssistScreenshot(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        return coreAssistVisit == visit && isSheetExpanded() && seeScreenEnabled && !isDeviceLocked() && !isSensitiveHidden();
    }

    void onAssistScreenStateChanged(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        mainHandler.post(() -> {
            if (coreAssistVisit == visit) updateAttachScreenshotTileState();
        });
    }

    boolean isSheetDismissing() {
        return sheetDismissing;
    }

    AlphaOverlaySheetPhysics.SheetDetent currentSheetDetent() {
        return sheetDetent;
    }

    int currentSheetHeightPx() {
        return currentSheetHeightPx;
    }

    /** Retire replaced recordings and warm the new resident while the floating assistant is available. */
    public void onResidentReady() {
        mainHandler.post(chatClient::onResidentReady);
    }

    @Override public AlphaOverlayChatClient.ChatHeight chatHeight() {
        if (keyguardHidden || isSensitiveHidden() || protectedForeground) return null;
        return switch (mode) {
            case SHEET -> switch (sheetDetent) {
                case FULL -> AlphaOverlayChatClient.ChatHeight.FULL;
                case HALF -> AlphaOverlayChatClient.ChatHeight.SHEET;
                case COLLAPSED -> null;
            };
            case VOICE_ACTIVE -> AlphaOverlayChatClient.ChatHeight.BAR;
            case PILL -> AlphaOverlayChatClient.ChatHeight.HIDDEN;
            default -> null;
        };
    }

    @Override public boolean isSeeScreenEnabled() {
        return seeScreenEnabled;
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    @Override public BooleanSupplier ambientScreenConsent() {
        Object consent = screenConsent;
        if (!seeScreenEnabled) return () -> false;
        return () -> seeScreenEnabled && consent == screenConsent;
    }

    void setSeeScreenEnabledForTest(boolean enabled) {
        applySeeScreenPreference(enabled);
    }

    int pendingAttachmentCount() {
        return pendingAttachments.size();
    }

    String currentQuotedText() {
        return quotedMessageText;
    }

    String currentEditingMessageId() {
        return editingMessageId;
    }

    String currentReadingAloudMessageId() {
        return readingAloudMessageId;
    }

    void addPendingAttachmentForTest(AlphaOverlayAttachments.AttachmentItem item) {
        addPendingAttachment(item);
    }

    void setCapturedScreenForTest(AlphaOverlayChatClient.ScreenSnapshot snapshot) {
        capturedScreen = snapshot;
        updatePrivacyBadge();
    }

    void setImeBottomInsetForTest(int insetPx) {
        imeBottomInsetPx = Math.max(0, insetPx);
        if (mode == Mode.SHEET) {
            syncSettledSheetGeometry(computeSheetBounds());
        }
    }

    void setSpeechDispatchForTest(AlphaOverlayChatClient.SpeechDispatch override) {
        chatClient.setSpeechDispatchForTest(override);
    }

    void cancelChatClientTurnForTest() {
        chatClient.cancelActiveTurn();
    }

    AlphaOverlayChatClient chatClientForTest() {
        return chatClient;
    }

    AlphaHeadlessDeviceActionClient deviceActionClient() {
        return chatClient.deviceActionClient();
    }

    AlphaHeadlessReviewCoordinator reviewCoordinator() {
        return chatClient.reviewCoordinator();
    }

    AlphaHeadlessReviewCoordinator.ReviewPresenter externalReviewPresenter() {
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
                long generation = interactionGeneration.get();
                mainHandler.post(() -> {
                    if (generation != interactionGeneration.get() || isDeviceLocked() || isSensitiveHidden()) {
                        if (choose != null) choose.accept(null);
                        return;
                    }
                    if (mode == Mode.SHEET && messagesList != null) {
                        onTrackedProposalReview(reviewId, kind, title, detail, approveLabel, cancelLabel, choose);
                        return;
                    }
                    showStandaloneReviewCard(reviewId, kind, title, detail, approveLabel, cancelLabel, choose);
                });
            }

            @Override public void dismissReview(String reviewId) {
                dismissTrackedProposalReview(reviewId);
                dismissStandaloneReviewCard(reviewId);
            }

            @Override public void pruneInactiveReviews() {
                mainHandler.post(AlphaFloatingOverlayController.this::pruneInactiveExternalReviews);
            }
        };
    }

    boolean isBrokerDirectOpenForegroundLive() {
        if (!AlphaIpcContract.isInteractiveAndUnlocked(appContext)
            || isDeviceLocked()
            || keyguardHidden
            || isSensitiveHidden()
            || protectedForeground
            || mode == Mode.SHEET) {
            return false;
        }
        if (foregroundConfirmed) {
            return assistantForegroundHidden;
        }
        return isFullScreenAssistantSurface(AlphaContextRegistryService.currentForegroundRegisteredPackage());
    }

    BooleanSupplier captureBrokerDirectOpenSource() {
        if (!isBrokerDirectOpenForegroundLive()) {
            return () -> false;
        }
        long capturedVisit = brokerForegroundVisit.get();
        return () -> isBrokerDirectOpenForegroundLive() && brokerForegroundVisit.get() == capturedVisit;
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    private BooleanSupplier signedCalendarAvailability(BooleanSupplier current) {
        final String calendarPkg = "ai.alphacompute.native.calendar";
        if (AlphaContextRegistryService.currentSignedCalendarVisit() <= 0L
            || !AlphaHeadlessViewOpenHandler.isAvailabilitySurface(appContext, calendarPkg, "")) {
            return null;
        }
        var sameVisit = sameSignedCalendarVisit(AlphaContextRegistryService::currentSignedCalendarVisit);
        BooleanSupplier available = () -> sameVisit.getAsBoolean()
            && current.getAsBoolean()
            && AlphaHeadlessViewOpenHandler.isAvailabilitySurface(appContext, calendarPkg, "")
            && sameVisit.getAsBoolean();
        try {
            return available.getAsBoolean() ? available : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    AlphaHeadlessDeviceActionClient.CalendarReadSource captureBrokerCalendarRead(String caller) {
        if (NATIVE_ASSISTANT_PACKAGE.equals(caller)) {
            return new AlphaHeadlessDeviceActionClient.CalendarReadSource(captureBrokerDirectOpenSource(), () -> false);
        }
        if (!NATIVE_OVERLAY_PACKAGE.equals(caller)) return null;
        var service = AlphaAccessibilityService.live();
        String underlay = service == null ? null : service.currentForegroundPackage();
        BooleanSupplier sheet = service == null ? () -> AlphaAccessibilityService.live() == null
            : captureBrokerCalendarSheet(() -> service.clearAskSheetWindow(underlay));
        var visit = calendarReadVisit(() -> mode != Mode.SHEET && sheet.getAsBoolean(), service, underlay, null);
        if (visit != null && service == null) {
            BooleanSupplier signed = signedCalendarAvailability(visit.current());
            if (signed != null) {
                return new AlphaHeadlessDeviceActionClient.CalendarReadSource(visit.current(), signed);
            }
        }
        return visit;
    }

    @Override public AlphaHeadlessDeviceActionClient.CalendarReadSource captureCalendarRead() {
        var presentation = sheetPresentation;
        if (presentation == null || mode != Mode.SHEET) return null;
        var service = AlphaAccessibilityService.live();
        String underlay = service == null ? null : service.currentForegroundPackage();
        var surface = residentAvailabilitySurface(appContext, foregroundPackage, foregroundActivity);
        var visit = calendarReadVisit(() -> visibleCalendarSheet(presentation), service, underlay, surface);
        if (visit == null) return null;
        if (service == null) {
            // Without Accessibility, only a live signed Calendar foreground visit or a verified sole-visible
            // Assist Home/Calendar visit can prove Home or Calendar is in front and non-sensitive.
            BooleanSupplier signed = signedCalendarAvailability(visit.current());
            if (signed != null) {
                return new AlphaHeadlessDeviceActionClient.CalendarReadSource(visit.current(), signed);
            }
            AlphaVoiceInteractionSession.CoreAssistVisit assist = coreAssistVisit;
            if (assist != null && assist.isVerifiedAvailabilitySurface(appContext)) {
                BooleanSupplier available = () -> assist == coreAssistVisit
                    && visit.current().getAsBoolean()
                    && assist.isVerifiedAvailabilitySurface(appContext)
                    && assist == coreAssistVisit;
                try {
                    if (available.getAsBoolean()) {
                        return new AlphaHeadlessDeviceActionClient.CalendarReadSource(visit.current(), available);
                    }
                } catch (RuntimeException unavailable) {
                }
            }
            return new AlphaHeadlessDeviceActionClient.CalendarReadSource(visit.current(), () -> false);
        }
        var window = sameCalendarWindow(() -> service.clearResidentCalendarWindow(
            surface == null ? underlay : service.currentForegroundPackage(),
            surface == null ? underlay : surface.packageName(),
            surface == null ? service.currentForegroundActivity() : surface.activity()));
        BooleanSupplier available = () -> visit.availability().getAsBoolean() && window.getAsBoolean();
        try {
            if (available.getAsBoolean()) return new AlphaHeadlessDeviceActionClient.CalendarReadSource(visit.current(), available);
        } catch (RuntimeException unavailable) {
        }
        return new AlphaHeadlessDeviceActionClient.CalendarReadSource(visit.current(), () -> false);
    }

    private boolean visibleCalendarSheet(Object presentation) {
        var answer = new CompletableFuture<Boolean>();
        runOnMain(() -> answer.complete(sheetPresentation == presentation && mode == Mode.SHEET &&
            !sheetDismissing && !isSystemOverlayHidden() && !pickerHidden && !screenConsentHidden && isRootVisible()));
        try {
            return answer.get(300L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException unavailable) {
            return false;
        }
        return false;
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    record CalendarSurface(String packageName, String activity) {
        boolean signedAndCurrent(Context context, String currentPackage, String currentActivity) {
            return packageName.equals(currentPackage) && activity.equals(currentActivity)
                && AlphaHeadlessViewOpenHandler.isAvailabilitySurface(context, packageName, activity);
        }
    }

    static CalendarSurface residentCalendarSurface(String packageName, String activity) {
        return "ai.alphacompute.native.calendar".equals(packageName) ? new CalendarSurface(packageName, activity) : null;
    }

    static CalendarSurface residentAvailabilitySurface(Context context, String packageName, String activity) {
        CalendarSurface calendar = residentCalendarSurface(packageName, activity == null ? "" : activity);
        if (calendar != null) return calendar;
        if (packageName != null && !packageName.isBlank() && activity != null && !activity.isBlank()
            && !AlphaAccessibilityService.isRecentsOrSystemUiActivity(packageName, activity)
            && AlphaHeadlessViewOpenHandler.isAvailabilitySurface(context, packageName, activity)) {
            return new CalendarSurface(packageName, activity);
        }
        return null;
    }

    private AlphaHeadlessDeviceActionClient.CalendarReadSource calendarReadVisit(
        BooleanSupplier visible, AlphaAccessibilityService service, String underlay, CalendarSurface surface
    ) {
        long visit = brokerForegroundVisit.get();
        String activity = service == null ? null : service.currentForegroundActivity();
        BooleanSupplier current = () -> brokerForegroundVisit.get() == visit && !keyguardHidden && !protectedForeground &&
            !isSensitiveHidden() && AlphaIpcContract.isInteractiveAndUnlocked(appContext) &&
            !AlphaHeadlessViewOpenHandler.isTurnSensitive(appContext, null) && AlphaAccessibilityService.live() == service &&
            (service == null || (surface != null
                ? surface.packageName().equals(foregroundPackage) && surface.activity().equals(foregroundActivity)
                : (underlay != null && underlay.equals(service.currentForegroundPackage()))));
        if (!current.getAsBoolean()) return null;
        return new AlphaHeadlessDeviceActionClient.CalendarReadSource(
            () -> current.getAsBoolean() && visible.getAsBoolean() && current.getAsBoolean(),
            () -> service != null && foregroundConfirmed && (surface != null
                ? surface.signedAndCurrent(appContext, foregroundPackage, foregroundActivity)
                    && !AlphaAccessibilityService.isRecentsOrSystemUiActivity(foregroundPackage, foregroundActivity)
                : underlay.equals(service.currentForegroundPackage()) &&
                    java.util.Objects.equals(activity, service.currentForegroundActivity()) &&
                    !AlphaAccessibilityService.isRecentsOrSystemUiActivity(underlay, activity) &&
                    AlphaHeadlessViewOpenHandler.isAvailabilitySurface(appContext, underlay, activity)));
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    BooleanSupplier captureBrokerCalendarSheet() {
        AlphaAccessibilityService service = AlphaAccessibilityService.live();
        if (service == null) return () -> false;
        String underlay = service.currentForegroundPackage();
        return captureBrokerCalendarSheet(() -> service.clearAskSheetWindow(underlay));
    }

    BooleanSupplier captureBrokerCalendarSheet(IntSupplier window) {
        long visit = brokerForegroundVisit.get();
        BooleanSupplier current = () -> brokerForegroundVisit.get() == visit && foregroundConfirmed &&
            !isDeviceLocked() && !keyguardHidden && !isSensitiveHidden() && !protectedForeground && mode != Mode.SHEET;
        if (!current.getAsBoolean()) return () -> false;
        var same = sameCalendarWindow(window);
        return () -> current.getAsBoolean() && same.getAsBoolean() && current.getAsBoolean();
    }

    static BooleanSupplier sameCalendarWindow(IntSupplier window) {
        var selected = new AtomicInteger(-1);
        return () -> {
            int id = window.getAsInt();
            return selected.updateAndGet(old -> id > 0 && (old == -1 || old == id) ? id : 0) > 0;
        };
    }

    static BooleanSupplier sameSignedCalendarVisit(LongSupplier visit) {
        var selected = new AtomicLong(-1L);
        return () -> {
            long id = visit.getAsLong();
            return selected.updateAndGet(old -> id > 0L && (old == -1L || old == id) ? id : 0L) > 0L;
        };
    }

    int activeDangerColorForTest() {
        return activePalette.danger();
    }

    int activeSecondaryColorForTest() {
        return activePalette.secondary();
    }

    boolean isSensitiveHidden() {
        return setupHidden || sensitiveHidden;
    }

    boolean isSystemOverlayHidden() {
        return systemOverlayHidden || AlphaContextRegistryService.hasForegroundSystemSheet();
    }

    boolean isExternalImeVisible() {
        return externalImeVisible;
    }

    boolean hasBottomInteractiveControls() {
        return bottomInteractiveControls;
    }

    boolean isPillStowed() {
        return isDockStowed();
    }

    boolean isSheetSearchOpen() {
        return sheetSearchBar != null && sheetSearchBar.getVisibility() == View.VISIBLE;
    }

    int sheetSearchMatchCount() {
        return sheetSearchMatches.size();
    }

    int sheetSearchCurrentIndex() {
        return sheetSearchMatchIndex;
    }

    void stowDockForTest() {
        stowDock();
    }

    void unstowDockForTest() {
        unstowDock();
    }

    void startInPlaceDockVoiceForTest() {
        startInPlaceDockVoice();
    }

    boolean isAssistantForegroundHidden() {
        return isAssistantSurfaceActive();
    }

    String activeAssistantBubbleTextForTest() {
        if (activeAssistantBubble == null || activeAssistantBubble.getText() == null) return "";
        return activeAssistantBubble.getText().toString();
    }

    int activeAssistantProgressRowCountForTest() {
        if (activeAssistantEntry == null || activeAssistantEntry.progressContainer == null
            || activeAssistantEntry.progressContainer.getVisibility() != View.VISIBLE) {
            return 0;
        }
        return activeAssistantEntry.progressContainer.getChildCount();
    }

    List<String> activeAssistantProgressLabelsForTest() {
        if (activeAssistantEntry == null || activeAssistantEntry.progressContainer == null
            || activeAssistantEntry.progressContainer.getVisibility() != View.VISIBLE) {
            return List.of();
        }
        List<String> labels = new ArrayList<>();
        LinearLayout container = activeAssistantEntry.progressContainer;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child instanceof ViewGroup row && row.getChildCount() >= 2
                && row.getChildAt(1) instanceof TextView labelView && labelView.getText() != null) {
                labels.add(labelView.getText().toString());
            }
        }
        return List.copyOf(labels);
    }

    void beginAssistantTurnForTest() {
        uiTurnEpoch.incrementAndGet();
        turnInFlight = true;
        activeAssistantEntry = appendMessageEntry(false, "Thinking", true, "", List.of());
        activeAssistantBubble = activeAssistantEntry == null ? null : activeAssistantEntry.bubble;
    }

    boolean isRootVisible() {
        if (mode == Mode.SHEET && sheetWindowRoot != null && sheetWindowAttached) {
            return sheetWindowRoot.getVisibility() == View.VISIBLE;
        }
        return rootView != null && rootView.getVisibility() == View.VISIBLE;
    }

    int currentWindowFlags() {
        if (mode == Mode.SHEET && sheetWindowAttached && sheetLayoutParams != null) {
            return sheetLayoutParams.flags;
        }
        return layoutParams == null ? 0 : layoutParams.flags;
    }

    int currentWindowGravity() {
        if (mode == Mode.SHEET && sheetWindowAttached && sheetLayoutParams != null) {
            return sheetLayoutParams.gravity;
        }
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
        if (mode == Mode.SHEET && sheetWindowRoot != null) {
            return sheetWindowRoot;
        }
        return rootView;
    }

    View debugDockView() {
        return rootView;
    }

    View debugSheetWindowRoot() {
        return sheetWindowRoot;
    }

    boolean isSheetWindowAttached() {
        return sheetWindowAttached;
    }

    boolean isPillWidthAnimating() {
        return pillWidthAnimator != null && pillWidthAnimator.isRunning();
    }

    int debugSheetLayoutParamsUpdateCount() {
        return sheetLayoutParamsUpdateCount;
    }

    int debugSheetFullHeightPx() {
        return computeSheetBounds().fullPx();
    }

    View debugSheetFooterContainer() {
        return sheetFooterContainer;
    }

    private View activeSheetHostView() {
        return sheetWindowRoot != null ? sheetWindowRoot : rootView;
    }

    void saveCustomPosition(AlphaDockLayoutPolicy.PersistedPosition position) {
        customPosition = position == null ? AlphaDockLayoutPolicy.PersistedPosition.DEFAULT : position;
        dockStowed = false;
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        AlphaDockLayoutPolicy.save(appContext, customPosition);
        updatePillAppearance();
        updateWindowParamsForCurrentMode(false);
    }

    void resetCustomPosition() {
        dockStowed = false;
        saveCustomPosition(AlphaDockLayoutPolicy.PersistedPosition.DEFAULT);
    }

    private void endAssist() {
        chatClient.retireScreenSpeech();
        cancelAssistEntry();
        chatClient.carrySheetVoiceCapture(this::deliverAmbientVoice);
        externalScreenReveal = null;
        if (screenFocusYield != null) {
            screenFocusYield = null;
            updateWindowParamsForCurrentMode(false);
        }
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        coreAssistVisit = null;
        if (visit != null) {
            AlphaAccessibilityService.clearAssistWebUri();
            visit.dismiss();
        }
    }

    /** Collapses an open sheet back down to the persistent floating dock. */
    public void collapseToPill() {
        mainHandler.post(() -> {
            clearPendingVoiceHandoff();
            cancelAssistEntry();
            clearPendingExpand();
            collapseSheet();
        });
    }

    /** Lowers the sheet on agent view open only when full-screen or explicitly forced (e.g. Browser webpage). */
    public void collapseToPillForViewOpen(boolean forceCollapse) {
        mainHandler.post(() -> {
            if (mode != Mode.SHEET) return;
            if (forceCollapse || sheetDetent == AlphaOverlaySheetPhysics.SheetDetent.FULL) {
                collapseSheet();
            }
        });
    }

    public boolean collapseToPillForBackSync(long timeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            if (mode != Mode.SHEET) return false;
            collapseSheet();
            detachSheetWindowNow();
            notifyBackCollapseSettledIfReady();
            return true;
        }
        java.util.concurrent.atomic.AtomicBoolean wasSheet = new java.util.concurrent.atomic.AtomicBoolean(false);
        java.util.concurrent.CountDownLatch settledLatch = new java.util.concurrent.CountDownLatch(1);
        mainHandler.post(() -> {
            if (mode != Mode.SHEET) {
                settledLatch.countDown();
                return;
            }
            wasSheet.set(true);
            pendingBackCollapseLatch = settledLatch;
            collapseSheet();
            detachSheetWindowNow();
            notifyBackCollapseSettledIfReady();
        });
        try {
            settledLatch.await(Math.max(10L, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            if (pendingBackCollapseLatch == settledLatch) {
                pendingBackCollapseLatch = null;
            }
        }
        return wasSheet.get();
    }

    private void notifyBackCollapseSettledIfReady() {
        java.util.concurrent.CountDownLatch latch = pendingBackCollapseLatch;
        if (latch == null) return;
        if (mode != Mode.SHEET && !sheetWindowAttached && imeBottomInsetPx <= 0) {
            pendingBackCollapseLatch = null;
            latch.countDown();
        }
    }

    /** Returns the classified presentation mode for the current foreground app window. */
    public AppMode currentAppMode() {
        if (AlphaContextRegistryService.cameraOwnsRestingDock()) return AppMode.CAMERA;
        return !foregroundConfirmed && foregroundAppMode == AppMode.CAMERA ? AppMode.STANDARD : foregroundAppMode;
    }

    /** Returns the active overlay surface mode for diagnostics and unit tests. */
    public Mode currentMode() {
        return mode;
    }

    public void onResidentChanged() {
        interactionGeneration.incrementAndGet();
        chatClient.invalidateResident();
        if (Looper.myLooper() == Looper.getMainLooper()) clearResidentState();
        else mainHandler.postAtFrontOfQueue(this::clearResidentState);
    }

    private void clearResidentState() {
        answeredQuestions.clear();
        if (screenConsentHidden) AlphaScreenContextActivity.cancel();
        browserTicket = null;
        resetTicket = null;
        activeBackup = null;
        conversationDrafts.clear();
        AlphaAgentBrokerService.clearRecentNativeCaller();
        AlphaVoiceContinuation.abort(takePendingVoiceHandoff());
        AlphaAccessibilityService.clearAssistWebUri();
        stopVoiceForProtectedOrLockedState();
        cancelAssistEntry();
        clearPendingExpand();
        clearLeasePrompt();
        pickerHidden = false;
        AlphaOverlayAttachments.clearPickerSession();
        controlUsedOps = 0;
        controlMaxOps = 0;
        controlActive = false;
        stoppingControl = false;
        controlAppLabel = "";
        controlStopOutcome = null;
        pendingAttachments.clear();
        renderPendingAttachmentsStrip();
        if (inputField != null) inputField.setText("");
        capturedScreen = null;
        if (sheetHistoryList != null) sheetHistoryList.removeAllViews();
        startNewChatFromOverlay();
        previouslyPresentedReviewIds.clear();
        suppressedReviewOwnerConversations.clear();
        dismissStandaloneReviewCards();
        brokerForegroundVisit.incrementAndGet();
        if (mode == Mode.SHEET) collapseSheet();
        else {
            endAssist();
            if (mode == Mode.CONTROL_ACTIVE) setMode(restingMode());
        }
    }

    /**
     * Continues a voice conversation handed off from a native Activity without tearing down the dock: the next
     * turn joins {@code conversation}, and the words that app had heard so far open what the owner says next.
     */
    void continueVoiceFromHandoff(String source, String conversation, String heardBefore, boolean fresh, BooleanSupplier current) {
        continueVoiceFromHandoff(source, conversation, heardBefore, fresh, null, false, current, current);
    }

    void continueVoiceFromHandoff(String source, String conversation, String heardBefore, boolean fresh,
        ResultReceiver finalWords, boolean muteSpeaker, BooleanSupplier current, BooleanSupplier sameOwner) {
        if (voiceHandoffBlocked()) {
            AlphaVoiceContinuation.abort(finalWords);
            return;
        }
        if (!BuildConfig.ALPHA_CORE_HEADLESS || pendingVoiceHandoff != null || chatClient.isVoiceActivityActive()) {
            AlphaVoiceContinuation.decline(finalWords);
            return;
        }
        long generation = interactionGeneration.get();
        Runnable resume = () -> {
            boolean named = conversation != null && !conversation.isBlank();
            boolean replace = fresh || (named && !conversation.equals(chatClient.activeConversationId()));
            if (generation != interactionGeneration.get() || isDeviceLocked() || isSensitiveHidden()
                || !AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext)) {
                AlphaVoiceContinuation.abort(finalWords);
                return;
            }
            if (!current.getAsBoolean() || (mode != Mode.SHEET && externalImeVisible)
                || (fresh && named) || (replace && composerBusy()) || chatClient.isVoiceActivityActive()) {
                AlphaVoiceContinuation.decline(finalWords);
                return;
            }
            if (replace) startNewChatFromOverlay();
            if (rootView == null) ensureWindowAttached(true);
            if (rootView != null && mode != Mode.SHEET) setMode(Mode.VOICE_ACTIVE);
            chatClient.continueHandedOffVoice(conversation, heardBefore, this::deliverAmbientVoice, finalWords, muteSpeaker,
                () -> !isDeviceLocked() && !isSensitiveHidden() && sameOwner.getAsBoolean(),
                AlphaVoiceContinuation.OVERLAY_DRAFT.equals(source));
        };
        if (AlphaVoiceContinuation.fromOverlay(source) && NATIVE_OVERLAY_PACKAGE.equals(foregroundPackage)) {
            pendingVoiceHandoff = resume;
            pendingFinalWords = finalWords;
            mainHandler.postDelayed(expireVoiceHandoff, PENDING_EXPAND_TTL_MS);
        } else {
            resume.run();
        }
    }

    // spec/app/voice/index.md, "The floating pill respects the sheet's draft and the active reading"
    private boolean voiceHandoffBlocked() {
        return isDeviceLocked() || protectedForeground || setupHidden
            || (sensitiveHidden && !NATIVE_OVERLAY_PACKAGE.equals(foregroundPackage));
    }

    private ResultReceiver takePendingVoiceHandoff() {
        ResultReceiver source = pendingFinalWords;
        pendingFinalWords = null;
        pendingVoiceHandoff = null;
        mainHandler.removeCallbacks(expireVoiceHandoff);
        return source;
    }

    private void clearPendingVoiceHandoff() {
        AlphaVoiceContinuation.decline(takePendingVoiceHandoff());
    }

    private void resumeVoiceOnAppSwitch(boolean systemUi) {
        if (pendingVoiceHandoff == null) return;
        if (voiceHandoffBlocked()) {
            AlphaVoiceContinuation.abort(takePendingVoiceHandoff());
            return;
        }
        if (systemUi || NATIVE_OVERLAY_PACKAGE.equals(foregroundPackage) || foregroundPackage.isBlank()) return;
        Runnable resume = pendingVoiceHandoff;
        takePendingVoiceHandoff();
        resume.run();
    }

    void collapseSheet() {
        if (mode != Mode.SHEET) return;
        sheetDragging = false;
        sheetDismissing = false;
        sheetRising = false;
        sheetDragController.reset();
        cancelSheetHeightAnimator();
        if (sheetCard != null) {
            sheetCard.animate().cancel();
            sheetCard.setTranslationY(0f);
            sheetCard.setAlpha(1f);
        }
        if (sheetFooterContainer != null) {
            sheetFooterContainer.setTranslationY(0f);
        }
        applySheetHeaderClearance(0f);
        if (sheetHeaderRow != null) {
            sheetHeaderRow.setAlpha(1f);
        }
        if (messagesScroll != null) {
            messagesScroll.setAlpha(1f);
        }
        if (sheetCardBg != null) {
            sheetCardBg.setAlpha(255);
        }
        applyScrimBackdropAlpha(1f);
        dockStowed = false;
        rememberedSheetShare = 0f;
        clearPendingKeyboardFocus();
        closeSheetSearchBar(false);
        closeSheetHistoryPanel();
        closeAttachMediaSheet();
        closeExpandedMessageActions();
        dismissReviewCards();
        hideSoftKeyboard();
        boolean stopVoice = isSensitiveHidden() || keyguardHidden
            || (coreAssistVisit != null && coreAssistVisit.localAssistant());
        if (stopVoice) stopVoiceForProtectedOrLockedState();
        chatClient.onSheetCollapsed(!stopVoice && isVoiceSessionActive());
        setMode(restingMode());
    }

    private boolean isSheetTalkVoiceActive() {
        boolean talkSpeaking = voiceSpeaking && readingAloudMessageId.isEmpty();
        return voiceListening || voicePaused || voiceTranscribing || talkSpeaking
            || (turnInFlight && chatClient.isSpokenTurnPending());
    }

    // spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"
    private void syncTalkScreenHold(boolean hidden) {
        boolean hold = !hidden && isSheetTalkVoiceActive();
        boolean sheet = mode == Mode.SHEET && sheetWindowRoot != null;
        if (rootView != null) rootView.setKeepScreenOn(hold && !sheet);
        if (sheetWindowRoot != null) sheetWindowRoot.setKeepScreenOn(hold && sheet && sheetWindowAttached);
    }

    private boolean isVoiceSessionActive() {
        return voiceListening || voicePaused || voiceTranscribing || voiceSpeaking || chatClient.isVoiceActivityActive();
    }

    private void stopVoiceForProtectedOrLockedState() {
        syncTalkScreenHold(true);
        if (!isVoiceSessionActive()) {
            stopBreathingRingAnimator();
            return;
        }
        voiceListening = false;
        voicePaused = false;
        voiceTranscribing = false;
        voiceSpeaking = false;
        clearVoiceInterimBubble();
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
            if (service != AlphaAccessibilityService.live()) return;
            if (accessibilityHost != null && accessibilityHost != service) {
                foregroundConfirmed = false;
                if (activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) detachForHostChange();
            }
            accessibilityHost = service;
            if (activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY && mode != Mode.SHEET) {
                detachWindow();
            }
            boolean hasCurrentPkg = currentPkg != null && !currentPkg.isBlank();
            String activePkg = hasCurrentPkg ? currentPkg.trim() : foregroundPackage;
            String cleanCurrentAct = currentAct == null ? "" : currentAct.trim();
            String activeAct = !cleanCurrentAct.isEmpty()
                ? cleanCurrentAct
                : (activePkg.equals(foregroundPackage) ? foregroundActivity : "");
            if (pendingExpand != null && pendingExpand.draft() != null && AlphaControlPolicy.isBlockedTarget(activePkg, activeAct)) {
                clearPendingExpand();
            }
            setupHidden = isCurrentSurfaceOnboarding(activePkg, activeAct);
            assistantForegroundHidden = isFullScreenAssistantSurface(currentPkg);
            sheetOverAssistant = mode == Mode.SHEET && isAssistantSurfaceActive();
            if (rootView == null
                && !isSensitiveHidden()
                && (!assistantForegroundHidden || pendingExpand != null || controlActive || isVoiceSessionActive())) {
                ensureWindowAttached(pendingExpand != null);
            } else {
                applyVisibilityState();
            }
            flushPendingExpandIfAttached();
        });
    }

    private DraftBinding currentDraftBinding() {
        try {
            var owner = servingSession.get();
            var route = chatClient.draftRoute();
            return owner == null || (route.epoch() != 0L && route.epoch() != owner.epoch())
                ? null : new DraftBinding(owner, route);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    // spec/app/assistant/composer.md, "Story: Write in the conversation showing"
    private void detachForHostChange() {
        retireScreenshot();
        PendingExpand restore = null;
        if (mode == Mode.SHEET && !sheetDismissing && !isDeviceLocked() && !isSensitiveHidden() && !protectedForeground
            && draftBinding != null && inputField != null && inputField.length() > 0
            && !hasPendingComposerWork() && draftBinding.equals(currentDraftBinding())) {
            var draft = new RehostDraft(draftBinding, inputField.getText().toString(),
                inputField.getSelectionStart(), inputField.getSelectionEnd(), activeBackup);
            restore = new PendingExpand(null, sheetWantsKeyboard ? PillAction.TYPE : PillAction.OPEN, null, null,
                SystemClock.elapsedRealtime() + PENDING_EXPAND_TTL_MS, interactionGeneration.get(), draft, null);
        }
        detachWindow();
        if (restore != null) queuePendingExpand(restore);
    }

    @Override public void onAccessibilityDisconnected() {
        mainHandler.post(() -> {
            clearPendingVoiceHandoff();
            dismissStandaloneReviewCards();
            brokerForegroundVisit.incrementAndGet();
            accessibilityHost = null;
            fixedControls = null;
            bottomInteractiveControls = false;
            foregroundConfirmed = false;
            assistantForegroundHidden = false;
            sheetOverAssistant = sheetOverAssistant && isAssistantSurfaceActive();
            cancelPendingEnvRestore();
            recentsSystemUiHidden = false;
            intentResolverHidden = false;
            envSystemOverlayHidden = false;
            systemOverlayHidden = false;
            externalImeVisible = false;
            volumeRail = null;
            if (activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                detachForHostChange();
            } else {
                refreshRetainedDockPlacement();
            }
            if (fallbackServiceHost != null) refreshFallbackSurface();
            else applyVisibilityState();
        });
    }

    @Override public void onForegroundWindowChanged(
        String packageName,
        String activityName,
        boolean protectedScreen,
        boolean blockedTarget
    ) {
        boolean hasPackage = packageName != null && !packageName.isBlank();
        boolean protectedWindow = protectedScreen || isPermissionController(packageName)
            || AlphaControlPolicy.isEmergencySurface(packageName, activityName);
        String cleanPkg = hasPackage ? packageName.trim() : "";
        String cleanAct = activityName == null ? "" : activityName.trim();
        mainHandler.post(() -> {
            String previousPkg = foregroundPackage;
            String previousActivity = foregroundActivity;
            boolean transientEmptyPkg = !hasPackage && !protectedWindow && !previousPkg.isEmpty();
            String effectivePkg = transientEmptyPkg ? previousPkg : cleanPkg;
            String effectiveAct = transientEmptyPkg
                ? foregroundActivity
                : (!cleanAct.isEmpty()
                    ? cleanAct
                    : (effectivePkg.equals(foregroundPackage) && !AlphaControlPolicy.FILES_PACKAGE.equals(effectivePkg)
                        ? foregroundActivity : ""));
            boolean hiddenAmbient = ALWAYS_HIDE_PACKAGES.contains(effectivePkg);
            boolean assistantHidden = transientEmptyPkg
                ? assistantForegroundHidden : isFullScreenAssistantSurface(effectivePkg);
            boolean wasCameraHidden = cameraHidesDock();
            AppMode nextAppMode = resolveAppMode(effectivePkg, effectiveAct);
            boolean enteringHome = AlphaDockLayoutPolicy.isHomeLauncherPackage(effectivePkg)
                && !effectivePkg.equals(previousPkg);
            if (!effectivePkg.equals(previousPkg)) {
                unstowedAppBarVisit = 0L;
                if (fixedControls != null && !effectivePkg.equals(fixedControls.owner())) {
                    fixedControls = null;
                    bottomInteractiveControls = false;
                }
            }
            if (enteringHome) {
                bottomInteractiveControls = false;
            } else if (AlphaDockLayoutPolicy.isBrowserPackage(effectivePkg)) {
                bottomInteractiveControls = false;
            }
            boolean recentsOrSysUi = AlphaAccessibilityService.isRecentsOrSystemUiActivity(effectivePkg, effectiveAct);
            boolean intentResolverSheet = AlphaAccessibilityService.isIntentResolverPackage(effectivePkg);
            keyguardHidden = isDeviceLocked();
            boolean firstFallbackForeground = !foregroundConfirmed && hasPackage
                && activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            foregroundConfirmed = hasPackage || (transientEmptyPkg && foregroundConfirmed);
            foregroundPackage = effectivePkg;
            foregroundActivity = effectiveAct;
            foregroundAppMode = nextAppMode;
            boolean nextCameraHidden = cameraHidesDock();
            chatClient.setForegroundAppMode(nextAppMode.wireName());
            boolean ownerSheet = mode == Mode.SHEET && coreAssistVisit != null
                && coreAssistVisit.currentLocalAssistant(effectivePkg);
            protectedForeground = protectedWindow;
            sensitiveHidden = protectedWindow || (hiddenAmbient && !ownerSheet);
            setupHidden = isCurrentSurfaceOnboarding(effectivePkg, effectiveAct);
            boolean shouldHide = isSensitiveHidden();
            assistantForegroundHidden = assistantHidden;
            boolean changed = !previousPkg.equals(effectivePkg)
                || (!previousActivity.isEmpty() && !previousActivity.equals(effectiveAct));
            if (changed || protectedWindow || shouldHide || keyguardHidden) clearVoiceInterimBubble();
            if (changed || protectedWindow || shouldHide || keyguardHidden || (blockedTarget && !assistantHidden)) {
                brokerForegroundVisit.incrementAndGet();
            }
            if (mode == Mode.SHEET && (changed || blockedTarget || shouldHide || keyguardHidden)) {
                boolean visible = hasPackage && !shouldHide && !keyguardHidden && !recentsOrSysUi && !intentResolverSheet;
                // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
                boolean unnamedAssistant = cleanAct.isEmpty() && assistantHidden && sheetOverAssistant
                    && coreAssistVisit != null && coreAssistVisit.localAssistant();
                boolean repeated = visible && blockedTarget && !changed && !previousActivity.isEmpty()
                    && (cleanAct.equals(previousActivity) || unnamedAssistant);
                changeUnderlyingScreen(effectivePkg, blockedTarget, visible && !assistantHidden, repeated);
            }
            if (recentsOrSysUi) {
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
                cancelPendingEnvRestore();
                recentsSystemUiHidden = true;
                intentResolverHidden = false;
                systemOverlayHidden = true;
            } else if (intentResolverSheet) {
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
                cancelPendingEnvRestore();
                recentsSystemUiHidden = false;
                intentResolverHidden = true;
                systemOverlayHidden = true;
            } else if (!effectivePkg.isEmpty() && (intentResolverHidden || recentsSystemUiHidden)) {
                boolean clearedIntentResolver = intentResolverHidden;
                intentResolverHidden = false;
                boolean clearedRecents = recentsSystemUiHidden
                    && (mode == Mode.SHEET || !AlphaDockLayoutPolicy.isHomeLauncherPackage(effectivePkg));
                if (clearedRecents) {
                    recentsSystemUiHidden = false;
                }
                if (clearedIntentResolver || clearedRecents) {
                    systemOverlayHidden = envSystemOverlayHidden || recentsSystemUiHidden;
                }
            }
            if (shouldHide) {
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
                stopVoiceForProtectedOrLockedState();
                if (mode == Mode.SHEET) {
                    collapseSheet();
                }
            } else if (intentResolverSheet && mode == Mode.SHEET) {
                collapseSheet();
            } else if (recentsOrSysUi && mode == Mode.SHEET && sheetDetent == AlphaOverlaySheetPhysics.SheetDetent.FULL) {
                collapseSheet();
            } else {
                reconcileAssistantSheet();
            }
            if (rootView == null && !shouldHide && (!assistantHidden || controlActive || isVoiceSessionActive())) {
                ensureWindowAttached();
            } else if (nextCameraHidden && !wasCameraHidden) {
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
                cancelPendingEnvRestore();
                animateEnvHideOrApply();
            } else if (!nextCameraHidden && wasCameraHidden && !shouldHide && !recentsOrSysUi
                && !systemOverlayHidden && !externalImeVisible) {
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
                applyVisibilityState();
                if (!isWindowHiddenPassThrough() && mode != Mode.SHEET) {
                    animateEnvRestoreSlideUp();
                }
            } else {
                boolean shouldDebouncePlacement = mode == Mode.PILL
                    && !firstFallbackForeground
                    && !shouldHide
                    && !recentsOrSysUi
                    && !systemOverlayHidden
                    && !nextCameraHidden
                    && rootView != null
                    && rootView.isLaidOut()
                    && rootView.getVisibility() == View.VISIBLE
                    && !AlphaOverlayMotion.isReducedMotion(appContext);
                if (shouldDebouncePlacement) {
                    schedulePlacementSettle();
                    applyVisibilityState();
                } else {
                    cancelPendingPlacementSettle();
                    cancelDockAnchorTransition();
                    if (!shouldHide && !recentsOrSysUi && !systemOverlayHidden && !nextCameraHidden) {
                        updatePillAppearance(false);
                    }
                    applyVisibilityState();
                }
            }
            resumeVoiceOnAppSwitch(recentsOrSysUi || intentResolverSheet);
        });
    }

    /** A signed Browser publication can identify the page without an accessibility window. */
    private static boolean hasScreenForFollow(AlphaOverlayChatClient.ScreenSnapshot screen) {
        if (screen == null || !screen.canShare()) return false;
        return screen.primaryWindowId >= 0 || (screen.ownedDirectActionApp
            && AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(screen.packageName)
            && screen.browserPage != null && screen.browserPage.publication() > 0);
    }

    /** An IME window can change while a command is being composed over a signed app. Never follow the draft elsewhere. */
    private boolean deferSignedControls(String pkg) {
        var visit = coreAssistVisit;
        Object presentation = sheetPresentation;
        if (visit == null || presentation == null) return false;
        boolean assistant = sheetOverAssistant && visit.localAssistant() && isFullScreenAssistantSurface(pkg);
        boolean typing = inputField != null && (inputField.hasFocus() || inputField.length() > 0);
        if (!assistant && !typing && !composerBusy()) return false;
        var component = new ComponentName(pkg, foregroundActivity);
        if (!AlphaNativeScreen.requiresAppControls(component)) return false;
        boolean composing = !turnInFlight && (assistant || typing || !pendingAttachments.isEmpty()
            || voiceListening || voicePaused || voiceTranscribing);
        long generation = interactionGeneration.get();
        BooleanSupplier permitted = currentAssistConsent(visit);
        return visit.deferControlCheck(component, composing, () -> permitted.getAsBoolean()
            && sheetPresentation == presentation && generation == interactionGeneration.get()
            && pkg.equals(foregroundPackage) && component.getClassName().equals(foregroundActivity)
            && isRootVisible() && !sheetDismissing && !keyguardHidden && !isDeviceLocked() && !isSensitiveHidden()
            && (assistant ? sheetOverAssistant && assistantForegroundHidden && pendingAttachments.isEmpty() : !assistantForegroundHidden)
            && !systemOverlayHidden && !controlActive && !pickerHidden && !screenConsentHidden
            && quotedMessageText.isEmpty() && editingMessageId.isEmpty() && pendingLease == null && pendingScreenReview == null);
    }

    private void changeUnderlyingScreen(String pkg, boolean blocked, boolean eligible, boolean repeated) {
        chatClient.retireScreenSpeech();
        var previous = capturedScreen;
        var visit = coreAssistVisit;
        boolean admitted = visit != null && visit.hasAdmittedOwnedApp();
        boolean deferred = repeated && deferSignedControls(pkg);
        boolean canRefresh = !deferred && (visit == null || visit.retireUnderlyingScreen());
        Object presentation = sheetPresentation;
        boolean follow = presentation != null && seeScreenEnabled && !composerBusy() && canRefresh
            && !controlActive && !keyguardHidden && !isSensitiveHidden()
            && (followingPresentation == presentation || admitted || hasScreenForFollow(previous));
        followingPresentation = follow ? presentation : null;
        pendingScreenRefresh = null;
        capturedScreen = null;
        clearLeasePrompt();
        updatePrivacyBadge();
        if (!follow || !eligible) return;
        ComponentName controls = blocked || AlphaControlPolicy.isBlockedTarget(pkg, foregroundActivity)
            ? new ComponentName(pkg, foregroundActivity) : null;
        if (controls != null && (visit == null || !AlphaNativeScreen.requiresAppControls(controls))) return;
        new WindowRead(pkg, controls).schedule(180);
    }

    private void stopFollowingScreen() {
        pendingScreenRefresh = null;
        followingPresentation = null;
    }

    /** One foreground transition, including at most one retry while the new window settles. */
    private final class WindowRead implements BooleanSupplier, Consumer<AlphaOverlayChatClient.ScreenSnapshot> {
        private final String pkg;
        private final String activity = foregroundActivity;
        private final Object presentation = sheetPresentation;
        private final AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        private final long generation = interactionGeneration.get();
        private final long expires = SystemClock.elapsedRealtime() + 2_000;
        private boolean retried;

        private final ComponentName appControls;

        WindowRead(String pkg, ComponentName appControls) {
            this.pkg = pkg;
            this.appControls = appControls;
        }

        @Override public boolean getAsBoolean() {
            return pendingScreenRefresh == this && sheetPresentation == presentation && seeScreenEnabled
                && generation == interactionGeneration.get() && SystemClock.elapsedRealtime() < expires
                && !keyguardHidden && !isDeviceLocked();
        }

        private boolean eligibleOnMain() {
            return getAsBoolean() && pkg.equals(foregroundPackage) && activity.equals(foregroundActivity)
                && coreAssistVisit == visit && !composerBusy() && !isSensitiveHidden() && isRootVisible()
                && !assistantForegroundHidden && !systemOverlayHidden && !controlActive;
        }

        private void schedule(long delayMs) {
            pendingScreenRefresh = this;
            mainHandler.postDelayed(() -> {
                if (pendingScreenRefresh != this) return;
                if (!eligibleOnMain()) pendingScreenRefresh = null;
                else if (appControls == null) chatClient.refreshUnderlyingScreen(this, this);
                else {
                    pendingScreenRefresh = null;
                    refreshControls(null);
                }
            }, delayMs);
        }

        @Override public void accept(AlphaOverlayChatClient.ScreenSnapshot next) {
            if (pendingScreenRefresh != this) return;
            boolean eligible = eligibleOnMain();
            pendingScreenRefresh = null;
            if (!eligible) return;
            boolean unavailable = next == null || (!next.protectedScreen && !next.blockedTarget
                && (next.packageName.isEmpty() || (pkg.equals(next.packageName) && next.canShare() && !hasScreenForFollow(next))));
            if (unavailable) {
                if (!retried) {
                    retried = true;
                    schedule(360);
                }
                return;
            }
            if (!pkg.equals(next.packageName)) return;
            capturedScreen = next;
            updatePrivacyBadge();
            if (visit != null && next.ownedDirectActionApp && next.canShare() && next.primaryWindowId > 0) {
                refreshControls(next);
            }
        }

        private void refreshControls(AlphaOverlayChatClient.ScreenSnapshot snapshot) {
            if (visit == null) return;
            visit.refreshOwnedScreen(pkg, appControls, () -> capturedScreen == snapshot && coreAssistVisit == visit
                && sheetPresentation == presentation && followingPresentation == presentation
                && seeScreenEnabled && pkg.equals(foregroundPackage)
                && activity.equals(foregroundActivity) && generation == interactionGeneration.get()
                && !composerBusy() && !isDeviceLocked() && !isSensitiveHidden() && !controlActive
                && !assistantForegroundHidden && !systemOverlayHidden);
        }
    }

    static boolean placementAnchorChanged(
        AlphaDockLayoutPolicy.ResolvedPlacement from,
        AlphaDockLayoutPolicy.ResolvedPlacement to
    ) {
        if (from == null || to == null) return false;
        return from.gravity() != to.gravity()
            || from.xMarginDp() != to.xMarginDp()
            || from.yMarginDp() != to.yMarginDp();
    }

    static boolean isVerticalOnlyShift(
        AlphaDockLayoutPolicy.ResolvedPlacement from,
        AlphaDockLayoutPolicy.ResolvedPlacement to
    ) {
        if (from == null || to == null) return false;
        return from.gravity() == to.gravity()
            && from.xMarginDp() == to.xMarginDp()
            && from.yMarginDp() != to.yMarginDp();
    }

    private void cancelDockYAnimator() {
        if (dockYAnimator != null) {
            dockYAnimator.cancel();
            dockYAnimator = null;
        }
    }

    private void cancelPendingPlacementSettle() {
        if (pendingPlacementSettleTask != null) {
            mainHandler.removeCallbacks(pendingPlacementSettleTask);
            pendingPlacementSettleTask = null;
        }
    }

    private void cancelDockAnchorTransition() {
        dockAnchorTransitionGen++;
        cancelDockYAnimator();
        if (dockAnchorTransitionActive) {
            dockAnchorTransitionActive = false;
            if (pillRingFrame != null) {
                pillRingFrame.animate().cancel();
                pillRingFrame.animate().setListener(null);
                pillRingFrame.setAlpha(1f);
                pillRingFrame.setScaleX(1f);
                pillRingFrame.setScaleY(1f);
                pillRingFrame.setTranslationY(0f);
            }
        }
    }

    private void cancelDockTouch() {
        if (pillContainer instanceof DockTouchContainer dock) dock.abandonTouch();
    }

    /** Layout and insets keep arriving while the starting touch still belongs to the dock. */
    private boolean deferDockPlacement() {
        if (mode != Mode.PILL || !(pillContainer instanceof DockTouchContainer dock)
            || dock.activeDownTime == Long.MIN_VALUE || dock.swipeHandled) return false;
        dock.pendingClearance = true;
        return true;
    }

    private void schedulePlacementSettle() {
        cancelPendingPlacementSettle();
        if (deferDockPlacement()) return;
        AlphaDockLayoutPolicy.ResolvedPlacement candidate = resolveCurrentPlacement();
        if (candidate.equals(activePlacement) && !dockAnchorTransitionActive) {
            return;
        }
        Runnable apply = () -> {
            pendingPlacementSettleTask = null;
            if (rootView == null || mode == Mode.SHEET) return;
            applySettledPlacementTransition();
        };
        pendingPlacementSettleTask = apply;
        mainHandler.postDelayed(apply, PLACEMENT_SETTLE_DEBOUNCE_MS);
    }

    private void applySettledPlacementTransition() {
        if (rootView == null || mode == Mode.SHEET || deferDockPlacement()) return;
        AlphaDockLayoutPolicy.ResolvedPlacement previous = activePlacement;
        AlphaDockLayoutPolicy.ResolvedPlacement target = resolveCurrentPlacement();
        boolean hidden = isWindowHiddenPassThrough() || rootView.getVisibility() != View.VISIBLE;
        if (hidden) {
            cancelDockAnchorTransition();
            updatePillAppearance(false);
            updateWindowParamsForCurrentMode(false);
            return;
        }
        boolean verticalOnly = isVerticalOnlyShift(previous, target);
        if (verticalOnly) {
            cancelDockAnchorTransition();
            updatePillAppearance(true);
            long yDur = AlphaOverlayMotion.resolveDuration(appContext, PILL_MORPH_DURATION_MS);
            animateDockWindowYIfNeeded(computeTargetWindowY(activePlacement), yDur);
            return;
        }
        boolean anchorChanged = placementAnchorChanged(previous, target);
        long exitDur = AlphaOverlayMotion.resolveDuration(appContext, ANCHOR_EXIT_DURATION_MS);
        long enterDur = AlphaOverlayMotion.resolveDuration(appContext, ANCHOR_ENTER_DURATION_MS);
        if (!anchorChanged || pillRingFrame == null || !pillRingFrame.isLaidOut() || exitDur <= 0L || enterDur <= 0L) {
            cancelDockAnchorTransition();
            updatePillAppearance(!anchorChanged);
            updateWindowParamsForCurrentMode(false);
            return;
        }
        startDockAnchorCrossTransition(exitDur, enterDur);
    }

    private void startDockAnchorCrossTransition(long exitDur, long enterDur) {
        long gen = ++dockAnchorTransitionGen;
        dockAnchorTransitionActive = true;
        cancelPillWidthAnimator();
        pillRingFrame.animate().cancel();
        pillRingFrame.animate().setListener(null);
        pillRingFrame.animate()
            .alpha(0f)
            .scaleX(0.94f)
            .scaleY(0.94f)
            .setDuration(exitDur)
            .setInterpolator(AlphaOverlayMotion.standardInterpolator())
            .withLayer()
            .setListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                }

                @Override public void onAnimationEnd(Animator animation) {
                    if (pillRingFrame != null) {
                        pillRingFrame.animate().setListener(null);
                    }
                    if (cancelled || gen != dockAnchorTransitionGen || rootView == null || pillRingFrame == null
                        || mode == Mode.SHEET || isWindowHiddenPassThrough()) {
                        if (gen == dockAnchorTransitionGen) {
                            dockAnchorTransitionActive = false;
                            if (pillRingFrame != null) {
                                pillRingFrame.setAlpha(1f);
                                pillRingFrame.setScaleX(1f);
                                pillRingFrame.setScaleY(1f);
                                pillRingFrame.setTranslationY(0f);
                            }
                        }
                        return;
                    }
                    updatePillAppearance(false);
                    updateWindowParamsForCurrentMode(false);
                    pillRingFrame.setAlpha(0f);
                    pillRingFrame.setScaleX(0.95f);
                    pillRingFrame.setScaleY(0.95f);
                    pillRingFrame.setTranslationY(dp(8));
                    pillRingFrame.animate()
                        .alpha(1f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .translationY(0f)
                        .setDuration(enterDur)
                        .setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator())
                        .withLayer()
                        .setListener(new AnimatorListenerAdapter() {
                            @Override public void onAnimationEnd(Animator enterAnim) {
                                if (gen == dockAnchorTransitionGen) {
                                    dockAnchorTransitionActive = false;
                                }
                                if (pillRingFrame != null) {
                                    pillRingFrame.animate().setListener(null);
                                    pillRingFrame.setAlpha(1f);
                                    pillRingFrame.setScaleX(1f);
                                    pillRingFrame.setScaleY(1f);
                                    pillRingFrame.setTranslationY(0f);
                                }
                            }

                            @Override public void onAnimationCancel(Animator enterAnim) {
                                if (gen == dockAnchorTransitionGen) {
                                    dockAnchorTransitionActive = false;
                                }
                                if (pillRingFrame != null) {
                                    pillRingFrame.animate().setListener(null);
                                    pillRingFrame.setAlpha(1f);
                                    pillRingFrame.setScaleX(1f);
                                    pillRingFrame.setScaleY(1f);
                                    pillRingFrame.setTranslationY(0f);
                                }
                            }
                        })
                        .start();
                }
            })
            .start();
    }

    public void onOverlayEnvironmentChanged(boolean systemHidden, boolean imeVisible, boolean bottomControls) {
        onOverlayEnvironmentChanged(systemHidden, imeVisible, bottomControls, null);
    }

    @Override public void onOverlayEnvironmentChanged(boolean hidden, boolean ime, boolean bottom,
        AlphaAccessibilityService.VolumeRail rail) {
        updateEnvironment(hidden, ime, bottom, rail, null);
    }

    @Override public void onOverlayEnvironmentChanged(boolean hidden, boolean ime,
        AlphaAccessibilityService.BottomControls controls, AlphaAccessibilityService.VolumeRail rail) {
        updateEnvironment(hidden, ime, controls != null, rail, controls);
    }

    private void updateEnvironment(
        boolean nextSystemOverlayHidden,
        boolean nextExternalImeVisible,
        boolean nextBottomInteractiveControls,
        AlphaAccessibilityService.VolumeRail nextRail,
        AlphaAccessibilityService.BottomControls controls
    ) {
        if (nextExternalImeVisible && Looper.myLooper() == Looper.getMainLooper() && mode != Mode.SHEET) {
            chatClient.retireVoiceCapture();
        }
        mainHandler.post(() -> {
            boolean railChanged = !java.util.Objects.equals(volumeRail, nextRail);
            volumeRail = nextRail;
            boolean bottomChanged = bottomInteractiveControls != nextBottomInteractiveControls
                || !java.util.Objects.equals(fixedControls, controls);
            fixedControls = controls;
            bottomInteractiveControls = nextBottomInteractiveControls;
            if (nextSystemOverlayHidden && mode == Mode.SHEET) {
                collapseSheet();
            }
            if (nextExternalImeVisible && mode != Mode.SHEET) chatClient.retireVoiceCapture();
            boolean currentlyHiddenByEnv = systemOverlayHidden || (externalImeVisible && mode != Mode.SHEET);
            boolean wantHiddenByEnv = nextSystemOverlayHidden || (nextExternalImeVisible && mode != Mode.SHEET);
            if (wantHiddenByEnv) {
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
                cancelPendingEnvRestore();
                envSystemOverlayHidden = nextSystemOverlayHidden;
                if (!nextSystemOverlayHidden) {
                    recentsSystemUiHidden = false;
                    intentResolverHidden = false;
                }
                systemOverlayHidden = nextSystemOverlayHidden;
                externalImeVisible = nextExternalImeVisible;
                if (!currentlyHiddenByEnv) {
                    animateEnvHideOrApply();
                } else {
                    applyVisibilityState();
                }
            } else if (currentlyHiddenByEnv) {
                scheduleEnvRestore(nextSystemOverlayHidden, nextExternalImeVisible);
            } else {
                envSystemOverlayHidden = false;
                recentsSystemUiHidden = false;
                intentResolverHidden = false;
                systemOverlayHidden = false;
                externalImeVisible = false;
                if (railChanged && mode == Mode.SHEET) updateWindowParamsForCurrentMode();
                if (bottomChanged && mode != Mode.SHEET) {
                    if (deferDockPlacement()) return;
                    boolean obstructing = controls != null && activePlacement != null
                        && resolveCurrentPlacement().yMarginDp() > activePlacement.yMarginDp();
                    if (!obstructing && rootView != null && rootView.isLaidOut() && rootView.getVisibility() == View.VISIBLE
                        && !AlphaOverlayMotion.isReducedMotion(appContext)) {
                        schedulePlacementSettle();
                    } else {
                        cancelPendingPlacementSettle();
                        cancelDockAnchorTransition();
                        updatePillAppearance(false);
                        updateWindowParamsForCurrentMode(false);
                    }
                }
            }
        });
    }

    private void cancelPendingEnvRestore() {
        if (pendingEnvRestoreTask != null) {
            mainHandler.removeCallbacks(pendingEnvRestoreTask);
            pendingEnvRestoreTask = null;
        }
    }

    /** A retained window skips the usual hidden-to-visible layout pass. Recheck its current controls. */
    private void refreshRetainedDockPlacement() {
        if (rootView == null || mode == Mode.SHEET || isWindowHiddenPassThrough()
            || resolveCurrentPlacement().equals(activePlacement)) return;
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        updatePillAppearance(false);
    }

    private void scheduleEnvRestore(boolean nextSystemOverlayHidden, boolean nextExternalImeVisible) {
        cancelPendingEnvRestore();
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        envHideAnimating = false;
        if (pillRingFrame != null) {
            pillRingFrame.animate().setListener(null);
            pillRingFrame.animate().cancel();
            pillRingFrame.setAlpha(1f);
            pillRingFrame.setScaleX(1f);
            pillRingFrame.setScaleY(1f);
            pillRingFrame.setTranslationY(0f);
        }
        if (rootView != null && mode != Mode.SHEET && rootView.getVisibility() == View.VISIBLE) {
            envSystemOverlayHidden = nextSystemOverlayHidden;
            if (!nextSystemOverlayHidden) {
                recentsSystemUiHidden = false;
                intentResolverHidden = false;
            }
            systemOverlayHidden = nextSystemOverlayHidden;
            externalImeVisible = nextExternalImeVisible;
            refreshRetainedDockPlacement();
            applyVisibilityState();
            return;
        }
        Runnable applyRestore = () -> {
            pendingEnvRestoreTask = null;
            envSystemOverlayHidden = nextSystemOverlayHidden;
            if (!nextSystemOverlayHidden) {
                recentsSystemUiHidden = false;
                intentResolverHidden = false;
            }
            systemOverlayHidden = nextSystemOverlayHidden;
            externalImeVisible = nextExternalImeVisible;
            boolean stillHidden = isWindowHiddenPassThrough();
            applyVisibilityState();
            if (!stillHidden && mode != Mode.SHEET) {
                animateEnvRestoreSlideUp();
            }
        };
        if (rootView != null && rootView.isLaidOut() && !AlphaOverlayMotion.isReducedMotion(appContext)) {
            pendingEnvRestoreTask = applyRestore;
            mainHandler.postDelayed(applyRestore, ENV_RESTORE_DEBOUNCE_MS);
        } else {
            applyRestore.run();
        }
    }

    private void updateDockPassThroughFlagsOnly(boolean passThrough) {
        if (activeWindowManager == null || rootView == null || layoutParams == null || mode == Mode.SHEET) return;
        int dockFlags = DOCK_WINDOW_FLAGS | (passThrough ? WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : 0);
        if (layoutParams.flags == dockFlags) return;
        layoutParams.flags = dockFlags;
        try {
            activeWindowManager.updateViewLayout(rootView, layoutParams);
        } catch (RuntimeException failed) {
            Log.w(TAG, "Failed to update dock pass-through flags: " + failed.getMessage());
        }
    }

    private void animateEnvHideOrApply() {
        cancelDockTouch();
        if (rootView == null || pillRingFrame == null || mode == Mode.SHEET) {
            applyVisibilityState();
            return;
        }
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        long dur = AlphaOverlayMotion.resolveDuration(appContext, ENV_HIDE_DURATION_MS);
        if (dur <= 0L || !pillRingFrame.isLaidOut() || rootView.getVisibility() != View.VISIBLE) {
            envHideAnimating = false;
            pillRingFrame.animate().setListener(null);
            pillRingFrame.animate().cancel();
            pillRingFrame.setAlpha(1f);
            pillRingFrame.setScaleX(1f);
            pillRingFrame.setScaleY(1f);
            pillRingFrame.setTranslationY(0f);
            applyVisibilityState();
            return;
        }
        pillRingFrame.animate().setListener(null);
        pillRingFrame.animate().cancel();
        envHideAnimating = true;
        updateDockPassThroughFlagsOnly(true);
        pillRingFrame.animate()
            .alpha(0f)
            .translationY(dp(10))
            .setDuration(dur)
            .setInterpolator(AlphaOverlayMotion.standardInterpolator())
            .withLayer()
            .setListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                @Override public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                    envHideAnimating = false;
                }

                @Override public void onAnimationEnd(Animator animation) {
                    envHideAnimating = false;
                    if (pillRingFrame != null) {
                        pillRingFrame.animate().setListener(null);
                        pillRingFrame.setAlpha(1f);
                        pillRingFrame.setScaleX(1f);
                        pillRingFrame.setScaleY(1f);
                        pillRingFrame.setTranslationY(0f);
                    }
                    if (!cancelled) {
                        applyVisibilityState();
                    }
                }
            })
            .start();
    }

    private void animateEnvRestoreSlideUp() {
        if (pillRingFrame == null || rootView == null || rootView.getVisibility() != View.VISIBLE) return;
        long dur = AlphaOverlayMotion.resolveDuration(appContext, ENV_SHOW_DURATION_MS);
        pillRingFrame.animate().cancel();
        pillRingFrame.animate().setListener(null);
        if (dur <= 0L) {
            pillRingFrame.setAlpha(1f);
            pillRingFrame.setScaleX(1f);
            pillRingFrame.setScaleY(1f);
            pillRingFrame.setTranslationY(0f);
            return;
        }
        pillRingFrame.setAlpha(0f);
        pillRingFrame.setScaleX(0.96f);
        pillRingFrame.setScaleY(0.96f);
        pillRingFrame.setTranslationY(dp(10));
        pillRingFrame.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(dur)
            .setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator())
            .withLayer()
            .setListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    if (pillRingFrame != null) {
                        pillRingFrame.animate().setListener(null);
                        pillRingFrame.setAlpha(1f);
                        pillRingFrame.setScaleX(1f);
                        pillRingFrame.setScaleY(1f);
                        pillRingFrame.setTranslationY(0f);
                    }
                }

                @Override public void onAnimationCancel(Animator animation) {
                    if (pillRingFrame != null) {
                        pillRingFrame.animate().setListener(null);
                        pillRingFrame.setAlpha(1f);
                        pillRingFrame.setScaleX(1f);
                        pillRingFrame.setScaleY(1f);
                        pillRingFrame.setTranslationY(0f);
                    }
                }
            })
            .start();
    }

    /** A settled local listing can replace the current turn's decline-only Files notice. */
    public void onFilesListing() {
        if (!isDeviceLocked() && !isSensitiveHidden() && mode == Mode.SHEET) chatClient.onFilesListing();
    }

    /** Reconciles the ambient window with the foreground app's signed lifecycle report. */
    @MainThread
    public void onForegroundAppBarChanged() {
        if (!BuildConfig.ALPHA_CORE_HEADLESS) return;
        if (unstowedAppBarVisit != AlphaContextRegistryService.currentForegroundAppBarVisit()) unstowedAppBarVisit = 0L;
        if (AlphaContextRegistryService.hasForegroundSystemSheet() && mode == Mode.SHEET) {
            collapseSheet();
        }
        reconcileAssistantSheet();
        if (mode == Mode.SHEET && splitHidesFallback() && mainHandler.hasCallbacks(expireUnfocusedSheet)) {
            expireUnfocusedSheet.run();
        }
        if (rootView == null) ensureWindowAttached(pendingExpand != null);
        else if (!isWindowHiddenPassThrough() && deferDockPlacement()) {
            applyVisibilityState();
        } else {
            cancelPendingPlacementSettle();
            cancelDockAnchorTransition();
            updatePillAppearance();
            updateWindowParamsForCurrentMode(false);
            applyVisibilityState();
        }
        flushPendingExpandIfAttached();
    }

    @Override public void onControlStep(String packageName, String opType, boolean active) {
        String label = chatClient.resolveAppLabel(packageName);
        postForInteraction(() -> {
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

    @Override public boolean coversScreen() {
        return sheetWindowAttached;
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

    @Override public void onAssistantProgress(String label, List<AlphaOverlayChatClient.StepSummary> steps) {
        long epoch = uiTurnEpoch.get();
        List<AlphaOverlayChatClient.StepSummary> safeSteps = steps == null ? List.of() : List.copyOf(steps);
        String cleanLabel = label == null ? "" : label.trim();
        mainHandler.post(() -> {
            if (epoch != uiTurnEpoch.get() || (!turnInFlight && activeAssistantBubble == null)) return;
            if (activeAssistantEntry == null) {
                restoreTypedTranscript();
                activeAssistantEntry = appendMessageEntry(false, "Thinking", true, "", List.of());
                activeAssistantBubble = activeAssistantEntry == null ? null : activeAssistantEntry.bubble;
            }
            if (activeAssistantEntry == null || activeAssistantEntry.hasReplyText) return;
            renderAssistantProgress(activeAssistantEntry, cleanLabel, safeSteps);
        });
    }

    @Override public void onAssistantDelta(String accumulatedText) {
        long epoch = uiTurnEpoch.get();
        mainHandler.post(() -> {
            if (epoch != uiTurnEpoch.get() || (!turnInFlight && activeAssistantBubble == null)) return;
            if (activeAssistantBubble == null) {
                restoreTypedTranscript();
                activeAssistantEntry = appendMessageEntry(false, "", false, "", List.of());
                activeAssistantBubble = activeAssistantEntry == null ? null : activeAssistantEntry.bubble;
                if (activeAssistantEntry != null) {
                    activeAssistantEntry.hasReplyText = true;
                    clearAssistantProgress(activeAssistantEntry);
                    renderAssistantEntry(activeAssistantEntry, accumulatedText, true);
                }
            } else {
                if (activeAssistantEntry != null) {
                    activeAssistantEntry.hasReplyText = true;
                    clearAssistantProgress(activeAssistantEntry);
                    renderAssistantEntry(activeAssistantEntry, accumulatedText, true);
                } else {
                    activeAssistantBubble.setShimmerActive(false, false);
                    activeAssistantBubble.setTextColor(activePalette.ink());
                    activeAssistantBubble.setText(formatAssistantMarkdown(accumulatedText, true));
                }
            }
        });
    }

    @Override public void onAssistantDone(String text, boolean spoken) {
        onAssistantResult(() -> text == null ? "" : text, spoken);
    }

    @Override public void onAssistantResult(Supplier<String> resolve, boolean spoken) {
        long epoch = uiTurnEpoch.get();
        mainHandler.post(() -> {
            if (epoch != uiTurnEpoch.get() || (!turnInFlight && activeAssistantBubble == null)) return;
            String finalText = resolve.get();
            if (finalText == null) return;
            finishCoreScreenReview();
            turnInFlight = false;
            clearAssistantProgress(activeAssistantEntry);
            if (!finalText.isEmpty()) {
                if (activeAssistantBubble == null) {
                    appendMessageEntry(false, finalText, false, "", List.of());
                } else if (activeAssistantEntry != null) {
                    activeAssistantEntry.hasReplyText = true;
                    renderAssistantEntry(activeAssistantEntry, finalText, false);
                } else {
                    activeAssistantBubble.setShimmerActive(false, false);
                    activeAssistantBubble.setTextColor(activePalette.ink());
                    activeAssistantBubble.setText(formatAssistantMarkdown(finalText, false));
                }
            } else if (activeAssistantBubble != null && messagesList != null) {
                activeAssistantBubble.setShimmerActive(false, false);
                if (activeAssistantEntry != null) {
                    messagesList.removeView(activeAssistantEntry.container);
                    messageEntries.remove(activeAssistantEntry);
                } else {
                    View row = activeAssistantBubble.getParent() instanceof View parent && parent.getParent() == messagesList
                        ? parent
                        : activeAssistantBubble;
                    messagesList.removeView(row);
                }
            }
            uiTurnEpoch.incrementAndGet();
            activeAssistantBubble = null;
            activeAssistantEntry = null;
            var scope = typedTurn == null ? null : retryScope();
            completedTypedChat = typedTurn != null && typedTurn.matches(scope) ? scope : null;
            typedTurn = null;
            activeTurnDraft = null;
            updateComposerActionButton();
            updateSheetComposerMode();
            updatePillAppearance();
        });
    }

    @Override public void onAssistantError(String message) {
        onAssistantError(AlphaOverlayChatClient.classifyErrorMessage(message));
    }

    @Override public void onAssistantError(AlphaOverlayChatClient.TurnError error) {
        finishAssistantError(error, false);
    }

    @Override public void onUnconfirmedTurn(AlphaOverlayChatClient.TurnError error) {
        finishAssistantError(error, true);
    }

    private void finishAssistantError(AlphaOverlayChatClient.TurnError error, boolean unconfirmed) {
        AlphaOverlayChatClient.TurnError safeError =
            error != null ? error : AlphaOverlayChatClient.classifyErrorMessage(null);
        long epoch = uiTurnEpoch.get();
        mainHandler.post(() -> {
            if (epoch != uiTurnEpoch.get() || (!turnInFlight && activeAssistantBubble == null)) return;
            uiTurnEpoch.incrementAndGet();
            finishCoreScreenReview();
            turnInFlight = false;
            var pending = typedTurn;
            typedTurn = null;
            if (unconfirmed && pending != null) {
                var scope = retryScope();
                if (pending.matches(scope)) {
                    typedTurn = new TypedTurn(scope, pending.turn(), pending.prompt(), safeError);
                }
            }
            TurnDraft failedDraft = activeTurnDraft;
            activeTurnDraft = null;
            clearAssistantProgress(activeAssistantEntry);
            String safeMessage = safeError.message() == null ? "" : safeError.message();
            MessageEntry errorEntry = activeAssistantEntry;
            if (activeAssistantBubble == null) {
                if (typedTurn != null && messagesList != null && messageEntries.isEmpty()) {
                    appendMessageEntry(true, typedTurn.prompt(), false, "", List.of());
                }
                errorEntry = appendMessageEntry(false, "", false, "", List.of());
            } else {
                activeAssistantBubble.setShimmerActive(false, false);
                activeAssistantBubble.setVisibility(View.VISIBLE);
                activeAssistantBubble.setText(safeMessage);
                if (errorEntry != null) {
                    errorEntry.text = safeMessage;
                }
            }
            if (errorEntry != null) {
                styleAssistantErrorNotice(errorEntry, safeMessage, safeError, failedDraft);
            } else if (activeAssistantBubble != null) {
                activeAssistantBubble.setTextColor(activePalette.secondary());
            }
            activeAssistantBubble = null;
            activeAssistantEntry = null;
            updateComposerActionButton();
            updateSheetComposerMode();
            updatePillAppearance();
        });
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private boolean mayRestorePair(RetryScope completed, ChatOrigin origin, long historyVisit) {
        return completed == completedTypedChat && historyVisit == sheetHistoryGeneration && mode == Mode.SHEET
            && !keyguardHidden && !isDeviceLocked() && !protectedForeground && !isSensitiveHidden()
            && AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext) && !chatClient.isActiveContextSensitive()
            && !AlphaControlPolicy.isBlockedTarget(foregroundPackage, foregroundActivity)
            && origin.presentation() != null && origin.equals(chatOrigin()) && completed.equals(retryScope())
            && isRootVisible() && shownOnSheet(messagesList) && shownOnSheet(inputField) && messageEntries.isEmpty()
            && !resetBusy() && !approvingLease && pendingStandaloneReview == null && queuedStandaloneReviews.isEmpty()
            && typedTurn == null && !isSheetSearchOpen() && !shownOnSheet(sheetHistoryPanel);
    }

    private void restoreCompletedPair() {
        var completed = completedTypedChat;
        if (completed == null || !messageEntries.isEmpty()) return;
        var origin = chatOrigin();
        long visit = sheetHistoryGeneration;
        // WindowManager may still be attaching this replacement sheet. Bind the visit before waiting.
        if (inputField == null) return;
        inputField.post(() -> {
            if (!mayRestorePair(completed, origin, visit)) return;
            chatClient.fetchCompletedPair(completed.route(), completed.owner(), (prompt, answer) -> mainHandler.post(() -> {
                if (!mayRestorePair(completed, origin, visit)) return;
                appendMessageEntry(true, prompt, false, "", List.of());
                appendMessageEntry(false, answer, false, "", List.of());
                scrollToLatestMessage();
            }));
        });
    }

    private void restoreTypedTranscript() {
        var saved = typedTurn;
        if (saved == null || messagesList == null || !messageEntries.isEmpty()
            || keyguardHidden || isDeviceLocked() || isSensitiveHidden() || protectedForeground) return;
        if (saved.notice() == null) {
            if (turnInFlight && saved.matches(retryScope())) {
                appendMessageEntry(true, saved.prompt(), false, "", List.of());
            }
            return;
        }
        if (!saved.sent().equals(retryScope())) {
            typedTurn = null;
            return;
        }
        appendMessageEntry(true, saved.prompt(), false, "", List.of());
        var entry = appendMessageEntry(false, "", false, "", List.of());
        if (entry != null) styleAssistantErrorNotice(entry, saved.notice().message(), saved.notice(), null);
    }

    private void styleAssistantErrorNotice(
        MessageEntry entry,
        String safeMessage,
        AlphaOverlayChatClient.TurnError error,
        TurnDraft failedDraft
    ) {
        entry.isErrorNotice = true;
        entry.hasReplyText = false;
        entry.text = safeMessage;
        entry.bubble.setShimmerActive(false, false);
        entry.showReplyText(true);
        entry.bubble.setTextColor(activePalette.secondary());
        entry.bubble.setText(safeMessage);
        if (entry.cardsContainer == null) return;
        entry.cardsContainer.removeAllViews();
        RetryScope failed = error.retryable() && failedDraft != null ? retryScope() : null;
        boolean showRetry = failed != null && failed.follows(failedDraft.sent())
            && (!failedDraft.prompt().isEmpty() || !failedDraft.attachments().isEmpty());
        boolean showSettings = error.action() != AlphaOverlayChatClient.ErrorAction.NONE;
        if (!showRetry && !showSettings) {
            entry.cardsContainer.setVisibility(View.GONE);
            return;
        }
        Context ctx = entry.cardsContainer.getContext();
        LinearLayout actionsRow = new LinearLayout(ctx);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        int pillCount = 0;
        if (showRetry) {
            TextView retryPill = buildErrorRecoveryPill(
                ctx,
                "Try again",
                false,
                view -> retryFailedTurn(failedDraft, failed, view)
            );
            actionsRow.addView(retryPill);
            pillCount++;
        }
        if (showSettings) {
            TextView settingsPill = buildErrorRecoveryPill(
                ctx,
                "Open Settings",
                true,
                view -> openAlphaSettings(error.action())
            );
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (pillCount > 0) lp.setMarginStart(dp(8));
            actionsRow.addView(settingsPill, lp);
        }
        entry.cardsContainer.addView(
            actionsRow,
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        );
        entry.cardsContainer.setVisibility(View.VISIBLE);
    }

    private TextView buildErrorRecoveryPill(
        Context ctx,
        String label,
        boolean primary,
        View.OnClickListener onClick
    ) {
        TextView pill = new TextView(ctx);
        pill.setText(label);
        pill.setContentDescription(label);
        pill.setTextColor(primary ? activePalette.onAlphaBlue() : activePalette.ink());
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(14), dp(8), dp(14), dp(8));
        pill.setBackground(primary
            ? roundedRect(activePalette.alphaBlue(), 0, 0, dp(18))
            : roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
        pill.setClickable(true);
        pill.setOnClickListener(onClick);
        return pill;
    }

    private void clearErrorRecoveryPills() {
        for (MessageEntry entry : messageEntries) {
            if (!entry.isErrorNotice || entry.cardsContainer == null) continue;
            entry.cardsContainer.removeAllViews();
            entry.cardsContainer.setVisibility(View.GONE);
        }
    }

    private RetryScope retryScope() {
        long generation = interactionGeneration.get();
        var binding = currentDraftBinding();
        if (binding != null) return new RetryScope(generation, binding.owner(), binding.route());
        var route = chatClient.draftRoute();
        return route.epoch() == 0L && route.conversation().isEmpty() && route.handed().isEmpty() && !route.forked()
            ? new RetryScope(generation, null, route) : null;
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    private void retryFailedTurn(TurnDraft draft, RetryScope failed, View pill) {
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (!currentComposerControl(visit, pill) || !isRootVisible() || protectedForeground || controlActive
            || !failed.equals(retryScope()) || isVoiceSessionActive()) return;
        EditText editor = visit.field();
        int start = editor.length();
        if (hasPendingComposerWork() || (start > 0 && (!failed.owns(draftBinding)
            || !draft.quote().isEmpty() || !draft.attachments().isEmpty()))) {
            Toast.makeText(appContext, R.string.alpha_overlay_toast_finish_draft, Toast.LENGTH_SHORT).show();
            return;
        }
        var batch = draft.attachments();
        for (int i = 0; i < batch.size(); i++) {
            if (!AlphaOverlayAttachments.canAddToBatch(batch.subList(0, i), batch.get(i))) {
                Toast.makeText(appContext, R.string.alpha_overlay_toast_attachment_unavailable, Toast.LENGTH_SHORT).show();
                return;
            }
        }
        closeAttachMediaSheet();
        closeExpandedMessageActions();
        if (!draft.prompt().isEmpty()) editor.append((start == 0 ? "" : "\n") + draft.prompt());
        if (!failed.equals(retryScope()) || !currentComposerControl(visit, pill)
            || (editor.length() != 0 && !failed.owns(draftBinding))) {
            if (editor.length() > start) editor.getText().delete(start, editor.length());
            return;
        }
        quotedMessageText = draft.quote();
        pendingAttachments.addAll(batch);
        recoveredDraft = failed;
        renderQuoteEditBar();
        renderPendingAttachmentsStrip();
        updateComposerActionButton();
        pill.setOnClickListener(null);
        pill.setVisibility(View.GONE);
        editor.setSelection(editor.length());
        showSoftKeyboard(editor);
    }

    static Intent buildSettingsIntent(Context context, AlphaOverlayChatClient.ErrorAction action) {
        String route = switch (action) {
            case OPEN_SETTINGS_ACCOUNT -> "account";
            case OPEN_SETTINGS_AI -> "provider-keys";
            case NONE -> "hub";
        };
        Intent targeted = new Intent(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.OS_SETTINGS_OPEN_ACTION)
            .setPackage(NATIVE_SETTINGS_PACKAGE)
            .putExtra(ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.OS_SETTINGS_EXTRA_ROUTE, route)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (context != null && context.getPackageManager() != null) {
            if (context.getPackageManager().resolveActivity(targeted, 0) != null) {
                return targeted;
            }
            Intent launcher = context.getPackageManager().getLaunchIntentForPackage(NATIVE_SETTINGS_PACKAGE);
            if (launcher != null) {
                launcher.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                return launcher;
            }
        }
        return new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private void openAlphaSettings(AlphaOverlayChatClient.ErrorAction action) {
        Context launchContext = fallbackServiceHost != null ? fallbackServiceHost : appContext;
        collapseSheet();
        Intent primary = buildSettingsIntent(launchContext, action);
        try {
            launchContext.startActivity(primary);
            return;
        } catch (RuntimeException ignored) {
        }
        try {
            launchContext.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) {
        }
    }

    @Override public void onScreenReview(String title, String detail, Consumer<Boolean> choose) {
        showReviewCard(null, title, detail, "Approve", "Decline", true, choose);
    }

    @Override public void onProposalReview(
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        Consumer<Boolean> choose
    ) {
        String safeApprove = approveLabel == null || approveLabel.isBlank() ? "Approve" : approveLabel.trim();
        String safeCancel = cancelLabel == null || cancelLabel.isBlank() ? "Cancel" : cancelLabel.trim();
        showReviewCard(null, title, detail, safeApprove, safeCancel, false, choose);
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Override public Consumer<String> captureCalendarAnswer(AlphaAgentService.Session owner, String conversation, String prompt) {
        long offer = uiTurnEpoch.get();
        long generation = interactionGeneration.get();
        if (offer == 0 || owner == null || conversation.isBlank() || prompt.isBlank()) return null;
        return text -> mainHandler.post(() -> {
            if (generation != interactionGeneration.get() || messagesList == null || keyguardHidden || isDeviceLocked()
                || isSensitiveHidden() || protectedForeground || text == null || text.isBlank()) return;
            var binding = currentDraftBinding();
            if (binding == null || !owner.equals(binding.owner()) || binding.route().epoch() != owner.epoch()
                || !conversation.equals(binding.route().conversation())) return;
            MessageEntry question = null;
            MessageEntry anchor = null;
            for (var entry : messageEntries) {
                if (entry.turn != offer) continue;
                if (entry.user) {
                    if (question != null || entry.calendarAnswered || !prompt.equals(entry.text)) return;
                    question = entry;
                }
                if (entry.isErrorNotice || entry.container.getParent() != messagesList) return;
                anchor = entry;
            }
            if (question == null || anchor == null) return;
            var answer = new TextView(messagesList.getContext());
            answer.setText(text);
            answer.setTextColor(activePalette.ink());
            answer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
            answer.setPaddingRelative(dp(30), dp(6), dp(24), 0);
            anchor.container.addView(answer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            question.calendarAnswered = true;
        });
    }

    @Override public long reviewOfferTurn() {
        return uiTurnEpoch.get();
    }

    @Override public void onTrackedProposalReview(
        String reviewId,
        String kind,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        Consumer<Boolean> choose
    ) {
        String safeApprove = approveLabel == null || approveLabel.isBlank() ? "Approve" : approveLabel.trim();
        String safeCancel = cancelLabel == null || cancelLabel.isBlank() ? "Cancel" : cancelLabel.trim();
        boolean notice = AlphaHeadlessDeviceActionClient.FILES_NOTICE.equals(kind);
        showReviewCard(reviewId, title, detail, notice ? null : safeApprove, safeCancel, false, choose);
    }

    @Override public BooleanSupplier readVisit() {
        long generation = interactionGeneration.get();
        Object presentation = sheetPresentation;
        return () -> presentation != null && presentation == sheetPresentation && generation == interactionGeneration.get();
    }

    @Override public BooleanSupplier filesDirectVisit() {
        long generation = interactionGeneration.get();
        Object presentation = sheetPresentation;
        long visit = brokerForegroundVisit.get();
        return () -> presentation != null && presentation == sheetPresentation
            && generation == interactionGeneration.get()
            && brokerForegroundVisit.get() == visit
            && mode == Mode.SHEET
            && !keyguardHidden && !isSensitiveHidden() && !protectedForeground && !isDeviceLocked();
    }

    // A reviewed read answers after onAssistantDone has already retired the streaming bubble.
    @Override public void onReadReply(String text, BooleanSupplier current) {
        mainHandler.post(() -> {
            if (!current.getAsBoolean() || mode != Mode.SHEET || turnInFlight || messagesList == null
                || isDeviceLocked() || isSensitiveHidden()) return;
            appendMessageBubble(false, text);
            scrollToLatestMessage();
        });
    }

    @Override public void dismissTrackedProposalReview(String reviewId) {
        if (reviewId == null || reviewId.isBlank()) return;
        postForInteraction(() -> {
            previouslyPresentedReviewIds.remove(reviewId);
            suppressedReviewOwnerConversations.remove(reviewId);
            if (reviewId.equals(pendingReviewId)) {
                clearReviewCard();
                pendingScreenReviewRequiresCoreVisit = false;
                presentNextQueuedReview();
                return;
            }
            if (queuedReviews.removeIf(request -> reviewId.equals(request.reviewId()))) {
                updateReviewQueueBadge();
            }
        });
    }

    private void showReviewCard(
        String reviewId,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        boolean requireCoreVisit,
        Consumer<Boolean> choose
    ) {
        long generation = interactionGeneration.get();
        Object presentation = sheetPresentation;
        mainHandler.post(() -> {
            if (generation != interactionGeneration.get() || presentation != sheetPresentation
                || !AlphaBrokerTurnBridge.reviewCurrent(choose)) {
                if (choose != null) choose.accept(requireCoreVisit ? Boolean.FALSE : null);
                return;
            }
            boolean isTracked = reviewId != null && !reviewId.isBlank();
            if (isTracked && suppressedReviewOwnerConversations.containsKey(reviewId)) {
                String ownerConversationId = suppressedReviewOwnerConversations.get(reviewId);
                String activeConversationId = chatClient.activeConversationId();
                if (ownerConversationId != null && !ownerConversationId.isEmpty()
                    && ownerConversationId.equals(activeConversationId)) {
                    suppressedReviewOwnerConversations.remove(reviewId);
                } else {
                    if (choose != null) {
                        choose.accept(null);
                    }
                    return;
                }
            }
            boolean resurfaced = isTracked && previouslyPresentedReviewIds.contains(reviewId);
            ReviewRequest request = new ReviewRequest(
                reviewId,
                title,
                detail,
                approveLabel,
                cancelLabel,
                requireCoreVisit,
                resurfaced,
                choose
            );
            if (pendingScreenReview != null) {
                if (isTracked) {
                    if (reviewId.equals(pendingReviewId)) {
                        return;
                    }
                    queuedReviews.removeIf(queued -> reviewId.equals(queued.reviewId()));
                }
                if (pendingScreenReviewRequiresCoreVisit && !requireCoreVisit) {
                    enqueueReviewNewestFirst(request);
                    updateReviewQueueBadge();
                    return;
                }
                if (!requireCoreVisit && resurfaced && (presentedReview == null || !presentedReview.resurfaced())) {
                    enqueueReviewNewestFirst(request);
                    updateReviewQueueBadge();
                    return;
                }
                ReviewRequest displaced = presentedReview;
                clearReviewCard();
                pendingScreenReviewRequiresCoreVisit = false;
                if (displaced != null) {
                    enqueueReviewNewestFirst(displaced);
                }
            }
            presentReviewCard(request);
            presentNextQueuedReview();
        });
    }

    private void recordPresentedReviewId(String reviewId) {
        if (reviewId == null || reviewId.isBlank()) return;
        previouslyPresentedReviewIds.remove(reviewId);
        previouslyPresentedReviewIds.add(reviewId);
        while (previouslyPresentedReviewIds.size() > MAX_PREVIOUSLY_PRESENTED_REVIEWS) {
            var it = previouslyPresentedReviewIds.iterator();
            it.next();
            it.remove();
        }
    }

    private void enqueueReviewNewestFirst(ReviewRequest request) {
        if (request == null) return;
        if (request.requireCoreVisit() || queuedReviews.isEmpty() || !queuedReviews.peekFirst().requireCoreVisit()) {
            queuedReviews.addFirst(request);
            return;
        }
        List<ReviewRequest> headScreenReviews = new ArrayList<>();
        while (!queuedReviews.isEmpty() && queuedReviews.peekFirst().requireCoreVisit()) {
            headScreenReviews.add(queuedReviews.pollFirst());
        }
        queuedReviews.addFirst(request);
        for (int i = headScreenReviews.size() - 1; i >= 0; i--) {
            queuedReviews.addFirst(headScreenReviews.get(i));
        }
    }

    /** A review resolves {@code null} unless the owner chooses on the current card. */
    private record ReviewRequest(
        String reviewId,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        boolean requireCoreVisit,
        boolean resurfaced,
        Consumer<Boolean> choose
    ) {
        boolean isTracked() {
            return reviewId != null && !reviewId.isBlank();
        }

        boolean isUntrackedLocalProposal() {
            return !requireCoreVisit && !isTracked();
        }
    }

    private Button decisionButton(Context context, String label, boolean primary) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        button.setTextColor(primary ? activePalette.onAlphaBlue() : activePalette.secondary());
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setBackground(roundedRect(primary ? activePalette.alphaBlue() : activePalette.surface(),
            primary ? activePalette.alphaBlue() : activePalette.border(), primary ? 0 : dp(1), dp(20)));
        button.setMinWidth(dp(64));
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setFocusable(true);
        button.setFocusableInTouchMode(false);
        button.setFilterTouchesWhenObscured(true);
        return button;
    }

    // spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
    private int reviewPosition(ReviewRequest request) {
        long offer = AlphaBrokerTurnBridge.reviewOfferTurn(request.choose());
        if (offer == 0L) return -1;
        for (int i = messageEntries.size() - 1; i >= 0; i--) {
            var entry = messageEntries.get(i);
            if (entry.turn != offer) continue;
            int index = messagesList.indexOfChild(entry.container);
            if (index >= 0) return index + 1;
        }
        return -1;
    }

    private void presentReviewCard(ReviewRequest request) {
        String title = request.title();
        String detail = request.detail();
        String approveLabel = request.approveLabel();
        String cancelLabel = request.cancelLabel();
        if (mode != Mode.SHEET || messagesList == null || !AlphaBrokerTurnBridge.reviewCurrent(request.choose())
            || (request.requireCoreVisit() && (coreAssistVisit == null || !seeScreenEnabled))) {
            request.choose().accept(null);
            return;
        }
        presentedReview = request;
        pendingScreenReview = request.choose();
        pendingReviewId = request.reviewId();
        pendingScreenReviewRequiresCoreVisit = request.requireCoreVisit();
        updateReplyChoices();
        recordPresentedReviewId(request.reviewId());
        Context ctx = messagesList.getContext();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(20)));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(4);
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
        titleView.setAccessibilityHeading(true);
        titleView.setTextColor(activePalette.ink());
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView queueBadge = new TextView(ctx);
        queueBadge.setTextColor(activePalette.secondary());
        queueBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        queueBadge.setPadding(dp(8), dp(2), dp(8), dp(2));
        queueBadge.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(10)));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        badgeLp.setMarginStart(dp(8));
        headerRow.addView(queueBadge, badgeLp);
        screenReviewQueueBadge = queueBadge;
        updateReviewQueueBadge();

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

        var visit = coreAssistVisit;
        BooleanSupplier current = () -> screenReviewRow == card && presentedReview == request && mode == Mode.SHEET
            && (!request.requireCoreVisit() || visit == coreAssistVisit) && isRootVisible()
            && !keyguardHidden && !isSensitiveHidden() && !isDeviceLocked();
        Button decline = decisionButton(ctx, cancelLabel, false);
        decline.setOnClickListener(view -> {
            if (current.getAsBoolean()) finishScreenReview(card, false);
        });
        LinearLayout.LayoutParams declineLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        declineLp.setMarginEnd(dp(8));
        choices.addView(decline, declineLp);

        if (approveLabel != null) {
            Button approve = decisionButton(ctx, approveLabel, true);
            approve.setOnClickListener(view -> {
                if (current.getAsBoolean()) finishScreenReview(card, true);
            });
            choices.addView(approve, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        card.addView(choices, choicesLp);
        screenReviewRow = card;
        int position = reviewPosition(request);
        messagesList.addView(card, position, cardLp);
        if (imeBottomInsetPx > 0) {
            syncSettledSheetGeometry(computeSheetBounds());
        }
        if (position < 0) scrollToLatestMessage();
    }

    private void updateReviewQueueBadge() {
        if (screenReviewQueueBadge == null) return;
        int total = (pendingScreenReview != null ? 1 : 0) + queuedReviews.size();
        if (total > 1) {
            screenReviewQueueBadge.setText(str(R.string.alpha_overlay_count_of, 1, total));
            screenReviewQueueBadge.setVisibility(View.VISIBLE);
        } else {
            screenReviewQueueBadge.setText("");
            screenReviewQueueBadge.setVisibility(View.GONE);
        }
    }

    private void pruneAbandonedLocalReviewCards() {
        List<ReviewRequest> pruned = new ArrayList<>();
        queuedReviews.removeIf(request -> request.isUntrackedLocalProposal() && pruned.add(request));
        if (presentedReview != null && presentedReview.isUntrackedLocalProposal()) {
            ReviewRequest active = presentedReview;
            clearReviewCard();
            pendingScreenReviewRequiresCoreVisit = false;
            pruned.add(active);
            presentNextQueuedReview();
        } else {
            updateReviewQueueBadge();
        }
        for (ReviewRequest request : pruned) {
            request.choose().accept(null);
        }
    }

    private void presentNextQueuedReview() {
        while (pendingScreenReview == null && !queuedReviews.isEmpty()) {
            presentReviewCard(queuedReviews.poll());
        }
        updateReviewQueueBadge();
    }

    private void finishCoreScreenReview() {
        List<ReviewRequest> interrupted = new ArrayList<>();
        queuedReviews.removeIf(request -> request.requireCoreVisit() && interrupted.add(request));
        for (ReviewRequest request : interrupted) request.choose().accept(null);
        if (pendingScreenReviewRequiresCoreVisit) {
            finishScreenReview(screenReviewRow, null);
        } else {
            updateReviewQueueBadge();
        }
    }

    private void dismissReviewCards() {
        List<ReviewRequest> dropped = new ArrayList<>(queuedReviews);
        queuedReviews.clear();
        Consumer<Boolean> choose = clearReviewCard();
        pendingScreenReviewRequiresCoreVisit = false;
        updateReplyChoices();
        if (choose != null) choose.accept(null);
        for (ReviewRequest request : dropped) request.choose().accept(null);
        dismissStandaloneReviewCards();
    }

    private void showStandaloneReviewCard(
        String reviewId,
        String kind,
        String title,
        String detail,
        String approveLabel,
        String cancelLabel,
        Consumer<Boolean> choose
    ) {
        if (isDeviceLocked() || isSensitiveHidden() || !AlphaBrokerTurnBridge.reviewCurrent(choose)) {
            if (choose != null) choose.accept(null);
            return;
        }
        pruneInactiveStandaloneReviews(false);
        String safeApprove = AlphaHeadlessDeviceActionClient.FILES_NOTICE.equals(kind)
            ? null
            : (approveLabel == null || approveLabel.isBlank() ? "Approve" : approveLabel.trim());
        String safeCancel = cancelLabel == null || cancelLabel.isBlank() ? "Cancel" : cancelLabel.trim();
        boolean isTracked = reviewId != null && !reviewId.isBlank();
        ReviewRequest request = new ReviewRequest(
            reviewId,
            title == null ? "Confirm action" : title,
            detail,
            safeApprove,
            safeCancel,
            false,
            false,
            choose != null ? choose : ignored -> {}
        );
        if (pendingStandaloneReview != null) {
            if (isTracked) {
                if (reviewId.equals(pendingStandaloneReviewId)) return;
                queuedStandaloneReviews.removeIf(queued -> reviewId.equals(queued.reviewId()));
            }
            queuedStandaloneReviews.addFirst(request);
            updateStandaloneReviewQueueBadge();
            return;
        }
        presentStandaloneReviewCard(request);
    }

    private void presentStandaloneReviewCard(ReviewRequest request) {
        if (request == null || isDeviceLocked() || isSensitiveHidden() || !AlphaBrokerTurnBridge.reviewCurrent(request.choose())) {
            if (request != null) request.choose().accept(null);
            return;
        }
        Context hostContext;
        int windowType;
        if (accessibilityHost != null) {
            hostContext = accessibilityHost;
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else if (fallbackServiceHost != null && Settings.canDrawOverlays(appContext)) {
            hostContext = fallbackServiceHost;
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else if (Settings.canDrawOverlays(appContext)) {
            hostContext = appContext;
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else {
            request.choose().accept(null);
            return;
        }
        WindowManager wm = hostContext.getSystemService(WindowManager.class);
        if (wm == null) {
            request.choose().accept(null);
            return;
        }
        activePalette = readCurrentPalette();
        FrameLayout container = new FrameLayout(hostContext) {
            @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
                if (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK
                    && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                    finishStandaloneReview(this, null);
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
        };
        container.setPadding(dp(16), dp(12), dp(16), dp(24));
        container.setOnTouchListener((v, event) -> {
            if (event != null && event.getAction() == android.view.MotionEvent.ACTION_OUTSIDE) {
                finishStandaloneReview(container, null);
                return true;
            }
            return false;
        });

        LinearLayout card = new LinearLayout(hostContext);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        card.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(20)));

        LinearLayout headerRow = new LinearLayout(hostContext);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView shield = new ImageView(hostContext);
        shield.setImageResource(R.drawable.ic_alpha_lucide_shield_alert);
        shield.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        LinearLayout.LayoutParams shieldLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        shieldLp.setMarginEnd(dp(8));
        headerRow.addView(shield, shieldLp);

        TextView titleView = new TextView(hostContext);
        titleView.setText(request.title());
        titleView.setAccessibilityHeading(true);
        titleView.setTextColor(activePalette.ink());
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView queueBadge = new TextView(hostContext);
        queueBadge.setTextColor(activePalette.secondary());
        queueBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        queueBadge.setPadding(dp(8), dp(2), dp(8), dp(2));
        queueBadge.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(10)));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        badgeLp.setMarginStart(dp(8));
        headerRow.addView(queueBadge, badgeLp);
        card.addView(headerRow);

        if (request.detail() != null && !request.detail().isBlank()) {
            TextView detailView = new TextView(hostContext);
            detailView.setText(request.detail());
            detailView.setTextColor(activePalette.secondary());
            detailView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            ScrollView details = new ScrollView(hostContext);
            details.addView(detailView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ));
            LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            );
            detailLp.topMargin = dp(8);
            card.addView(details, detailLp);
        }

        LinearLayout choices = new LinearLayout(hostContext);
        choices.setOrientation(LinearLayout.HORIZONTAL);
        choices.setGravity(Gravity.END);
        LinearLayout.LayoutParams choicesLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        choicesLp.topMargin = dp(14);

        BooleanSupplier current = () -> standaloneReviewWindow == container && presentedStandaloneReview == request
            && !keyguardHidden && !isSensitiveHidden() && !isDeviceLocked()
            && AlphaBrokerTurnBridge.reviewCurrent(request.choose());
        Button decline = decisionButton(hostContext, request.cancelLabel(), false);
        decline.setOnClickListener(view -> {
            if (current.getAsBoolean()) finishStandaloneReview(container, false);
        });
        LinearLayout.LayoutParams declineLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        declineLp.setMarginEnd(dp(8));
        choices.addView(decline, declineLp);

        if (request.approveLabel() != null) {
            Button approve = decisionButton(hostContext, request.approveLabel(), true);
            approve.setOnClickListener(view -> {
                if (current.getAsBoolean()) finishStandaloneReview(container, true);
            });
            choices.addView(approve, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        card.addView(choices, choicesLp);
        container.addView(card, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ));

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_DIM_BEHIND
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        );
        params.dimAmount = 0.55f;
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        try {
            wm.addView(container, params);
        } catch (RuntimeException failed) {
            request.choose().accept(null);
            return;
        }
        standaloneReviewWindow = container;
        standaloneReviewWindowManager = wm;
        standaloneReviewQueueBadge = queueBadge;
        presentedStandaloneReview = request;
        pendingStandaloneReview = request.choose();
        pendingStandaloneReviewId = request.reviewId();
        updateStandaloneReviewQueueBadge();
    }

    private void updateStandaloneReviewQueueBadge() {
        if (standaloneReviewQueueBadge == null) return;
        int total = (pendingStandaloneReview != null ? 1 : 0) + queuedStandaloneReviews.size();
        if (total > 1) {
            standaloneReviewQueueBadge.setText(str(R.string.alpha_overlay_count_of, 1, total));
            standaloneReviewQueueBadge.setVisibility(View.VISIBLE);
        } else {
            standaloneReviewQueueBadge.setText("");
            standaloneReviewQueueBadge.setVisibility(View.GONE);
        }
    }

    private Consumer<Boolean> clearStandaloneReviewWindow() {
        Consumer<Boolean> choose = pendingStandaloneReview;
        presentedStandaloneReview = null;
        pendingStandaloneReview = null;
        pendingStandaloneReviewId = null;
        standaloneReviewQueueBadge = null;
        View window = standaloneReviewWindow;
        WindowManager wm = standaloneReviewWindowManager;
        standaloneReviewWindow = null;
        standaloneReviewWindowManager = null;
        if (window != null && wm != null) {
            try {
                wm.removeViewImmediate(window);
            } catch (RuntimeException ignored) {
            }
        }
        return choose;
    }

    private void finishStandaloneReview(View window, Boolean approved) {
        if (window != standaloneReviewWindow) return;
        Consumer<Boolean> choose = clearStandaloneReviewWindow();
        if (choose != null) choose.accept(approved);
        presentNextStandaloneReview();
    }

    private void presentNextStandaloneReview() {
        while (pendingStandaloneReview == null && !queuedStandaloneReviews.isEmpty()) {
            presentStandaloneReviewCard(queuedStandaloneReviews.poll());
        }
    }

    private void dismissStandaloneReviewCard(String reviewId) {
        if (reviewId == null || reviewId.isBlank()) return;
        mainHandler.post(() -> {
            if (reviewId.equals(pendingStandaloneReviewId)) {
                Consumer<Boolean> choose = clearStandaloneReviewWindow();
                if (choose != null) choose.accept(null);
                presentNextStandaloneReview();
                return;
            }
            if (queuedStandaloneReviews.removeIf(request -> reviewId.equals(request.reviewId()))) {
                updateStandaloneReviewQueueBadge();
            }
        });
    }

    private void dismissStandaloneReviewCards() {
        List<ReviewRequest> dropped = new ArrayList<>(queuedStandaloneReviews);
        queuedStandaloneReviews.clear();
        Consumer<Boolean> choose = clearStandaloneReviewWindow();
        if (choose != null) choose.accept(null);
        for (ReviewRequest request : dropped) request.choose().accept(null);
    }

    private void pruneInactiveStandaloneReviews(boolean presentNext) {
        List<ReviewRequest> dropped = new ArrayList<>();
        queuedStandaloneReviews.removeIf(request ->
            !AlphaBrokerTurnBridge.reviewCurrent(request.choose()) && dropped.add(request));
        if (pendingStandaloneReview != null && !AlphaBrokerTurnBridge.reviewCurrent(pendingStandaloneReview)) {
            Consumer<Boolean> choose = clearStandaloneReviewWindow();
            if (choose != null) choose.accept(null);
            if (presentNext) presentNextStandaloneReview();
        } else {
            updateStandaloneReviewQueueBadge();
        }
        for (ReviewRequest request : dropped) request.choose().accept(null);
    }

    private void pruneInactiveExternalReviews() {
        pruneInactiveStandaloneReviews(true);
        List<ReviewRequest> droppedSheet = new ArrayList<>();
        queuedReviews.removeIf(request ->
            !AlphaBrokerTurnBridge.reviewCurrent(request.choose()) && droppedSheet.add(request));
        if (pendingScreenReview != null && !AlphaBrokerTurnBridge.reviewCurrent(pendingScreenReview)) {
            Consumer<Boolean> choose = clearReviewCard();
            pendingScreenReviewRequiresCoreVisit = false;
            if (choose != null) choose.accept(null);
            presentNextQueuedReview();
        } else {
            updateReviewQueueBadge();
        }
        for (ReviewRequest request : droppedSheet) request.choose().accept(null);
    }

    boolean hasStandaloneReviewWindowForTest() {
        return standaloneReviewWindow != null;
    }

    private Consumer<Boolean> clearReviewCard() {
        Consumer<Boolean> choose = pendingScreenReview;
        presentedReview = null;
        pendingScreenReview = null;
        pendingReviewId = null;
        screenReviewQueueBadge = null;
        boolean removed = screenReviewRow != null;
        if (screenReviewRow != null && messagesList != null) messagesList.removeView(screenReviewRow);
        screenReviewRow = null;
        if (removed && mode == Mode.SHEET && imeBottomInsetPx > 0) {
            syncSettledSheetGeometry(computeSheetBounds());
        }
        return choose;
    }

    private void finishScreenReview(LinearLayout card, Boolean approved) {
        if (card != screenReviewRow) return;
        if (approved != null && (mode != Mode.SHEET || !shownOnSheet(card) || card.getParent() != messagesList)) return;
        boolean requireCore = pendingScreenReviewRequiresCoreVisit;
        String finishedReviewId = pendingReviewId;
        Consumer<Boolean> choose = clearReviewCard();
        pendingScreenReviewRequiresCoreVisit = false;
        updateReplyChoices();
        if (finishedReviewId != null) {
            previouslyPresentedReviewIds.remove(finishedReviewId);
        }
        if (choose != null) {
            choose.accept(requireCore && (!seeScreenEnabled || coreAssistVisit == null) ? null : approved);
        }
        presentNextQueuedReview();
    }

    private void postForInteraction(Runnable task) {
        long generation = interactionGeneration.get();
        mainHandler.post(() -> {
            if (generation == interactionGeneration.get()) task.run();
        });
    }

    private void runOnMain(Runnable task) {
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else postForInteraction(task);
    }

    @Override public void onVoiceState(boolean listening, String statusText) {
        runOnMain(() -> {
            if (listening && mode != Mode.SHEET && externalImeVisible) {
                chatClient.retireVoiceCapture();
                return;
            }
            voiceListening = listening;
            String normalizedStatus = statusText == null ? "" : statusText.trim();
            String lowerStatus = normalizedStatus.toLowerCase(Locale.ROOT);
            voiceConnecting = listening && (lowerStatus.startsWith("starting") || lowerStatus.startsWith("connecting"));
            voiceTranscribing = !listening && lowerStatus.contains("transcrib");
            if (listening) {
                voicePaused = false;
                readingAloudMessageId = "";
                updateMessageReadAloudUi();
            } else if ("paused".equals(lowerStatus)) {
                voicePaused = true;
            } else if (!normalizedStatus.isEmpty()) {
                voicePaused = false;
            }
            if (!listening || voiceConnecting) {
                clearVoiceInterimBubble();
            }
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            if (voiceStatusView != null) {
                boolean isNonErrorVoiceStatus = lowerStatus.isEmpty()
                    || "paused".equals(lowerStatus)
                    || "muted".equals(lowerStatus)
                    || "mic muted".equals(lowerStatus)
                    || "microphone muted".equals(lowerStatus)
                    || "listening".equals(lowerStatus)
                    || "listening...".equals(lowerStatus)
                    || "listening…".equals(lowerStatus)
                    || "speaking".equals(lowerStatus)
                    || "transcribing".equals(lowerStatus)
                    || "transcribing...".equals(lowerStatus)
                    || "transcribing…".equals(lowerStatus)
                    || "thinking".equals(lowerStatus);
                boolean isErrorNotice = !listening
                    && !voiceTranscribing
                    && !voicePaused
                    && !isNonErrorVoiceStatus;
                voiceStatusView.setText(isErrorNotice ? normalizedStatus : "");
                voiceStatusView.setShimmerActive(false, false);
                voiceStatusView.setVisibility(isErrorNotice ? View.VISIBLE : View.GONE);
            }
            updateMicTint();
            updateSheetComposerMode();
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
        runOnMain(() -> {
            voicePaused = paused;
            if (paused) {
                voiceListening = false;
                voiceTranscribing = false;
                clearVoiceInterimBubble();
            }
            if (voiceStatusView != null) {
                voiceStatusView.setText("");
                voiceStatusView.setShimmerActive(false, false);
                voiceStatusView.setVisibility(View.GONE);
            }
            updateSheetComposerMode();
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
        runOnMain(() -> {
            if (!voiceListening || voiceConnecting || voicePaused || voiceTranscribing || isSensitiveHidden() || keyguardHidden) return;
            String words = partial == null ? "" : partial.trim();
            voicePreview = words.isEmpty() ? null : new VoicePreview(currentDraftBinding(), words);
            if (mode == Mode.SHEET) updateVoiceInterimBubble(words);
            else updatePillAppearance();
        });
    }

    @Override public void onVoiceLevelChanged(float normalizedLevel) {
        postForInteraction(() -> {
            if (pillWaveform != null) {
                pillWaveform.setVoiceLevel(normalizedLevel);
            }
            if (sheetVoiceWaveform != null) {
                sheetVoiceWaveform.setVoiceLevel(normalizedLevel);
            }
        });
    }

    @Override public void onVoicePlaybackState(boolean speaking) {
        boolean queued = Looper.myLooper() != Looper.getMainLooper();
        runOnMain(() -> {
            if (queued && speaking != chatClient.isVoicePlaybackActive()) return;
            voiceSpeaking = speaking;
            if (!speaking && !readingAloudMessageId.isEmpty()) {
                readingAloudMessageId = "";
                updateMessageReadAloudUi();
            }
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            updateSheetComposerMode();
            if (rootView != null && mode != Mode.SHEET) {
                if (speaking && !controlActive && mode == Mode.PILL) {
                    setMode(Mode.VOICE_ACTIVE);
                } else if (!speaking && !isVoiceSessionActive() && mode == Mode.VOICE_ACTIVE) {
                    setMode(restingMode());
                } else {
                    updatePillAppearance();
                }
            }
        });
    }

    @Override public void onVoiceDraft(String transcript) {
        postVoiceWords(transcript, true);
    }

    @Override public void onVoiceTranscript(String transcript) {
        postVoiceWords(transcript, false);
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"
    private void postVoiceWords(String transcript, boolean draftOnly) {
        var voice = chatClient.voiceDeliveryGuard();
        var route = chatClient.draftRoute();
        var binding = currentDraftBinding();
        postForInteraction(() -> {
            if (!voice.getAsBoolean() || !route.equals(chatClient.draftRoute())
                || !java.util.Objects.equals(binding, currentDraftBinding())) return;
            voiceTranscribing = false;
            clearVoiceInterimBubble();
            updateSheetComposerMode();
            deliverAmbientVoice(transcript, draftOnly);
        });
    }

    /**
     * Sends what the owner said as the next voice turn. Words said while Alpha is still thinking about a spoken turn
     * give up that reply and become the next turn; words that cannot be sent now are kept in the message box, and the owner is told.
     */
    private void deliverAmbientVoice(String transcript) {
        deliverAmbientVoice(transcript, false);
    }

    private void deliverAmbientVoice(String transcript, boolean draftOnly) {
        voiceTranscribing = false;
        clearVoiceInterimBubble();
        if (isSensitiveHidden() || isDeviceLocked() || transcript == null || transcript.isBlank()) return;
        if (rootView == null) ensureWindowAttached(true);
        if (rootView == null || inputField == null) {
            expandFromAssist(transcript, PillAction.OPEN, null);
            return;
        }
        boolean opening = mode != Mode.SHEET;
        boolean typed = inputField.length() != 0;
        if (opening) expandSheet(null, PillAction.OPEN, null);
        boolean held = pendingScreenReviewRequiresCoreVisit || pendingLease != null || screenFocusYield != null
            || !pendingAttachments.isEmpty() || !quotedMessageText.isEmpty() || !editingMessageId.isEmpty()
            || (turnInFlight && !chatClient.isSpokenTurnPending());
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (draftOnly || typed || held || !(opening || currentComposer(visit))) {
            keepSpokenWords(transcript);
            return;
        }
        if (turnInFlight) cancelActiveTurnAndResetUi();
        inputField.setText(transcript);
        inputField.setSelection(inputField.length());
        submitCurrentInput(Submission.SPOKEN);
    }

    private void keepSpokenWords(String transcript) {
        String typed = inputField.getText() == null ? "" : inputField.getText().toString();
        String separator = typed.isEmpty() || Character.isWhitespace(typed.charAt(typed.length() - 1)) ? "" : " ";
        String kept = typed + separator + transcript.trim();
        inputField.setText(kept);
        inputField.setSelection(inputField.length());
        showVoiceNotice(pendingScreenReviewRequiresCoreVisit
            ? "Answer the review first. What you said is in the message box."
            : "What you said is in the message box. Send it when you’re ready.");
    }

    /** Tells the owner that Android would not let Alpha keep the microphone while another app is in front. */
    void onMicrophoneKeepRefused() {
        mainHandler.post(() -> showVoiceNotice("Android won’t let Alpha listen behind other apps right now. Keep Ask Alpha open while you talk."));
    }

    private void showVoiceNotice(String notice) {
        if (voiceStatusView == null) return;
        voiceStatusView.setText(notice);
        voiceStatusView.setShimmerActive(false, false);
        voiceStatusView.setVisibility(View.VISIBLE);
    }

    @Override public void onLeaseRequested(AlphaOverlayChatClient.LeaseConsent consent, String appLabel) {
        postForInteraction(() -> {
            if (pendingLease == consent || approvingLease || leaseBar == null || leaseActions == null || leasePromptText == null
                || (!isRootVisible() && externalScreenReveal == null) || !consent.sourceCurrent().getAsBoolean()) return;
            clearLeasePrompt();
            pendingLease = consent;
            updateReplyChoices();
            Object presentation = sheetPresentation;
            String label = appLabel == null || appLabel.isBlank() ? consent.request().packageName() : appLabel;
            String detail = str(
                R.string.alpha_overlay_lease_detail,
                AlphaOverlayChatClient.APPROVED_CONTROL_OPS,
                label,
                AlphaOverlayChatClient.APPROVED_LEASE_MINUTES
            );
            leasePromptText.setText(str(R.string.alpha_overlay_lease_prompt, detail));
            Button deny = decisionButton(leaseBar.getContext(), str(R.string.alpha_overlay_lease_deny), false);
            Button allow = decisionButton(leaseBar.getContext(), str(R.string.alpha_overlay_lease_allow), true);
            deny.setContentDescription(str(R.string.alpha_overlay_lease_deny_desc, label));
            allow.setContentDescription(str(R.string.alpha_overlay_lease_allow_desc, detail));
            deny.setOnClickListener(view -> {
                if (pendingLease == consent && !approvingLease) clearLeasePrompt();
            });
            allow.setOnClickListener(view -> {
                if (pendingLease != consent || approvingLease) return;
                if (!isRootVisible() || !currentLeaseSource(presentation, consent.source()) ||
                    !consent.sourceCurrent().getAsBoolean()) {
                    clearLeasePrompt();
                    return;
                }
                approvingLease = true;
                allow.setEnabled(false);
                deny.setEnabled(false);
                chatClient.approveControlLease(consent, () -> pendingLease == consent && currentLeaseSource(presentation, consent.source()));
            });
            leaseDenyButton = deny;
            leaseAllowButton = allow;
            var denyLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            denyLp.setMarginEnd(dp(8));
            leaseActions.addView(deny, denyLp);
            leaseActions.addView(allow, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            leaseBar.setVisibility(View.VISIBLE);
        });
    }

    @Override public void onLeaseApproval(AlphaOverlayChatClient.LeaseConsent consent, AlphaOverlayChatClient.LeaseOutcome outcome) {
        postForInteraction(() -> {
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
            && source.canShare() && seeScreenEnabled && !keyguardHidden && !isSensitiveHidden() && !isDeviceLocked();
    }

    private void clearLeasePrompt() {
        if (pendingLease != null) {
            pendingLease = null;
            updateReplyChoices();
        }
        approvingLease = false;
        if (leaseBar != null) leaseBar.setVisibility(View.GONE);
        if (leasePromptText != null) leasePromptText.setText("");
        if (leaseActions != null) leaseActions.removeAllViews();
        leaseDenyButton = null;
        leaseAllowButton = null;
    }

    @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {
        postForInteraction(() -> {
            String target = label == null || label.isBlank() ? (packageName == null ? "" : packageName) : label;
            if (!active || !controlActive || !target.equals(controlAppLabel)) controlStopOutcome = null;
            controlActive = active;
            updateReplyChoices();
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
        postForInteraction(() -> {
            stoppingControl = false;
            controlStopOutcome = outcome;
            if (outcome == AlphaOverlayChatClient.ControlStopOutcome.STOPPED) {
                controlActive = false;
                updateReplyChoices();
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
        if (accessibilityHost != null) {
            hostContext = accessibilityHost;
            windowType = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        } else if (fallbackServiceHost != null && Settings.canDrawOverlays(appContext)) {
            hostContext = fallbackServiceHost;
            windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else {
            return;
        }
        Mode initialMode = restingMode();
        if (!forceAttach && shouldDetachDock(initialMode)) {
            return;
        }
        WindowManager wm = hostContext.getSystemService(WindowManager.class);
        if (wm == null) return;
        keyguardHidden = isDeviceLocked();
        activePalette = readCurrentPalette();
        refreshSeeScreenPreference();
        displayBars = readDisplayBars(wm);
        navBottomInsetPx = displayBars.bottom;
        statusTopInsetPx = displayBars.top;
        activePlacement = resolveCurrentPlacement();
        View built = buildRootHierarchy(hostContext);
        FrameLayout sheetHost = createSheetHostContainer(hostContext);
        if (sheetScrim != null && sheetScrim.getParent() instanceof ViewGroup parent) {
            parent.removeView(sheetScrim);
            sheetHost.addView(sheetScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ));
        }
        WindowManager.LayoutParams params = createPillLayoutParams(windowType);
        pendingTransientSurface = forceAttach;
        try {
            wm.addView(built, params);
            activeWindowManager = wm;
            activeWindowType = windowType;
            rootView = built;
            layoutParams = params;
            sheetWindowRoot = sheetHost;
            sheetTouchRegion = null;
            sheetLayoutParams = null;
            sheetWindowAttached = false;
            mode = initialMode;
            chatClient.warmResident();
            registerThemeObserver();
            applyThemePalette();
            updatePillAppearance();
            if (!forceAttach) {
                applyVisibilityState();
            }
            Log.i(TAG, "Attached Ask Alpha overlay (windowType=" + windowType + ", navBottomPx=" + navBottomInsetPx + ")");
        } catch (RuntimeException failed) {
            pendingTransientSurface = false;
            Log.w(TAG, "Failed to attach floating overlay (windowType=" + windowType + "): " + failed.getMessage());
            clearPendingExpand();
        }
    }

    private WindowInsetsCompat applyOverlayInsets(View view, WindowInsetsCompat insets) {
        if (view != (mode == Mode.SHEET ? activeSheetHostView() : rootView)) return insets;
        int bars = WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout();
        Insets safe = insets.getInsets(bars);
        if (view == sheetWindowRoot && sheetCard != null) {
            int gutter = dp(16);
            sheetCard.setPadding(gutter + safe.left, sheetCard.getPaddingTop(), gutter + safe.right, sheetCard.getPaddingBottom());
        }
        Insets stable = Insets.max(displayBars, Insets.max(safe, insets.getInsetsIgnoringVisibility(bars)));
        int measuredNav = stable.bottom;
        int measuredStatus = stable.top;
        if (mode != Mode.SHEET && layoutParams != null) {
            int edge = layoutParams.gravity & Gravity.VERTICAL_GRAVITY_MASK;
            if (edge == Gravity.BOTTOM) {
                measuredStatus = displayBars.top;
                if (measuredNav > displayBars.bottom && measuredNav == layoutParams.y) measuredNav = navBottomInsetPx;
            } else if (edge == Gravity.TOP) {
                measuredNav = displayBars.bottom;
                if (measuredStatus > displayBars.top && measuredStatus == layoutParams.y) measuredStatus = statusTopInsetPx;
            }
        }
        int ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
        boolean barsChanged = measuredNav != navBottomInsetPx || measuredStatus != statusTopInsetPx;
        boolean imeChanged = ime != imeBottomInsetPx;
        navBottomInsetPx = measuredNav;
        statusTopInsetPx = measuredStatus;
        imeBottomInsetPx = ime;
        notifyBackCollapseSettledIfReady();
        if (!barsChanged && !imeChanged) return insets;
        if (sheetCard != null && !sheetDragging && !sheetDismissing) {
            syncSettledSheetGeometry(computeSheetBounds());
        }
        if (barsChanged && mode != Mode.SHEET && !deferDockPlacement()) {
            cancelDockYAnimator();
            if (fixedControls != null && activePlacement != null && activePlacement.wideBar()) {
                activePlacement = resolveCurrentPlacement();
            }
            updateWindowParamsForCurrentMode();
        }
        if (!envHideAnimating) applyVisibilityState();
        return insets;
    }

    private FrameLayout createSheetHostContainer(Context hostContext) {
        FrameLayout host = new FrameLayout(hostContext) {
            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (focused && this == sheetWindowRoot) mainHandler.removeCallbacks(expireUnfocusedSheet);
            }

            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (mode == Mode.SHEET && event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) return true;
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                        handleSheetBackAction();
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
        };
        host.setBackgroundColor(Color.TRANSPARENT);
        host.setClipChildren(false);
        host.setClipToPadding(false);
        ViewCompat.setOnApplyWindowInsetsListener(host, this::applyOverlayInsets);
        host.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int newH = bottom - top;
            int oldH = oldBottom - oldTop;
            if (v == sheetWindowRoot && mode == Mode.SHEET) syncVolumeRegion();
            if (v == sheetWindowRoot && newH > 0 && newH != oldH && mode == Mode.SHEET && sheetCard != null && !sheetDragging && !sheetDismissing) {
                syncSettledSheetGeometry(computeSheetBounds());
            }
        });
        return host;
    }

    private void detachWindow() {
        cancelDockTouch();
        mainHandler.removeCallbacks(expireUnfocusedSheet);
        activeBackup = null;
        draftBinding = null;
        capturedScreen = null;
        AlphaAccessibilityService.clearAssistWebUri();
        if (!turnInFlight) uiTurnEpoch.incrementAndGet();
        imeBottomInsetPx = 0;
        dismissReviewCards();
        clearLeasePrompt();
        pendingTransientSurface = false;
        clearPendingExpand();
        endAssist();
        unregisterBackCallback();
        sheetDragging = false;
        sheetDismissing = false;
        sheetRising = false;
        sheetDragController.reset();
        cancelSheetHeightAnimator();
        cancelPillWidthAnimator();
        cancelPendingWindowHandover();
        clearPendingKeyboardFocus();
        cancelPendingEnvRestore();
        envHideAnimating = false;
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        if (sheetCard != null) sheetCard.animate().cancel();
        if (pillRingFrame != null) pillRingFrame.animate().cancel();
        if (pillContainer != null) pillContainer.animate().cancel();
        if (pillContentRow != null) pillContentRow.animate().cancel();
        if (pillKeyboardButton != null) pillKeyboardButton.animate().cancel();
        if (attachMediaSheet != null) attachMediaSheet.animate().cancel();
        if (sheetSearchBar != null) sheetSearchBar.animate().cancel();
        stopBreathingRingAnimator();
        if (pillLabel != null) {
            pillLabel.setShimmerActive(false, false);
        }
        if (pillWaveform != null) {
            pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
        }
        if (sheetVoiceWaveform != null) {
            sheetVoiceWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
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
        pickerHidden = false;
        syncTalkScreenHold(true);
        detachSheetWindowNow();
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
        sheetWindowRoot = null;
        sheetLayoutParams = null;
        retrySheetLayout = false;
        sheetWindowAttached = false;
        java.util.concurrent.CountDownLatch pendingLatch = pendingBackCollapseLatch;
        pendingBackCollapseLatch = null;
        if (pendingLatch != null) {
            pendingLatch.countDown();
        }
        backCallbackHostView = null;
        pillRingFrame = null;
        pillContainer = null;
        pillCenterSlot = null;
        pillContentRow = null;
        lastPillTargetWidthPx = 0;
        lastPillCenterKind = -1;
        pillMarkBadge = null;
        pillMarkIcon = null;
        pillActiveDot = null;
        pillWaveform = null;
        pillLabel = null;
        pillChatActions = null;
        pillKeyboardButton = null;
        pillMuteButton = null;
        pillPauseButton = null;
        pillMicButton = null;
        pillCancelButton = null;
        pillCancelText = null;
        pillCancelIcon = null;
        sheetScrim = null;
        sheetCard = null;
        dismissEditActions();
        sheetFooterContainer = null;
        compactKeyboard = false;
        sheetLayoutParamsUpdateCount = 0;
        sheetCardBg = null;
        lastSheetBgRadiusPx = -1;
        lastSheetBgStrokePx = -1;
        currentScrimAlphaFraction = 1f;
        sheetHeaderRow = null;
        sheetGrabberWrap = null;
        sheetGrabberBar = null;
        hideSheetControl = null;
        sheetHistoryButton = null;
        sheetExpandButton = null;
        sheetCollapseButton = null;
        sheetHeaderMarkBadge = null;
        sheetPrivacyBadge = null;
        attachMediaSheet = null;
        ownerAttachmentTiles = List.of();
        attachScreenshotTile = null;
        screenContextButton = null;
        screenshotChoice = null;
        attachSearchTile = null;
        historyNewChat = null;
        historyClose = null;
        sheetSearchBar = null;
        sheetSearchInput = null;
        sheetSearchCount = null;
        sheetSearchPrevButton = null;
        sheetSearchNextButton = null;
        sheetSearchCloseButton = null;
        sheetHistoryPanel = null;
        sheetHistoryStatus = null;
        sheetHistoryList = null;
        pendingHistoryPosition = -1;
        sheetHistoryGeneration++;
        sheetSearchQuery = "";
        sheetSearchMatches.clear();
        sheetSearchMatchIndex = -1;
        pillMotionInitialized = false;
        clearAttachmentChips();
        pendingAttachmentsScroll = null;
        pendingAttachmentsRow = null;
        quoteEditBar = null;
        quoteEditAccent = null;
        quoteEditLabel = null;
        quoteEditDismiss = null;
        composerBar = null;
        attachButton = null;
        sheetVoiceBar = null;
        sheetVoiceWaveform = null;
        sheetVoiceLabel = null;
        sheetVoiceMuteButton = null;
        sheetVoicePauseButton = null;
        sheetVoiceStopButton = null;
        leaseDenyButton = null;
        leaseAllowButton = null;
        screenPreviewChipRow = null;
        screenPreviewChipLabel = null;
        screenPreviewDismissBtn = null;
        voiceStatusView = null;
        leaseBar = null;
        leaseActions = null;
        leasePromptText = null;
        messagesScroll = null;
        messagesList = null;
        stopNotice = null;
        inputField = null;
        sendButton = null;
        activeAssistantBubble = null;
        activeAssistantEntry = null;
        activeTurnDraft = null;
        voiceInterimBubble = null;
        voicePreview = null;
        retireReplyChoices();
        messageEntries.clear();
        expandedActionsMessageId = "";
        readingAloudMessageId = "";
        editingMessageId = "";
        mode = Mode.HIDDEN;
        retireScreenshot();
        sheetPresentation = null;
    }

    private View buildRootHierarchy(Context hostContext) {
        FrameLayout root = new FrameLayout(hostContext) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (mode == Mode.SHEET && event != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) return true;
                    if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                        handleSheetBackAction();
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
        };
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        ViewCompat.setOnApplyWindowInsetsListener(root, this::applyOverlayInsets);

        root.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int newH = bottom - top;
            int oldH = oldBottom - oldTop;
            if (v == rootView && newH > 0 && newH != oldH && sheetWindowRoot == null && mode == Mode.SHEET && sheetCard != null && !sheetDragging && !sheetDismissing) {
                syncSettledSheetGeometry(computeSheetBounds());
            }
        });

        pillRingFrame = buildDockView(hostContext);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        );
        pillLp.setMargins(
            dp(PILL_SHADOW_INSET_H_DP),
            dp(AlphaIpcContract.DOCK_SHADOW_TOP_DP),
            dp(PILL_SHADOW_INSET_H_DP),
            dp(AlphaIpcContract.DOCK_SHADOW_BOTTOM_DP)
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
        int ring = dp(AlphaIpcContract.DOCK_RING_DP);
        ringFrame.setPadding(ring, ring, ring, ring);
        ringFrame.setBackground(roundedRect(Color.TRANSPARENT, Color.TRANSPARENT, 0, dp(33)));

        LinearLayout pill = new DockTouchContainer(hostContext);
        pill.setId(R.id.alpha_floating_pill);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP));
        pill.setPadding(dp(8), dp(6), dp(8), dp(6));
        pill.setElevation(dp(3));
        pill.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(31)));
        pill.setClickable(true);
        pill.setOnClickListener(view -> {
            if (isDockStowed()) {
                unstowDock();
            } else if (voiceSpeaking) {
                chatClient.interruptSpeechAndListen();
            } else if (activePlacement.cameraBubble()) {
                openPill(PillAction.OPEN);
            } else if (activePlacement.wideBar() && !controlActive && !isVoiceSessionActive()) {
                openPill(PillAction.TYPE);
            } else {
                openPill(controlActive ? PillAction.TYPE : PillAction.OPEN);
            }
        });

        FrameLayout markBadge = createCircularMarkBadge(hostContext, 42);
        markBadge.setContentDescription(str(R.string.alpha_overlay_ask_alpha));
        markBadge.setClickable(true);
        markBadge.setOnClickListener(view -> {
            if (voiceSpeaking) {
                chatClient.interruptSpeechAndListen();
            } else {
                openPill(controlActive ? PillAction.TYPE : PillAction.OPEN);
            }
        });
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        markLp.setMarginEnd(dp(10));
        pill.addView(markBadge, markLp);
        pillMarkBadge = markBadge;
        pillMarkIcon = (ImageView) markBadge.getChildAt(0);

        FrameLayout centerSlot = new FrameLayout(hostContext);
        centerSlot.setClipChildren(false);
        centerSlot.setClipToPadding(false);

        LinearLayout contentRow = new LinearLayout(hostContext);
        contentRow.setOrientation(LinearLayout.HORIZONTAL);
        contentRow.setGravity(Gravity.CENTER_VERTICAL);

        // spec/app/assistant/dock.md, "Story: Keep the app's screen while Ask Alpha rests"
        pillChatActions = createDockIconButton(hostContext, R.id.alpha_overlay_chat_actions,
            "Chat actions", R.drawable.ic_alpha_lucide_plus, 42);
        pillChatActions.setOnClickListener(view -> {
            if (view.isShown() && mode == Mode.PILL && canOpenPillActions()) openPill(PillAction.ACTIONS);
        });
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        actionsLp.setMarginEnd(dp(4));
        contentRow.addView(pillChatActions, actionsLp);

        View activeDot = new View(hostContext);
        activeDot.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(4)));
        activeDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(8));
        contentRow.addView(activeDot, dotLp);
        pillActiveDot = activeDot;

        AlphaDockWaveformView waveform = new AlphaDockWaveformView(hostContext);
        waveform.setId(R.id.alpha_overlay_waveform);
        waveform.setContentDescription(str(R.string.alpha_overlay_voice_waveform));
        waveform.setPreferredBarCount(35);
        waveform.setBarColor(activePalette.alphaBlue());
        waveform.setVisibility(View.GONE);
        waveform.setOnClickListener(view -> {
            if (voiceSpeaking) {
                chatClient.interruptSpeechAndListen();
            } else if (voiceListening) {
                chatClient.finishCurrentRecording();
            }
        });
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(dp(72), dp(28));
        waveLp.setMarginEnd(dp(8));
        contentRow.addView(waveform, waveLp);
        pillWaveform = waveform;

        AlphaShimmerLabelView label = new AlphaShimmerLabelView(hostContext);
        label.setText(R.string.alpha_overlay_ask_alpha);
        label.setTextColor(activePalette.secondary());
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        label.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelLp.setMarginEnd(dp(8));
        contentRow.addView(label, labelLp);
        pillLabel = label;

        centerSlot.addView(contentRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_VERTICAL
        ));
        pillContentRow = contentRow;

        ImageButton keyboardBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_keyboard,
            "Type to Alpha",
            R.drawable.ic_alpha_lucide_keyboard,
            40
        );
        keyboardBtn.setVisibility(View.GONE);
        keyboardBtn.setOnClickListener(view -> openPill(PillAction.TYPE));
        FrameLayout.LayoutParams kbLp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER);
        centerSlot.addView(keyboardBtn, kbLp);
        pillKeyboardButton = keyboardBtn;

        LinearLayout.LayoutParams centerLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        pill.addView(centerSlot, centerLp);
        pillCenterSlot = centerSlot;

        ImageButton muteBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_mute,
            "Mute speaker",
            R.drawable.ic_alpha_lucide_volume_2,
            40
        );
        muteBtn.setVisibility(View.GONE);
        muteBtn.setOnClickListener(view -> {
            boolean muted = chatClient.toggleSpeakerMuted();
            if (muted && !readingAloudMessageId.isEmpty()) {
                readingAloudMessageId = "";
                updateMessageReadAloudUi();
            }
            muteBtn.setImageResource(muted ? R.drawable.ic_alpha_lucide_volume_x : R.drawable.ic_alpha_lucide_volume_2);
            muteBtn.setContentDescription(str(muted ? R.string.alpha_overlay_unmute_speaker : R.string.alpha_overlay_mute_speaker));
            updatePillAppearance();
        });
        LinearLayout.LayoutParams muteLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        muteLp.setMarginEnd(dp(4));
        pill.addView(muteBtn, muteLp);
        pillMuteButton = muteBtn;

        ImageButton pauseBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_pause,
            "Mute microphone",
            R.drawable.ic_alpha_lucide_mic,
            40
        );
        pauseBtn.setVisibility(View.GONE);
        pauseBtn.setOnClickListener(view -> toggleVoiceMic());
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
                startInPlaceDockVoice();
            }
        });
        pill.addView(mic, new LinearLayout.LayoutParams(dp(42), dp(42)));
        pillMicButton = mic;

        LinearLayout cancelWrap = new LinearLayout(hostContext);
        cancelWrap.setId(R.id.alpha_overlay_cancel_control);
        cancelWrap.setContentDescription(str(R.string.alpha_overlay_cancel_control));
        cancelWrap.setOrientation(LinearLayout.HORIZONTAL);
        cancelWrap.setGravity(Gravity.CENTER);
        cancelWrap.setMinimumWidth(dp(42));
        cancelWrap.setMinimumHeight(dp(42));
        cancelWrap.setPadding(dp(10), dp(8), dp(10), dp(8));
        cancelWrap.setVisibility(View.GONE);
        cancelWrap.setOnClickListener(this::handleDockStopClicked);

        ImageView cancelIcon = new ImageView(hostContext);
        cancelIcon.setImageResource(R.drawable.ic_alpha_lucide_square);
        cancelIcon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        cancelWrap.addView(cancelIcon, new LinearLayout.LayoutParams(dp(14), dp(14)));
        pillCancelIcon = cancelIcon;

        TextView cancelText = new TextView(hostContext);
        cancelText.setText(R.string.alpha_overlay_stop);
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

    private final class DockTouchContainer extends LinearLayout {
        private long activeDownTime = Long.MIN_VALUE;
        private float downRawX;
        private float downRawY;
        private int startParamX;
        private int startParamY;
        private boolean startedOnButton;
        private boolean gestureStartedStowed;
        private boolean pendingClearance;
        private boolean dragging;
        private boolean verticalGestureLocked;
        private boolean swipeHandled;
        private VelocityTracker dockVelocityTracker;

        DockTouchContainer(Context context) {
            super(context);
        }

        private void resetDockVelocityTracker() {
            if (dockVelocityTracker != null) {
                dockVelocityTracker.recycle();
                dockVelocityTracker = null;
            }
        }

        private void trackDockMotion(MotionEvent event) {
            if (dockVelocityTracker == null) {
                dockVelocityTracker = VelocityTracker.obtain();
            }
            addRawMovement(dockVelocityTracker, event);
        }

        private boolean isPointInsideActionChild(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            View[] buttons = new View[] {
                pillMarkBadge,
                pillChatActions,
                pillKeyboardButton,
                pillMuteButton,
                pillPauseButton,
                pillMicButton,
                pillCancelButton
            };
            for (View child : buttons) {
                if (child == null || child.getVisibility() != View.VISIBLE) continue;
                float left = child.getLeft();
                float top = child.getTop();
                ViewGroup parent = child.getParent() instanceof ViewGroup vg ? vg : null;
                while (parent != null && parent != this) {
                    left += parent.getLeft();
                    top += parent.getTop();
                    parent = parent.getParent() instanceof ViewGroup vg ? vg : null;
                }
                if (x >= left && x <= left + child.getWidth() && y >= top && y <= top + child.getHeight()) {
                    return true;
                }
            }
            return false;
        }

        private void resetDockGestureTranslation(boolean animate) {
            if (pillRingFrame == null) return;
            pillRingFrame.animate().cancel();
            pillRingFrame.animate().setListener(null);
            if (!animate || Math.abs(pillRingFrame.getTranslationY()) < 0.5f || AlphaOverlayMotion.isReducedMotion(appContext)) {
                pillRingFrame.setTranslationY(0f);
                return;
            }
            pillRingFrame.animate()
                .translationY(0f)
                .setDuration(120L)
                .setInterpolator(AlphaOverlayMotion.sheetSettleInterpolator())
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        if (pillRingFrame != null) {
                            pillRingFrame.animate().setListener(null);
                            pillRingFrame.setTranslationY(0f);
                        }
                    }

                    @Override public void onAnimationCancel(Animator animation) {
                        if (pillRingFrame != null) {
                            pillRingFrame.animate().setListener(null);
                            pillRingFrame.setTranslationY(0f);
                        }
                    }
                })
                .start();
        }

        private void animateDockSnapFeedback() {
            if (pillRingFrame == null || AlphaOverlayMotion.isReducedMotion(appContext)) return;
            pillRingFrame.animate().cancel();
            pillRingFrame.animate().setListener(null);
            pillRingFrame.setScaleX(0.95f);
            pillRingFrame.setScaleY(0.95f);
            pillRingFrame.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(140L)
                .setInterpolator(AlphaOverlayMotion.sheetSettleInterpolator())
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        if (pillRingFrame != null) {
                            pillRingFrame.animate().setListener(null);
                            pillRingFrame.setScaleX(1f);
                            pillRingFrame.setScaleY(1f);
                        }
                    }

                    @Override public void onAnimationCancel(Animator animation) {
                        if (pillRingFrame != null) {
                            pillRingFrame.animate().setListener(null);
                            pillRingFrame.setScaleX(1f);
                            pillRingFrame.setScaleY(1f);
                        }
                    }
                })
                .start();
        }

        private boolean canStowDownNow() {
            return canStowDock() && !isDockStowed();
        }

        private void handleSwipeUpAction() {
            if (isDockStowed()) {
                unstowDock();
            } else {
                resetDockGestureTranslation(false);
                openPill(PillAction.OPEN);
            }
        }

        private void beginGestureIfNeeded(MotionEvent event, boolean checkActionChild) {
            long downTime = event.getDownTime();
            if (activeDownTime == downTime) {
                return;
            }
            activeDownTime = downTime;
            if (mode == Mode.PILL && (pendingPlacementSettleTask != null || dockYAnimator != null || dockAnchorTransitionActive)) {
                pendingClearance = true;
                cancelPendingPlacementSettle();
                cancelDockAnchorTransition();
            }
            downRawX = event.getRawX();
            downRawY = event.getRawY();
            startParamX = layoutParams.x;
            startParamY = layoutParams.y;
            startedOnButton = checkActionChild && isPointInsideActionChild(event);
            gestureStartedStowed = isDockStowed();
            dragging = false;
            verticalGestureLocked = false;
            swipeHandled = false;
            resetDockVelocityTracker();
            trackDockMotion(event);
        }

        private boolean handleMoveGesture(MotionEvent event) {
            if (activeDownTime != event.getDownTime()) return true;
            if (mode == Mode.SHEET || layoutParams == null || activeWindowManager == null) {
                return false;
            }
            if (swipeHandled) {
                return true;
            }
            trackDockMotion(event);
            float dx = event.getRawX() - downRawX;
            float dy = event.getRawY() - downRawY;
            float dragSlopPx = dp(AlphaDockLayoutPolicy.DRAG_SLOP_DP);

            if (!dragging && !verticalGestureLocked) {
                boolean clearlyVertical = Math.abs(dy) >= dragSlopPx && Math.abs(dy) > Math.abs(dx) * 1.15f;
                if (clearlyVertical && (dy < 0f || canStowDownNow() || gestureStartedStowed)) {
                    verticalGestureLocked = true;
                    setPressed(false);
                }
            }

            if (!dragging && pillRingFrame != null
                && (verticalGestureLocked || Math.abs(dy) > Math.abs(dx) * 1.15f)) {
                if (dy < -dp(6)) {
                    float maxUp = gestureStartedStowed ? dp(7) : dp(14);
                    float damping = gestureStartedStowed ? 0.20f : 0.28f;
                    pillRingFrame.setTranslationY(Math.max(-maxUp, dy * damping));
                } else if (dy > dp(6)) {
                    if (canStowDownNow()) {
                        pillRingFrame.setTranslationY(Math.min(dp(10), dy * 0.26f));
                    } else if (gestureStartedStowed && pillRingFrame.getTranslationY() != 0f) {
                        pillRingFrame.setTranslationY(0f);
                    }
                }
            }

            if (!dragging
                && AlphaDockLayoutPolicy.isSwipeUpToOpenSheet(dx, dy, dp(AlphaDockLayoutPolicy.SWIPE_UP_THRESHOLD_DP))) {
                swipeHandled = true;
                verticalGestureLocked = true;
                setPressed(false);
                resetDockVelocityTracker();
                handleSwipeUpAction();
                return true;
            }
            if (!dragging
                && canStowDownNow()
                && AlphaDockLayoutPolicy.isSwipeDownToStow(dx, dy, dp(AlphaDockLayoutPolicy.SWIPE_DOWN_STOW_THRESHOLD_DP))) {
                swipeHandled = true;
                verticalGestureLocked = true;
                setPressed(false);
                resetDockVelocityTracker();
                stowDock();
                return true;
            }
            if (!dragging && !verticalGestureLocked
                && !gestureStartedStowed
                && !isDockStowed()
                && !activePlacement.wideBar()
                && !controlActive
                && !isVoiceSessionActive()
                && currentAppMode() != AppMode.CAMERA) {
                float slopPx = dp(startedOnButton
                    ? AlphaDockLayoutPolicy.BUTTON_DRAG_SLOP_DP
                    : AlphaDockLayoutPolicy.DRAG_SLOP_DP);
                float horizontalRatio = startedOnButton ? 1.15f : 0.7f;
                if (Math.hypot(dx, dy) >= slopPx && Math.abs(dx) >= Math.abs(dy) * horizontalRatio) {
                    dragging = true;
                    cancelPillWidthAnimator();
                    setPressed(false);
                    resetDockGestureTranslation(false);
                }
            }
            if (dragging) {
                DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
                int nextY = Math.max(
                    navBottomInsetPx + dp(AlphaDockLayoutPolicy.DEFAULT_BOTTOM_MARGIN_DP),
                    Math.min(startParamY - Math.round(dy), Math.max(navBottomInsetPx + dp(120), dm.heightPixels - statusTopInsetPx - dp(120)))
                );
                int pillW = rootView != null && rootView.getWidth() > 0 ? rootView.getWidth() : dp(TUCKED_PILL_WIDTH_DP);
                int edgePad = dp(AlphaDockLayoutPolicy.EDGE_MARGIN_DP);
                int nextX;
                if ((layoutParams.gravity & Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL) {
                    int maxOffset = Math.max(0, (dm.widthPixels - pillW) / 2 - edgePad);
                    nextX = Math.max(-maxOffset, Math.min(maxOffset, startParamX + Math.round(dx)));
                } else {
                    int horizontalDir = (layoutParams.gravity & Gravity.END) == Gravity.END ? -1 : 1;
                    int maxX = Math.max(edgePad, dm.widthPixels - pillW - edgePad);
                    nextX = Math.max(edgePad, Math.min(maxX, startParamX + Math.round(dx) * horizontalDir));
                }
                layoutParams.x = nextX;
                layoutParams.y = nextY;
                try {
                    activeWindowManager.updateViewLayout(rootView, layoutParams);
                } catch (RuntimeException ignored) {
                }
                return true;
            }
            return verticalGestureLocked;
        }

        /** Hiding or replacing the window can take the terminal event away from this view. */
        private void abandonTouch() {
            if (activeDownTime == Long.MIN_VALUE) return;
            activeDownTime = Long.MIN_VALUE;
            resetDockVelocityTracker();
            pendingClearance = false;
            dragging = false;
            verticalGestureLocked = false;
            gestureStartedStowed = false;
            swipeHandled = false;
            setPressed(false);
            if (pillRingFrame != null) pillRingFrame.setTranslationY(0f);
        }

        private void settleAfterTouch() {
            mainHandler.post(() -> {
                if (pillContainer != this || mode != Mode.PILL || dockYAnimator != null || dockAnchorTransitionActive) return;
                applySettledPlacementTransition();
            });
        }

        private boolean finishGesture(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                boolean restore = dragging || pendingClearance;
                abandonTouch();
                if (restore) settleAfterTouch();
                return false;
            }
            if (activeDownTime != event.getDownTime()) return true;
            activeDownTime = Long.MIN_VALUE;
            if (pendingClearance) {
                pendingClearance = false;
                settleAfterTouch();
            }
            float vyPxPerSec = 0f;
            if (dockVelocityTracker != null) {
                if (event != null) addRawMovement(dockVelocityTracker, event);
                dockVelocityTracker.computeCurrentVelocity(1000);
                vyPxPerSec = dockVelocityTracker.getYVelocity();
                resetDockVelocityTracker();
            }
            if (swipeHandled) {
                swipeHandled = false;
                verticalGestureLocked = false;
                gestureStartedStowed = false;
                setPressed(false);
                return true;
            }
            if (dragging) {
                dragging = false;
                verticalGestureLocked = false;
                gestureStartedStowed = false;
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
                animateDockSnapFeedback();
                return true;
            }

            float dx = event.getRawX() - downRawX;
            float dy = event.getRawY() - downRawY;
            boolean wasVerticalLocked = verticalGestureLocked;
            boolean startedStowed = gestureStartedStowed;
            verticalGestureLocked = false;
            gestureStartedStowed = false;

            if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
                float density = dm.density > 0f ? dm.density : 1f;
                float upFlickPx = AlphaDockLayoutPolicy.SWIPE_UP_FLICK_DP_PER_SEC * density;
                float downFlickPx = AlphaDockLayoutPolicy.SWIPE_DOWN_FLICK_DP_PER_SEC * density;
                if (vyPxPerSec <= -upFlickPx && dy <= -dp(14) && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                    setPressed(false);
                    handleSwipeUpAction();
                    return true;
                }
                if (canStowDownNow() && vyPxPerSec >= downFlickPx && dy >= dp(12) && Math.abs(dy) > Math.abs(dx) * 1.15f) {
                    setPressed(false);
                    stowDock();
                    return true;
                }
            }

            resetDockGestureTranslation(true);
            float totalTravel = (float) Math.hypot(dx, dy);
            boolean downwardGestureOnStowed = startedStowed && dy >= dp(6) && Math.abs(dy) > Math.abs(dx);
            if (wasVerticalLocked || downwardGestureOnStowed || totalTravel >= dp(AlphaDockLayoutPolicy.DRAG_SLOP_DP)) {
                setPressed(false);
                return true;
            }
            return false;
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (mode == Mode.SHEET || layoutParams == null || activeWindowManager == null) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    beginGestureIfNeeded(event, true);
                    return false;
                }
                case MotionEvent.ACTION_MOVE -> {
                    return handleMoveGesture(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    return finishGesture(event);
                }
                default -> {
                    return false;
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (mode == Mode.SHEET || layoutParams == null || activeWindowManager == null) {
                return super.onTouchEvent(event);
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    beginGestureIfNeeded(event, false);
                    return super.onTouchEvent(event);
                }
                case MotionEvent.ACTION_MOVE -> {
                    if (handleMoveGesture(event)) return true;
                    return super.onTouchEvent(event);
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (finishGesture(event)) return true;
                    return super.onTouchEvent(event);
                }
                default -> {
                    return super.onTouchEvent(event);
                }
            }
        }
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

    private FrameLayout buildSheetView(Context hostContext) {
        FrameLayout scrim = new FrameLayout(hostContext) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN && editActions != null) {
                    Rect bounds = new Rect();
                    if (!editActions.getGlobalVisibleRect(bounds)
                        || !bounds.contains((int) event.getRawX(), (int) event.getRawY())) dismissEditActions();
                }
                return super.dispatchTouchEvent(event);
            }
        };
        scrim.setBackgroundColor(activePalette.isDark() ? COLOR_SCRIM_DARK : COLOR_SCRIM_LIGHT);
        scrim.setClickable(true);
        scrim.setOnClickListener(view -> {
            if (sheetDismissing) return;
            if (isAttachMediaSheetOpen()) {
                closeAttachMediaSheet();
                return;
            }
            if (!expandedActionsMessageId.isEmpty()) {
                closeExpandedMessageActions();
                return;
            }
            animateSheetCollapseAndClose(0f);
        });

        AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
        int initialHeight = AlphaOverlaySheetPhysics.restingHeightPx(rememberedSheetShare, bounds);
        currentSheetHeightPx = initialHeight;

        LinearLayout card = new LinearLayout(hostContext);
        card.setId(R.id.alpha_floating_sheet);
        card.setContentDescription(str(R.string.alpha_overlay_ask_alpha_sheet));
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(8), dp(16), 0);
        card.setElevation(dp(18));
        card.setClipToOutline(true);
        card.setClickable(true);
        card.setOnClickListener(view -> {
            closeExpandedMessageActions();
            closeAttachMediaSheet();
        });
        card.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int newH = bottom - top;
            int oldH = oldBottom - oldTop;
            if (v == sheetCard && newH > 0 && newH != oldH && mode == Mode.SHEET && !sheetDragging && !sheetDismissing) {
                syncSettledSheetGeometry(computeSheetBounds());
            }
        });
        sheetCard = card;
        updateSheetCardBackground(activePalette.sheetSurface(), activePalette.border(), dp(1), dp(30));

        FrameLayout header = new FrameLayout(hostContext);
        header.setMinimumHeight(dp(48));
        header.setPadding(0, dp(2), 0, dp(8));
        sheetHeaderRow = header;

        LinearLayout headerLeft = new LinearLayout(hostContext);
        headerLeft.setOrientation(LinearLayout.HORIZONTAL);
        headerLeft.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout mark = createCircularMarkBadge(hostContext, 34);
        mark.setContentDescription(str(R.string.alpha_overlay_ask_alpha));
        headerLeft.addView(mark, new LinearLayout.LayoutParams(dp(34), dp(34)));
        sheetHeaderMarkBadge = mark;

        TextView privacyBadge = new TextView(hostContext);
        privacyBadge.setId(R.id.alpha_overlay_privacy_badge);
        privacyBadge.setText(R.string.alpha_overlay_private);
        privacyBadge.setContentDescription(str(R.string.alpha_overlay_private_screen));
        privacyBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        privacyBadge.setTypeface(Typeface.DEFAULT_BOLD);
        privacyBadge.setTextColor(activePalette.secondary());
        privacyBadge.setPadding(dp(10), dp(4), dp(10), dp(4));
        privacyBadge.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));
        privacyBadge.setVisibility(View.GONE);
        LinearLayout.LayoutParams privacyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        privacyLp.setMarginStart(dp(8));
        headerLeft.addView(privacyBadge, privacyLp);
        header.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int limit = Math.max(0, (right - left) / 2 - dp(34 + 8 + 32 + 4));
            if (privacyBadge.getMaxWidth() != limit) privacyBadge.setMaxWidth(limit);
        });
        sheetPrivacyBadge = privacyBadge;

        header.addView(headerLeft, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.START | Gravity.CENTER_VERTICAL
        ));

        FrameLayout grabberWrap = new FrameLayout(hostContext);
        grabberWrap.setId(R.id.alpha_overlay_grabber);
        grabberWrap.setContentDescription(str(R.string.alpha_overlay_resize_chat));
        View grabber = new View(hostContext);
        grabber.setBackground(roundedRect(activePalette.border(), activePalette.border(), 0, dp(2)));
        grabberWrap.addView(grabber, new FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER));
        sheetGrabberWrap = grabberWrap;
        sheetGrabberBar = grabber;
        header.addView(grabberWrap, new FrameLayout.LayoutParams(
            dp(64),
            dp(44),
            Gravity.CENTER
        ));

        LinearLayout headerRight = new LinearLayout(hostContext);
        headerRight.setOrientation(LinearLayout.HORIZONTAL);
        headerRight.setGravity(Gravity.CENTER_VERTICAL);

        ImageButton expandBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_expand,
            "Expand chat",
            R.drawable.ic_alpha_lucide_maximize_2,
            38
        );
        expandBtn.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        expandBtn.setOnClickListener(view -> toggleSheetDetent());
        headerRight.addView(expandBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
        sheetExpandButton = expandBtn;

        ImageButton collapseBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_minimize,
            "Minimize chat",
            R.drawable.ic_alpha_lucide_chevron_down,
            38
        );
        collapseBtn.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        collapseBtn.setOnClickListener(view -> animateSheetCollapseAndClose());
        LinearLayout.LayoutParams collapseLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        collapseLp.setMarginStart(dp(2));
        headerRight.addView(collapseBtn, collapseLp);
        hideSheetControl = collapseBtn;
        sheetCollapseButton = collapseBtn;

        header.addView(headerRight, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END | Gravity.CENTER_VERTICAL
        ));

        attachSheetDragHandler(grabberWrap, true);
        attachSheetDragHandler(header, false);

        card.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout searchBar = buildSheetSearchBar(hostContext);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        searchLp.bottomMargin = dp(8);
        card.addView(searchBar, searchLp);
        sheetSearchBar = searchBar;

        LinearLayout lease = new LinearLayout(hostContext);
        lease.setOrientation(LinearLayout.VERTICAL);
        LinearLayout leaseHeading = new LinearLayout(hostContext);
        leaseHeading.setGravity(Gravity.CENTER_VERTICAL);
        lease.setPadding(dp(12), dp(10), dp(12), dp(10));
        lease.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
        lease.setVisibility(View.GONE);
        ImageView leaseIcon = new ImageView(hostContext);
        leaseIcon.setImageResource(R.drawable.ic_alpha_lucide_shield_alert);
        leaseIcon.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        LinearLayout.LayoutParams leaseIconLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        leaseIconLp.setMarginEnd(dp(8));
        leaseHeading.addView(leaseIcon, leaseIconLp);

        TextView leaseText = new TextView(hostContext);
        leaseText.setTextColor(activePalette.ink());
        leaseText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        leaseText.setAccessibilityHeading(true);
        leaseHeading.addView(leaseText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lease.addView(leaseHeading);
        leaseActions = new LinearLayout(hostContext);
        leaseActions.setPadding(0, dp(8), 0, 0);
        lease.addView(leaseActions);
        LinearLayout.LayoutParams leaseLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        leaseLp.bottomMargin = dp(8);
        card.addView(lease, leaseLp);
        leaseBar = lease;
        leasePromptText = leaseText;

        LinearLayout historyPanel = buildSheetHistoryPanel(hostContext);
        LinearLayout.LayoutParams historyLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        historyLp.bottomMargin = dp(8);
        card.addView(historyPanel, historyLp);
        sheetHistoryPanel = historyPanel;

        TranscriptScroll scroll = new TranscriptScroll(hostContext);
        scroll.setId(R.id.alpha_overlay_messages);
        scroll.setContentDescription(str(R.string.alpha_overlay_ask_alpha_messages));
        scroll.setFillViewport(true);
        LinearLayout list = new LinearLayout(hostContext);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(8), 0, dp(10));
        list.setOnClickListener(view -> {
            closeExpandedMessageActions();
            closeAttachMediaSheet();
        });
        scroll.addView(list, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        );
        card.addView(scroll, scrollLp);
        messagesScroll = scroll;
        messagesList = list;

        LinearLayout footer = new LinearLayout(hostContext);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackgroundColor(activePalette.sheetSurface());
        footer.setPadding(0, dp(6), 0, Math.max(navBottomInsetPx, imeBottomInsetPx) + dp(12));
        sheetFooterContainer = footer;
        LinearLayout previewChip = new LinearLayout(hostContext);
        previewChip.setId(R.id.alpha_overlay_screen_chip);
        previewChip.setOrientation(LinearLayout.HORIZONTAL);
        previewChip.setGravity(Gravity.CENTER_VERTICAL);
        previewChip.setPadding(dp(12), dp(6), dp(6), dp(6));
        previewChip.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
        previewChip.setVisibility(View.GONE);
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
        previewChip.addView(dismissPreview, new LinearLayout.LayoutParams(dp(26), dp(26)));
        footer.addView(previewChip, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        screenPreviewChipRow = previewChip;
        screenPreviewChipLabel = previewLabel;
        screenPreviewDismissBtn = dismissPreview;

        LinearLayout attachSheet = buildAttachMediaSheet(hostContext);
        LinearLayout.LayoutParams attachSheetLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        attachSheetLp.bottomMargin = dp(8);
        footer.addView(attachSheet, attachSheetLp);
        attachMediaSheet = attachSheet;

        HorizontalScrollView attScroll = new HorizontalScrollView(hostContext);
        attScroll.setId(R.id.alpha_overlay_attachments_strip);
        attScroll.setHorizontalScrollBarEnabled(false);
        attScroll.setVisibility(View.GONE);
        LinearLayout attRow = new LinearLayout(hostContext);
        attRow.setOrientation(LinearLayout.HORIZONTAL);
        attRow.setGravity(Gravity.CENTER_VERTICAL);
        attScroll.addView(attRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LinearLayout.LayoutParams attScrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        attScrollLp.bottomMargin = dp(8);
        footer.addView(attScroll, attScrollLp);
        pendingAttachmentsScroll = attScroll;
        pendingAttachmentsRow = attRow;

        LinearLayout quoteBar = new LinearLayout(hostContext);
        quoteBar.setId(R.id.alpha_overlay_quote_bar);
        quoteBar.setOrientation(LinearLayout.HORIZONTAL);
        quoteBar.setGravity(Gravity.CENTER_VERTICAL);
        quoteBar.setPadding(dp(10), dp(7), dp(6), dp(7));
        quoteBar.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));
        quoteBar.setVisibility(View.GONE);
        View qAccent = new View(hostContext);
        qAccent.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(2)));
        LinearLayout.LayoutParams qAccentLp = new LinearLayout.LayoutParams(dp(3), dp(22));
        qAccentLp.setMarginEnd(dp(10));
        quoteBar.addView(qAccent, qAccentLp);
        quoteEditAccent = qAccent;

        TextView qLabel = new TextView(hostContext);
        qLabel.setTextColor(activePalette.secondary());
        qLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        qLabel.setSingleLine(true);
        qLabel.setEllipsize(TextUtils.TruncateAt.END);
        quoteBar.addView(qLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        quoteEditLabel = qLabel;

        ImageButton qDismiss = createDockIconButton(
            hostContext,
            View.NO_ID,
            "Clear reply or edit",
            R.drawable.ic_alpha_lucide_x,
            28
        );
        qDismiss.setPadding(dp(6), dp(6), dp(6), dp(6));
        qDismiss.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        qDismiss.setOnClickListener(view -> clearQuoteAndEditState());
        quoteBar.addView(qDismiss, new LinearLayout.LayoutParams(dp(28), dp(28)));
        quoteEditDismiss = qDismiss;

        LinearLayout.LayoutParams quoteBarLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        quoteBarLp.bottomMargin = dp(8);
        footer.addView(quoteBar, quoteBarLp);
        quoteEditBar = quoteBar;

        AlphaShimmerLabelView voiceStatus = new AlphaShimmerLabelView(hostContext);
        voiceStatus.setShimmerColors(activePalette.secondary(), activePalette.ink(), activePalette.accent());
        voiceStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        voiceStatus.setPadding(dp(4), 0, dp(4), dp(6));
        voiceStatus.setVisibility(View.GONE);
        footer.addView(voiceStatus);
        voiceStatusView = voiceStatus;

        LinearLayout composer = new LinearLayout(hostContext);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setMinimumHeight(dp(56));
        composer.setPadding(dp(6), dp(6), dp(6), dp(6));
        composer.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(28)));
        composerBar = composer;

        ImageButton attachBtn = createDockIconButton(
            hostContext,
            R.id.alpha_overlay_attach,
            "Add attachment",
            R.drawable.ic_alpha_lucide_plus,
            40
        );
        attachBtn.setImageTintList(ColorStateList.valueOf(activePalette.ink()));
        attachBtn.setOnClickListener(view -> setAttachMediaSheetOpen(!isAttachMediaSheetOpen()));
        composer.addView(attachBtn, new LinearLayout.LayoutParams(dp(40), dp(40)));
        attachButton = attachBtn;

        EditText input = new EditText(hostContext) {
            @Override public ActionMode startActionMode(ActionMode.Callback callback, int type) {
                ActionMode nativeMenu = super.startActionMode(callback, type);
                // A WindowManager overlay has no Activity decor to present the text toolbar.
                if (nativeMenu == null && type == ActionMode.TYPE_FLOATING) showEditActions(this);
                return nativeMenu;
            }

            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (!focused && this == inputField) {
                    dismissEditActions();
                    closeExpandedMessageActions();
                }
            }
        };
        input.setOnLongClickListener(view -> input.length() == 0 && showEditActions(input));
        input.setId(R.id.alpha_overlay_input);
        input.setContentDescription(str(R.string.alpha_overlay_message_alpha));
        input.setHint(R.string.alpha_overlay_message_alpha);
        input.setHintTextColor(activePalette.secondary());
        input.setTextColor(activePalette.ink());
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, COMPOSER_SP * textFactor);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setImeOptions(INLINE_EDITOR | EditorInfo.IME_ACTION_SEND);
        input.setHorizontallyScrolling(false);
        input.setMaxLines(COMPOSER_LINES);
        input.setPadding(dp(6), dp(6), dp(6), dp(6));
        input.addTextChangedListener(new TextWatcher() {
            private boolean startedEmpty;
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                startedEmpty = s.length() == 0;
                if (inputField == input && (count > 0 || after > 0)) stopFollowingScreen();
            }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (inputField != input) return;
                dismissEditActions();
                if (s.length() == 0) {
                    secureDrafts.remove(activeBackup);
                    activeBackup = null;
                    draftBinding = null;
                } else if (startedEmpty) draftBinding = currentDraftBinding();
                updateComposerActionButton();
            }
        });
        input.setOnEditorActionListener((view, actionId, event) -> {
            if (view != inputField || !activeComposerSource(view)) return true;
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitCurrentInput(Submission.TYPED);
                return true;
            }
            if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) return true;
                if (event.getAction() == KeyEvent.ACTION_UP) {
                    submitCurrentInput(Submission.TYPED);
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

        ImageButton send = new ImageButton(hostContext);
        send.setId(R.id.alpha_overlay_send);
        send.setContentDescription(str(R.string.alpha_overlay_talk));
        send.setImageResource(R.drawable.ic_alpha_lucide_mic);
        send.setImageTintList(ColorStateList.valueOf(activePalette.ink()));
        send.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        send.setPadding(dp(10), dp(10), dp(10), dp(10));
        send.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(21)));
        send.setOnClickListener(view -> {
            if (view == sendButton && activeComposerSource(view)) handleComposerActionClicked();
        });
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        sendLp.setMarginStart(dp(6));
        composer.addView(send, sendLp);
        sendButton = send;

        footer.addView(composer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout voiceStrip = buildSheetVoiceBar(hostContext);
        footer.addView(voiceStrip, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        sheetVoiceBar = voiceStrip;

        card.addView(footer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.BOTTOM
        );
        scrim.addView(card, cardLp);
        return scrim;
    }

    private LinearLayout buildSheetSearchBar(Context ctx) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setId(R.id.alpha_overlay_search_bar);
        bar.setContentDescription(str(R.string.alpha_overlay_search_chat_bar));
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(2), dp(4), dp(6), dp(4));
        bar.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(16)));
        bar.setVisibility(View.GONE);

        ImageButton history = createDockIconButton(ctx, R.id.alpha_overlay_history,
            "Chat history", R.drawable.ic_alpha_lucide_history, 40);
        history.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        history.setOnClickListener(view -> {
            if (view.isShown() && isSheetSearchOpen()) openSheetHistoryPanel();
        });
        bar.addView(history, new LinearLayout.LayoutParams(dp(40), dp(44)));
        sheetHistoryButton = history;

        EditText searchInput = new EditText(ctx);
        searchInput.setId(R.id.alpha_overlay_search_input);
        searchInput.setContentDescription(str(R.string.alpha_overlay_search_messages));
        searchInput.setHint(R.string.alpha_overlay_search_messages_hint);
        searchInput.setHintTextColor(activePalette.secondary());
        searchInput.setTextColor(activePalette.ink());
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, SEARCH_SP * textFactor);
        searchInput.setSingleLine(true);
        searchInput.setBackgroundColor(Color.TRANSPARENT);
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT);
        searchInput.setImeOptions(INLINE_EDITOR | EditorInfo.IME_ACTION_SEARCH);
        searchInput.setPadding(0, dp(6), dp(6), dp(6));
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateSheetSearchMatches(s == null ? "" : s.toString());
            }
        });
        searchInput.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                stepSheetSearchMatch(1);
                return true;
            }
            return false;
        });
        bar.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sheetSearchInput = searchInput;

        TextView count = new TextView(ctx);
        count.setId(R.id.alpha_overlay_search_count);
        count.setText("");
        count.setTextColor(activePalette.secondary());
        count.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        count.setPadding(dp(4), 0, dp(4), 0);
        bar.addView(count, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        sheetSearchCount = count;

        ImageButton prevBtn = createDockIconButton(
            ctx,
            R.id.alpha_overlay_search_prev,
            "Previous match",
            R.drawable.ic_alpha_lucide_chevron_up,
            32
        );
        prevBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
        prevBtn.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        prevBtn.setOnClickListener(view -> stepSheetSearchMatch(-1));
        bar.addView(prevBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));
        sheetSearchPrevButton = prevBtn;

        ImageButton nextBtn = createDockIconButton(
            ctx,
            R.id.alpha_overlay_search_next,
            "Next match",
            R.drawable.ic_alpha_lucide_chevron_down,
            32
        );
        nextBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
        nextBtn.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        nextBtn.setOnClickListener(view -> stepSheetSearchMatch(1));
        bar.addView(nextBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));
        sheetSearchNextButton = nextBtn;

        ImageButton closeBtn = createDockIconButton(
            ctx,
            R.id.alpha_overlay_search_close,
            "Close search",
            R.drawable.ic_alpha_lucide_x,
            32
        );
        closeBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
        closeBtn.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
        closeBtn.setOnClickListener(view -> closeSheetSearchBar(true));
        bar.addView(closeBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));
        sheetSearchCloseButton = closeBtn;

        return bar;
    }

    private void openSheetSearchBar() {
        if (sheetSearchBar == null) return;
        closeAttachMediaSheet();
        closeSheetHistoryPanel();
        closeExpandedMessageActions();
        sheetSearchBar.animate().cancel();
        sheetSearchBar.setVisibility(View.VISIBLE);
        syncComposerVisibility();
        long dur = AlphaOverlayMotion.resolveDuration(appContext, PANEL_TRANSITION_DURATION_MS);
        if (dur > 0L) {
            sheetSearchBar.setAlpha(0f);
            sheetSearchBar.setTranslationY(-dp(8));
            sheetSearchBar.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(dur)
                .setInterpolator(AlphaOverlayMotion.standardInterpolator())
                .withLayer()
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        if (sheetSearchBar != null) {
                            sheetSearchBar.animate().setListener(null);
                            sheetSearchBar.setAlpha(1f);
                            sheetSearchBar.setTranslationY(0f);
                        }
                    }

                    @Override public void onAnimationCancel(Animator animation) {
                        if (sheetSearchBar != null) {
                            sheetSearchBar.animate().setListener(null);
                            sheetSearchBar.setAlpha(1f);
                            sheetSearchBar.setTranslationY(0f);
                        }
                    }
                })
                .start();
        } else {
            sheetSearchBar.setAlpha(1f);
            sheetSearchBar.setTranslationY(0f);
        }
        if (sheetSearchInput != null) {
            showSoftKeyboard(sheetSearchInput);
            updateSheetSearchMatches(sheetSearchInput.getText() == null ? "" : sheetSearchInput.getText().toString());
        }
    }

    private void closeSheetSearchBar(boolean animate) {
        if (sheetSearchBar == null) return;
        sheetSearchBar.animate().cancel();
        sheetSearchQuery = "";
        sheetSearchMatches.clear();
        sheetSearchMatchIndex = -1;
        applySheetSearchHighlights();
        if (sheetSearchInput != null && sheetSearchInput.length() > 0) {
            sheetSearchInput.setText("");
        }
        if (sheetSearchCount != null) {
            sheetSearchCount.setText("");
        }
        if (sheetSearchBar.getVisibility() != View.VISIBLE) return;
        long dur = animate ? AlphaOverlayMotion.resolveDuration(appContext, PANEL_TRANSITION_DURATION_MS) : 0L;
        if (dur > 0L) {
            sheetSearchBar.animate()
                .alpha(0f)
                .translationY(-dp(8))
                .setDuration(dur)
                .setInterpolator(AlphaOverlayMotion.standardInterpolator())
                .withLayer()
                .setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        if (sheetSearchBar != null) {
                            sheetSearchBar.animate().setListener(null);
                            sheetSearchBar.setVisibility(View.GONE);
                            syncComposerVisibility();
                            sheetSearchBar.setAlpha(1f);
                            sheetSearchBar.setTranslationY(0f);
                        }
                    }

                    @Override public void onAnimationCancel(Animator animation) {
                        if (sheetSearchBar != null) {
                            sheetSearchBar.animate().setListener(null);
                            sheetSearchBar.setAlpha(1f);
                            sheetSearchBar.setTranslationY(0f);
                        }
                    }
                })
                .start();
        } else {
            sheetSearchBar.setAlpha(1f);
            sheetSearchBar.setTranslationY(0f);
            sheetSearchBar.setVisibility(View.GONE);
            syncComposerVisibility();
        }
    }

    private void updateSheetSearchMatches(String rawQuery) {
        String clean = rawQuery == null ? "" : rawQuery.trim();
        sheetSearchQuery = clean;
        sheetSearchMatches.clear();
        if (!clean.isEmpty()) {
            String needle = clean.toLowerCase(Locale.ROOT);
            for (MessageEntry entry : messageEntries) {
                String haystack = entry.user ? entry.text : messagePlainText(entry.text);
                if (haystack != null && haystack.toLowerCase(Locale.ROOT).contains(needle)) {
                    sheetSearchMatches.add(entry);
                }
            }
        }
        if (sheetSearchMatches.isEmpty()) {
            sheetSearchMatchIndex = -1;
        } else if (sheetSearchMatchIndex < 0 || sheetSearchMatchIndex >= sheetSearchMatches.size()) {
            sheetSearchMatchIndex = 0;
        }
        updateSheetSearchCounterUi();
        applySheetSearchHighlights();
        scrollToActiveSheetSearchMatch();
    }

    private void stepSheetSearchMatch(int delta) {
        if (sheetSearchMatches.isEmpty()) return;
        int size = sheetSearchMatches.size();
        if (sheetSearchMatchIndex < 0) {
            sheetSearchMatchIndex = 0;
        } else {
            sheetSearchMatchIndex = (sheetSearchMatchIndex + delta + size) % size;
        }
        updateSheetSearchCounterUi();
        applySheetSearchHighlights();
        scrollToActiveSheetSearchMatch();
    }

    private void updateSheetSearchCounterUi() {
        if (sheetSearchCount != null) {
            if (sheetSearchQuery.isEmpty()) {
                sheetSearchCount.setText("");
            } else if (sheetSearchMatches.isEmpty()) {
                sheetSearchCount.setText(str(R.string.alpha_overlay_count_of, 0, 0));
            } else {
                sheetSearchCount.setText(str(R.string.alpha_overlay_count_of, sheetSearchMatchIndex + 1, sheetSearchMatches.size()));
            }
        }
        boolean hasMatches = !sheetSearchMatches.isEmpty();
        if (sheetSearchPrevButton != null) {
            sheetSearchPrevButton.setEnabled(hasMatches);
            sheetSearchPrevButton.setAlpha(hasMatches ? 1f : 0.35f);
        }
        if (sheetSearchNextButton != null) {
            sheetSearchNextButton.setEnabled(hasMatches);
            sheetSearchNextButton.setAlpha(hasMatches ? 1f : 0.35f);
        }
    }

    private void applySheetSearchHighlights() {
        MessageEntry active = sheetSearchMatchIndex >= 0 && sheetSearchMatchIndex < sheetSearchMatches.size()
            ? sheetSearchMatches.get(sheetSearchMatchIndex)
            : null;
        for (MessageEntry entry : messageEntries) {
            if (entry == null || entry.container == null) continue;
            boolean isActive = entry == active;
            boolean isMatch = sheetSearchMatches.contains(entry);
            if (isActive) {
                entry.container.setBackground(roundedRect(activePalette.accentTint(), activePalette.alphaBlue(), dp(1), dp(16)));
                entry.container.setPadding(dp(6), dp(4), dp(6), dp(4));
            } else if (isMatch) {
                entry.container.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(16)));
                entry.container.setPadding(dp(6), dp(4), dp(6), dp(4));
            } else {
                entry.container.setBackground(null);
                entry.container.setPadding(0, 0, 0, 0);
            }
        }
    }

    private void scrollToActiveSheetSearchMatch() {
        if (messagesScroll == null || sheetSearchMatchIndex < 0 || sheetSearchMatchIndex >= sheetSearchMatches.size()) {
            return;
        }
        MessageEntry target = sheetSearchMatches.get(sheetSearchMatchIndex);
        if (target == null || target.container == null) return;
        messagesScroll.post(() -> {
            if (messagesScroll != null && target.container != null) {
                int y = Math.max(0, target.container.getTop() - dp(12));
                messagesScroll.smoothScrollTo(0, y);
            }
        });
    }

    private LinearLayout buildAttachMediaSheet(Context ctx) {
        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setId(R.id.alpha_overlay_attach_sheet);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(10), dp(12), dp(10), dp(12));
        sheet.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(20)));
        sheet.setVisibility(View.GONE);

        LinearLayout tilesRow = new LinearLayout(ctx);
        tilesRow.setOrientation(LinearLayout.HORIZONTAL);
        tilesRow.setGravity(Gravity.CENTER_VERTICAL);

        attachScreenshotTile = createAttachTile(ctx, "Capture screenshot", "Screen", R.drawable.ic_alpha_lucide_scan);
        ownerAttachmentTiles = List.of(
            createAttachTile(ctx, "Photo library", "Photos", R.drawable.ic_alpha_lucide_image,
                () -> launchMediaPicker(AlphaOverlayMediaPickerActivity.MODE_PHOTOS)),
            createAttachTile(ctx, "Take photo", "Camera", R.drawable.ic_alpha_lucide_camera,
                () -> launchMediaPicker(AlphaOverlayMediaPickerActivity.MODE_CAMERA)),
            createAttachTile(ctx, "Files", "Files", R.drawable.ic_alpha_lucide_file_text,
                () -> launchMediaPicker(AlphaOverlayMediaPickerActivity.MODE_FILES)),
            attachScreenshotTile);
        ownerAttachmentTiles.forEach(tilesRow::addView);
        updateAttachScreenshotTileState();
        attachSearchTile = createAttachTile(ctx, "Search chat", "Search", R.drawable.ic_alpha_lucide_search,
            this::openSheetSearchBar);
        tilesRow.addView(attachSearchTile);

        sheet.addView(tilesRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        if (BuildConfig.ALPHA_CORE_HEADLESS && Build.VERSION.SDK_INT >= 37) {
            screenshotChoice = decisionButton(ctx, "Take screenshot", false);
            screenshotChoice.setVisibility(View.GONE);
            sheet.addView(screenshotChoice, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            screenContextButton = decisionButton(ctx, "", false);
            screenContextButton.setVisibility(View.GONE);
            sheet.addView(screenContextButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return sheet;
    }

    private LinearLayout buildSheetHistoryPanel(Context ctx) {
        LinearLayout panel = new LinearLayout(ctx);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setContentDescription(str(R.string.alpha_overlay_chat_history));
        panel.setPadding(dp(12), dp(10), dp(12), dp(10));
        panel.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
        panel.setVisibility(View.GONE);

        LinearLayout headerRow = new LinearLayout(ctx);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(ctx);
        title.setText(R.string.alpha_overlay_chat_history);
        title.setTextColor(activePalette.ink());
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView newChatBtn = new TextView(ctx);
        newChatBtn.setId(R.id.alpha_overlay_new_chat);
        newChatBtn.setText(R.string.alpha_overlay_new_chat);
        newChatBtn.setMinimumHeight(dp(48));
        newChatBtn.setContentDescription(str(R.string.alpha_overlay_start_new_chat));
        newChatBtn.setTextColor(activePalette.onAlphaBlue());
        newChatBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        newChatBtn.setTypeface(Typeface.DEFAULT_BOLD);
        newChatBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        newChatBtn.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(14)));
        newChatBtn.setOnClickListener(view -> {
            if (view.isShown()) requestChatSwitch(null, List.of());
        });
        LinearLayout.LayoutParams newLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        newLp.setMarginEnd(dp(8));
        headerRow.addView(newChatBtn, newLp);
        historyNewChat = newChatBtn;

        ImageButton closeBtn = createDockIconButton(
            ctx,
            View.NO_ID,
            "Close chat history",
            R.drawable.ic_alpha_lucide_x,
            32
        );
        closeBtn.setOnClickListener(view -> closeSheetHistoryPanel());
        historyClose = closeBtn;
        headerRow.addView(closeBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));

        panel.addView(headerRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        TextView status = new TextView(ctx);
        status.setTextColor(activePalette.secondary());
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        status.setPadding(0, dp(8), 0, dp(4));
        status.setVisibility(View.GONE);
        panel.addView(status, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        sheetHistoryStatus = status;

        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setNestedScrollingEnabled(true);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.setOnScrollChangeListener((view, x, y, oldX, oldY) -> {
            if (list == sheetHistoryList && pendingHistoryPosition >= 0
                && !fullyVisibleHistoryRow(list.getChildAt(pendingHistoryPosition))) {
                pendingHistoryPosition = -1;
                sheetHistoryGeneration++;
                chatSwitchNotice("Chat moved out of view. Choose again.");
            }
        });
        scroll.addView(list, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(190)
        );
        scrollLp.topMargin = dp(8);
        panel.addView(scroll, scrollLp);
        sheetHistoryList = list;

        return panel;
    }

    private void openSheetHistoryPanel() {
        if (sheetHistoryPanel == null) return;
        closeAttachMediaSheet();
        closeSheetSearchBar(false);
        pendingHistoryPosition = -1;
        sheetHistoryPanel.setVisibility(View.VISIBLE);
        if (sheetHistoryList != null) sheetHistoryList.removeAllViews();
        if (sheetHistoryStatus != null) {
            sheetHistoryStatus.setText(R.string.alpha_overlay_loading_chats);
            sheetHistoryStatus.setVisibility(View.VISIBLE);
        }
        long gen = ++sheetHistoryGeneration;
        DraftBinding origin = currentDraftBinding();
        if (origin == null) {
            chatSwitchNotice("Connect to Alpha to see saved chats.");
            return;
        }
        chatClient.fetchConversationHistory(origin.owner().epoch(),
            items -> mainHandler.post(() -> {
                if (gen != sheetHistoryGeneration || sheetHistoryPanel == null
                    || sheetHistoryPanel.getVisibility() != View.VISIBLE) return;
                if (!origin.equals(currentDraftBinding()) || isDeviceLocked() || isSensitiveHidden()) {
                    closeSheetHistoryPanel();
                    return;
                }
                renderSheetHistoryItems(items, origin);
            }),
            errorMessage -> mainHandler.post(() -> {
                if (gen != sheetHistoryGeneration || sheetHistoryStatus == null) return;
                sheetHistoryStatus.setText(errorMessage == null || errorMessage.isBlank()
                    ? str(R.string.alpha_overlay_history_load_error) : errorMessage);
                sheetHistoryStatus.setVisibility(View.VISIBLE);
            })
        );
    }

    private void closeSheetHistoryPanel() {
        pendingHistoryPosition = -1;
        sheetHistoryGeneration++;
        if (sheetHistoryList != null) sheetHistoryList.removeAllViews();
        if (sheetHistoryPanel != null) {
            sheetHistoryPanel.setVisibility(View.GONE);
        }
    }

    private static final String HISTORY_POSITION = "Open chat in position ";
    private record HistoryRow(int index, DraftBinding binding, AlphaOverlayChatClient.ConversationSummary chat) {
        String label() { return HISTORY_POSITION + (index + 1); }
    }

    private void renderSheetHistoryItems(List<AlphaOverlayChatClient.ConversationSummary> items, DraftBinding origin) {
        if (sheetHistoryList == null || sheetHistoryStatus == null || sheetHistoryPanel == null) return;
        sheetHistoryList.removeAllViews();
        if (items == null || items.isEmpty()) {
            sheetHistoryStatus.setText(R.string.alpha_overlay_no_saved_chats);
            sheetHistoryStatus.setVisibility(View.VISIBLE);
            return;
        }
        sheetHistoryStatus.setVisibility(View.GONE);
        Context ctx = sheetHistoryPanel.getContext();
        String activeId = chatClient.activeConversationId();
        int limit = Math.min(items.size(), HISTORY_LIMIT);
        for (int i = 0; i < limit; i++) {
            AlphaOverlayChatClient.ConversationSummary item = items.get(i);
            boolean current = !activeId.isEmpty() && activeId.equals(item.id());
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            row.setBackground(roundedRect(
                current ? activePalette.accentTint() : activePalette.surface(),
                current ? activePalette.alphaBlue() : activePalette.border(),
                dp(1),
                dp(12)
            ));
            row.setContentDescription(str(R.string.alpha_overlay_open_chat_desc, item.title()));
            row.setTag(new HistoryRow(i, origin, item));
            row.setMinimumHeight(dp(48));
            row.setOnClickListener(view -> {
                if (view.getParent() == sheetHistoryList && view.isShown() && origin.equals(currentDraftBinding())) {
                    selectHistoryConversation(item);
                }
            });

            TextView titleView = new TextView(ctx);
            titleView.setText(item.title());
            titleView.setTextColor(activePalette.ink());
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
            titleView.setSingleLine(true);
            titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (current) {
                TextView badge = new TextView(ctx);
                badge.setText(R.string.alpha_overlay_current);
                badge.setTextColor(activePalette.accent());
                badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                badge.setTypeface(Typeface.DEFAULT_BOLD);
                LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                );
                badgeLp.setMarginStart(dp(8));
                row.addView(badge, badgeLp);
            }

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (i > 0) rowLp.topMargin = dp(6);
            sheetHistoryList.addView(row, rowLp);
        }
    }

    private void recordSuppressedStaleReviewId(String reviewId, String ownerConversationId) {
        if (reviewId == null || reviewId.isBlank()) return;
        String cleanOwner = ownerConversationId == null ? "" : ownerConversationId.trim();
        String existing = suppressedReviewOwnerConversations.get(reviewId);
        if (existing != null && !existing.isEmpty()) {
            return;
        }
        suppressedReviewOwnerConversations.remove(reviewId);
        suppressedReviewOwnerConversations.put(reviewId, cleanOwner);
        while (suppressedReviewOwnerConversations.size() > MAX_PREVIOUSLY_PRESENTED_REVIEWS) {
            var it = suppressedReviewOwnerConversations.entrySet().iterator();
            it.next();
            it.remove();
        }
    }

    private void clearSuppressedReviewsForConversation(String conversationId) {
        if (conversationId == null || conversationId.isBlank()) return;
        String clean = conversationId.trim();
        suppressedReviewOwnerConversations.entrySet().removeIf(entry -> clean.equals(entry.getValue()));
    }

    private void suppressStaleReviewsForConversationSwitch(
        String leavingConversationId,
        boolean includeAllPreviouslyPresented
    ) {
        if (pendingReviewId != null) {
            recordSuppressedStaleReviewId(pendingReviewId, leavingConversationId);
        }
        if (presentedReview != null && presentedReview.isTracked()) {
            recordSuppressedStaleReviewId(presentedReview.reviewId(), leavingConversationId);
        }
        for (ReviewRequest queued : queuedReviews) {
            if (queued != null && queued.isTracked()) {
                recordSuppressedStaleReviewId(queued.reviewId(), leavingConversationId);
            }
        }
        if (includeAllPreviouslyPresented) {
            for (String prevId : previouslyPresentedReviewIds) {
                recordSuppressedStaleReviewId(prevId, leavingConversationId);
            }
        }
    }

    private void startNewChatFromOverlay() {
        closeAttachMediaSheet();
        closeSheetSearchBar(false);
        closeSheetHistoryPanel();
        suppressStaleReviewsForConversationSwitch(chatClient.activeConversationId(), true);
        clearSheetMessagesForSwitch();
        chatClient.startNewConversation();
        updateComposerActionButton();
        updateSheetComposerMode();
    }

    private ChatOrigin chatOrigin() {
        return new ChatOrigin(interactionGeneration.get(), sheetPresentation, composerRevision, currentDraftBinding());
    }

    private boolean resetAllowed() {
        return !isDeviceLocked() && !setupHidden && (NATIVE_SETTINGS_PACKAGE.equals(foregroundPackage)
            || (!isSensitiveHidden() && !protectedForeground));
    }

    private boolean resetBusy() {
        return composerBusy() || pendingExpand != null || pendingVoiceHandoff != null || sheetDismissing ||
            controlActive || stoppingControl || externalScreenReveal != null || screenFocusYield != null ||
            !queuedReviews.isEmpty() || presentedReview != null || pendingReviewId != null ||
            activeTurnDraft != null || chatClient.isVoiceActivityActive();
    }

    static AlphaHeadlessDeviceActionClient idleControls() {
        var controller = instance;
        if (controller == null || Looper.myLooper() != Looper.getMainLooper() || controller.resetBusy()
            || (controller.mode != Mode.PILL && controller.mode != Mode.HIDDEN)
            || (controller.resetTicket != null && SystemClock.elapsedRealtime() < controller.resetTicket.expires())
            || controller.approvingLease || controller.pendingLease != null || controller.pendingScreenReview != null
            || controller.pendingStandaloneReview != null
            || !controller.queuedStandaloneReviews.isEmpty()
            || controller.setupHidden || controller.isDeviceLocked()) return null;
        return controller.deviceActionClient();
    }

    Bundle resetFromSettings(boolean confirm, String token) {
        if (Looper.myLooper() != Looper.getMainLooper() || !BuildConfig.ALPHA_CORE_HEADLESS) {
            return AlphaOverlayReset.result("unavailable");
        }
        ResetTicket pending = resetTicket;
        if (confirm && (pending == null || !pending.token().equals(token))) return AlphaOverlayReset.result("stale");
        resetTicket = null;
        ChatOrigin origin = chatOrigin();
        if (confirm && (SystemClock.elapsedRealtime() >= pending.expires() || !origin.equals(pending.origin()))) {
            return AlphaOverlayReset.result("stale");
        }
        if (origin.binding() == null || !resetAllowed()) {
            return AlphaOverlayReset.result("unavailable");
        }
        if (resetBusy()) return AlphaOverlayReset.result("busy");
        if (!confirm) {
            resetTicket = new ResetTicket(UUID.randomUUID().toString(), origin, SystemClock.elapsedRealtime() + 60_000);
            Bundle result = AlphaOverlayReset.result(null);
            result.putString("token", resetTicket.token());
            return result;
        }
        BooleanSupplier current = () -> origin.equals(chatOrigin()) && resetAllowed() && !resetBusy();
        if (!AlphaOverlayReset.begin(appContext, origin.binding().owner(), current)) {
            return AlphaOverlayReset.result(current.getAsBoolean() ? "storage" : "stale");
        }
        if (!current.getAsBoolean()) return AlphaOverlayReset.result("stale");
        browserTicket = null;
        startNewChatFromOverlay();
        draftBinding = currentDraftBinding();
        if (draftBinding == null || !origin.binding().owner().equals(draftBinding.owner()) ||
            !draftBinding.route().fresh() || !messageEntries.isEmpty()) return AlphaOverlayReset.result("stale");
        return AlphaOverlayReset.result(null);
    }

    private boolean acceptsBrowserDraft(ChatOrigin origin) {
        return BuildConfig.ALPHA_CORE_HEADLESS && Looper.myLooper() == Looper.getMainLooper()
            && origin.binding() != null && !isDeviceLocked() && !isSensitiveHidden() && canOpenAssist(null)
            && !protectedForeground && !sheetDismissing && pendingExpand == null && !hasPendingComposerWork()
            && !controlActive && externalScreenReveal == null && screenFocusYield == null
            && (inputField == null || inputField.length() == 0 || origin.binding().equals(draftBinding));
    }

    /** Pins the current conversation and draft revision without exposing either to Browser. */
    public String beginBrowserDraft(String ownerScope, long epoch) {
        if (Looper.myLooper() != Looper.getMainLooper()) return null;
        ChatOrigin origin = chatOrigin();
        if (!acceptsBrowserDraft(origin) || epoch <= 0L || origin.binding().owner().epoch() != epoch ||
            !origin.binding().owner().ownerScope().equals(ownerScope)) return null;
        browserTicket = new BrowserTicket(UUID.randomUUID().toString(), origin, SystemClock.elapsedRealtime(), false);
        return browserTicket.token();
    }

    private boolean browserDraftCurrent(BrowserTicket pending) {
        long elapsed = SystemClock.elapsedRealtime() - pending.startedAt();
        return elapsed >= 0L && elapsed < 300_000L && pending.origin().equals(chatOrigin())
            && acceptsBrowserDraft(pending.origin());
    }

    /** Reserves the unmodified destination once before the broker asks Browser for any words. */
    public boolean claimBrowserDraft(String ticket) {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        var pending = browserTicket;
        if (pending == null || pending.claimed() || !pending.token().equals(ticket)) return false;
        if (!browserDraftCurrent(pending)) {
            browserTicket = null;
            return false;
        }
        browserTicket = new BrowserTicket(ticket, pending.origin(), pending.startedAt(), true);
        return true;
    }

    /** Consumes one reviewed draft on the main thread, preserving any unchanged text and never sending. */
    public boolean commitBrowserDraft(String ticket, String words) {
        if (Looper.myLooper() != Looper.getMainLooper()) return false;
        var pending = browserTicket;
        if (pending == null || !pending.claimed() || !pending.token().equals(ticket)) return false;
        browserTicket = null;
        if (words == null || words.isBlank() || words.length() > 5_002 || !browserDraftCurrent(pending)) return false;
        if (rootView == null) ensureWindowAttached(true);
        if (rootView == null || inputField == null || !browserDraftCurrent(pending)) return false;
        String before = inputField.getText().toString();
        String next = before.isEmpty() ? words : before + "\n\n" + words;
        if (next.length() > SAVED_TEXT_LIMIT) return false;
        expandSheet(null, PillAction.TYPE, null, true, null);
        inputField.setText(next);
        inputField.setSelection(inputField.length());
        return true;
    }

    private void chatSwitchNotice(String message) {
        historyNoticeRevision++;
        if (sheetHistoryPanel != null && sheetHistoryPanel.getVisibility() == View.VISIBLE && sheetHistoryStatus != null) {
            sheetHistoryStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            sheetHistoryStatus.setText(message);
            sheetHistoryStatus.setVisibility(View.VISIBLE);
        } else {
            showVoiceNotice(message);
        }
    }

    private boolean canChangeChat() {
        if (mode != Mode.SHEET || inputField == null || !isRootVisible() || isDeviceLocked() || isSensitiveHidden()
            || pickerHidden || externalScreenReveal != null || screenFocusYield != null) return false;
        if (turnInFlight || isVoiceSessionActive() || pendingScreenReviewRequiresCoreVisit || pendingLease != null) {
            chatSwitchNotice("Finish the current turn or review before switching chats.");
            return false;
        }
        return true;
    }

    private void selectHistoryConversation(AlphaOverlayChatClient.ConversationSummary summary) {
        selectHistoryConversation(summary, -1, () -> true);
    }

    private void selectHistoryConversation(AlphaOverlayChatClient.ConversationSummary summary,
        int position, BooleanSupplier current) {
        if (summary == null || !canChangeChat()) return;
        ChatOrigin origin = chatOrigin();
        if (origin.binding() == null) {
            chatSwitchNotice("Connect to Alpha to open saved chats.");
            return;
        }
        var route = origin.binding().route();
        if (summary.id().equals(route.conversation()) && summary.roomId().equals(route.room())) {
            closeSheetHistoryPanel();
            restoreCompletedPair();
            return;
        }
        long gen = ++sheetHistoryGeneration;
        pendingHistoryPosition = position;
        chatSwitchNotice("Opening chat…");
        long openingNotice = historyNoticeRevision;
        chatClient.fetchConversationMessages(summary, origin.binding().owner().epoch(),
            messages -> mainHandler.post(() -> {
                if (gen != sheetHistoryGeneration) return;
                pendingHistoryPosition = -1;
                if (openingNotice != historyNoticeRevision) return;
                if (!current.getAsBoolean() || !origin.equals(chatOrigin())) {
                    chatSwitchNotice("The current chat changed. Choose a chat again.");
                    return;
                }
                prepareChatSwitch(summary, messages, origin);
            }),
            error -> mainHandler.post(() -> {
                if (gen != sheetHistoryGeneration) return;
                pendingHistoryPosition = -1;
                if (openingNotice != historyNoticeRevision) return;
                if (current.getAsBoolean() && origin.equals(chatOrigin())) {
                    chatSwitchNotice(error);
                } else if (sheetHistoryStatus != null) {
                    sheetHistoryStatus.setText(null);
                    sheetHistoryStatus.setVisibility(View.GONE);
                }
            })
        );
    }

    private void requestChatSwitch(AlphaOverlayChatClient.ConversationSummary target,
        List<AlphaOverlayChatClient.StoredMessage> messages) {
        prepareChatSwitch(target, messages, chatOrigin());
    }

    private void prepareChatSwitch(AlphaOverlayChatClient.ConversationSummary target,
        List<AlphaOverlayChatClient.StoredMessage> messages, ChatOrigin origin) {
        if (!canChangeChat()) return;
        DraftBinding binding = origin.binding();
        if (target != null && binding == null) return;
        Slot from = binding == null ? null : binding.slot();
        boolean hasText = inputField.length() != 0;
        boolean attached = !pendingAttachments.isEmpty() || !quotedMessageText.isEmpty() || !editingMessageId.isEmpty();
        boolean keep = hasText && !attached && from != null && binding.equals(draftBinding)
            && (target != null || !from.conversation().isEmpty()) && !conversationDrafts.containsKey(from)
            && conversationDrafts.size() < HISTORY_LIMIT && inputField.length() <= SAVED_TEXT_LIMIT;
        if (attached || (hasText && !keep)) {
            if (pendingScreenReview != null) {
                chatSwitchNotice("Finish the current review before switching chats.");
                return;
            }
            closeSheetHistoryPanel();
            String action = target == null ? "start a new chat" : "open the selected chat";
            onProposalReview("Discard this draft?", "Your unsent message and attachments will be removed if you " + action + ".",
                "Discard", "Keep editing", approved -> {
                    if (!Boolean.TRUE.equals(approved) || !canChangeChat()) return;
                    changeChat(target, messages, origin, false);
                });
            return;
        }
        changeChat(target, messages, origin, keep);
    }

    private void changeChat(AlphaOverlayChatClient.ConversationSummary target,
        List<AlphaOverlayChatClient.StoredMessage> messages, ChatOrigin expected, boolean keep) {
        if (!expected.equals(chatOrigin())) {
            chatSwitchNotice("Your draft changed. It is still here.");
            return;
        }
        DraftBinding origin = expected.binding();
        if (keep) {
            String text = inputField.getText().toString();
            var backup = secureDrafts.save(origin.slot(), activeBackup, text);
            activeBackup = null;
            conversationDrafts.put(origin.slot(), new RehostDraft(origin, text,
                inputField.getSelectionStart(), inputField.getSelectionEnd(), backup));
        }
        if (target == null) {
            startNewChatFromOverlay();
        } else {
            closeSheetHistoryPanel();
            suppressStaleReviewsForConversationSwitch(chatClient.activeConversationId(), false);
            clearSuppressedReviewsForConversation(target.id());
            clearSheetMessagesForSwitch();
            if (!origin.equals(currentDraftBinding())) return;
            chatClient.activateConversation(target, origin.owner().epoch());
            DraftBinding opened = currentDraftBinding();
            if (opened == null || !origin.owner().equals(opened.owner()) || shownOnSheet(sheetHistoryPanel)
                || !target.id().equals(opened.route().conversation()) || !target.roomId().equals(opened.route().room())) return;
            for (var message : messages) {
                if (message.failure() == null) {
                    appendMessageEntry(message.user(), message.text(), false, "", List.of());
                } else {
                    var entry = appendMessageEntry(false, "", false, "", List.of());
                    if (entry != null) styleAssistantErrorNotice(entry, message.text(), message.failure(), null);
                }
            }
        }
        updateComposerActionButton();
        updateSheetComposerMode();
        if (target == null && activeComposerSource(inputField)) showSoftKeyboard(inputField);
        DraftBinding current = currentDraftBinding();
        if (origin == null || current == null || !origin.owner().equals(current.owner()) || current.slot() == null) return;
        Slot slot = current.slot();
        RehostDraft saved = conversationDrafts.get(slot);
        if (saved != null) {
            if (restoreChatDraft(current, saved)) conversationDrafts.remove(slot);
        } else {
            ChatOrigin opened = chatOrigin();
            secureDrafts.read(slot, (backup, text) -> mainHandler.post(() -> {
                if (opened.equals(chatOrigin())) {
                    restoreChatDraft(current, new RehostDraft(current, text, text.length(), text.length(), backup));
                }
            }));
        }
    }

    private boolean restoreChatDraft(DraftBinding current, RehostDraft draft) {
        if (!canChangeChat() || composerBusy() || !current.equals(currentDraftBinding())) return false;
        inputField.setText(draft.text());
        if (!current.equals(draftBinding)) {
            inputField.setText("");
            return false;
        }
        activeBackup = draft.backup();
        if (draft.start() >= 0 && draft.end() >= 0) inputField.setSelection(draft.start(), draft.end());
        return true;
    }

    private void clearSheetMessagesForSwitch() {
        completedTypedChat = null;
        recoveredDraft = null;
        uiTurnEpoch.incrementAndGet();
        pickerGeneration++;
        pickerHidden = false;
        AlphaOverlayAttachments.clearPickerSession();
        if (inputField != null) inputField.setText("");
        pendingAttachments.clear();
        renderPendingAttachmentsStrip();
        dismissEditActions();
        if (sheetPresentation != null) {
            sheetPresentation = new Object();
            screenshotDraftStarted = SystemClock.elapsedRealtime();
        }
        capturedScreen = null;
        AlphaAccessibilityService.clearAssistWebUri();
        clearLeasePrompt();
        endAssist();
        updatePrivacyBadge();
        closeExpandedMessageActions();
        clearQuoteAndEditState();
        clearVoiceInterimBubble();
        dismissReviewCards();
        readingAloudMessageId = "";
        turnInFlight = false;
        activeAssistantBubble = null;
        activeAssistantEntry = null;
        typedTurn = null;
        activeTurnDraft = null;
        retireReplyChoices();
        messageEntries.clear();
        stopNotice = null;
        if (messagesList != null) {
            messagesList.removeAllViews();
            scrollToLatestMessage();
        }
    }

    private LinearLayout createAttachTile(Context ctx, String contentDesc, String label, int iconRes, Runnable action) {
        LinearLayout tile = createAttachTile(ctx, contentDesc, label, iconRes);
        tile.setOnClickListener(view -> {
            if (!view.isEnabled() || !shownOnSheet(view)) return;
            closeAttachMediaSheet();
            action.run();
        });
        return tile;
    }

    private LinearLayout createAttachTile(Context ctx, String contentDesc, String label, int iconRes) {
        LinearLayout tile = new LinearLayout(ctx);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setContentDescription(contentDesc);
        tile.setPadding(dp(4), dp(10), dp(4), dp(10));
        tile.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        tile.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        TextView text = new TextView(ctx);
        text.setText(label);
        text.setTextColor(activePalette.ink());
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setSingleLine(true);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        textLp.topMargin = dp(6);
        tile.addView(text, textLp);

        LinearLayout.LayoutParams tileLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tileLp.setMarginStart(dp(2));
        tileLp.setMarginEnd(dp(2));
        tile.setLayoutParams(tileLp);
        return tile;
    }

    private LinearLayout buildSheetVoiceBar(Context ctx) {
        LinearLayout bar = new LinearLayout(ctx);
        bar.setId(R.id.alpha_overlay_voice_strip);
        bar.setContentDescription(str(R.string.alpha_overlay_voice_conversation));
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(dp(58));
        bar.setPadding(dp(16), dp(6), dp(6), dp(6));
        bar.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(28)));
        bar.setVisibility(View.GONE);

        AlphaDockWaveformView waveform = new AlphaDockWaveformView(ctx);
        waveform.setId(R.id.alpha_overlay_voice_waveform);
        waveform.setPreferredBarCount(35);
        waveform.setBarColor(activePalette.alphaBlue());
        waveform.setForegroundGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        waveform.setOnClickListener(view -> {
            if (view != sheetVoiceWaveform || mode != Mode.SHEET || !view.isEnabled() || !shownOnSheet(view)
                || sheetDismissing || keyguardHidden || isDeviceLocked() || isSensitiveHidden()) return;
            if (voiceSpeaking) chatClient.interruptSpeechAndListen();
            else if (voiceListening && !voicePaused && !voiceTranscribing) chatClient.finishCurrentRecording();
        });
        FrameLayout activity = new FrameLayout(ctx);
        activity.addView(waveform, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        TextView phase = new TextView(ctx);
        phase.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        phase.setSingleLine();
        phase.setEllipsize(TextUtils.TruncateAt.END);
        phase.setGravity(Gravity.CENTER);
        phase.setIncludeFontPadding(false);
        phase.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        activity.addView(phase, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22), Gravity.TOP));
        LinearLayout.LayoutParams waveLp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        waveLp.setMarginEnd(dp(10));
        bar.addView(activity, waveLp);
        sheetVoiceWaveform = waveform;
        sheetVoiceLabel = phase;

        ImageButton muteBtn = createDockIconButton(
            ctx,
            R.id.alpha_overlay_voice_mute,
            "Mute speaker",
            R.drawable.ic_alpha_lucide_volume_2,
            42
        );
        muteBtn.setOnClickListener(view -> {
            boolean muted = chatClient.toggleSpeakerMuted();
            if (muted && !readingAloudMessageId.isEmpty()) {
                readingAloudMessageId = "";
                updateMessageReadAloudUi();
            }
            updateSheetComposerMode();
            updatePillAppearance();
        });
        bar.addView(muteBtn, new LinearLayout.LayoutParams(dp(42), dp(42)));
        sheetVoiceMuteButton = muteBtn;

        ImageButton pauseBtn = createDockIconButton(
            ctx,
            R.id.alpha_overlay_voice_pause,
            "Mute microphone",
            R.drawable.ic_alpha_lucide_mic,
            42
        );
        pauseBtn.setOnClickListener(view -> toggleVoiceMic());
        LinearLayout.LayoutParams pauseLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        pauseLp.setMarginStart(dp(4));
        bar.addView(pauseBtn, pauseLp);
        sheetVoicePauseButton = pauseBtn;

        ImageButton stopBtn = new ImageButton(ctx);
        stopBtn.setId(R.id.alpha_overlay_voice_stop);
        stopBtn.setContentDescription(str(R.string.alpha_overlay_stop_voice_conversation));
        stopBtn.setImageResource(R.drawable.ic_alpha_lucide_square);
        stopBtn.setImageTintList(ColorStateList.valueOf(activePalette.onAlphaBlue()));
        stopBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        stopBtn.setPadding(dp(11), dp(11), dp(11), dp(11));
        stopBtn.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(21)));
        stopBtn.setOnClickListener(this::handleDockStopClicked);
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        stopLp.setMarginStart(dp(6));
        bar.addView(stopBtn, stopLp);
        sheetVoiceStopButton = stopBtn;

        return bar;
    }

    private AlphaOverlaySheetPhysics.SheetBounds computeSheetBounds() {
        DisplayMetrics metrics = appContext.getResources().getDisplayMetrics();
        float density = metrics.density > 0f ? metrics.density : 1f;
        int viewport = 0;
        if (sheetScrim != null && sheetScrim.getHeight() > 0) {
            viewport = sheetScrim.getHeight();
        } else if (activeWindowManager != null && Build.VERSION.SDK_INT >= 30) {
            try {
                int windowH = activeWindowManager.getCurrentWindowMetrics().getBounds().height();
                if (activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    && windowH > statusTopInsetPx) {
                    viewport = windowH - statusTopInsetPx;
                } else {
                    viewport = windowH;
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (viewport <= 0) {
            viewport = metrics.heightPixels > 0 ? metrics.heightPixels : dp(800);
        }
        return AlphaOverlaySheetPhysics.computeBounds(viewport, density);
    }

    private int computeSheetFloorPx() {
        return composerBar != null && composerBar.getHeight() > 0
            ? composerBar.getHeight() + dp(28)
            : dp(Math.round(AlphaOverlaySheetPhysics.FALLBACK_FLOOR_DP));
    }

    private int computeSheetMinLayoutHeightPx(AlphaOverlaySheetPhysics.SheetBounds bounds, int floorPx) {
        return Math.min(bounds.halfPx(), Math.max(bounds.minPx(), floorPx + dp(56)));
    }

    private int computeSheetTopPaddingPx(int heightPx, AlphaOverlaySheetPhysics.SheetBounds bounds) {
        int baseTop = dp(8);
        if (bounds.fullPx() <= 0) return baseTop;
        int dist = bounds.fullPx() - heightPx;
        int band = Math.max(1, dp(48));
        if (dist >= band) return baseTop;
        int remainingStatusInset = statusTopInsetPx;
        if (sheetScrim != null && sheetScrim.isAttachedToWindow()) {
            int[] loc = new int[2];
            sheetScrim.getLocationOnScreen(loc);
            remainingStatusInset = Math.max(0, statusTopInsetPx - loc[1]);
        } else if (activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
            remainingStatusInset = 0;
        }
        float progress = 1f - Math.max(0f, dist) / (float) band;
        return baseTop + Math.round(remainingStatusInset * progress);
    }

    private void updateSheetCardBackground(int fillColor, int borderColor, int strokePx, int radiusPx) {
        if (sheetCard == null) return;
        if (sheetCardBg != null
            && lastSheetBgFillColor == fillColor
            && lastSheetBgBorderColor == borderColor
            && lastSheetBgStrokePx == strokePx
            && lastSheetBgRadiusPx == radiusPx) {
            return;
        }
        if (sheetCardBg == null) {
            sheetCardBg = topRoundedRect(fillColor, borderColor, strokePx, radiusPx);
            sheetCard.setBackground(sheetCardBg);
        } else {
            sheetCardBg.setColor(fillColor);
            sheetCardBg.setCornerRadii(new float[] {
                radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f
            });
            sheetCardBg.setStroke(strokePx, borderColor);
            sheetCard.invalidateOutline();
        }
        lastSheetBgFillColor = fillColor;
        lastSheetBgBorderColor = borderColor;
        lastSheetBgStrokePx = strokePx;
        lastSheetBgRadiusPx = radiusPx;
    }

    private void applyScrimBackdropAlpha(float fraction) {
        currentScrimAlphaFraction = Math.max(0f, Math.min(1f, fraction));
        if (sheetScrim == null) return;
        int base = activePalette.isDark() ? COLOR_SCRIM_DARK : COLOR_SCRIM_LIGHT;
        int baseAlpha = Color.alpha(base);
        int scaledAlpha = Math.round(baseAlpha * currentScrimAlphaFraction);
        sheetScrim.setBackgroundColor(Color.argb(scaledAlpha, Color.red(base), Color.green(base), Color.blue(base)));
    }

    private int computeFullDisplayHeightPx() {
        if (activeWindowManager != null && Build.VERSION.SDK_INT >= 30) {
            try {
                int windowH = activeWindowManager.getCurrentWindowMetrics().getBounds().height();
                if (windowH > 0) {
                    return windowH;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return appContext.getResources().getDisplayMetrics().heightPixels;
    }

    private boolean isSheetWindowFittedAboveIme() {
        int displayH = computeFullDisplayHeightPx();
        return sheetWindowRoot != null
            && sheetWindowRoot.getHeight() > 0
            && imeBottomInsetPx > 0
            && sheetWindowRoot.getHeight() <= Math.max(0, displayH - imeBottomInsetPx + dp(24));
    }

    private int computeSettledSheetHeightPx(AlphaOverlaySheetPhysics.SheetBounds bounds) {
        if (sheetDetent == AlphaOverlaySheetPhysics.SheetDetent.FULL) {
            return bounds.fullPx();
        }
        int resting = AlphaOverlaySheetPhysics.restingHeightPx(rememberedSheetShare, bounds);
        if (imeBottomInsetPx > 0) {
            int minVisibleAboveIme = screenReviewRow != null ? dp(380) : dp(300);
            return Math.min(bounds.fullPx(), Math.max(resting, imeBottomInsetPx + minVisibleAboveIme));
        }
        return resting;
    }

    private void syncSettledSheetGeometry(AlphaOverlaySheetPhysics.SheetBounds bounds) {
        syncSheetFullContainerLayout(bounds);
        if (mode != Mode.SHEET || sheetCard == null || sheetDragging || sheetDismissing) return;
        if (sheetRising) {
            if (currentSheetHeightPx == 0 && sheetCard.getTranslationY() < bounds.fullPx()) {
                sheetCard.setTranslationY(bounds.fullPx());
            }
            return;
        }
        if (sheetHeightAnimator != null && sheetHeightAnimator.isRunning()) {
            return;
        }
        int desiredH = computeSettledSheetHeightPx(bounds);
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        float density = dm.density > 0f ? dm.density : 1f;
        float offsetY = Math.max(0f, (float) (bounds.fullPx() - desiredH));
        long smoothDur = AlphaOverlayMotion.resolveDuration(appContext, 150L);
        if (smoothDur > 0L && sheetCard.isLaidOut() && Math.abs(offsetY - sheetCard.getTranslationY()) > dp(12)) {
            settleSheetToDetent(sheetDetent, desiredH, smoothDur);
            return;
        }
        applySheetGpuOffset(offsetY, bounds, density, computeSheetFloorPx(), false);
        syncMessagesListFooterClearance(offsetY, bounds);
    }

    private void syncSheetFullContainerLayout(AlphaOverlaySheetPhysics.SheetBounds bounds) {
        if (sheetCard == null) return;
        ViewGroup.LayoutParams lp = sheetCard.getLayoutParams();
        if (lp != null && lp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
            lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            sheetCard.setLayoutParams(lp);
            sheetLayoutParamsUpdateCount++;
        }
        boolean windowFittedAboveIme = isSheetWindowFittedAboveIme();
        int effectiveBottomInset = windowFittedAboveIme ? 0 : Math.max(navBottomInsetPx, imeBottomInsetPx);
        int frame = bounds.fullPx() - effectiveBottomInset;
        boolean compact = imeBottomInsetPx > 0 && frame - statusTopInsetPx < dp(156);
        if (compact != compactKeyboard) {
            compactKeyboard = compact;
            if (inputField != null) {
                inputField.setHorizontallyScrolling(compact);
                inputField.setMaxLines(compact ? 1 : COMPOSER_LINES);
            }
            sheetCard.setPadding(sheetCard.getPaddingLeft(), compact ? 0 : dp(8), sheetCard.getPaddingRight(), 0);
            if (sheetHeaderRow != null) {
                sheetHeaderRow.setMinimumHeight(compact ? 0 : dp(48));
                sheetHeaderRow.setPadding(0, compact ? 0 : dp(2), 0, compact ? 0 : dp(8));
            }
            if (composerBar != null) {
                int vertical = compact ? dp(2) : dp(6);
                composerBar.setMinimumHeight(dp(compact ? 48 : 56));
                composerBar.setPadding(dp(6), vertical, dp(6), vertical);
                syncComposerVisibility();
            }
        }
        int targetBottom = effectiveBottomInset + dp(compact ? 2 : 12);
        if (sheetFooterContainer != null) {
            int top = dp(compact ? 2 : 6);
            if (sheetFooterContainer.getPaddingBottom() != targetBottom || sheetFooterContainer.getPaddingTop() != top) {
                sheetFooterContainer.setPadding(0, top, 0, targetBottom);
            }
        } else if (sheetCard.getPaddingBottom() != targetBottom) {
            sheetCard.setPadding(sheetCard.getPaddingLeft(), dp(8), sheetCard.getPaddingRight(), targetBottom);
        }
    }

    private float computeSheetMaxPinOffsetPx(AlphaOverlaySheetPhysics.SheetBounds bounds) {
        int restingPinH = Math.min(bounds.halfPx(), AlphaOverlaySheetPhysics.restingHeightPx(rememberedSheetShare, bounds));
        int pinnedFloorH = Math.max(bounds.minPx(), restingPinH);
        return Math.max(0f, (float) (bounds.fullPx() - pinnedFloorH));
    }

    private float computeSheetHeaderStatusClearancePx(int virtualHeightPx, AlphaOverlaySheetPhysics.SheetBounds bounds) {
        int topPad = computeSheetTopPaddingPx(virtualHeightPx, bounds);
        return Math.max(0f, (float) (topPad - dp(8)));
    }

    private void applySheetHeaderClearance(float clearancePx) {
        if (sheetHeaderRow != null) {
            sheetHeaderRow.setTranslationY(clearancePx);
        }
        if (sheetSearchBar != null) {
            sheetSearchBar.setTranslationY(clearancePx);
        }
        if (leaseBar != null) {
            leaseBar.setTranslationY(clearancePx);
        }
        if (sheetHistoryPanel != null) {
            sheetHistoryPanel.setTranslationY(clearancePx);
        }
        if (messagesScroll != null) {
            messagesScroll.setTranslationY(clearancePx);
        }
    }

    private void syncMessagesListFooterClearance(float offsetY, AlphaOverlaySheetPhysics.SheetBounds bounds) {
        if (messagesList == null) return;
        int fullPx = Math.max(1, bounds.fullPx());
        float clampedOffset = Math.max(0f, Math.min((float) fullPx, offsetY));
        int virtualHeightPx = Math.max(0, Math.min(fullPx, Math.round(fullPx - clampedOffset)));
        float lift = Math.min(clampedOffset, computeSheetMaxPinOffsetPx(bounds));
        float headerClearance = computeSheetHeaderStatusClearancePx(virtualHeightPx, bounds);
        int nextBottomPad = dp(10) + Math.round(lift + headerClearance);
        if (messagesList.getPaddingBottom() != nextBottomPad || messagesList.getPaddingTop() != dp(8)) {
            messagesList.setPadding(0, dp(8), 0, nextBottomPad);
        }
    }

    private void revealDockBehindDismissingSheet() {
        if (mode != Mode.SHEET || rootView == null || isWindowHiddenPassThrough()) return;
        if (pillRingFrame != null) {
            pillRingFrame.animate().cancel();
            pillRingFrame.setAlpha(1f);
            pillRingFrame.setTranslationY(0f);
            pillRingFrame.setVisibility(View.VISIBLE);
        }
        if (layoutParams != null && activeWindowManager != null) {
            int passthroughFlags = layoutParams.flags
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            if (layoutParams.flags != passthroughFlags) {
                layoutParams.flags = passthroughFlags;
                try {
                    activeWindowManager.updateViewLayout(rootView, layoutParams);
                } catch (RuntimeException ignored) {
                }
            }
        }
        if (rootView.getVisibility() != View.VISIBLE) {
            rootView.setVisibility(View.VISIBLE);
        }
    }

    private void applySheetGpuOffset(
        float offsetY,
        AlphaOverlaySheetPhysics.SheetBounds bounds,
        float density,
        int floorPx,
        boolean updateScrim
    ) {
        if (sheetCard == null) return;
        int fullPx = Math.max(1, bounds.fullPx());
        float clampedOffset = Math.max(0f, Math.min((float) fullPx, offsetY));
        int virtualHeightPx = Math.max(0, Math.min(fullPx, Math.round(fullPx - clampedOffset)));
        currentSheetHeightPx = virtualHeightPx;
        sheetCard.setTranslationY(clampedOffset);
        sheetCard.setAlpha(1f);
        float maxPinOffset = computeSheetMaxPinOffsetPx(bounds);
        float footerLift = Math.min(clampedOffset, maxPinOffset);
        if (sheetFooterContainer != null) {
            sheetFooterContainer.setTranslationY(-footerLift);
        }
        int radiusPx = AlphaOverlaySheetPhysics.computeTopCornerRadiusPx(virtualHeightPx, bounds, density);
        int strokePx = radiusPx > 0 ? dp(1) : 0;
        updateSheetCardBackground(activePalette.sheetSurface(), activePalette.border(), strokePx, radiusPx);
        if (sheetCardBg != null) {
            sheetCardBg.setAlpha(255);
        }
        applySheetHeaderClearance(computeSheetHeaderStatusClearancePx(virtualHeightPx, bounds));
        if (sheetHeaderRow != null) {
            sheetHeaderRow.setAlpha(1f);
        }
        if (messagesScroll != null) {
            messagesScroll.setAlpha(1f);
        }
        if (updateScrim) {
            if (clampedOffset <= maxPinOffset) {
                applyScrimBackdropAlpha(1f);
                if (mode == Mode.SHEET && rootView != null && rootView.getVisibility() == View.VISIBLE) {
                    hideDockWindowBehindSheet();
                }
            } else {
                float tailSpan = Math.max(1f, fullPx - maxPinOffset);
                float dismissProgress = Math.max(0f, Math.min(1f, (clampedOffset - maxPinOffset) / tailSpan));
                applyScrimBackdropAlpha(1f - dismissProgress);
                if (clampedOffset > maxPinOffset + dp(8)) {
                    revealDockBehindDismissingSheet();
                }
            }
        }
    }

    private void applySheetDragState(
        int virtualHeightPx,
        AlphaOverlaySheetPhysics.SheetBounds bounds,
        float density,
        int floorPx
    ) {
        float offsetY = Math.max(0f, (float) (bounds.fullPx() - virtualHeightPx));
        applySheetGpuOffset(offsetY, bounds, density, floorPx, true);
    }

    private static void addRawMovement(VelocityTracker tracker, MotionEvent event) {
        if (tracker == null || event == null) return;
        MotionEvent raw = MotionEvent.obtain(event);
        raw.setLocation(event.getRawX(), event.getRawY());
        tracker.addMovement(raw);
        raw.recycle();
    }

    private final class SheetDragController {
        private float downRawY;
        private float dragOriginRawY;
        private int startHeightPx;
        private boolean dragging;
        private boolean interruptedMotion;
        private VelocityTracker velocityTracker;

        boolean begin(MotionEvent event) {
            return beginFromPoint(event == null ? 0f : event.getRawY(), event);
        }

        boolean beginFromPoint(float originRawY, MotionEvent event) {
            if (mode != Mode.SHEET || sheetCard == null || sheetDismissing || event == null) return false;
            interruptedMotion = sheetRising || (sheetHeightAnimator != null && sheetHeightAnimator.isRunning());
            cancelSheetHeightAnimator();
            sheetRising = false;
            sheetCard.animate().cancel();
            AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
            downRawY = originRawY;
            dragOriginRawY = originRawY;
            startHeightPx = Math.max(0, Math.min(bounds.fullPx(), Math.round(bounds.fullPx() - Math.max(0f, sheetCard.getTranslationY()))));
            if (startHeightPx <= 0) startHeightPx = bounds.halfPx();
            dragging = false;
            if (velocityTracker != null) velocityTracker.recycle();
            velocityTracker = VelocityTracker.obtain();
            addRawMovement(velocityTracker, event);
            return true;
        }

        boolean move(MotionEvent event, boolean allowUpward) {
            if (mode != Mode.SHEET || sheetCard == null || sheetDismissing || event == null) return false;
            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
            float density = dm.density > 0f ? dm.density : 1f;
            float slopPx = AlphaOverlaySheetPhysics.TAP_SLOP_DP * density;
            AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
            int floorPx = computeSheetFloorPx();
            addRawMovement(velocityTracker, event);
            float rawDy = event.getRawY() - downRawY;
            if (!allowUpward && rawDy < 0f) {
                rawDy = 0f;
            }
            if (!dragging && Math.abs(rawDy) >= slopPx) {
                dragging = true;
                sheetDragging = true;
                dragOriginRawY = downRawY + Math.signum(rawDy) * slopPx;
                closeAttachMediaSheet();
                closeExpandedMessageActions();
                hideSoftKeyboard();
            }
            if (dragging) {
                float effectiveDy = event.getRawY() - dragOriginRawY;
                if (!allowUpward && effectiveDy < 0f) {
                    effectiveDy = 0f;
                }
                int nextHeight = AlphaOverlaySheetPhysics.computeDragHeightPx(startHeightPx, effectiveDy, bounds);
                applySheetDragState(nextHeight, bounds, density, floorPx);
            }
            return true;
        }

        boolean finish(MotionEvent event, boolean allowTapToggle) {
            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
            float density = dm.density > 0f ? dm.density : 1f;
            AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
            int floorPx = computeSheetFloorPx();
            float velocityY = 0f;
            if (velocityTracker != null) {
                if (event != null) addRawMovement(velocityTracker, event);
                velocityTracker.computeCurrentVelocity(1000);
                velocityY = velocityTracker.getYVelocity();
                velocityTracker.recycle();
                velocityTracker = null;
            }
            boolean wasDragging = dragging;
            boolean wasInterrupted = interruptedMotion;
            dragging = false;
            interruptedMotion = false;
            sheetDragging = false;
            if (sheetDismissing) return true;
            if (!wasDragging) {
                if (allowTapToggle && !wasInterrupted && event != null && event.getActionMasked() == MotionEvent.ACTION_UP) {
                    toggleSheetDetent();
                } else {
                    int settledH = computeSettledSheetHeightPx(bounds);
                    if (wasInterrupted || Math.abs(currentSheetHeightPx - settledH) > dp(4) || currentScrimAlphaFraction < 0.99f) {
                        settleSheetToDetent(sheetDetent, settledH);
                    }
                }
                return true;
            }
            if (event != null && event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                settleSheetToDetent(sheetDetent, computeSettledSheetHeightPx(bounds));
                return true;
            }
            AlphaOverlaySheetPhysics.Landing landing = AlphaOverlaySheetPhysics.resolveLanding(
                sheetDetent,
                currentSheetHeightPx,
                velocityY,
                floorPx,
                bounds,
                density
            );
            if (landing.detent() == AlphaOverlaySheetPhysics.SheetDetent.COLLAPSED) {
                animateSheetCollapseAndClose(velocityY);
            } else {
                if (landing.detent() == AlphaOverlaySheetPhysics.SheetDetent.HALF) {
                    rememberedSheetShare = landing.keptShare();
                }
                settleSheetToDetent(landing.detent(), landing.targetHeightPx());
            }
            return true;
        }

        void reset() {
            dragging = false;
            interruptedMotion = false;
            if (velocityTracker != null) {
                velocityTracker.recycle();
                velocityTracker = null;
            }
        }
    }

    private void attachSheetDragHandler(View handle, boolean allowTapToggle) {
        handle.setOnTouchListener((v, event) -> {
            if (mode != Mode.SHEET || sheetCard == null || sheetDismissing) return false;
            return switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> sheetDragController.begin(event);
                case MotionEvent.ACTION_MOVE -> sheetDragController.move(event, true);
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> sheetDragController.finish(event, allowTapToggle);
                default -> false;
            };
        });
    }

    private void handleSheetBackAction() {
        if (mode != Mode.SHEET || sheetDismissing) return;
        if (editActions != null) {
            dismissEditActions();
            return;
        }
        if (sheetSearchBar != null && sheetSearchBar.getVisibility() == View.VISIBLE) {
            closeSheetSearchBar(true);
            return;
        }
        if (isAttachMediaSheetOpen()) {
            closeAttachMediaSheet();
            return;
        }
        if (!expandedActionsMessageId.isEmpty()) {
            closeExpandedMessageActions();
            return;
        }
        if (sheetDetent == AlphaOverlaySheetPhysics.SheetDetent.FULL) {
            toggleSheetDetent();
            return;
        }
        animateSheetCollapseAndClose(0f);
    }

    private void toggleSheetDetent() {
        if (sheetDismissing) return;
        AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
        if (sheetDetent == AlphaOverlaySheetPhysics.SheetDetent.FULL) {
            int target = AlphaOverlaySheetPhysics.restingHeightPx(rememberedSheetShare, bounds);
            settleSheetToDetent(AlphaOverlaySheetPhysics.SheetDetent.HALF, target);
        } else {
            settleSheetToDetent(AlphaOverlaySheetPhysics.SheetDetent.FULL, bounds.fullPx());
        }
    }

    private void settleSheetToDetent(AlphaOverlaySheetPhysics.SheetDetent targetDetent, int targetHeightPx) {
        settleSheetToDetent(targetDetent, targetHeightPx, AlphaOverlayMotion.DURATION_SHEET_SETTLE_MS);
    }

    private void settleSheetToDetent(AlphaOverlaySheetPhysics.SheetDetent targetDetent, int targetHeightPx, long normalDurationMs) {
        if (sheetDismissing) return;
        sheetDetent = targetDetent;
        sheetRising = false;
        updateSheetDetentUi();
        AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
        int clampedTarget = Math.max(bounds.minPx(), Math.min(bounds.fullPx(), targetHeightPx));
        float targetOffsetY = Math.max(0f, (float) (bounds.fullPx() - clampedTarget));
        cancelSheetHeightAnimator();
        if (sheetCard != null) sheetCard.animate().cancel();
        long duration = AlphaOverlayMotion.resolveDuration(appContext, normalDurationMs);
        float startOffsetY = sheetCard == null
            ? targetOffsetY
            : Math.max(0f, Math.min((float) bounds.fullPx(), sheetCard.getTranslationY()));
        float startScrim = currentScrimAlphaFraction;
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        float density = dm.density > 0f ? dm.density : 1f;
        int floorPx = computeSheetFloorPx();
        boolean alreadyAtTarget = Math.abs(targetOffsetY - startOffsetY) < 1.5f
            && Math.abs(1f - startScrim) < 0.01f;
        if (sheetCard == null || duration <= 0L || alreadyAtTarget) {
            applySheetGpuOffset(targetOffsetY, bounds, density, floorPx, false);
            applyScrimBackdropAlpha(1f);
            syncMessagesListFooterClearance(targetOffsetY, bounds);
            if (mode == Mode.SHEET) {
                hideDockWindowBehindSheet();
            }
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(duration);
        animator.setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator());
        animator.addUpdateListener(anim -> {
            float f = (Float) anim.getAnimatedValue();
            AlphaOverlaySheetPhysics.SheetBounds liveBounds = computeSheetBounds();
            int liveTargetH = computeSettledSheetHeightPx(liveBounds);
            float liveTargetOffset = Math.max(0f, (float) (liveBounds.fullPx() - liveTargetH));
            float nextOffset = startOffsetY + (liveTargetOffset - startOffsetY) * f;
            applySheetGpuOffset(nextOffset, liveBounds, density, floorPx, false);
            applyScrimBackdropAlpha(startScrim + (1f - startScrim) * f);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator animation) {
                cancelled = true;
                if (sheetHeightAnimator == animator) {
                    sheetHeightAnimator = null;
                }
            }

            @Override public void onAnimationEnd(Animator animation) {
                if (sheetHeightAnimator == animator) {
                    sheetHeightAnimator = null;
                }
                if (!cancelled && mode == Mode.SHEET && !sheetDismissing) {
                    AlphaOverlaySheetPhysics.SheetBounds liveBounds = computeSheetBounds();
                    int liveTargetH = computeSettledSheetHeightPx(liveBounds);
                    float liveTargetOffset = Math.max(0f, (float) (liveBounds.fullPx() - liveTargetH));
                    applySheetGpuOffset(liveTargetOffset, liveBounds, density, floorPx, false);
                    applyScrimBackdropAlpha(1f);
                    syncMessagesListFooterClearance(liveTargetOffset, liveBounds);
                    hideDockWindowBehindSheet();
                }
            }
        });
        sheetHeightAnimator = animator;
        animator.start();
    }

    private void animateSheetCollapseAndClose() {
        animateSheetCollapseAndClose(0f);
    }

    private void animateSheetCollapseAndClose(float releaseVelocityYPxPerSec) {
        if (mode != Mode.SHEET || sheetDismissing) return;
        sheetDismissing = true;
        sheetDragging = false;
        sheetRising = false;
        sheetDragController.reset();
        cancelSheetHeightAnimator();
        if (sheetCard != null) sheetCard.animate().cancel();
        closeAttachMediaSheet();
        closeExpandedMessageActions();
        hideSoftKeyboard();

        AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
        long baseDuration = AlphaOverlayMotion.resolveDuration(appContext, AlphaOverlayMotion.DURATION_SHEET_DISMISS_MS);
        float targetOffsetY = (float) Math.max(1, bounds.fullPx());
        float startOffsetY = sheetCard == null
            ? targetOffsetY
            : Math.max(0f, Math.min(targetOffsetY, sheetCard.getTranslationY()));
        float remainingPx = targetOffsetY - startOffsetY;
        if (sheetCard == null || baseDuration <= 0L || remainingPx <= dp(12)) {
            finishSheetDismissImmediately();
            return;
        }

        revealDockBehindDismissingSheet();
        float startScrim = currentScrimAlphaFraction;
        float remainingFraction = Math.min(1f, remainingPx / Math.max(1f, (float) bounds.halfPx()));
        float safeVelocity = Float.isFinite(releaseVelocityYPxPerSec) ? Math.max(0f, releaseVelocityYPxPerSec) : 0f;
        long duration = Math.round(baseDuration * (0.60f + 0.40f * remainingFraction));
        if (safeVelocity > 0f) {
            long velocityDuration = Math.round((remainingPx / safeVelocity) * 1000f * 1.25f);
            duration = Math.min(duration, Math.max(120L, velocityDuration));
        }
        duration = Math.max(120L, Math.min(baseDuration, duration));
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        float density = dm.density > 0f ? dm.density : 1f;
        int floorPx = computeSheetFloorPx();

        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(duration);
        animator.setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator());
        animator.addUpdateListener(anim -> {
            float f = (Float) anim.getAnimatedValue();
            float nextOffset = startOffsetY + remainingPx * f;
            applySheetGpuOffset(nextOffset, bounds, density, floorPx, false);
            applyScrimBackdropAlpha(Math.max(0f, startScrim * (1f - f)));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator animation) {
                cancelled = true;
            }

            @Override public void onAnimationEnd(Animator animation) {
                if (sheetHeightAnimator == animator) {
                    sheetHeightAnimator = null;
                }
                if (!cancelled) {
                    finishSheetDismissImmediately();
                } else {
                    sheetDismissing = false;
                }
            }
        });
        sheetHeightAnimator = animator;
        animator.start();
    }

    private void finishSheetDismissImmediately() {
        sheetDismissing = false;
        sheetRising = false;
        if (sheetScrim != null) {
            sheetScrim.setVisibility(View.GONE);
        }
        if (sheetCard != null) {
            sheetCard.setTranslationY(0f);
            sheetCard.setAlpha(1f);
        }
        if (sheetFooterContainer != null) {
            sheetFooterContainer.setTranslationY(0f);
        }
        applySheetHeaderClearance(0f);
        if (sheetHeaderRow != null) {
            sheetHeaderRow.setAlpha(1f);
        }
        if (messagesScroll != null) {
            messagesScroll.setAlpha(1f);
        }
        if (sheetCardBg != null) {
            sheetCardBg.setAlpha(255);
        }
        applyScrimBackdropAlpha(1f);
        collapseSheet();
    }

    private void cancelSheetHeightAnimator() {
        if (sheetHeightAnimator != null) {
            sheetHeightAnimator.cancel();
            sheetHeightAnimator = null;
        }
    }

    private void updateSheetDetentUi() {
        if (sheetExpandButton == null) return;
        boolean full = sheetDetent == AlphaOverlaySheetPhysics.SheetDetent.FULL;
        sheetExpandButton.setImageResource(full ? R.drawable.ic_alpha_lucide_minimize_2 : R.drawable.ic_alpha_lucide_maximize_2);
        sheetExpandButton.setContentDescription(str(full ? R.string.alpha_overlay_shrink_chat : R.string.alpha_overlay_expand_chat));
    }

    private void expandSheet(String initialQuery, boolean startVoice) {
        expandSheet(initialQuery, startVoice ? PillAction.TALK : PillAction.OPEN, null);
    }

    private void expandSheet(String initialQuery, PillAction action) {
        expandSheet(initialQuery, action, null);
    }

    private boolean composerBusy() {
        return (inputField != null && inputField.length() > 0) || hasPendingComposerWork();
    }

    private boolean hasPendingComposerWork() {
        return pickerHidden || screenshotRequest != null || screenConsentHidden || !pendingAttachments.isEmpty()
            || !quotedMessageText.isEmpty() || !editingMessageId.isEmpty() || pendingLease != null
            || pendingScreenReview != null || turnInFlight || isVoiceSessionActive();
    }

    private void expandSheet(String initialQuery, PillAction action, AlphaOverlayChatClient.ScreenSnapshot openingScreen) {
        expandSheet(initialQuery, action, openingScreen, false, null);
    }

    private void expandSheet(String initialQuery, PillAction action, AlphaOverlayChatClient.ScreenSnapshot openingScreen,
        boolean restoringDraft, AppAsk appAsk) {
        if (rootView == null) return;
        boolean openingSheet = mode != Mode.SHEET;
        boolean needsFirstFocus = activeWindowType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            && (action == PillAction.TYPE || action == PillAction.OPEN) && !restoringDraft && !composerBusy()
            && (initialQuery == null || initialQuery.isBlank());
        dismissStandaloneReviewCards();
        brokerForegroundVisit.incrementAndGet();
        if (inputField != null && inputField.length() > 0) initialQuery = null;
        if ((action == PillAction.SEND || action == PillAction.TALK) && composerBusy()) {
            action = PillAction.OPEN;
            initialQuery = null;
        }
        sheetDismissing = false;
        sheetDragging = false;
        sheetRising = false;
        sheetDragController.reset();
        cancelSheetHeightAnimator();
        if (sheetCard != null) sheetCard.animate().cancel();
        refreshThemePalette();
        refreshSeeScreenPreference();
        capturedScreen = restoringDraft ? null : seeScreenEnabled && openingScreen != null && openingScreen.prepared != null
            ? openingScreen : chatClient.captureUnderlyingScreen(seeScreenEnabled);
        sheetDetent = AlphaOverlaySheetPhysics.SheetDetent.HALF;
        AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
        int targetHeight = AlphaOverlaySheetPhysics.restingHeightPx(rememberedSheetShare, bounds);
        syncSheetFullContainerLayout(bounds);
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        float density = dm.density > 0f ? dm.density : 1f;
        int floorPx = computeSheetFloorPx();
        long riseDuration = AlphaOverlayMotion.resolveDuration(appContext, SHEET_RISE_DURATION_MS);
        float targetOffsetY = Math.max(0f, (float) (bounds.fullPx() - targetHeight));
        if (riseDuration > 0L) {
            sheetRising = true;
            applySheetGpuOffset((float) bounds.fullPx(), bounds, density, floorPx, false);
            if (sheetCard != null && dm.heightPixels > bounds.fullPx()) {
                sheetCard.setTranslationY((float) dm.heightPixels);
            }
            applyScrimBackdropAlpha(0f);
        } else {
            applySheetGpuOffset(targetOffsetY, bounds, density, floorPx, false);
            applyScrimBackdropAlpha(1f);
            syncMessagesListFooterClearance(targetOffsetY, bounds);
        }
        dockStowed = false;
        updateSheetDetentUi();
        boolean wantsKeyboard = action == PillAction.TYPE && !isSheetTalkVoiceActive();
        setMode(Mode.SHEET, wantsKeyboard);
        // Another empty invocation during the same opening keeps the original deadline.
        if (!needsFirstFocus) {
            mainHandler.removeCallbacks(expireUnfocusedSheet);
        } else if (openingSheet && mode == Mode.SHEET && sheetWindowRoot != null && !sheetWindowRoot.hasWindowFocus()) {
            mainHandler.postDelayed(expireUnfocusedSheet, PENDING_EXPAND_TTL_MS);
        }
        restoreTypedTranscript();
        animateSheetRise(targetHeight);
        updatePrivacyBadge();
        renderPendingAttachmentsStrip();
        renderQuoteEditBar();
        updateComposerActionButton();
        updateSheetComposerMode();
        // Rendering the attachment and quote controls advances composerRevision, even when both are empty.
        if (!restoringDraft && (initialQuery == null || initialQuery.isBlank())
            && (action == PillAction.OPEN || action == PillAction.TYPE || action == PillAction.ACTIONS)) restoreCompletedPair();
        // spec/app/voice/index.md, "What the owner says is shown as it is heard"
        if (mode == Mode.SHEET && voiceListening && !voiceConnecting && !voicePaused && !voiceTranscribing
            && !isSensitiveHidden() && !keyguardHidden && !isDeviceLocked() && voicePreview != null
            && voicePreview.binding() != null && voicePreview.binding().equals(currentDraftBinding())) {
            updateVoiceInterimBubble(voicePreview.words());
        } else {
            clearVoiceInterimBubble();
        }
        chatClient.onSheetVisible();
        chatClient.refreshControlState();
        if (appAsk != null && !appAsk.current(servingSession)) return;
        if (initialQuery != null && !initialQuery.isBlank() && inputField != null) {
            inputField.setText(initialQuery);
            inputField.setSelection(initialQuery.length());
        }
        if (action == PillAction.TALK) {
            startSheetVoiceMode();
        } else if (action == PillAction.SEND && inputField != null && inputField.length() > 0) {
            submitCurrentInput(Submission.SUGGESTED, null, appAsk == null ? null : appAsk.owner());
        } else if (wantsKeyboard && inputField != null) {
            showSoftKeyboard(inputField);
        } else {
            if (sheetCard != null) {
                sheetCard.setFocusableInTouchMode(true);
                sheetCard.requestFocus();
            }
            if (action == PillAction.ACTIONS && mode == Mode.SHEET && canOpenPillActions()) setAttachMediaSheetOpen(true);
        }
    }

    private final class SheetKeyboardRequest implements ViewTreeObserver.OnWindowFocusChangeListener, Runnable {
        private final View editor;
        private final View host = activeSheetHostView();
        private final Object presentation = sheetPresentation;

        SheetKeyboardRequest(View editor) {
            this.editor = editor;
        }

        @Override public void onWindowFocusChanged(boolean focused) {
            if (pendingKeyboard != this) return;
            editor.removeCallbacks(this);
            if (focused) editor.post(this);
        }

        @Override public void run() {
            if (pendingKeyboard != this) return;
            clearPendingKeyboardFocus();
            if (presentation == null || presentation != sheetPresentation || host != activeSheetHostView()
                || mode != Mode.SHEET || sheetDismissing || screenFocusYield != null || externalScreenReveal != null
                || keyguardHidden || isSensitiveHidden() || isDeviceLocked() || isSheetTalkVoiceActive()
                || !shownOnSheet(editor) || !editor.isEnabled() || !editor.isFocused() || !editor.hasWindowFocus()
                || host == null || host.getWindowToken() != editor.getWindowToken()) return;
            if (Build.VERSION.SDK_INT >= 30) {
                var insets = editor.getWindowInsetsController();
                if (insets != null) insets.show(WindowInsets.Type.ime());
            } else {
                var imm = editor.getContext().getSystemService(InputMethodManager.class);
                if (imm != null) imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
            }
        }
    }

    private void showSoftKeyboard(View editor) {
        clearPendingKeyboardFocus();
        if (mode != Mode.SHEET || screenFocusYield != null) return;
        editor.setFocusableInTouchMode(true);
        if (!editor.requestFocus()) return;
        pendingKeyboard = new SheetKeyboardRequest(editor);
        editor.getViewTreeObserver().addOnWindowFocusChangeListener(pendingKeyboard);
        pendingKeyboard.onWindowFocusChanged(editor.hasWindowFocus());
    }

    private void clearPendingKeyboardFocus() {
        if (pendingKeyboard == null) return;
        var editor = pendingKeyboard.editor;
        editor.removeCallbacks(pendingKeyboard);
        var observer = editor.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(pendingKeyboard);
        pendingKeyboard = null;
    }

    private void toggleCurrentVoice() {
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (!currentComposer(visit, true)) return;
        EditText composer = visit.field();
        var window = composer.getWindowToken();
        long revision = composerRevision;
        chatClient.toggleVoiceInput(transcript -> {
            if (!currentComposer(visit, true) || composer.getWindowToken() != window
                || composerRevision != revision || composer.length() != 0 || !pendingAttachments.isEmpty()
                || !quotedMessageText.isEmpty() || !editingMessageId.isEmpty() || pendingLease != null
                || pendingScreenReview != null || turnInFlight) {
                deliverAmbientVoice(transcript);
                return;
            }
            composer.setText(transcript);
            composer.setSelection(composer.length());
            submitCurrentInput(Submission.SPOKEN);
        });
    }

    private void animateSheetRise(int targetHeightPx) {
        if (sheetCard == null) {
            sheetRising = false;
            return;
        }
        cancelSheetHeightAnimator();
        sheetCard.animate().cancel();
        AlphaOverlaySheetPhysics.SheetBounds initialBounds = computeSheetBounds();
        int clampedTargetH = targetHeightPx > 0
            ? Math.max(initialBounds.minPx(), Math.min(initialBounds.fullPx(), targetHeightPx))
            : initialBounds.halfPx();
        long duration = AlphaOverlayMotion.resolveDuration(appContext, SHEET_RISE_DURATION_MS);
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        float density = dm.density > 0f ? dm.density : 1f;
        int floorPx = computeSheetFloorPx();
        if (duration <= 0L) {
            sheetRising = false;
            float settledOffset = Math.max(0f, (float) (initialBounds.fullPx() - clampedTargetH));
            applySheetGpuOffset(settledOffset, initialBounds, density, floorPx, false);
            applyScrimBackdropAlpha(1f);
            syncMessagesListFooterClearance(settledOffset, initialBounds);
            return;
        }
        sheetRising = true;
        final int coverThresholdPx = dp(76);
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(duration);
        animator.setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator());
        animator.addUpdateListener(anim -> {
            float f = (Float) anim.getAnimatedValue();
            AlphaOverlaySheetPhysics.SheetBounds liveBounds = computeSheetBounds();
            int liveTargetH = computeSettledSheetHeightPx(liveBounds);
            float liveTargetOffset = Math.max(0f, (float) (liveBounds.fullPx() - liveTargetH));
            float nextOffset = liveBounds.fullPx() + (liveTargetOffset - liveBounds.fullPx()) * f;
            applySheetGpuOffset(nextOffset, liveBounds, density, floorPx, false);
            applyScrimBackdropAlpha(f);
            if (liveBounds.fullPx() - nextOffset >= coverThresholdPx && mode == Mode.SHEET) {
                hideDockWindowBehindSheet();
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator animation) {
                cancelled = true;
                sheetRising = false;
                if (sheetHeightAnimator == animator) {
                    sheetHeightAnimator = null;
                }
            }

            @Override public void onAnimationEnd(Animator animation) {
                sheetRising = false;
                if (sheetHeightAnimator == animator) {
                    sheetHeightAnimator = null;
                }
                if (!cancelled && mode == Mode.SHEET && sheetCard != null) {
                    AlphaOverlaySheetPhysics.SheetBounds liveBounds = computeSheetBounds();
                    int liveTargetH = computeSettledSheetHeightPx(liveBounds);
                    float liveTargetOffset = Math.max(0f, (float) (liveBounds.fullPx() - liveTargetH));
                    applySheetGpuOffset(liveTargetOffset, liveBounds, density, floorPx, false);
                    applyScrimBackdropAlpha(1f);
                    syncMessagesListFooterClearance(liveTargetOffset, liveBounds);
                    hideDockWindowBehindSheet();
                }
            }
        });
        sheetHeightAnimator = animator;
        animator.start();
    }

    // spec/app/assistant/composer.md, "Story: Write in the conversation showing"
    private boolean activeComposerSource(View source) {
        return mode == Mode.SHEET && !sheetDismissing && !keyguardHidden && !isDeviceLocked() && !isSensitiveHidden()
            && !protectedForeground && !pickerHidden && !screenConsentHidden && screenFocusYield == null
            && externalScreenReveal == null && shownOnSheet(source) && source.isEnabled();
    }

    // spec/app/assistant/chats.md, "Story: Reuse words from a message"
    private boolean showEditActions(EditText input) {
        if (input != inputField || !activeComposerSource(input) || !input.hasWindowFocus()
            || sheetFooterContainer == null || composerBar == null || !input.requestFocus()) return false;
        int at = sheetFooterContainer.indexOfChild(composerBar);
        if (at < 0) return false;
        dismissEditActions();
        closeExpandedMessageActions();

        var actions = new LinearLayout(input.getContext());
        actions.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));
        if (input.hasSelection()) {
            addEditAction(actions, input, android.R.string.cut, android.R.id.cut);
            addEditAction(actions, input, android.R.string.copy, android.R.id.copy);
        }
        if (hasPaste(input)) addEditAction(actions, input, android.R.string.paste, android.R.id.pasteAsPlainText);
        if (Math.abs(input.getSelectionEnd() - input.getSelectionStart()) < input.length()) {
            addEditAction(actions, input, android.R.string.selectAll, android.R.id.selectAll);
        }
        if (actions.getChildCount() == 0) return false;

        editActions = new HorizontalScrollView(input.getContext());
        editActions.setHorizontalScrollBarEnabled(false);
        editActions.addView(actions);
        var params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMarginStart(dp(40));
        params.bottomMargin = dp(6);
        sheetFooterContainer.addView(editActions, at, params);
        return true;
    }

    private static boolean hasPaste(EditText input) {
        try {
            var clipboard = input.getContext().getSystemService(ClipboardManager.class);
            return clipboard != null && clipboard.hasPrimaryClip();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void addEditAction(LinearLayout row, EditText input, int label, int operation) {
        TextView item = new TextView(input.getContext());
        item.setText(label);
        item.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        item.setTextColor(activePalette.ink());
        item.setGravity(Gravity.CENTER);
        item.setMinHeight(dp(46));
        item.setPadding(dp(14), 0, dp(14), 0);
        item.setOnClickListener(view -> {
            if (editActions == null || row.getParent() != editActions || input != inputField
                || !activeComposerSource(input) || !input.isFocused() || !input.hasWindowFocus()) return;
            dismissEditActions();
            // Use Android's selection and input pipeline. Only a deliberate Paste reads the clip.
            try {
                input.onTextContextMenuItem(operation);
                if (operation == android.R.id.selectAll && input.hasSelection()) showEditActions(input);
            } catch (RuntimeException unavailable) {
                Toast.makeText(appContext, R.string.alpha_overlay_toast_clipboard_unavailable, Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(item);
    }

    private void dismissEditActions() {
        if (editActions != null && editActions.getParent() instanceof ViewGroup parent) parent.removeView(editActions);
        editActions = null;
    }

    private void handleComposerActionClicked() {
        if (screenshotRequest != null) return;
        if (turnInFlight) {
            cancelActiveTurnAndResetUi();
            return;
        }
        if (canSendCurrentComposer()) {
            submitCurrentInput(Submission.TYPED);
        } else {
            startSheetVoiceMode();
        }
    }

    private void startSheetVoiceMode() {
        readingAloudMessageId = "";
        updateMessageReadAloudUi();
        closeAttachMediaSheet();
        closeExpandedMessageActions();
        hideSoftKeyboard();
        toggleCurrentVoice();
        updateSheetComposerMode();
    }

    private boolean canSendCurrentComposer() {
        boolean hasText = inputField != null && inputField.getText() != null
            && !inputField.getText().toString().trim().isEmpty();
        return hasText || !pendingAttachments.isEmpty();
    }

    private void updateComposerActionButton() {
        updateReplyChoices();
        if (recoveredDraft != null && inputField != null && inputField.length() == 0 && pendingAttachments.isEmpty()
            && quotedMessageText.isEmpty() && editingMessageId.isEmpty()) recoveredDraft = null;
        if (sendButton == null) return;
        if (screenshotRequest != null) {
            sendButton.setEnabled(false);
            sendButton.setContentDescription(str(R.string.alpha_overlay_capturing_screenshot));
            sendButton.setAlpha(0.45f);
        } else if (turnInFlight) {
            sendButton.setImageResource(R.drawable.ic_alpha_lucide_square);
            sendButton.setContentDescription(str(R.string.alpha_overlay_stop));
            sendButton.setImageTintList(ColorStateList.valueOf(activePalette.onAlphaBlue()));
            sendButton.setEnabled(true);
            sendButton.setAlpha(1f);
            sendButton.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(21)));
        } else if (canSendCurrentComposer()) {
            sendButton.setImageResource(R.drawable.ic_alpha_lucide_arrow_up);
            sendButton.setContentDescription(str(R.string.alpha_overlay_send));
            sendButton.setImageTintList(ColorStateList.valueOf(activePalette.onAlphaBlue()));
            sendButton.setEnabled(true);
            sendButton.setAlpha(1f);
            sendButton.setBackground(roundedRect(activePalette.alphaBlue(), activePalette.alphaBlue(), 0, dp(21)));
        } else {
            sendButton.setImageResource(R.drawable.ic_alpha_lucide_mic);
            sendButton.setContentDescription(str(R.string.alpha_overlay_talk));
            sendButton.setImageTintList(ColorStateList.valueOf(activePalette.ink()));
            sendButton.setEnabled(true);
            sendButton.setAlpha(1f);
            sendButton.setBackground(roundedRect(activePalette.surface(), activePalette.border(), dp(1), dp(21)));
        }
    }

    private void toggleVoiceMic() {
        if (voiceConnecting) return;
        if (voicePaused) chatClient.resumeVoiceCapture();
        else if (voiceListening) chatClient.pauseVoiceCapture();
        else if (voiceSpeaking) chatClient.interruptSpeechAndListen();
    }

    // spec/app/voice/index.md, "Mute turns the microphone off and discards what was said and not yet sent, and unmuting opens it again only where Alpha listens"
    private void configureVoiceMic(ImageButton button) {
        boolean held = !voicePaused && !voiceListening && !voiceSpeaking;
        button.setEnabled(!voiceConnecting && !held);
        button.setAlpha(voiceConnecting ? 0.35f : 1f);
        button.setImageResource(voicePaused || held ? R.drawable.ic_alpha_lucide_mic_off : R.drawable.ic_alpha_lucide_mic);
        button.setContentDescription(str(voiceConnecting ? R.string.alpha_overlay_mic_unconfirmed
            : voicePaused ? R.string.alpha_overlay_mic_unmute : voiceListening ? R.string.alpha_overlay_mic_mute
            : voiceSpeaking ? R.string.alpha_overlay_interrupt_and_listen : R.string.alpha_overlay_mic_paused_responding));
        button.setImageTintList(ColorStateList.valueOf(
            voicePaused || held ? activePalette.voicePaused() : activePalette.ink()));
    }

    private String voicePhaseLabel() {
        if (voiceSpeaking) return str(R.string.alpha_overlay_voice_speaking);
        if (voicePaused) return str(R.string.alpha_overlay_voice_muted);
        if (voiceListening) return str(voiceConnecting ? R.string.alpha_overlay_voice_connecting : R.string.alpha_overlay_voice_listening);
        if (voiceTranscribing) return str(R.string.alpha_overlay_voice_transcribing);
        if (turnInFlight) return str(R.string.alpha_overlay_voice_thinking);
        return "";
    }

    private void configureVoiceWaveform(AlphaDockWaveformView waveform, boolean visible) {
        boolean interrupt = visible && voiceSpeaking;
        boolean finish = visible && voiceListening && !voiceConnecting && !voicePaused && !voiceTranscribing && !interrupt;
        String action = interrupt ? str(R.string.alpha_overlay_interrupt_and_listen) : finish ? str(R.string.alpha_overlay_finish_speaking_and_send) : null;
        waveform.setContentDescription(action);
        waveform.setTooltipText(action);
        waveform.setEnabled(action != null);
        waveform.setClickable(action != null);
        int inset = finish ? dp(30) : 0;
        waveform.setPaddingRelative(0, dp(22), inset, dp(4));
        if (sheetVoiceLabel != null) {
            sheetVoiceLabel.setTextColor(activePalette.ink());
            sheetVoiceLabel.setPaddingRelative(0, 0, inset, 0);
            String label = visible ? voicePhaseLabel() : "";
            if (!TextUtils.equals(sheetVoiceLabel.getText(), label)) sheetVoiceLabel.setText(label);
        }
        if (finish) {
            Drawable arrow = waveform.getForeground();
            if (arrow == null) {
                arrow = waveform.getContext().getDrawable(R.drawable.ic_alpha_lucide_arrow_up).mutate();
                waveform.setForeground(arrow);
            }
            arrow.setTint(activePalette.accent());
        } else {
            waveform.setForeground(null);
        }
    }

    private void syncComposerVisibility() {
        if (composerBar == null || sheetVoiceBar == null) return;
        boolean hidden = sheetVoiceBar.getVisibility() == View.VISIBLE || (compactKeyboard && isSheetSearchOpen());
        composerBar.setVisibility(hidden ? View.GONE : View.VISIBLE);
        updateReplyChoices();
    }

    private void updateSheetComposerMode() {
        if (composerBar == null || sheetVoiceBar == null) return;
        syncTalkScreenHold(externalScreenReveal != null || isWindowHiddenPassThrough());
        boolean showVoice = mode == Mode.SHEET && isSheetTalkVoiceActive();
        sheetVoiceBar.setVisibility(showVoice ? View.VISIBLE : View.GONE);
        syncComposerVisibility();
        if (showVoice) {
            closeAttachMediaSheet();
        }
        if (sheetVoiceWaveform != null) {
            configureVoiceWaveform(sheetVoiceWaveform, showVoice);
            if (!showVoice) {
                sheetVoiceWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
            } else if (voiceListening) {
                sheetVoiceWaveform.setBarColor(activePalette.accent());
                sheetVoiceWaveform.setPhase(AlphaDockWaveformView.Phase.LISTENING);
            } else if (voicePaused) {
                sheetVoiceWaveform.setBarColor(activePalette.voicePaused());
                sheetVoiceWaveform.setPhase(AlphaDockWaveformView.Phase.PAUSED);
            } else if (voiceTranscribing || turnInFlight) {
                sheetVoiceWaveform.setBarColor(activePalette.voiceProcessing());
                sheetVoiceWaveform.setPhase(voiceTranscribing
                    ? AlphaDockWaveformView.Phase.TRANSCRIBING
                    : AlphaDockWaveformView.Phase.THINKING);
            } else if (voiceSpeaking) {
                sheetVoiceWaveform.setBarColor(activePalette.isDark() ? activePalette.accent() : activePalette.voiceSpeaking());
                sheetVoiceWaveform.setPhase(AlphaDockWaveformView.Phase.SPEAKING);
            } else {
                sheetVoiceWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
            }
        }
        if (sheetVoiceMuteButton != null) {
            boolean speakerMuted = chatClient.isSpeakerMuted();
            sheetVoiceMuteButton.setImageResource(speakerMuted
                ? R.drawable.ic_alpha_lucide_volume_x
                : R.drawable.ic_alpha_lucide_volume_2);
            sheetVoiceMuteButton.setContentDescription(str(speakerMuted ? R.string.alpha_overlay_unmute_speaker : R.string.alpha_overlay_mute_speaker));
            sheetVoiceMuteButton.setImageTintList(ColorStateList.valueOf(
                speakerMuted ? activePalette.secondary() : activePalette.ink()));
        }
        if (sheetVoicePauseButton != null) configureVoiceMic(sheetVoicePauseButton);
        if (sheetVoiceBar != null && showVoice) {
            sheetVoiceBar.setBackground(roundedRect(
                activePalette.subtle(),
                voiceListening ? activePalette.alphaBlue() : activePalette.border(),
                dp(voiceListening ? 2 : 1),
                dp(28)
            ));
        }
    }

    private void updateVoiceInterimBubble(String partial) {
        if (messagesList == null) return;
        if (partial == null || partial.isBlank()) {
            clearVoiceInterimBubble();
            return;
        }
        if (voiceInterimBubble == null) {
            TextView interim = new TextView(messagesList.getContext());
            interim.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textFactor);
            interim.setTextColor(activePalette.onAlphaBlue());
            interim.setPadding(dp(14), dp(10), dp(14), dp(10));
            interim.setBackground(userBubbleRect(activePalette.alphaBlue(), dp(20), dp(6)));
            interim.setAlpha(0.86f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.gravity = Gravity.END;
            lp.bottomMargin = dp(10);
            lp.leftMargin = dp(48);
            messagesList.addView(interim, lp);
            voiceInterimBubble = interim;
        }
        voiceInterimBubble.setText(partial);
        scrollToLatestMessage();
    }

    private void clearVoiceInterimBubble() {
        voicePreview = null;
        if (voiceInterimBubble != null && messagesList != null) {
            messagesList.removeView(voiceInterimBubble);
        }
        voiceInterimBubble = null;
    }

    private void updateAttachButtonRotation(boolean open, boolean animate) {
        if (attachButton == null) return;
        float target = open ? 45f : 0f;
        attachButton.setContentDescription(str(open ? R.string.alpha_overlay_close_attachments : R.string.alpha_overlay_add_attachment));
        long dur = animate ? AlphaOverlayMotion.resolveDuration(appContext, 180L) : 0L;
        attachButton.animate().cancel();
        if (dur > 0L) {
            attachButton.animate()
                .rotation(target)
                .setDuration(dur)
                .setInterpolator(AlphaOverlayMotion.standardInterpolator())
                .start();
        } else {
            attachButton.setRotation(target);
        }
    }

    private boolean isAttachMediaSheetOpen() {
        return attachMediaSheet != null && attachMediaSheet.getVisibility() == View.VISIBLE;
    }

    private void setAttachMediaSheetOpen(boolean opening) {
        if (attachMediaSheet == null || opening == isAttachMediaSheetOpen()) return;
        if (opening) {
            hideSoftKeyboard();
            closeExpandedMessageActions();
            updateAttachScreenshotTileState();
            hideScreenOptions();
            bindScreenTile();
            updateAttachButtonRotation(true, true);
            attachMediaSheet.animate().cancel();
            attachMediaSheet.setVisibility(View.VISIBLE);
            long dur = AlphaOverlayMotion.resolveDuration(appContext, PANEL_TRANSITION_DURATION_MS);
            if (dur > 0L) {
                attachMediaSheet.setAlpha(0f);
                attachMediaSheet.setTranslationY(dp(8));
                attachMediaSheet.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(dur)
                    .setInterpolator(AlphaOverlayMotion.standardInterpolator())
                    .withLayer()
                    .setListener(new AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(Animator animation) {
                            if (attachMediaSheet != null) {
                                attachMediaSheet.animate().setListener(null);
                                attachMediaSheet.setAlpha(1f);
                                attachMediaSheet.setTranslationY(0f);
                            }
                        }

                        @Override public void onAnimationCancel(Animator animation) {
                            if (attachMediaSheet != null) {
                                attachMediaSheet.animate().setListener(null);
                                attachMediaSheet.setAlpha(1f);
                                attachMediaSheet.setTranslationY(0f);
                            }
                        }
                    })
                    .start();
            } else {
                attachMediaSheet.setAlpha(1f);
                attachMediaSheet.setTranslationY(0f);
            }
        } else {
            closeAttachMediaSheet();
        }
    }

    private void closeAttachMediaSheet() {
        hideScreenOptions();
        boolean wasVisible = isAttachMediaSheetOpen();
        if (wasVisible) {
            attachMediaSheet.animate().cancel();
            attachMediaSheet.animate().setListener(null);
            attachMediaSheet.setAlpha(1f);
            attachMediaSheet.setTranslationY(0f);
            attachMediaSheet.setVisibility(View.GONE);
        }
        updateAttachButtonRotation(false, wasVisible);
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private void bindScreenTile() {
        bindScreenTile(() -> AlphaScreenContextActivity.access(appContext));
    }

    private void bindScreenTile(Supplier<AlphaScreenContextActivity.Access> access) {
        var tile = attachScreenshotTile;
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        long generation = interactionGeneration.get();
        var binding = currentDraftBinding();
        var source = capturedScreen;
        BooleanSupplier current = () -> tile == attachScreenshotTile && currentComposerControl(visit, tile)
            && isRootVisible() && !protectedForeground && !controlActive && !screenConsentHidden && !pickerHidden
            && !isVoiceSessionActive() && !isScreenshotTileBlockedOrFull() && screenshotRequest == null
            && generation == interactionGeneration.get() && java.util.Objects.equals(binding, currentDraftBinding())
            && source == capturedScreen;
        tile.setOnClickListener(view -> {
            if (view != tile || !current.getAsBoolean()) return;
            closeAttachMediaSheet();
            captureScreenshotIntoPending(binding);
        });

        var state = screenContextButton != null && binding != null ? access.get() : AlphaScreenContextActivity.Access.HIDDEN;
        if (state != AlphaScreenContextActivity.Access.REQUESTABLE && state != AlphaScreenContextActivity.Access.BLOCKED) {
            tile.setOnLongClickListener(null);
            tile.setLongClickable(false);
            ViewCompat.removeAccessibilityAction(tile, AccessibilityActionCompat.ACTION_LONG_CLICK.getId());
            return;
        }
        tile.setOnLongClickListener(view -> {
            if (view == tile && current.getAsBoolean()) bindScreenContextButton(access.get());
            return true;
        });
        ViewCompat.replaceAccessibilityAction(tile, AccessibilityActionCompat.ACTION_LONG_CLICK,
            "Screen access options", (view, args) -> view.performLongClick());
    }

    private boolean showScreenOptions() {
        return screenContextButton != null && bindScreenContextButton(AlphaScreenContextActivity.access(appContext));
    }

    private void hideScreenOptions() {
        if (screenContextButton == null) return;
        screenContextButton.setOnClickListener(null);
        screenContextButton.setVisibility(View.GONE);
        screenshotChoice.setOnClickListener(null);
        screenshotChoice.setVisibility(View.GONE);
    }

    private boolean bindScreenContextButton(AlphaScreenContextActivity.Access access) {
        hideScreenOptions();
        boolean requestable = access == AlphaScreenContextActivity.Access.REQUESTABLE;
        if (!requestable && access != AlphaScreenContextActivity.Access.BLOCKED) return false;
        if (isScreenshotTileBlockedOrFull()) return true;
        var binding = currentDraftBinding();
        if (binding == null) {
            Toast.makeText(appContext, R.string.alpha_overlay_toast_connect_screen_options, Toast.LENGTH_SHORT).show();
            return true;
        }
        long generation = interactionGeneration.get();
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        var source = capturedScreen;
        BooleanSupplier eligible = () -> isRootVisible() && !protectedForeground && !controlActive && !screenConsentHidden
            && !pickerHidden && !isVoiceSessionActive() && screenshotRequest == null && source == capturedScreen
            && generation == interactionGeneration.get() && binding.equals(currentDraftBinding());
        screenshotChoice.setVisibility(View.VISIBLE);
        screenshotChoice.setOnClickListener(view -> {
            if (view != screenshotChoice || !currentComposerControl(visit, view) || !eligible.getAsBoolean()
                || isScreenshotTileBlockedOrFull()) return;
            closeAttachMediaSheet();
            captureScreenshotIntoPending(binding);
        });
        screenContextButton.setText(requestable ? R.string.alpha_overlay_let_alpha_read_screen : R.string.alpha_overlay_screen_access_blocked);
        screenContextButton.setEnabled(requestable);
        screenContextButton.setVisibility(View.VISIBLE);
        if (!requestable) return true;
        screenContextButton.setOnClickListener(view -> {
            if (view != screenContextButton || !currentComposerControl(visit, view) || !eligible.getAsBoolean()) return;
            if (composerBusy()) {
                Toast.makeText(appContext, R.string.alpha_overlay_toast_finish_draft_screen_access, Toast.LENGTH_SHORT).show();
                return;
            }
            BooleanSupplier current = () -> generation == interactionGeneration.get() && seeScreenEnabled
                && !isDeviceLocked() && AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext)
                && binding.equals(currentDraftBinding()) && querySeeScreenEnabled();
            if (!AlphaScreenContextActivity.launch(appContext, current, result -> {
                screenConsentHidden = false;
                if (generation != interactionGeneration.get()) return;
                applyVisibilityState(false);
                if (result == AlphaScreenContextActivity.Access.GRANTED) {
                    Toast.makeText(appContext, R.string.alpha_overlay_toast_screen_access_allowed, Toast.LENGTH_LONG).show();
                }
            })) {
                showScreenOptions();
                return;
            }
            screenConsentHidden = true;
            closeAttachMediaSheet();
            collapseSheet();
            applyVisibilityState(false);
        });
        return true;
    }

    private void launchMediaPicker(String pickerMode) {
        int remaining = AlphaOverlayAttachments.MAX_ATTACHMENTS - pendingAttachments.size();
        if (remaining <= 0 || screenshotRequest != null) return;
        hideSoftKeyboard();
        long generation = interactionGeneration.get();
        long picker = ++pickerGeneration;
        String token = AlphaOverlayAttachments.registerPickerSession(
            remaining,
            items -> mainHandler.post(() -> {
                if (generation == interactionGeneration.get() && picker == pickerGeneration) handlePickedAttachments(items);
            })
        );
        pickerHidden = true;
        applyVisibilityState();
        try {
            appContext.startActivity(AlphaOverlayMediaPickerActivity.createIntent(appContext, pickerMode, token, remaining));
        } catch (RuntimeException failed) {
            Log.w(TAG, "Unable to open media picker: " + failed.getMessage());
            AlphaOverlayAttachments.completePickerSession(token, List.of());
        }
    }

    private boolean canCaptureScreenshotNow() {
        return chatClient.canCaptureScreenshotNow(capturedScreen, seeScreenEnabled, pendingAttachments.size());
    }

    private boolean isAssistScreenshotEnabled() {
        try {
            var resolver = appContext.getContentResolver();
            return Settings.Secure.getInt(resolver, "assist_structure_enabled", 1) != 0
                && Settings.Secure.getInt(resolver, "assist_screenshot_enabled", 1) != 0;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean canCaptureAssistScreenshotNow() {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Build.VERSION.SDK_INT < 33 || isScreenshotTileBlockedOrFull()) {
            return false;
        }
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        if (visit == null || !visit.open() || visit.localAssistant() || visit.isInitialScreenBlocked()) {
            return false;
        }
        return !isDeviceLocked()
            && !isSensitiveHidden()
            && AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext)
            && isAssistScreenshotEnabled();
    }

    private boolean isScreenshotTileBlockedOrFull() {
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        return !seeScreenEnabled
            || chatClient.isScreenProtectedOrBlocked(capturedScreen)
            || (visit != null && visit.isInitialScreenBlocked())
            || pendingAttachments.size() >= AlphaOverlayAttachments.MAX_ATTACHMENTS;
    }

    private void updateAttachScreenshotTileState() {
        if (attachScreenshotTile == null) return;
        if (screenshotRequest != null || isScreenshotTileBlockedOrFull()) {
            hideScreenOptions();
            attachScreenshotTile.setEnabled(false);
            attachScreenshotTile.setAlpha(0.42f);
            return;
        }
        boolean directReady = canCaptureScreenshotNow() || canCaptureAssistScreenshotNow();
        attachScreenshotTile.setEnabled(true);
        attachScreenshotTile.setAlpha(directReady ? 1f : 0.78f);
    }

    private void showScreenCaptureFailedNotice() {
        if (messagesList == null) return;
        appendMessageEntry(false, "I couldn’t capture this screen. Close any pop-ups and try again with one app visible.", false, null, null);
        scrollToLatestMessage();
    }

    private void showScreenCaptureAccessibilityNotice() {
        if (messagesList == null) return;
        if (AlphaAccessibilityService.live() != null) {
            showScreenCaptureFailedNotice();
            return;
        }
        MessageEntry notice = appendMessageEntry(
            false,
            "Enable Accessibility for Alpha in Settings to capture a screenshot.",
            false,
            null,
            null
        );
        if (notice == null || notice.cardsContainer == null) return;
        notice.isErrorNotice = true;
        notice.bubble.setTextColor(activePalette.secondary());
        notice.cardsContainer.removeAllViews();
        Context ctx = notice.cardsContainer.getContext();
        TextView settingsPill = buildErrorRecoveryPill(
            ctx,
            "Open Settings",
            true,
            view -> openAccessibilitySettingsForScreenCapture()
        );
        notice.cardsContainer.addView(
            settingsPill,
            new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        );
        notice.cardsContainer.setVisibility(View.VISIBLE);
        scrollToLatestMessage();
    }

    private void openAccessibilitySettingsForScreenCapture() {
        Context launchContext = fallbackServiceHost != null ? fallbackServiceHost : appContext;
        collapseSheet();
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            launchContext.startActivity(intent);
        } catch (RuntimeException ignored) {
            openAlphaSettings(AlphaOverlayChatClient.ErrorAction.NONE);
        }
    }

    private static final class SavedCaptures {
        int loading;
    }

    static AlphaFloatingOverlayController savedScreenshotEditor(long capturedAt) {
        var active = instance;
        return active != null && (active.mode == Mode.SHEET || capturedAt < active.screenshotDraftStarted)
            ? active : null;
    }

    /** A saved system image can only join the still mounted draft where the owner took it. */
    Consumer<AlphaOverlayAttachments.AttachmentItem> reserveSavedScreenshot(long capturedAt, String sourcePackage, Runnable onAttached) {
        if (capturedAt < screenshotDraftStarted || capturedAt <= lastSavedCapture || mode != Mode.SHEET || inputField == null
            || (screenshotRequest != null && !(screenshotRequest instanceof SavedCaptures))) return null;
        var binding = currentDraftBinding();
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        long generation = interactionGeneration.get();
        long turn = uiTurnEpoch.get();
        long window = brokerForegroundVisit.get();
        BooleanSupplier current = () -> binding != null && interactionGeneration.get() == generation && uiTurnEpoch.get() == turn
            && brokerForegroundVisit.get() == window && !protectedForeground && !controlActive && !isSensitiveHidden()
            && !pickerHidden && !screenConsentHidden && !isVoiceSessionActive() && editingMessageId.isEmpty()
            && (foregroundConfirmed
                ? !foregroundPackage.isEmpty() && foregroundPackage.equals(sourcePackage)
                : visit.assist() != null && visit.assist().ownsSavedScreenshot(sourcePackage))
            && (capturedScreen == null || !capturedScreen.protectedScreen)
            && (visit.assist() == null || !visit.assist().isInitialScreenBlocked())
            && isRootVisible() && currentComposerControl(visit, visit.field()) && binding.equals(currentDraftBinding())
            && (visit.field().length() == 0 || binding.equals(draftBinding))
            && AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext);
        if (!current.getAsBoolean()) return null;
        lastSavedCapture = capturedAt;
        var batch = screenshotRequest instanceof SavedCaptures loading ? loading : new SavedCaptures();
        if (pendingAttachments.size() + batch.loading >= AlphaOverlayAttachments.MAX_ATTACHMENTS) {
            Toast.makeText(appContext, R.string.alpha_overlay_toast_attachment_unavailable, Toast.LENGTH_SHORT).show();
            return null;
        }
        batch.loading++;
        screenshotRequest = batch;
        updateComposerActionButton();
        updateAttachScreenshotTileState();
        return item -> {
            if (batch != screenshotRequest) return;
            if (--batch.loading == 0) screenshotRequest = null;
            if (current.getAsBoolean()) {
                if (item != null && item.isImage() && addPendingAttachment(item)) {
                    onAttached.run();
                } else {
                    Toast.makeText(appContext, R.string.alpha_overlay_toast_attachment_unavailable, Toast.LENGTH_SHORT).show();
                }
            }
            updateComposerActionButton();
            updateAttachScreenshotTileState();
        };
    }

    private void captureScreenshotIntoPending(DraftBinding binding) {
        if (screenshotRequest != null || pickerHidden || turnInFlight || isScreenshotTileBlockedOrFull()) return;
        boolean directAccessibility = canCaptureScreenshotNow();
        boolean directAssist = !directAccessibility && canCaptureAssistScreenshotNow();
        if (!directAccessibility && !directAssist) {
            showScreenCaptureAccessibilityNotice();
            return;
        }
        if (BuildConfig.ALPHA_CORE_HEADLESS && binding == null) {
            Toast.makeText(appContext, R.string.alpha_overlay_toast_connect_screenshot, Toast.LENGTH_SHORT).show();
            return;
        }
        Object request = new Object();
        screenshotRequest = request;
        updateComposerActionButton();
        updateAttachScreenshotTileState();
        var source = capturedScreen;
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        long generation = interactionGeneration.get();
        long turn = uiTurnEpoch.get();
        if (directAssist) {
            AlphaVoiceInteractionSession.CoreAssistVisit assistVisit = coreAssistVisit;
            Object consent = screenConsent;
            BooleanSupplier current = () -> request == screenshotRequest && mode == Mode.SHEET
                && assistVisit != null && assistVisit == coreAssistVisit && assistVisit.open()
                && generation == interactionGeneration.get() && turn == uiTurnEpoch.get()
                && sheetPresentation == visit.presentation()
                && java.util.Objects.equals(binding, currentDraftBinding())
                && consent == screenConsent
                && !isDeviceLocked() && !isSensitiveHidden() && seeScreenEnabled
                && AlphaFloatingOverlayService.isForegroundPrimaryUser(appContext)
                && isAssistScreenshotEnabled();
            if (chatClient.isVerifiedControlBridgeInstalled()) {
                BooleanSupplier targetClear = () -> assistVisit != null
                    && assistVisit.canCaptureVerifiedScreen()
                    && !chatClient.isScreenProtectedOrBlocked(capturedScreen);
                if (!current.getAsBoolean() || !targetClear.getAsBoolean()) {
                    finishScreenshot(request, false);
                    if (!isScreenshotTileBlockedOrFull()) showScreenCaptureFailedNotice();
                    return;
                }
                boolean wholeDisplay = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
                Runnable capture = () -> {
                    if (!current.getAsBoolean() || !targetClear.getAsBoolean()) {
                        finishScreenshot(request, wholeDisplay);
                        return;
                    }
                    chatClient.captureVerifiedBridgeScreenshotAttachment(current, targetClear, item -> mainHandler.post(() -> {
                        boolean accept = current.getAsBoolean() && targetClear.getAsBoolean()
                            && !isScreenshotTileBlockedOrFull()
                            && (wholeDisplay || currentComposer(visit));
                        finishScreenshot(request, wholeDisplay);
                        if (accept) {
                            if (item != null) addPendingAttachment(item);
                            else showScreenCaptureFailedNotice();
                        }
                    }));
                };
                if (wholeDisplay) {
                    hideSoftKeyboard();
                    pickerHidden = true;
                    screenshotHidOverlay = true;
                    applyVisibilityState();
                    mainHandler.postDelayed(capture, SCREENSHOT_SETTLE_MS);
                } else {
                    capture.run();
                }
                return;
            }
            Runnable capture = () -> {
                if (!current.getAsBoolean() || !canCaptureAssistScreenshotNow()) {
                    finishScreenshot(request, true);
                    return;
                }
                assistVisit.captureAssistScreenshot(current, bitmap -> {
                    if (bitmap == null) {
                        mainHandler.post(() -> {
                            boolean accept = current.getAsBoolean() && !isScreenshotTileBlockedOrFull();
                            finishScreenshot(request, true);
                            if (accept) showScreenCaptureFailedNotice();
                        });
                        return;
                    }
                    chatClient.encodeScreenshotBitmapAttachment(bitmap, current, item -> mainHandler.post(() -> {
                        boolean accept = current.getAsBoolean() && !isScreenshotTileBlockedOrFull();
                        finishScreenshot(request, true);
                        if (accept) {
                            if (item != null) addPendingAttachment(item);
                            else showScreenCaptureFailedNotice();
                        }
                    }));
                });
            };
            hideSoftKeyboard();
            pickerHidden = true;
            screenshotHidOverlay = true;
            applyVisibilityState();
            mainHandler.postDelayed(capture, SCREENSHOT_SETTLE_MS);
            return;
        }
        BooleanSupplier sameWindow = AlphaAccessibilityService.watchScreenshotWindow(source.primaryWindowId, request);
        boolean wholeDisplay = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE;
        BooleanSupplier current = () -> request == screenshotRequest && mode == Mode.SHEET && sameWindow.getAsBoolean()
            && generation == interactionGeneration.get() && turn == uiTurnEpoch.get()
            && currentLeaseSource(visit.presentation(), source) && java.util.Objects.equals(binding, currentDraftBinding());
        Runnable capture = () -> {
            if (!current.getAsBoolean() || !canCaptureScreenshotNow()) {
                finishScreenshot(request, wholeDisplay);
                return;
            }
            chatClient.captureScreenshotAttachment(source, current, item -> mainHandler.post(() -> {
                boolean accept = current.getAsBoolean() && !isScreenshotTileBlockedOrFull()
                    && (wholeDisplay || currentComposer(visit));
                finishScreenshot(request, wholeDisplay);
                if (accept) {
                    if (item != null) addPendingAttachment(item);
                    else showScreenCaptureAccessibilityNotice();
                }
            }));
        };
        if (wholeDisplay) {
            hideSoftKeyboard();
            pickerHidden = true;
            screenshotHidOverlay = true;
            applyVisibilityState();
            mainHandler.postDelayed(capture, SCREENSHOT_SETTLE_MS);
        } else {
            capture.run();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private void retireScreenshot() {
        if (screenshotRequest == null) return;
        if (screenshotRequest instanceof SavedCaptures) {
            screenshotRequest = null;
            return;
        }
        AlphaAccessibilityService.finishScreenshotWindow(screenshotRequest);
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        if (visit != null) visit.cancelAssistScreenshot();
        screenshotRequest = null;
        if (screenshotHidOverlay || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            screenshotHidOverlay = false;
            pickerHidden = false;
        }
    }

    private void finishScreenshot(Object request, boolean wholeDisplay) {
        if (request != screenshotRequest) return;
        retireScreenshot();
        updateComposerActionButton();
        updateAttachScreenshotTileState();
        if (wholeDisplay) applyVisibilityState();
    }

    private void handlePickedAttachments(List<AlphaOverlayAttachments.AttachmentItem> items) {
        pickerHidden = false;
        if (items != null) {
            for (AlphaOverlayAttachments.AttachmentItem item : items) {
                addPendingAttachment(item);
            }
        }
        applyVisibilityState();
        updateComposerActionButton();
    }

    private boolean addPendingAttachment(AlphaOverlayAttachments.AttachmentItem item) {
        if (!AlphaOverlayAttachments.canAddToBatch(pendingAttachments, item)) return false;
        pendingAttachments.add(item);
        renderPendingAttachmentsStrip();
        updateComposerActionButton();
        return true;
    }

    private void removePendingAttachment(AttachmentChip chip) {
        if (pendingAttachmentsRow == null || chip.getParent() != pendingAttachmentsRow) return;
        pendingAttachments.removeIf(item -> chip.id.equals(item.id()));
        renderPendingAttachmentsStrip();
        updateComposerActionButton();
    }

    private static final class AttachmentChip extends LinearLayout {
        private static final ThreadPoolExecutor THUMBNAILS = new ThreadPoolExecutor(
            0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(AlphaOverlayAttachments.MAX_ATTACHMENTS),
            new ThreadPoolExecutor.DiscardPolicy());
        final String id;
        final ImageView thumb;
        FutureTask<Void> preview;

        AttachmentChip(Context context, String id) {
            super(context);
            this.id = id;
            thumb = new ImageView(context);
        }

        void loadPreview(String data, int edge, Handler main) {
            var target = new WeakReference<>(this);
            preview = new FutureTask<>(() -> {
                Bitmap image = decodeThumbnail(data, edge);
                if (image == null) return;
                main.post(() -> {
                    AttachmentChip chip = target.get();
                    if (chip == null || chip.preview == null || chip.getParent() == null) {
                        image.recycle();
                        return;
                    }
                    chip.thumb.setImageTintList(null);
                    chip.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    chip.thumb.setImageBitmap(image);
                });
            }, null);
            THUMBNAILS.execute(preview);
        }

        void cancelPreview() {
            if (preview == null) return;
            preview.cancel(false);
            THUMBNAILS.remove(preview);
            preview = null;
        }
    }

    private void removeAttachmentChipAt(int index) {
        ((AttachmentChip) pendingAttachmentsRow.getChildAt(index)).cancelPreview();
        pendingAttachmentsRow.removeViewAt(index);
    }

    private void clearAttachmentChips() {
        if (pendingAttachmentsRow == null) return;
        while (pendingAttachmentsRow.getChildCount() > 0) removeAttachmentChipAt(0);
    }

    private void renderPendingAttachmentsStrip() {
        composerRevision++;
        if (!pendingAttachments.isEmpty()) stopFollowingScreen();
        updateAttachScreenshotTileState();
        if (pendingAttachmentsScroll == null || pendingAttachmentsRow == null) return;
        if (pendingAttachments.isEmpty()) {
            clearAttachmentChips();
            pendingAttachmentsScroll.setVisibility(View.GONE);
            return;
        }
        Context ctx = pendingAttachmentsRow.getContext();
        for (int i = 0; i < pendingAttachments.size(); i++) {
            var item = pendingAttachments.get(i);
            while (i < pendingAttachmentsRow.getChildCount()
                && !item.id().equals(((AttachmentChip) pendingAttachmentsRow.getChildAt(i)).id)) {
                removeAttachmentChipAt(i);
            }
            if (i < pendingAttachmentsRow.getChildCount()) continue;
            var chip = new AttachmentChip(ctx, item.id());
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(8), dp(5), dp(4), dp(5));
            chip.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));

            ImageView thumb = chip.thumb;
            thumb.setImageResource(item.isImage() ? R.drawable.ic_alpha_lucide_image : R.drawable.ic_alpha_lucide_file_text);
            thumb.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
            thumb.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams thumbLp = new LinearLayout.LayoutParams(dp(24), dp(24));
            thumbLp.setMarginEnd(dp(6));
            chip.addView(thumb, thumbLp);

            TextView name = new TextView(ctx);
            name.setText(item.name());
            name.setTextColor(activePalette.ink());
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            name.setSingleLine(true);
            name.setMaxWidth(dp(120));
            name.setEllipsize(TextUtils.TruncateAt.END);
            chip.addView(name);

            ImageButton remove = createDockIconButton(
                ctx,
                View.NO_ID,
                "Remove " + item.name(),
                R.drawable.ic_alpha_lucide_x,
                24
            );
            remove.setPadding(dp(5), dp(5), dp(5), dp(5));
            remove.setImageTintList(ColorStateList.valueOf(activePalette.secondary()));
            if (BuildConfig.DEBUG) remove.setTag(AlphaOverlayAttachments.class);
            remove.setOnClickListener(view -> removePendingAttachment(chip));
            LinearLayout.LayoutParams removeLp = new LinearLayout.LayoutParams(dp(24), dp(24));
            removeLp.setMarginStart(dp(4));
            chip.addView(remove, removeLp);

            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            chipLp.setMarginEnd(dp(8));
            pendingAttachmentsRow.addView(chip, chipLp);
            if (item.isImage()) chip.loadPreview(item.base64Data(), thumbLp.width, mainHandler);
        }
        while (pendingAttachmentsRow.getChildCount() > pendingAttachments.size()) {
            removeAttachmentChipAt(pendingAttachments.size());
        }
        pendingAttachmentsScroll.setVisibility(View.VISIBLE);
    }

    private static Bitmap decodeThumbnail(String base64Data, int edge) {
        if (base64Data == null || base64Data.isEmpty()) return null;
        try {
            byte[] bytes = Base64.decode(base64Data, Base64.DEFAULT);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (opts.outWidth <= 0 || opts.outHeight <= 0
                || Math.max(opts.outWidth, opts.outHeight) > AlphaOverlayAttachments.MAX_IMAGE_DIM_PX) return null;
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = AlphaOverlayAttachments.computeInSampleSize(opts.outWidth, opts.outHeight, Math.max(1, edge));
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (RuntimeException | OutOfMemoryError ignored) {
            return null;
        }
    }

    private void renderQuoteEditBar() {
        composerRevision++;
        updateReplyChoices();
        if (!quotedMessageText.isEmpty() || !editingMessageId.isEmpty()) stopFollowingScreen();
        if (quoteEditBar == null || quoteEditLabel == null) return;
        if (!editingMessageId.isEmpty()) {
            quoteEditLabel.setText(R.string.alpha_overlay_editing_message);
            quoteEditBar.setVisibility(View.VISIBLE);
        } else if (!quotedMessageText.isEmpty()) {
            quoteEditLabel.setText(str(R.string.alpha_overlay_replying_to, quotedMessageText.replace('\n', ' ')));
            quoteEditBar.setVisibility(View.VISIBLE);
        } else {
            quoteEditBar.setVisibility(View.GONE);
        }
    }

    private void clearQuoteAndEditState() {
        boolean wasEditing = !editingMessageId.isEmpty();
        quotedMessageText = "";
        editingMessageId = "";
        if (wasEditing && inputField != null) {
            inputField.setText("");
        }
        renderQuoteEditBar();
        updateComposerActionButton();
    }

    private record DockVoiceStop(long voice, long interaction, boolean pending) {}

    private void handleDockStopClicked(View button) {
        if (controlActive) {
            if (stoppingControl) return;
            stoppingControl = true;
            controlStopOutcome = null;
            updatePillAppearance();
            chatClient.cancelControl();
            if (turnInFlight) {
                cancelActiveTurnAndResetUi();
            }
            return;
        }
        boolean cancelledTurn = false;
        if (turnInFlight) {
            cancelActiveTurnAndResetUi();
            cancelledTurn = true;
        }
        if (isVoiceSessionActive() || !cancelledTurn) {
            readingAloudMessageId = "";
            voiceListening = false;
            voicePaused = false;
            voiceTranscribing = false;
            voiceSpeaking = false;
            stopBreathingRingAnimator();
            updateMessageReadAloudUi();
            clearVoiceInterimBubble();
            if (BuildConfig.DEBUG && BuildConfig.ALPHA_CORE_HEADLESS && button == pillCancelButton
                && mode == Mode.VOICE_ACTIVE && chatClient.recorderStarted()) {
                button.setTag(R.id.alpha_overlay_cancel_control,
                    new DockVoiceStop(chatClient.voiceGeneration(), interactionGeneration.get(), chatClient.handoffPending()));
            }
            chatClient.stopActiveVoiceSession();
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, false, false);
            updateSheetComposerMode();
            if (mode == Mode.VOICE_ACTIVE) {
                setMode(restingMode(), false);
            } else {
                updatePillAppearance();
            }
        }
    }

    private void clearStopNotice() {
        if (stopNotice == null) return;
        if (messagesList != null) messagesList.removeView(stopNotice);
        stopNotice = null;
    }

    // spec/app/assistant/index.md, "Story: Stop a reply"
    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    private void cancelActiveTurnAndResetUi() {
        uiTurnEpoch.incrementAndGet();
        chatClient.cancelActiveTurn();
        resetCancelledTurn(true);
    }

    @Override public void onSpokenTurnInterrupted() {
        uiTurnEpoch.incrementAndGet();
        resetCancelledTurn(false);
    }

    private void resetCancelledTurn(boolean showNotice) {
        typedTurn = null;
        turnInFlight = false;
        activeTurnDraft = null;
        finishCoreScreenReview();
        MessageEntry entry = activeAssistantEntry;
        activeAssistantBubble = null;
        activeAssistantEntry = null;
        if (entry != null && messagesList != null) {
            clearAssistantProgress(entry);
            entry.bubble.setShimmerActive(false, false);
            String shown = entry.hasReplyText ? AlphaOverlayRichText.parse(entry.text, true).displayMarkdown() : "";
            if (shown.isBlank()) {
                if (entry.id.equals(expandedActionsMessageId)) closeExpandedMessageActions();
                messageEntries.remove(entry);
                messagesList.removeView(entry.container);
            } else {
                renderAssistantEntry(entry, shown, false);
            }
            clearStopNotice();
            if (showNotice) {
                stopNotice = new TextView(messagesList.getContext());
                stopNotice.setTextColor(activePalette.secondary());
                stopNotice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
                stopNotice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                stopNotice.setPadding(0, 0, 0, dp(12));
                messagesList.addView(stopNotice);
                stopNotice.setText(R.string.alpha_overlay_stop_notice_unconfirmed);
            }
            scrollToLatestMessage();
        }
        updateComposerActionButton();
        updateSheetComposerMode();
        updatePillAppearance();
    }

    // spec/app/assistant/composer.md, "Story: Write in the conversation showing"
    private void submitCurrentInput(Submission source) {
        submitCurrentInput(source, null, null);
    }

    private void submitCurrentInput(Submission source, ChoiceAnswer answer, AlphaAgentService.Session requestedBy) {
        if (screenshotRequest != null || (answer != null && !canAnswer(answer))) return;
        boolean speakReply = source == Submission.SPOKEN;
        if (inputField == null || turnInFlight) return;
        RetryScope recovered = recoveredDraft;
        if (recovered != null && (source != Submission.TYPED || !recovered.equals(retryScope()))) {
            Toast.makeText(appContext, R.string.alpha_overlay_toast_draft_wrong_session, Toast.LENGTH_SHORT).show();
            return;
        }
        String request = answer != null ? answer.value()
            : inputField.getText() == null ? "" : inputField.getText().toString();
        String text = request.trim();
        if (text.isEmpty() && pendingAttachments.isEmpty()) return;
        boolean typed = source == Submission.TYPED && pendingAttachments.isEmpty();
        if (("Press " + VOICE_DICTATION).equalsIgnoreCase(text)) {
            if (typed) pressVoiceDictation(request);
            return;
        }
        if (typed) chatClient.retireVoiceCapture();
        if (handleLocalSheetFill(request, typed)) return;
        if (handleLocalSheetRequest(request, source)) return;
        if (handleLocalBrowserRequest(request, source)) return;
        if (pendingAttachments.isEmpty() && source != Submission.SUGGESTED) {
            if (handleLocalAssistantRequest(request, speakReply)) return;
        } else {
            var command = AlphaNativeScreen.AssistantCommand.parse(request);
            if (command != null && command.appOnly()) return;
        }
        closeAttachMediaSheet();
        closeExpandedMessageActions();
        clearVoiceInterimBubble();
        if (answer != null) {
            dispatchTurnSubmission(text, source, "", List.of(), answer.offer().scope(), answer, null);
            return;
        }

        List<AlphaOverlayAttachments.AttachmentItem> sentAttachments = List.copyOf(pendingAttachments);
        String sentQuote = quotedMessageText;
        String editTargetId = editingMessageId;
        pendingAttachments.clear();
        quotedMessageText = "";
        editingMessageId = "";
        renderQuoteEditBar();
        renderPendingAttachmentsStrip();

        if (!editTargetId.isEmpty()) {
            rewindMessagesFromEditTarget(editTargetId);
        }
        inputField.setText("");
        dispatchTurnSubmission(text, source, sentQuote, sentAttachments, recovered, null, requestedBy);
    }

    BooleanSupplier currentAssistConsent(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        Object consent = screenConsent;
        if (!seeScreenEnabled || visit == null || visit != coreAssistVisit) return () -> false;
        return () -> visit == coreAssistVisit && seeScreenEnabled && consent == screenConsent;
    }

    private void dispatchTurnSubmission(
        String text,
        Submission source,
        String sentQuote,
        List<AlphaOverlayAttachments.AttachmentItem> sentAttachments,
        RetryScope expected,
        ChoiceAnswer answer,
        AlphaAgentService.Session requestedBy
    ) {
        clearErrorRecoveryPills();
        screenshotDraftStarted = SystemClock.elapsedRealtime();
        uiTurnEpoch.incrementAndGet();
        clearLeasePrompt();
        pruneAbandonedLocalReviewCards();
        var sent = retryScope();
        if (expected != null && !expected.equals(sent)) return;
        if (requestedBy != null && (sent == null || !requestedBy.equals(sent.owner()))) return;
        if (answer != null) {
            if (!canAnswer(answer) || !answeredQuestions.add(new Question(sent.owner(), answer.row().choice().question()))) return;
            stopFollowingScreen();
        }
        turnInFlight = true;
        typedTurn = null;
        completedTypedChat = null;
        activeTurnDraft = new TurnDraft(text, sentQuote, sentAttachments, sent);
        appendMessageEntry(true, text, false, sentQuote, sentAttachments);
        activeAssistantEntry = appendMessageEntry(false, "Thinking", true, "", List.of());
        activeAssistantBubble = activeAssistantEntry == null ? null : activeAssistantEntry.bubble;
        updateComposerActionButton();
        updatePillAppearance();
        scrollToLatestMessage();
        if (answer != null) {
            chatClient.sendChoice(text, sent.owner());
            updateSheetComposerMode();
            return;
        }
        AlphaVoiceInteractionSession.CoreAssistVisit visit = coreAssistVisit;
        BooleanSupplier permitted = currentAssistConsent(visit);
        AlphaOverlayChatClient.NotesReader notes = visit == null ? null : (current, reply) ->
            mainHandler.post(() -> {
                View sheetHost = activeSheetHostView();
                if (!current.getAsBoolean() || !permitted.getAsBoolean() || mode != Mode.SHEET
                    || sheetHost == null || !sheetHost.isShown()) {
                    reply.accept(null);
                    return;
                }
                visit.describe(AlphaIpcContract.screenRead(text), () -> current.getAsBoolean() && permitted.getAsBoolean(), reply);
            });
        AlphaOverlayChatClient.CoreScreenAccess core = visit == null ? null
            : new AlphaOverlayChatClient.CoreScreenAccess(permitted,
                visit::hasAdmittedOwnedApp, visit::hasUnsupportedAospHome, visit::run,
                () -> yieldScreenFocus(visit), visit::screenAccess, visit.admittedView());
        var leaseSource = capturedScreen;
        Object leasePresentation = sheetPresentation;
        chatClient.sendPrompt(
            text,
            leaseSource,
            seeScreenEnabled,
            source == Submission.SPOKEN,
            notes,
            core,
            sentAttachments,
            sentQuote,
            () -> currentLeaseSource(leasePresentation, leaseSource),
            () -> revealExternalScreen(leasePresentation, leaseSource),
            requestedBy
        );
        if (source == Submission.TYPED && sent != null && sent.owner() != null && sentQuote.isEmpty()
            && sentAttachments.isEmpty() && sent.route().handed().isEmpty() && !sent.route().forked()) {
            typedTurn = new TypedTurn(sent, chatClient.draftRoute().turn(), text, null);
        }
        updateSheetComposerMode();
    }

    private boolean handleLocalBrowserRequest(String request, Submission submission) {
        var assist = coreAssistVisit;
        var source = capturedScreen;
        boolean local = assist != null && assist.localBrowser();
        if (!local && !AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(foregroundPackage)
            && (source == null || !AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(source.packageName))) return false;
        String text = request.stripLeading();
        var named = AlphaNativeScreen.BrowserCommand.localRequest(text);
        boolean fill = named != null && "fill".equals(named.kind());
        boolean speakReply = submission == Submission.SPOKEN;
        boolean alone = pendingAttachments.isEmpty() && submission != Submission.SUGGESTED;
        var command = AlphaNativeScreen.BrowserCommand.parse(named);
        boolean read = alone && AlphaNativeScreen.BrowserCommand.readsControls(text,
            source != null && source.browserPage != null && source.canShare());
        boolean allowed = local && alone && (read || command != null);
        if (!allowed && !fill && !AlphaNativeScreen.BrowserCommand.targetsDraft(text)) return false;
        var screenRead = AlphaIpcContract.screenRead(text);
        var visit = new ComposerVisit(sheetPresentation, assist, sheetCard, inputField);
        if (!currentComposer(visit, speakReply)) return true;
        if (!allowed || !quotedMessageText.isEmpty()
            || !editingMessageId.isEmpty() || controlActive || protectedForeground) {
            showLocalAssistantReply(screenRead.reply("Ask for the Browser control on its own from an available page."), speakReply);
            return true;
        }
        visit.field().setText("");
        appendMessageBubble(true, read ? text.trim() : command.summary());
        ChatOrigin origin = chatOrigin();
        if (!seeScreenEnabled || origin.binding() == null) {
            showLocalAssistantReply(screenRead.reply("Check See screen and the active account before using Browser controls."), speakReply);
            return true;
        }
        long revision = composerRevision;
        BooleanSupplier consent = currentAssistConsent(assist);
        BooleanSupplier live = () -> currentComposer(visit, speakReply) && assist.localBrowser() && consent.getAsBoolean()
            && revision == composerRevision && !controlActive && !protectedForeground && origin.equals(chatOrigin());
        if (read) {
            BooleanSupplier sheet = readVisit();
            assist.describe(screenRead, () -> sheet.getAsBoolean() && consent.getAsBoolean() && !protectedForeground, shown -> {
                if (!live.getAsBoolean()) return;
                var observation = shown == null ? null : shown.metadata().optJSONObject("observation");
                boolean available = observation != null && "browser".equals(observation.optString("view"))
                    && shown.current().getAsBoolean() && !shown.summary().isBlank();
                showLocalAssistantReply(screenRead.reply(available ? shown.summary()
                    : "Browser controls aren’t available on this screen."), speakReply, available ? shown.current() : null);
            });
        } else {
            assist.browserControl(command, live, reply -> showLocalAssistantReply(reply, speakReply));
        }
        return true;
    }

    private boolean handleLocalAssistantRequest(String request, boolean speakReply) {
        var command = AlphaNativeScreen.AssistantCommand.parse(request);
        if (command == null) return false;
        var assist = coreAssistVisit;
        boolean localAssistant = assist != null && assist.localAssistant();
        boolean fill = command instanceof AlphaNativeScreen.AssistantFill;
        if (!localAssistant && !sheetOverAssistant && !command.appOnly()) return false;
        var visit = new ComposerVisit(sheetPresentation, assist, sheetCard, inputField);
        if (!clearSheetCommand(visit, request)) return true;
        if (!fill) appendMessageBubble(true, request.trim());
        var screenRead = AlphaIpcContract.screenRead(request);
        if (!seeScreenEnabled) {
            showLocalAssistantReply(screenRead.reply("Turn on See screen to use the app’s controls."), speakReply);
        } else if (!localAssistant) {
            showLocalAssistantReply(sheetOverAssistant ? AlphaNativeScreen.ASSISTANT_UNSEEN
                : fill ? "Open the Assistant app and ask from there to fill its draft."
                : "Open the Assistant app and ask from there to use its controls.", speakReply);
        } else if (command instanceof AlphaNativeScreen.AssistantFill draft && !draft.valid()) {
            showLocalAssistantReply("Enter a draft between 1 and 4,000 characters.", speakReply);
        } else {
            ChatOrigin origin = chatOrigin();
            BooleanSupplier consent = currentAssistConsent(assist);
            boolean spokenRead = speakReply && command.readsControls();
            assist.localAssistantControl(command, screenRead,
                () -> currentComposer(visit, spokenRead) && consent.getAsBoolean() && origin.equals(chatOrigin())
                    && (!spokenRead || assist.localAssistant() && !controlActive && !protectedForeground
                        && pendingScreenReview == null && !sheetDismissing),
                (text, current) -> showLocalAssistantReply(screenRead.reply(text), speakReply, current));
        }
        return true;
    }

    private void showLocalAssistantReply(String text, boolean speakReply) {
        showLocalAssistantReply(text, speakReply, null);
    }

    private void showLocalAssistantReply(String text, boolean speakReply, BooleanSupplier screenCurrent) {
        appendMessageBubble(false, text);
        scrollToLatestMessage();
        if (speakReply) {
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, true);
            if (!chatClient.speakText(text, screenCurrent)) {
                AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
            }
        }
    }

    private boolean hasAppBehindSheet() {
        return coreAssistVisit != null && coreAssistVisit.hasAdmittedOwnedApp()
            || capturedScreen != null && !TextUtils.isEmpty(capturedScreen.packageName);
    }

    private boolean handleLocalSheetFill(String request, boolean typed) {
        String literal = AlphaIpcContract.localComposerDraft(request);
        boolean search = literal == null;
        if (search) literal = AlphaIpcContract.localDraft(request, "Search messages" + SHEET_SUFFIX);
        if (literal == null) {
            literal = AlphaIpcContract.localDraft(request, "Search messages");
            if (literal == null) return false;
            if (!shownOnSheet(sheetSearchInput) || hasAppBehindSheet() && !sheetSearchInput.hasFocus()) return false;
        }
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        EditText field = search ? sheetSearchInput : visit.field();
        if (!typed || literal.isBlank() || !seeScreenEnabled || !currentComposerControl(visit, field)
            || !TextUtils.equals(visit.field().getText(), request)) return true;
        var window = field.getWindowToken();
        long revision = composerRevision;
        if (search && !clearSheetCommand(visit, request)) return true;
        if (!seeScreenEnabled || !currentComposerControl(visit, field) || field.getWindowToken() != window) return true;
        field.setText(literal);
        if (!seeScreenEnabled || composerRevision != revision + 1 || !currentComposerControl(visit, field)
            || field.getWindowToken() != window) return true;
        if (!TextUtils.equals(field.getText(), literal)) {
            if (!search) {
                field.setText(request);
                field.setSelection(field.length());
            }
            return true;
        }
        field.setSelection(field.length());
        appendMessageBubble(false, search ? "Filled Search messages." : "Filled Message Alpha.");
        scrollToLatestMessage();
        return true;
    }

    private boolean clearSheetCommand(ComposerVisit visit, String request) {
        if (!currentComposerControl(visit, visit.field()) || !TextUtils.equals(visit.field().getText(), request)) return false;
        long revision = composerRevision;
        var window = visit.field().getWindowToken();
        visit.field().setText("");
        return composerRevision == revision + 1 && currentComposerControl(visit, visit.field())
            && visit.field().getWindowToken() == window && visit.field().length() == 0 && pendingAttachments.isEmpty();
    }

    private boolean currentComposer(ComposerVisit visit) {
        return currentComposer(visit, false);
    }

    private boolean currentComposer(ComposerVisit visit, boolean voiceBarStandsIn) {
        var composer = visit.field();
        var sheet = visit.sheet();
        var assist = visit.assist();
        return mode == Mode.SHEET && !turnInFlight && !pendingScreenReviewRequiresCoreVisit && screenFocusYield == null
            && pendingLease == null && !keyguardHidden && !isSensitiveHidden() && !isDeviceLocked()
            && visit.presentation() != null && visit.presentation() == sheetPresentation
            && assist == coreAssistVisit && (assist == null || assist.open()) && sheet == sheetCard && composer == inputField
            && shownOnSheet(sheet) && composer.isEnabled()
            && (shownOnSheet(composer) || voiceBarStandsIn && isSheetTalkVoiceActive() && shownOnSheet(sheetVoiceBar))
            && sheet.getWindowToken() != null && sheet.getWindowToken() == composer.getWindowToken();
    }

    private boolean currentComposerControl(ComposerVisit visit, View control) {
        return pendingScreenReview == null && !sheetDismissing && currentComposer(visit) && mountedSheetControl(visit, control);
    }

    private static boolean mountedSheetControl(ComposerVisit visit, View control) {
        return visibleSheetControl(visit, control) && control.isEnabled();
    }

    private static boolean visibleSheetControl(ComposerVisit visit, View control) {
        return shownOnSheet(control) && control.getWindowToken() == visit.field().getWindowToken();
    }

    private void pressVoiceDictation(String command) {
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        ImageButton mic = sendButton;
        if (!currentComposerControl(visit, mic) || !clearSheetCommand(visit, command)) return;
        EditText composer = visit.field();
        if (mic != sendButton || !currentComposerControl(visit, mic) || canSendCurrentComposer()
            || !TextUtils.equals(mic.getContentDescription(), "Talk")) return;
        if (!mic.performClick() && currentComposer(visit) && composer.length() == 0) {
            composer.setText(command);
            composer.setSelection(composer.length());
        }
    }

    private View[] sheetControls() {
        return new View[] { sheetExpandButton, hideSheetControl, sheetHistoryButton,
            historyNewChat, historyClose, attachSearchTile, sheetSearchInput, sheetSearchPrevButton,
            sheetSearchNextButton, sheetSearchCloseButton, attachButton, inputField, sendButton };
    }

    private void describeOwnerAttachments(ComposerVisit visit, StringJoiner controls) {
        if (!visibleSheetControl(visit, attachMediaSheet)) return;
        for (var tile : ownerAttachmentTiles) {
            if (tile.getChildAt(1) instanceof TextView caption && visibleSheetControl(visit, caption)) {
                controls.add(caption.getText() + (tile.isEnabled() ? "" : " (disabled)"));
            }
        }
        for (var choice : new Button[] { screenshotChoice, screenContextButton }) {
            if (visibleSheetControl(visit, choice) && choice.getParent() == attachMediaSheet) controls.add(choice.getText());
        }
    }

    private boolean matchesSheetCaption(ComposerVisit visit, View control, String name) {
        if (control == historyNewChat) return name.equalsIgnoreCase(historyNewChat.getText().toString());
        return control == attachSearchTile && attachSearchTile.getChildAt(1) instanceof TextView caption
            && mountedSheetControl(visit, caption) && name.equalsIgnoreCase(caption.getText().toString());
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    private HistoryRow visibleHistoryRow(ComposerVisit visit, int index) {
        if (!seeScreenEnabled || protectedForeground || hasPendingComposerWork() || !shownOnSheet(sheetHistoryPanel) || sheetHistoryList == null) return null;
        View row = sheetHistoryList.getChildAt(index);
        if (!currentComposerControl(visit, row) || !row.isClickable() || !(row.getTag() instanceof HistoryRow entry)
            || entry.index() != index || !entry.binding().equals(currentDraftBinding()) || entry.chat().roomId().isBlank()) return null;
        return fullyVisibleHistoryRow(row) ? entry : null;
    }

    private static boolean fullyVisibleHistoryRow(View row) {
        Rect visible = new Rect();
        return row != null && row.getGlobalVisibleRect(visible) && visible.width() == row.getWidth() && visible.height() == row.getHeight();
    }

    private void pressHistoryRow(ComposerVisit visit, String name, String request) {
        if (sheetHistoryList == null) return;
        for (int index = 0; index < sheetHistoryList.getChildCount(); index++) {
            HistoryRow row = visibleHistoryRow(visit, index);
            if (row == null || !row.label().equalsIgnoreCase(name)) continue;
            if (!row.binding().equals(draftBinding)) return;
            long generation = sheetHistoryGeneration;
            BooleanSupplier consent = ambientScreenConsent();
            BooleanSupplier current = () -> consent.getAsBoolean() && !composerBusy() && visibleHistoryRow(visit, row.index()) == row;
            if (clearSheetCommand(visit, request) && generation == sheetHistoryGeneration && current.getAsBoolean()) {
                selectHistoryConversation(row.chat(), index, current);
            }
            return;
        }
    }

    private boolean handleLocalSheetRequest(String request, Submission source) {
        String text = request.trim();
        boolean read = "What controls are on the Ask Alpha sheet?".equalsIgnoreCase(text)
            || "What controls are on the Ask Alpha sheet".equalsIgnoreCase(text);
        var named = AlphaIpcContract.namedScreenRequest(text);
        String pressed = named == null ? "" : java.util.Objects.toString(named.group(1), "");
        boolean hide = "Hide Ask Alpha".equalsIgnoreCase(text) || "Hide Ask Alpha".equalsIgnoreCase(pressed);
        if (!read && !hide && pressed.isEmpty()) return false;
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        if (read) {
            if (source == Submission.SUGGESTED || !pendingAttachments.isEmpty() || !clearSheetCommand(visit, request)) return true;
            var controls = new StringJoiner(", ", "The Ask Alpha sheet shows ", ". See screen is " + (seeScreenEnabled ? "on." : "off."));
            for (View control : sheetControls()) {
                if (mountedSheetControl(visit, control)) controls.add(control.getContentDescription());
            }
            describeOwnerAttachments(visit, controls);
            if (sheetHistoryList != null) {
                for (int index = 0; index < sheetHistoryList.getChildCount(); index++) {
                    HistoryRow row = visibleHistoryRow(visit, index);
                    if (row != null) controls.add(row.label());
                }
            }
            appendMessageEntry(true, text, false, "", List.of());
            appendMessageEntry(false, controls.toString(), false, "", List.of());
            scrollToLatestMessage();
            return true;
        }
        int end = pressed.length() - SHEET_SUFFIX.length();
        boolean scoped = end > 0 && pressed.regionMatches(true, end, SHEET_SUFFIX, 0, SHEET_SUFFIX.length());
        String name = scoped ? pressed.substring(0, end) : pressed;
        if (name.regionMatches(true, 0, HISTORY_POSITION, 0, HISTORY_POSITION.length())) {
            if (source == Submission.TYPED && (scoped || !hasAppBehindSheet())) pressHistoryRow(visit, name, request);
            return true;
        }
        if ("Talk".equalsIgnoreCase(name) || "Send".equalsIgnoreCase(name)) return scoped || !hasAppBehindSheet();
        for (View control : sheetControls()) {
            if (control == null || control == sendButton || control instanceof EditText) continue;
            String label = String.valueOf(control.getContentDescription());
            boolean byCaption = scoped && matchesSheetCaption(visit, control, name);
            if (hide ? control != hideSheetControl : !label.equalsIgnoreCase(name) && !byCaption) continue;
            boolean localOnly = hide || scoped;
            if (!localOnly && !shownOnSheet(control)) continue;
            if (!localOnly && hasAppBehindSheet()) {
                if (control == historyNewChat) continue;
                if (control == sheetSearchCloseButton && !sheetSearchBar.hasFocus()) continue;
                if (control == attachButton && "Close attachments".equals(label) && !attachMediaSheet.hasFocus()) continue;
            }
            if (source == Submission.SUGGESTED || !pendingAttachments.isEmpty() || !editingMessageId.isEmpty()
                || !quotedMessageText.isEmpty() || !currentComposerControl(visit, control)
                || !clearSheetCommand(visit, request)) return true;
            if (editingMessageId.isEmpty() && quotedMessageText.isEmpty() && currentComposerControl(visit, control)
                && TextUtils.equals(label, control.getContentDescription())
                && (!byCaption || matchesSheetCaption(visit, control, name))) {
                control.performClick();
            }
            return true;
        }
        return hide || scoped;
    }

    private void appendMessageBubble(boolean user, String text) {
        appendMessageEntry(user, text, false, "", List.of());
    }

    private static boolean shownOnSheet(View control) {
        return control != null && control.isAttachedToWindow() && control.isShown();
    }

    private MessageEntry appendMessageEntry(
        boolean user,
        String text,
        boolean thinking,
        String quoteText,
        List<AlphaOverlayAttachments.AttachmentItem> attachments
    ) {
        if (messagesList == null) return null;
        if (user || thinking) clearStopNotice();
        Context ctx = messagesList.getContext();
        String id = "msg-" + UUID.randomUUID();
        String safeText = text == null ? "" : text;

        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapperLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        wrapperLp.bottomMargin = dp(user ? 10 : 12);

        AlphaShimmerLabelView bubble = new AlphaShimmerLabelView(ctx);
        bubble.setText(safeText);
        bubble.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textFactor);
        bubble.setShimmerColors(activePalette.secondary(), activePalette.ink(), activePalette.secondary());

        if (user) {
            wrapper.setGravity(Gravity.END);
            if (quoteText != null && !quoteText.isBlank()) {
                TextView quotePreview = new TextView(ctx);
                quotePreview.setText(quoteText.replace('\n', ' '));
                quotePreview.setTextColor(activePalette.secondary());
                quotePreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                quotePreview.setMaxLines(2);
                quotePreview.setEllipsize(TextUtils.TruncateAt.END);
                quotePreview.setPadding(dp(10), dp(4), dp(10), dp(4));
                quotePreview.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(10)));
                LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                );
                qLp.leftMargin = dp(48);
                qLp.bottomMargin = dp(4);
                wrapper.addView(quotePreview, qLp);
            }
            if (attachments != null && !attachments.isEmpty()) {
                LinearLayout attBadges = new LinearLayout(ctx);
                attBadges.setOrientation(LinearLayout.HORIZONTAL);
                attBadges.setGravity(Gravity.END);
                for (AlphaOverlayAttachments.AttachmentItem item : attachments) {
                    TextView tag = new TextView(ctx);
                    tag.setText(item.name());
                    tag.setTextColor(activePalette.ink());
                    tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    tag.setSingleLine(true);
                    tag.setMaxWidth(dp(140));
                    tag.setEllipsize(TextUtils.TruncateAt.END);
                    tag.setPadding(dp(10), dp(4), dp(10), dp(4));
                    tag.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(12)));
                    LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    );
                    tagLp.setMarginStart(dp(6));
                    attBadges.addView(tag, tagLp);
                }
                LinearLayout.LayoutParams attLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                );
                attLp.leftMargin = dp(48);
                attLp.bottomMargin = dp(4);
                wrapper.addView(attBadges, attLp);
            } else if (safeText.isEmpty() && (quoteText == null || quoteText.isBlank())) {
                bubble.setText(str(R.string.alpha_overlay_message_without_text));
            }
            if (bubble.length() > 0) {
                bubble.setTextColor(activePalette.onAlphaBlue());
                bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
                bubble.setBackground(userBubbleRect(activePalette.alphaBlue(), dp(20), dp(6)));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                );
                lp.leftMargin = dp(48);
                wrapper.addView(bubble, lp);
            }
        } else {
            wrapper.setGravity(Gravity.START);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            rowLp.rightMargin = dp(24);

            FrameLayout mark = createCircularMarkBadge(ctx, 20);
            LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(20), dp(20));
            markLp.topMargin = dp(2);
            markLp.setMarginEnd(dp(10));
            row.addView(mark, markLp);

            bubble.setTextColor(thinking ? activePalette.secondary() : activePalette.ink());
            bubble.setShimmerActive(thinking, false);
            bubble.setPadding(0, 0, dp(4), 0);
            row.addView(bubble, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            wrapper.addView(row, rowLp);
        }

        MessageEntry entry = new MessageEntry(id, user, safeText, wrapper, bubble, uiTurnEpoch.get());
        retireReplyChoices();
        messageEntries.add(entry);
        if (!user) {
            entry.hasReplyText = !thinking && !safeText.isEmpty();
            LinearLayout progressContainer = new LinearLayout(ctx);
            progressContainer.setOrientation(LinearLayout.VERTICAL);
            progressContainer.setVisibility(View.GONE);
            LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            progressLp.topMargin = dp(4);
            progressLp.setMarginStart(dp(30));
            progressLp.setMarginEnd(dp(24));
            wrapper.addView(progressContainer, progressLp);
            entry.progressContainer = progressContainer;

            LinearLayout cardsContainer = new LinearLayout(ctx);
            cardsContainer.setOrientation(LinearLayout.VERTICAL);
            cardsContainer.setVisibility(View.GONE);
            LinearLayout.LayoutParams cardsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            cardsLp.topMargin = dp(6);
            cardsLp.setMarginStart(dp(30));
            cardsLp.setMarginEnd(dp(24));
            wrapper.addView(cardsContainer, cardsLp);
            entry.cardsContainer = cardsContainer;
            if (!thinking && !safeText.isEmpty()) {
                renderAssistantEntry(entry, safeText, false);
            }
        }
        if (!safeText.isEmpty() || !user) {
            View.OnClickListener toggleListener = view -> toggleMessageActions(entry);
            View.OnLongClickListener longListener = view -> {
                openMessageActions(entry);
                return true;
            };
            bubble.setClickable(true);
            bubble.setLongClickable(true);
            bubble.setOnClickListener(toggleListener);
            bubble.setOnLongClickListener(longListener);
        }

        messagesList.addView(wrapper, wrapperLp);
        if (replyChoices != null && replyChoices.entry() == entry) updateReplyChoices();
        return entry;
    }

    private CharSequence formatAssistantMarkdown(String rawText, boolean streaming) {
        AlphaOverlayRichText.ParsedReply parsed = AlphaOverlayRichText.parse(rawText, streaming);
        return AlphaOverlayRichText.formatMarkdown(
            parsed.displayMarkdown(),
            activePalette.subtle(),
            activePalette.ink(),
            activePalette.secondary(),
            activePalette.accent()
        );
    }

    private void clearAssistantProgress(MessageEntry entry) {
        if (entry == null) return;
        entry.progressCue = "";
        if (entry.progressContainer != null) {
            entry.progressContainer.removeAllViews();
            entry.progressContainer.setVisibility(View.GONE);
        }
    }

    static String resolveSingleProgressLabel(
        String label,
        String previousCue,
        List<AlphaOverlayChatClient.StepSummary> steps
    ) {
        if (steps != null && !steps.isEmpty()) {
            for (int i = steps.size() - 1; i >= 0; i--) {
                AlphaOverlayChatClient.StepSummary step = steps.get(i);
                if (step != null && "running".equals(step.status())
                    && step.label() != null && !step.label().isBlank()) {
                    return step.label().trim();
                }
            }
            for (int i = steps.size() - 1; i >= 0; i--) {
                AlphaOverlayChatClient.StepSummary step = steps.get(i);
                if (step != null && step.label() != null && !step.label().isBlank()) {
                    return step.label().trim();
                }
            }
        }
        String safeLabel = label == null ? "" : label.trim();
        if (!safeLabel.isEmpty()) {
            return safeLabel;
        }
        String safeCue = previousCue == null ? "" : previousCue.trim();
        return !safeCue.isEmpty() ? safeCue : "Thinking";
    }

    private void renderAssistantProgress(
        MessageEntry entry,
        String label,
        List<AlphaOverlayChatClient.StepSummary> steps
    ) {
        if (entry == null || entry.hasReplyText) return;
        String safeLabel = label == null ? "" : label.trim();
        if (!safeLabel.isEmpty()) {
            entry.progressCue = safeLabel;
        }
        String header = resolveSingleProgressLabel(safeLabel, entry.progressCue, steps);
        entry.showReplyText(true);
        entry.bubble.setShimmerColors(activePalette.secondary(), activePalette.ink(), activePalette.secondary());
        entry.bubble.setText(header);
        entry.bubble.setShimmerActive(true, false);
        if (entry.progressContainer != null) {
            entry.progressContainer.removeAllViews();
            entry.progressContainer.setVisibility(View.GONE);
        }
    }

    private void renderAssistantEntry(MessageEntry entry, String rawText, boolean streaming) {
        if (entry == null) return;
        String safeRaw = rawText == null ? "" : rawText;
        entry.text = safeRaw;
        AlphaOverlayRichText.ParsedReply parsed = AlphaOverlayRichText.parse(safeRaw, streaming);
        CharSequence formatted = AlphaOverlayRichText.formatMarkdown(
            parsed.displayMarkdown(),
            activePalette.subtle(),
            activePalette.ink(),
            activePalette.secondary(),
            activePalette.accent()
        );
        entry.bubble.setShimmerActive(false, false);
        entry.bubble.setTextColor(activePalette.ink());
        entry.bubble.setText(formatted);
        boolean hasCardsOrChoices = !parsed.cards().isEmpty() || !parsed.choices().isEmpty();
        entry.showReplyText(formatted.length() > 0 || !hasCardsOrChoices);

        if (entry.cardsContainer == null) return;
        if (replyChoices != null && replyChoices.entry() == entry) retireReplyChoices();
        entry.cardsContainer.removeAllViews();
        if (!hasCardsOrChoices) {
            entry.cardsContainer.setVisibility(View.GONE);
            return;
        }
        Context ctx = entry.cardsContainer.getContext();
        int addedCount = 0;
        for (int i = 0; i < parsed.cards().size(); i++) {
            View cardView = buildStructuredCardView(ctx, parsed.cards().get(i), entry);
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (addedCount > 0) cardLp.topMargin = dp(8);
            entry.cardsContainer.addView(cardView, cardLp);
            addedCount++;
        }
        List<ChoiceRow> rows = parsed.choices().isEmpty() ? List.of() : new ArrayList<>();
        for (var choice : parsed.choices()) {
            LinearLayout choiceRow = new LinearLayout(ctx);
            choiceRow.setOrientation(LinearLayout.VERTICAL);
            rows.add(new ChoiceRow(choiceRow, choice));
            LinearLayout.LayoutParams choiceLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (addedCount > 0) choiceLp.topMargin = dp(8);
            entry.cardsContainer.addView(choiceRow, choiceLp);
            addedCount++;
        }
        entry.cardsContainer.setVisibility(View.VISIBLE);
        if (!rows.isEmpty()) bindReplyChoices(entry, streaming ? null : retryScope(), rows);
    }

    // spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"
    private boolean newestReply(MessageEntry entry) {
        return !messageEntries.isEmpty() && messageEntries.get(messageEntries.size() - 1) == entry
            && !entry.user && entry.hasReplyText && !entry.isErrorNotice;
    }

    private void bindReplyChoices(MessageEntry entry, RetryScope scope, List<ChoiceRow> rows) {
        var visit = new ComposerVisit(sheetPresentation, coreAssistVisit, sheetCard, inputField);
        var offer = new ReplyChoices(entry, scope, visit, rows);
        if (newestReply(entry)) {
            retireReplyChoices();
            if (scope != null && scope.owner() != null) replyChoices = offer;
        }
        for (var row : rows) {
            row.view().removeAllViews();
            buildShareChoiceRow(row, offer);
        }
        updateReplyChoices();
    }

    private void retireReplyChoices() {
        if (replyChoices == null) return;
        for (var row : replyChoices.rows()) {
            for (int i = 0; i < row.view().getChildCount(); i++) {
                View button = row.view().getChildAt(i);
                button.setEnabled(false);
                button.setAlpha(0.45f);
                button.setOnClickListener(null);
            }
        }
        replyChoices = null;
    }

    private boolean choicesAvailable(ReplyChoices offer) {
        return offer == replyChoices && newestReply(offer.entry()) && offer.entry().container.getParent() == messagesList
            && !composerBusy() && !controlActive && queuedReviews.isEmpty()
            && !protectedForeground && !sheetDismissing && !isSystemOverlayHidden() && externalScreenReveal == null && isRootVisible()
            && currentComposer(offer.visit()) && offer.scope().equals(retryScope());
    }

    private boolean unanswered(ReplyChoices offer, String id) {
        return !id.isEmpty() && !answeredQuestions.contains(new Question(offer.scope().owner(), id));
    }

    private boolean canAnswer(ChoiceAnswer answer) {
        return choicesAvailable(answer.offer()) && unanswered(answer.offer(), answer.row().choice().question())
            && answer.button().getParent() == answer.row().view()
            && answer.row().view().getParent() == answer.offer().entry().cardsContainer
            && activeComposerSource(answer.button()) && currentComposerControl(answer.offer().visit(), answer.button());
    }

    private void updateReplyChoices() {
        var offer = replyChoices;
        if (offer == null) return;
        if (!newestReply(offer.entry())) {
            retireReplyChoices();
            return;
        }
        boolean ready = choicesAvailable(offer);
        for (var row : offer.rows()) {
            boolean enabled = ready && unanswered(offer, row.choice().question()) && shownOnSheet(row.view());
            for (int i = 0; i < row.view().getChildCount(); i++) {
                View button = row.view().getChildAt(i);
                button.setEnabled(enabled);
                button.setAlpha(enabled ? 1f : 0.45f);
            }
        }
    }

    // spec/app/assistant/reply.md, "Story: Read a reply with its cards"
    private void buildShareChoiceRow(ChoiceRow group, ReplyChoices offer) {
        var row = group.view();
        var choice = group.choice();
        Context ctx = row.getContext();
        List<AlphaOverlayRichText.ChoiceOption> options = choice.options();
        for (int i = 0; i < options.size(); i++) {
            AlphaOverlayRichText.ChoiceOption opt = options.get(i);
            boolean primary = i == 0;
            TextView btn = new TextView(ctx);
            btn.setText(opt.label());
            btn.setContentDescription(opt.label());
            btn.setTextColor(primary ? activePalette.onAlphaBlue() : activePalette.ink());
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            btn.setTypeface(Typeface.DEFAULT_BOLD);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(14), dp(8), dp(14), dp(8));
            btn.setBackground(primary
                ? roundedRect(activePalette.alphaBlue(), 0, 0, dp(18))
                : roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(18)));
            btn.setMinHeight(dp(48));
            btn.setEnabled(false);
            btn.setAlpha(0.45f);
            if (offer == replyChoices && !choice.question().isEmpty()) {
                btn.setOnClickListener(v -> submitCurrentInput(Submission.SUGGESTED,
                    new ChoiceAnswer(offer, group, opt.value(), v), null));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (i > 0) lp.topMargin = dp(8);
            row.addView(btn, lp);
        }
    }

    private View buildStructuredCardView(Context ctx, AlphaOverlayRichText.CardSpec card, MessageEntry entry) {
        boolean places = card.isMapsCard() && "places".equals(card.kind());
        LinearLayout cardBox = new LinearLayout(ctx);
        cardBox.setOrientation(LinearLayout.VERTICAL);
        cardBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        cardBox.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(16)));
        cardBox.setOnLongClickListener(v -> {
            openMessageActions(entry);
            return true;
        });

        LinearLayout headerRow = new LinearLayout(ctx);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(card.isMapsCard() ? R.drawable.ic_navigation : R.drawable.ic_alpha_lucide_file_text);
        icon.setImageTintList(ColorStateList.valueOf(activePalette.accent()));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        iconLp.setMarginEnd(dp(8));
        headerRow.addView(icon, iconLp);

        TextView titleView = new TextView(ctx);
        titleView.setText(card.title());
        titleView.setTextColor(activePalette.ink());
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        headerRow.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cardBox.addView(headerRow);

        for (String line : card.lines()) {
            if (line == null || line.isBlank()) continue;
            TextView lineView = new TextView(ctx);
            if (places) {
                lineView.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_BALANCED);
                int split = line.indexOf(" · ");
                var row = new SpannableString(line);
                row.setSpan(new ForegroundColorSpan(activePalette.ink()), 0, split < 0 ? line.length() : split,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                lineView.setText(row);
            } else {
                lineView.setText(line);
            }
            lineView.setTextColor(activePalette.secondary());
            lineView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lineLp.topMargin = dp(places ? 9 : 4);
            cardBox.addView(lineView, lineLp);
        }

        LinearLayout footer = cardBox;
        if (places) {
            footer = new LinearLayout(ctx);
            footer.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            footerLp.topMargin = dp(12);
            cardBox.addView(footer, footerLp);
        }
        if (card.attribution() != null && !card.attribution().isBlank()) {
            TextView attrView = new TextView(ctx);
            attrView.setText(card.attribution());
            attrView.setTextColor(activePalette.secondary());
            attrView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            LinearLayout.LayoutParams attrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (places) {
                attrLp.width = 0;
                attrLp.weight = 1;
                attrLp.setMarginEnd(dp(8));
            } else {
                attrLp.topMargin = dp(6);
            }
            footer.addView(attrView, attrLp);
        }

        String actionLabel = card.actionLabel() != null && !card.actionLabel().isBlank()
            ? card.actionLabel()
            : (card.isMapsCard() ? "Open in Maps" : "");
        if (!actionLabel.isEmpty()) {
            TextView actionButton = new TextView(ctx);
            actionButton.setText(actionLabel);
            actionButton.setContentDescription(actionLabel);
            actionButton.setTextColor(activePalette.onAlphaBlue());
            actionButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            actionButton.setTypeface(Typeface.DEFAULT_BOLD);
            actionButton.setGravity(Gravity.CENTER);
            actionButton.setPadding(dp(14), dp(8), dp(14), dp(8));
            actionButton.setBackground(roundedRect(activePalette.alphaBlue(), 0, 0, dp(places ? 24 : 18)));
            actionButton.setClickable(true);
            actionButton.setOnClickListener(v -> openStructuredCardAction(card));
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            );
            if (places) {
                actionButton.setMinHeight(dp(48));
                if (footer.getChildCount() > 0) {
                    btnLp.width = 0;
                    btnLp.weight = 1.5f;
                }
            } else {
                btnLp.topMargin = dp(10);
            }
            footer.addView(actionButton, btnLp);
        }

        return cardBox;
    }

    private void openStructuredCardAction(AlphaOverlayRichText.CardSpec card) {
        if (card == null) return;
        Context launchContext = fallbackServiceHost != null ? fallbackServiceHost : appContext;
        collapseSheet();
        if (card.isMapsCard() || (card.mapsQuery() != null && !card.mapsQuery().isBlank())
            || (card.latitude() != null && card.longitude() != null)) {
            Intent targeted = AlphaOverlayRichText.buildOpenMapsIntent(card);
            try {
                launchContext.startActivity(targeted);
                return;
            } catch (RuntimeException ignored) {
            }
            try {
                launchContext.startActivity(AlphaOverlayRichText.buildOpenMapsFallbackIntent(card));
            } catch (RuntimeException ignored) {
            }
            return;
        }
        String uri = card.webUri();
        if (uri != null && uri.startsWith("https://")) {
            Intent webIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            webIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                launchContext.startActivity(webIntent);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void toggleMessageActions(MessageEntry entry) {
        if (entry == null || entry == activeAssistantEntry || entry.text == null || entry.text.isBlank()) return;
        if (entry.id.equals(expandedActionsMessageId)) {
            closeExpandedMessageActions();
        } else {
            openMessageActions(entry);
        }
    }

    private void openMessageActions(MessageEntry entry) {
        if (entry == null || entry == activeAssistantEntry || entry.text == null || entry.text.isBlank()) return;
        closeExpandedMessageActions();
        closeAttachMediaSheet();
        expandedActionsMessageId = entry.id;
        entry.actionsBar = buildMessageActionsRow(entry);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        barLp.topMargin = dp(6);
        if (!entry.user) {
            barLp.setMarginStart(dp(30));
        }
        entry.container.addView(entry.actionsBar, barLp);
        updateMessageReadAloudUi();
    }

    private void closeExpandedMessageActions() {
        if (expandedActionsMessageId.isEmpty()) return;
        for (MessageEntry entry : messageEntries) {
            if (entry.actionsBar != null) {
                entry.container.removeView(entry.actionsBar);
                entry.actionsBar = null;
                entry.readAloudIcon = null;
                entry.readAloudAction = null;
            }
        }
        expandedActionsMessageId = "";
    }

    private LinearLayout buildMessageActionsRow(MessageEntry entry) {
        Context ctx = entry.container.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(4), dp(4), dp(4));
        row.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));

        String words = entry.user ? entry.text : messagePlainText(entry.text);
        row.addView(createMessageActionButton(ctx, "Reply", "Reply", R.drawable.ic_alpha_lucide_corner_up_left, activePalette.ink(), ignored -> {
            quotedMessageText = words;
            editingMessageId = "";
            renderQuoteEditBar();
            closeExpandedMessageActions();
            if (inputField != null) {
                showSoftKeyboard(inputField);
            }
        }));

        if (!words.isBlank()) {
            row.addView(createMessageActionButton(ctx, "Copy", "Copy", R.drawable.ic_alpha_lucide_copy,
                activePalette.ink(), label -> copyMessage(entry, label, words)));
        }

        if (entry.user) {
            row.addView(createMessageActionButton(ctx, "Edit", "Edit and resend", R.drawable.ic_alpha_lucide_pencil, activePalette.ink(), ignored -> {
                editingMessageId = entry.id;
                quotedMessageText = "";
                renderQuoteEditBar();
                closeExpandedMessageActions();
                if (inputField != null) {
                    inputField.setText(entry.text);
                    inputField.setSelection(entry.text.length());
                    showSoftKeyboard(inputField);
                }
            }));
        } else if (!entry.isErrorNotice) {
            LinearLayout readWrap = createMessageActionButton(
                ctx,
                "Read aloud",
                "Read aloud",
                R.drawable.ic_alpha_lucide_audio_lines,
                activePalette.accent(),
                ignored -> toggleReadMessageAloud(entry)
            );
            if (readWrap.getChildCount() >= 2 && readWrap.getChildAt(0) instanceof ImageView icon && readWrap.getChildAt(1) instanceof TextView label) {
                entry.readAloudIcon = icon;
                entry.readAloudAction = label;
            }
            row.addView(readWrap);
        }

        return row;
    }

    private LinearLayout createMessageActionButton(
        Context ctx,
        String label,
        String contentDesc,
        int iconRes,
        int tintColor,
        Consumer<TextView> onClick
    ) {
        LinearLayout btn = new LinearLayout(ctx);
        btn.setOrientation(LinearLayout.HORIZONTAL);
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setContentDescription(contentDesc);
        btn.setPadding(dp(8), dp(6), dp(8), dp(6));

        ImageView icon = new ImageView(ctx);
        icon.setImageResource(iconRes);
        icon.setImageTintList(ColorStateList.valueOf(tintColor));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(14), dp(14));
        iconLp.setMarginEnd(dp(4));
        btn.addView(icon, iconLp);

        TextView text = new TextView(ctx);
        text.setText(label);
        text.setTextColor(tintColor);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        btn.addView(text);
        btn.setOnClickListener(view -> onClick.accept(text));
        return btn;
    }

    private static String messagePlainText(String raw) {
        var parsed = AlphaOverlayRichText.parse(raw, false);
        return parsed.plainText().isBlank() ? parsed.spokenText() : parsed.plainText();
    }

    private void toggleReadMessageAloud(MessageEntry entry) {
        if (entry == null || entry.text == null || entry.text.isBlank()) return;
        if (entry.id.equals(readingAloudMessageId)) {
            readingAloudMessageId = "";
            voiceSpeaking = false;
            chatClient.stopSpeakingOnly();
            AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, false);
            updateMessageReadAloudUi();
        } else {
            String spoken = AlphaOverlayRichText.toSpokenText(entry.text);
            if (!spoken.isEmpty()) {
                readingAloudMessageId = entry.id;
                AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, true);
                boolean started = chatClient.readMessageAloud(spoken);
                if (!started && entry.id.equals(readingAloudMessageId)) {
                    readingAloudMessageId = "";
                    AlphaFloatingOverlayService.updateVoiceForegroundState(appContext, voiceListening, voiceSpeaking);
                }
                updateMessageReadAloudUi();
                updateSheetComposerMode();
            }
        }
    }

    private void rewindMessagesFromEditTarget(String targetId) {
        if (targetId == null || targetId.isEmpty() || messagesList == null) return;
        uiTurnEpoch.incrementAndGet();
        int editIdx = -1;
        for (int i = 0; i < messageEntries.size(); i++) {
            if (targetId.equals(messageEntries.get(i).id)) {
                editIdx = i;
                break;
            }
        }
        if (editIdx < 0) return;
        StringBuilder priorSummary = new StringBuilder();
        for (int i = 0; i < editIdx; i++) {
            MessageEntry entry = messageEntries.get(i);
            String summaryText = entry.user ? entry.text : messagePlainText(entry.text);
            if (summaryText == null || summaryText.isBlank()) continue;
            if (priorSummary.length() > 0) priorSummary.append('\n');
            priorSummary.append(entry.user ? "User: " : "Alpha: ").append(summaryText);
        }
        for (int i = messageEntries.size() - 1; i >= editIdx; i--) {
            MessageEntry removed = messageEntries.remove(i);
            messagesList.removeView(removed.container);
        }
        readingAloudMessageId = "";
        activeAssistantBubble = null;
        activeAssistantEntry = null;
        chatClient.resetConversationForFork(priorSummary.toString());
    }

    private void updateMessageReadAloudUi() {
        for (MessageEntry entry : messageEntries) {
            if (entry.readAloudAction == null || entry.readAloudIcon == null) continue;
            boolean active = entry.id.equals(readingAloudMessageId);
            entry.readAloudAction.setText(active ? R.string.alpha_overlay_stop : R.string.alpha_overlay_read_aloud);
            entry.readAloudIcon.setImageResource(active ? R.drawable.ic_alpha_lucide_square : R.drawable.ic_alpha_lucide_audio_lines);
            View parent = entry.readAloudAction.getParent() instanceof View v ? v : null;
            if (parent != null) {
                parent.setContentDescription(str(active ? R.string.alpha_overlay_stop_reading : R.string.alpha_overlay_read_aloud));
            }
        }
    }

    private void forkConversationFrom(MessageEntry target) {
        if (target == null || messagesList == null) return;
        int idx = messageEntries.indexOf(target);
        if (idx < 0) return;
        clearStopNotice();
        uiTurnEpoch.incrementAndGet();
        closeExpandedMessageActions();
        clearQuoteAndEditState();
        clearVoiceInterimBubble();
        readingAloudMessageId = "";
        turnInFlight = false;
        activeAssistantBubble = null;
        activeAssistantEntry = null;
        typedTurn = null;
        activeTurnDraft = null;

        StringBuilder summary = new StringBuilder();
        for (int i = 0; i <= idx; i++) {
            MessageEntry entry = messageEntries.get(i);
            String summaryText = entry.user ? entry.text : messagePlainText(entry.text);
            if (summaryText == null || summaryText.isBlank()) continue;
            if (summary.length() > 0) summary.append('\n');
            summary.append(entry.user ? "User: " : "Alpha: ").append(summaryText);
        }
        for (int i = messageEntries.size() - 1; i > idx; i--) {
            MessageEntry removed = messageEntries.remove(i);
            messagesList.removeView(removed.container);
        }
        chatClient.resetConversationForFork(summary.toString());
        updateComposerActionButton();
        updateSheetComposerMode();
    }

    // spec/app/assistant/chats.md, "Story: Reuse words from a message"
    private void copyMessage(MessageEntry entry, TextView label, String words) {
        LinearLayout bar = entry.actionsBar;
        if (bar == null || !(label.getParent() instanceof View button) || button.getParent() != bar
            || !activeComposerSource(button) || !button.hasWindowFocus()
            || !entry.id.equals(expandedActionsMessageId) || !messageEntries.contains(entry)) return;

        boolean copied = AlphaClipboard.copy(appContext, words);
        button.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        label.setText(copied ? R.string.alpha_overlay_copied : R.string.alpha_overlay_retry_copy);
        button.setContentDescription(str(copied ? R.string.alpha_overlay_copied : R.string.alpha_overlay_retry_copy_desc));
        if (!copied) return;
        button.setEnabled(false);
        mainHandler.postDelayed(() -> {
            if (entry.actionsBar == bar && entry.id.equals(expandedActionsMessageId) && messageEntries.contains(entry)) {
                closeExpandedMessageActions();
            }
        }, 1200L);
    }

    // spec/app/assistant/chats.md, "The conversation keeps its newest message in view until the owner scrolls up from it"
    private final class TranscriptScroll extends ScrollView {
        private int previousEnd;
        private int drawnY;
        private int readingY = -1;

        TranscriptScroll(Context context) {
            super(context);
        }

        void followLatest() {
            readingY = -1;
            drawnY = getScrollY();
            requestLayout();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int prior = getScrollY();
            if (prior != drawnY) readingY = previousEnd - prior < dp(80) ? -1 : prior;
            super.onLayout(changed, left, top, right, bottom);
            if (messagesScroll != this || getHeight() == 0) return;
            previousEnd = Math.max(0, messagesList.getHeight() - getHeight());
            if (!isSheetSearchOpen() && sheetHistoryPanel.getVisibility() != VISIBLE && expandedActionsMessageId.isEmpty()) {
                int target = readingY < 0 ? previousEnd : readingY;
                if (readingY < 0 && screenReviewRow != null && screenReviewRow.getParent() == messagesList
                    && messagesList.indexOfChild(screenReviewRow) == messagesList.getChildCount() - 1) {
                    target = Math.max(0, screenReviewRow.getTop() - dp(8));
                }
                scrollTo(0, Math.min(target, previousEnd));
            }
            drawnY = getScrollY();
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (getParent() != null && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE)) {
                getParent().requestDisallowInterceptTouchEvent(true);
            }
            return super.dispatchTouchEvent(event);
        }
    }

    private void scrollToLatestMessage() {
        if (messagesScroll != null) messagesScroll.followLatest();
    }

    private boolean sheetWantsKeyboard;
    private boolean sheetDetachPending;
    private boolean dockHideBehindSheetPending;

    private void setMode(Mode next) {
        setMode(next, false);
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    private final Runnable expireUnfocusedSheet = () -> {
        if (mode == Mode.SHEET && !sheetDismissing && !sheetDragging && !controlActive
            && screenFocusYield == null && externalScreenReveal == null && !composerBusy()
            && sheetWindowRoot != null && !sheetWindowRoot.hasWindowFocus()) collapseSheet();
    };

    private void setMode(Mode next, boolean showKeyboard) {
        if (next != mode) cancelDockTouch();
        if (next != Mode.SHEET) mainHandler.removeCallbacks(expireUnfocusedSheet);
        clearPendingKeyboardFocus();
        clearLeasePrompt();
        pendingTransientSurface = false;
        cancelPendingPlacementSettle();
        cancelDockAnchorTransition();
        boolean leavingSheet = mode == Mode.SHEET && next != Mode.SHEET;
        if (leavingSheet) {
            stopFollowingScreen();
            capturedScreen = null;
            endAssist();
        }
        mode = next;
        sheetWantsKeyboard = next == Mode.SHEET && showKeyboard;
        sheetOverAssistant = next == Mode.SHEET && isAssistantSurfaceActive();
        if (screenshotRequest != null) {
            retireScreenshot();
            updateComposerActionButton();
        }
        dismissEditActions();
        clearAttachmentChips();
        sheetPresentation = next == Mode.SHEET ? new Object() : null;
        if (next == Mode.SHEET || leavingSheet) screenshotDraftStarted = SystemClock.elapsedRealtime();
        if (next == Mode.SHEET && replyChoices != null) {
            bindReplyChoices(replyChoices.entry(), replyChoices.scope(), replyChoices.rows());
        }
        if (pillRingFrame != null) {
            pillRingFrame.animate().cancel();
            pillRingFrame.animate().setListener(null);
            pillRingFrame.setAlpha(1f);
            pillRingFrame.setScaleX(1f);
            pillRingFrame.setScaleY(1f);
            pillRingFrame.setTranslationY(0f);
            if (sheetWindowRoot == null) {
                pillRingFrame.setVisibility(next == Mode.SHEET ? View.GONE : View.VISIBLE);
            } else {
                pillRingFrame.setVisibility(View.VISIBLE);
            }
        }
        if (sheetScrim != null) {
            sheetScrim.setVisibility(next == Mode.SHEET ? View.VISIBLE : View.GONE);
        }
        if (next == Mode.SHEET) {
            stopBreathingRingAnimator();
        } else {
            unregisterBackCallback();
            if (rootView != null && !isWindowHiddenPassThrough() && rootView.getVisibility() != View.VISIBLE) {
                rootView.setVisibility(View.VISIBLE);
            }
        }
        if (next != Mode.SHEET || !sheetRising) {
            updatePillAppearance();
        }
        updateWindowParamsForCurrentMode(sheetWantsKeyboard);
        if (next == Mode.SHEET) {
            registerBackCallback();
        }
        applyVisibilityState();
        if (leavingSheet) moveToAccessibilityHostWhenResting();
    }

    /** Takes the accessibility overlay as Ask Alpha's window once it rests, when the service connected while the sheet was open. */
    private void moveToAccessibilityHostWhenResting() {
        mainHandler.post(() -> {
            if (accessibilityHost == null || rootView == null || mode == Mode.SHEET
                || activeWindowType != WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) return;
            detachWindow();
            ensureWindowAttached();
        });
    }

    private boolean isCompactLandscapeDisplay() {
        Configuration cfg = appContext.getResources().getConfiguration();
        if (cfg != null && cfg.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            return true;
        }
        DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
        if (dm != null && dm.widthPixels > dm.heightPixels && dm.heightPixels > 0) {
            float density = Float.isFinite(dm.density) && dm.density > 0f ? dm.density : 1f;
            return (dm.heightPixels / density) < 500f;
        }
        return false;
    }

    private boolean hasConfirmedFallbackForeground() {
        return foregroundConfirmed || AlphaContextRegistryService.hasSignedForegroundVisit();
    }

    private AlphaDockLayoutPolicy.ResolvedPlacement resolveCurrentPlacement() {
        boolean activeStrip = controlActive || isVoiceSessionActive() || mode == Mode.VOICE_ACTIVE || mode == Mode.CONTROL_ACTIVE;
        boolean compactLandscape = isCompactLandscapeDisplay();
        var resting = AlphaDockLayoutPolicy.resolvePlacement(
            currentAppMode(),
            foregroundPackage,
            activeStrip,
            customPosition,
            isDockStowed(),
            !compactLandscape && (bottomInteractiveControls || AlphaContextRegistryService.hasForegroundAppBarOwner())
        );
        if (!BuildConfig.ALPHA_CORE_HEADLESS || activeStrip || compactLandscape) return resting;
        if (fallbackServiceHost != null && accessibilityHost == null && !hasConfirmedFallbackForeground()) {
            return resting.reserveBottomRow();
        }
        if (fixedControls == null || !foregroundPackage.equals(fixedControls.owner())) return resting;
        return resting.clearControls(fixedControls.topDepthPx(), fixedControls.bottomDepthPx(),
            navBottomInsetPx, appContext.getResources().getDisplayMetrics().density);
    }

    private boolean canOpenPillActions() {
        return activePlacement.wideBar() && !controlActive && !turnInFlight && !isVoiceSessionActive();
    }

    private void updatePillAppearance() {
        updatePillAppearance(true);
    }

    private void updatePillAppearance(boolean allowMotion) {
        if (pillContainer == null || pillLabel == null || pillActiveDot == null || pillCancelButton == null || pillMicButton == null) {
            return;
        }
        cancelPillWidthAnimator();
        AlphaDockLayoutPolicy.ResolvedPlacement previousPlacement = activePlacement;
        activePlacement = resolveCurrentPlacement();
        boolean anchorChanged = placementAnchorChanged(previousPlacement, activePlacement);
        boolean verticalOnly = isVerticalOnlyShift(previousPlacement, activePlacement);
        boolean animateInPlace = allowMotion && (!anchorChanged || verticalOnly);

        boolean showActions = canOpenPillActions();
        pillChatActions.setVisibility(showActions ? View.VISIBLE : View.GONE);
        if (activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL) {
            applyStowedPillAppearance(animateInPlace, previousPlacement);
            return;
        }
        int targetHeightPx = activePlacement.cameraBubble()
            ? dp(48)
            : (activePlacement.wideBar() ? dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP) : dp(54));
        pillLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP,
            voiceListening || voicePaused || voiceSpeaking || voiceTranscribing ? 12f : 15f);
        pillContainer.setContentDescription(null);
        pillContainer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        boolean cameraBubble = activePlacement.cameraBubble();
        boolean compactCenter = activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.COMPACT_CENTER_PILL;
        boolean edgeTucked = activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.BOTTOM_NAV_EDGE_PILL
            || activePlacement.placement() == AlphaDockLayoutPolicy.DockPlacement.USER_DRAGGED_EDGE;
        boolean voiceBarMode = !controlActive && !voiceTranscribing && !turnInFlight
            && (voiceListening || voicePaused || voiceSpeaking);
        int targetWidthPx = computeTargetPillWidthPx(cameraBubble, activePlacement.wideBar());
        int centerKind;
        if (cameraBubble) {
            centerKind = 0;
        } else if (controlActive) {
            centerKind = 1;
        } else if (voiceBarMode) {
            centerKind = 2;
        } else if (voiceTranscribing || turnInFlight) {
            centerKind = 3;
        } else if (compactCenter || edgeTucked) {
            centerKind = 4;
        } else {
            centerKind = 5;
        }

        int dockRadiusPx = dp(activePlacement.wideBar()
            ? Math.round(AlphaOverlayMotion.DOCK_RADIUS_DP)
            : Math.round(AlphaOverlayMotion.DOCK_COMPACT_RADIUS_DP));
        int borderColor = voiceBarMode && voiceSpeaking
            ? activePalette.voiceSpeaking()
            : activePalette.border();
        int borderStrokePx = dp(voiceBarMode && voiceSpeaking ? 2 : 1);
        Drawable restBackground = roundedRect(activePalette.surface(), borderColor, borderStrokePx, dockRadiusPx);
        pendingMorphStartHeightPx = dp(STOWED_PILL_TOUCH_HEIGHT_DP);
        pendingMorphStartVisualHeightPx = dp(STOWED_PILL_HEIGHT_DP);
        pendingMorphTargetHeightPx = targetHeightPx;
        pendingMorphTargetBorderColor = borderColor;
        pendingMorphTargetBorderStrokePx = borderStrokePx;
        pendingMorphFinalBackground = restBackground;
        pillContainer.setBackground(restBackground);
        pillContainer.setAlpha(1f);
        pillContainer.setScaleX(1f);

        if (pillRingFrame != null && pillRingFrame.getLayoutParams() instanceof FrameLayout.LayoutParams ringLp) {
            int nextRingGravity = activePlacement.gravity();
            if (ringLp.gravity != nextRingGravity) {
                ringLp.gravity = nextRingGravity;
                pillRingFrame.setLayoutParams(ringLp);
            }
        }

        if (pillMarkBadge != null) {
            LinearLayout.LayoutParams markLp = (LinearLayout.LayoutParams) pillMarkBadge.getLayoutParams();
            int markSize = cameraBubble ? dp(44) : dp(42);
            markLp.width = markSize;
            markLp.height = markSize;
            markLp.setMarginEnd(cameraBubble ? 0 : ((compactCenter || edgeTucked || showActions) ? dp(4) : dp(10)));
            pillMarkBadge.setLayoutParams(markLp);
            pillMarkBadge.setAlpha(1f);
            pillMarkBadge.setVisibility(voiceBarMode ? View.GONE : View.VISIBLE);
        }

        if (pillWaveform != null) {
            LinearLayout.LayoutParams waveLp = (LinearLayout.LayoutParams) pillWaveform.getLayoutParams();
            if (voiceBarMode) {
                waveLp.width = 0;
                waveLp.height = dp(28);
                waveLp.weight = 1f;
                waveLp.setMarginEnd(dp(10));
            } else {
                waveLp.width = dp(72);
                waveLp.height = dp(28);
                waveLp.weight = 0f;
                waveLp.setMarginEnd(dp(8));
            }
            pillWaveform.setLayoutParams(waveLp);
        }

        if (pillCenterSlot != null) {
            pillCenterSlot.setVisibility(cameraBubble ? View.GONE : View.VISIBLE);
        }

        if (cameraBubble) {
            pillContainer.setMinimumWidth(0);
            pillContainer.setMinimumHeight(dp(48));
            pillContainer.setPadding(dp(2), dp(2), dp(2), dp(2));
        } else if (activePlacement.wideBar()) {
            pillContainer.setMinimumWidth(0);
            pillContainer.setMinimumHeight(dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP));
            pillContainer.setPadding(voiceBarMode ? dp(14) : dp(8), dp(6), dp(8), dp(6));
        } else {
            pillContainer.setMinimumWidth(0);
            pillContainer.setMinimumHeight(dp(54));
            pillContainer.setPadding(dp(7), dp(5), dp(7), dp(5));
        }
        pillMicButton.setAlpha(1f);
        pillMicButton.setContentDescription(str(!controlActive && voiceListening ? R.string.alpha_overlay_finish_recording : R.string.alpha_overlay_talk));
        pillCancelButton.setEnabled(!controlActive || !stoppingControl);
        if (controlActive) {
            stopBreathingRingAnimator();
            String target = controlAppLabel.isEmpty() ? str(R.string.alpha_overlay_acting_app_fallback) : controlAppLabel;
            String progress = controlMaxOps > 0 ? " (" + controlUsedOps + "/" + controlMaxOps + ")" : "";
            if (pillContentRow != null) pillContentRow.setVisibility(View.VISIBLE);
            if (stoppingControl) {
                pillLabel.setText(R.string.alpha_overlay_stopping_phone_use);
            } else if (controlStopOutcome == AlphaOverlayChatClient.ControlStopOutcome.REFUSED) {
                pillLabel.setText(R.string.alpha_overlay_could_not_stop_phone_use);
            } else if (controlStopOutcome == AlphaOverlayChatClient.ControlStopOutcome.UNKNOWN) {
                pillLabel.setText(R.string.alpha_overlay_could_not_confirm_phone_use_stopped);
            } else {
                pillLabel.setText(str(R.string.alpha_overlay_acting_in, target, progress));
            }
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
            configureCancelPill(str(R.string.alpha_overlay_stop), R.drawable.ic_alpha_lucide_square, true);
            pillCancelButton.setContentDescription(str(R.string.alpha_overlay_cancel_control));
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (voiceBarMode) {
            if (voiceListening) {
                startBreathingRingAnimator();
            } else {
                stopBreathingRingAnimator();
            }
            if (pillContentRow != null) pillContentRow.setVisibility(View.VISIBLE);
            pillLabel.setShimmerActive(false, false);
            pillLabel.setText(voicePhaseLabel());
            pillLabel.setTextColor(activePalette.ink());
            pillLabel.setVisibility(View.VISIBLE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setPreferredBarCount(18);
                if (voiceListening) {
                    pillWaveform.setBarColor(activePalette.accent());
                    pillWaveform.setPhase(AlphaDockWaveformView.Phase.LISTENING);
                } else if (voicePaused) {
                    pillWaveform.setBarColor(activePalette.voicePaused());
                    pillWaveform.setPhase(AlphaDockWaveformView.Phase.PAUSED);
                } else {
                    pillWaveform.setBarColor(activePalette.isDark() ? activePalette.accent() : activePalette.voiceSpeaking());
                    pillWaveform.setPhase(AlphaDockWaveformView.Phase.SPEAKING);
                }
                pillWaveform.setVisibility(View.VISIBLE);
            }
            if (pillKeyboardButton != null) pillKeyboardButton.setVisibility(View.GONE);
            if (pillMuteButton != null) {
                boolean muted = chatClient.isSpeakerMuted();
                pillMuteButton.setImageResource(muted ? R.drawable.ic_alpha_lucide_volume_x : R.drawable.ic_alpha_lucide_volume_2);
                pillMuteButton.setContentDescription(str(muted ? R.string.alpha_overlay_unmute_speaker : R.string.alpha_overlay_mute_speaker));
                pillMuteButton.setImageTintList(ColorStateList.valueOf(
                    muted ? activePalette.secondary() : activePalette.ink()));
                pillMuteButton.setVisibility(View.VISIBLE);
            }
            if (pillPauseButton != null) {
                configureVoiceMic(pillPauseButton);
                pillPauseButton.setVisibility(View.VISIBLE);
            }
            pillMicButton.setVisibility(View.GONE);
            configureCancelPill("", R.drawable.ic_alpha_lucide_square, false);
            pillCancelButton.setContentDescription(str(R.string.alpha_overlay_stop_voice_conversation));
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (voiceTranscribing || turnInFlight) {
            stopBreathingRingAnimator();
            if (pillContentRow != null) pillContentRow.setVisibility(View.VISIBLE);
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
            pillCancelButton.setContentDescription(str(R.string.alpha_overlay_stop));
            pillCancelButton.setVisibility(View.VISIBLE);
        } else if (cameraBubble) {
            stopBreathingRingAnimator();
            if (pillContentRow != null) pillContentRow.setVisibility(View.GONE);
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
            if (pillContentRow != null) pillContentRow.setVisibility(View.GONE);
            pillLabel.setShimmerActive(false, false);
            pillLabel.setVisibility(View.GONE);
            pillActiveDot.setVisibility(View.GONE);
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
                pillWaveform.setVisibility(View.GONE);
            }
            if (pillKeyboardButton != null) {
                pillKeyboardButton.setVisibility(View.VISIBLE);
            }
            if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
            if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.VISIBLE);
            pillCancelButton.setVisibility(View.GONE);
        } else {
            stopBreathingRingAnimator();
            if (pillContentRow != null) pillContentRow.setVisibility(View.VISIBLE);
            pillLabel.setText(R.string.alpha_overlay_ask_alpha);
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
        animateDockWidthAndCenterCrossfade(targetWidthPx, centerKind, activePlacement.wideBar(), voiceBarMode, animateInPlace);
    }

    private Drawable buildStowedPillBackground() {
        GradientDrawable capsule = roundedRect(Color.WHITE, STOWED_PILL_BORDER, dp(1), dp(STOWED_PILL_HEIGHT_DP));
        LayerDrawable stowedBg = new LayerDrawable(new Drawable[] { capsule });
        stowedBg.setLayerSize(0, dp(STOWED_PILL_WIDTH_DP), dp(STOWED_PILL_HEIGHT_DP));
        stowedBg.setLayerGravity(0, Gravity.CENTER);
        return stowedBg;
    }

    private static int blendArgb(int from, int to, float fraction) {
        float t = Math.max(0f, Math.min(1f, fraction));
        int a = Math.round(Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * t);
        int r = Math.round(Color.red(from) + (Color.red(to) - Color.red(from)) * t);
        int g = Math.round(Color.green(from) + (Color.green(to) - Color.green(from)) * t);
        int b = Math.round(Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t);
        return Color.argb(a, r, g, b);
    }

    /** Draws Ask Alpha stowed: one small white capsule centered at fixed size inside its touch target. */
    private void applyStowedPillAppearance(
        boolean animateInPlace,
        AlphaDockLayoutPolicy.ResolvedPlacement previousPlacement
    ) {
        stopBreathingRingAnimator();
        int prevHeightPx = previousPlacement != null && !previousPlacement.wideBar()
            && previousPlacement.placement() != AlphaDockLayoutPolicy.DockPlacement.STOWED_PILL
            ? dp(54)
            : dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP);
        Drawable stowedBg = buildStowedPillBackground();
        pendingMorphStartHeightPx = prevHeightPx;
        pendingMorphStartVisualHeightPx = prevHeightPx;
        pendingMorphTargetHeightPx = dp(STOWED_PILL_TOUCH_HEIGHT_DP);
        pendingMorphTargetBorderColor = STOWED_PILL_BORDER;
        pendingMorphTargetBorderStrokePx = dp(1);
        pendingMorphFinalBackground = stowedBg;
        pillContainer.setBackground(stowedBg);
        pillContainer.setMinimumWidth(0);
        pillContainer.setMinimumHeight(dp(STOWED_PILL_TOUCH_HEIGHT_DP));
        pillContainer.setPadding(0, 0, 0, 0);
        pillContainer.setAlpha(1f);
        pillContainer.setScaleX(1f);
        pillContainer.setContentDescription(str(R.string.alpha_overlay_show_ask_alpha));
        pillContainer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if (pillRingFrame != null && pillRingFrame.getLayoutParams() instanceof FrameLayout.LayoutParams ringLp
            && ringLp.gravity != activePlacement.gravity()) {
            ringLp.gravity = activePlacement.gravity();
            pillRingFrame.setLayoutParams(ringLp);
        }
        if (pillMarkBadge != null) pillMarkBadge.setVisibility(View.GONE);
        if (pillCenterSlot != null) pillCenterSlot.setVisibility(View.GONE);
        if (pillLabel != null) pillLabel.setShimmerActive(false, false);
        if (pillWaveform != null) pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
        if (pillMuteButton != null) pillMuteButton.setVisibility(View.GONE);
        if (pillPauseButton != null) pillPauseButton.setVisibility(View.GONE);
        pillMicButton.setVisibility(View.GONE);
        pillCancelButton.setVisibility(View.GONE);
        animateDockWidthAndCenterCrossfade(dp(STOWED_PILL_TOUCH_WIDTH_DP), STOWED_CENTER_KIND, false, false, animateInPlace);
    }

    private int computeTargetPillWidthPx(boolean cameraBubble, boolean wideBar) {
        if (cameraBubble) {
            return dp(CAMERA_BUBBLE_WIDTH_DP);
        }
        if (wideBar) {
            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
            return Math.max(dp(WIDE_DOCK_MIN_WIDTH_DP), Math.min(dp(WIDE_DOCK_MAX_WIDTH_DP), dm.widthPixels - dp(32)));
        }
        return dp(TUCKED_PILL_WIDTH_DP);
    }

    private void applyPillWidthPx(int widthPx) {
        if (pillContainer == null) return;
        ViewGroup.LayoutParams lp = pillContainer.getLayoutParams();
        if (lp != null && lp.width != widthPx) {
            lp.width = widthPx;
            pillContainer.setLayoutParams(lp);
        }
    }

    private void cancelPillWidthAnimator() {
        if (pillWidthAnimator != null) {
            pillWidthAnimator.cancel();
            pillWidthAnimator = null;
        }
        if (rootView != null && rootView.getMinimumWidth() != 0) {
            rootView.setMinimumWidth(0);
        }
    }

    private void animateInnerCenterCrossfade(View enteringView) {
        if (enteringView == null || enteringView.getVisibility() != View.VISIBLE) return;
        enteringView.animate().cancel();
        enteringView.animate().setListener(null);
        long dur = AlphaOverlayMotion.resolveDuration(appContext, VOICE_CROSSFADE_DURATION_MS);
        if (dur <= 0L || !pillContainer.isLaidOut()) {
            enteringView.setAlpha(1f);
            return;
        }
        enteringView.setAlpha(0f);
        enteringView.animate()
            .alpha(1f)
            .setDuration(dur)
            .setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator())
            .setListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    enteringView.animate().setListener(null);
                    enteringView.setAlpha(1f);
                }

                @Override public void onAnimationCancel(Animator animation) {
                    enteringView.animate().setListener(null);
                    enteringView.setAlpha(1f);
                }
            })
            .start();
    }

    private void setDockRingInset(int inset) {
        var frame = pillRingFrame;
        if (frame != null && frame.getPaddingTop() != inset) {
            frame.setPadding(frame.getPaddingLeft(), inset, frame.getPaddingRight(), inset);
        }
    }

    private void animateDockWidthAndCenterCrossfade(
        int targetWidthPx,
        int nextCenterKind,
        boolean nextWideBar,
        boolean nextVoiceBar,
        boolean allowMotion
    ) {
        if (pillContainer == null) return;
        boolean initialized = pillMotionInitialized;
        int prevCenterKind = lastPillCenterKind;
        int prevTargetWidthPx = lastPillTargetWidthPx;
        pillMotionInitialized = true;
        lastRenderedWideBar = nextWideBar;
        lastRenderedVoiceBar = nextVoiceBar;
        lastPillCenterKind = nextCenterKind;
        lastPillTargetWidthPx = targetWidthPx;
        pillContainer.animate().cancel();
        pillContainer.setAlpha(1f);
        pillContainer.setScaleX(1f);

        int currentWidthPx = pillContainer.getLayoutParams() != null && pillContainer.getLayoutParams().width > 0
            ? pillContainer.getLayoutParams().width
            : (pillContainer.getWidth() > 0 ? pillContainer.getWidth() : prevTargetWidthPx);
        boolean widthChanged = allowMotion && initialized && currentWidthPx > 0 && Math.abs(currentWidthPx - targetWidthPx) > 2;
        boolean centerChanged = allowMotion && initialized && prevCenterKind != nextCenterKind;

        boolean stowingToPill = prevCenterKind != STOWED_CENTER_KIND && nextCenterKind == STOWED_CENTER_KIND;
        boolean expandingFromStowed = prevCenterKind == STOWED_CENTER_KIND && nextCenterKind != STOWED_CENTER_KIND;
        float startTransY = pendingMorphStartTranslationY;
        pendingMorphStartTranslationY = 0f;
        long morphDur = allowMotion ? AlphaOverlayMotion.resolveDuration(appContext, PILL_MORPH_DURATION_MS) : 0L;
        int ring = dp(AlphaIpcContract.DOCK_RING_DP);
        int targetInset = nextCenterKind == STOWED_CENTER_KIND ? 0 : ring;
        if (!widthChanged || morphDur <= 0L || !pillContainer.isLaidOut() || mode == Mode.SHEET) {
            setDockRingInset(targetInset);
            applyPillWidthPx(targetWidthPx);
            if (pillRingFrame != null && Math.abs(pillRingFrame.getTranslationY()) > 0.1f) {
                pillRingFrame.setTranslationY(0f);
            }
            restoreDockChromeAlpha();
        } else {
            int startInset = prevCenterKind == STOWED_CENTER_KIND ? 0 : ring;
            applyPillWidthPx(currentWidthPx);
            final boolean capsuleMorph = stowingToPill || expandingFromStowed;
            final int startContainerH = pendingMorphStartHeightPx > 0 ? pendingMorphStartHeightPx : dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP);
            final int endContainerH = pendingMorphTargetHeightPx > 0 ? pendingMorphTargetHeightPx : dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP);
            final int startVisW = stowingToPill ? currentWidthPx : dp(STOWED_PILL_WIDTH_DP);
            final int endVisW = stowingToPill ? dp(STOWED_PILL_WIDTH_DP) : targetWidthPx;
            final int startVisH = stowingToPill
                ? (pendingMorphStartVisualHeightPx > 0 ? pendingMorphStartVisualHeightPx : dp(AlphaIpcContract.DOCK_BAR_HEIGHT_DP))
                : dp(STOWED_PILL_HEIGHT_DP);
            final int endVisH = stowingToPill ? dp(STOWED_PILL_HEIGHT_DP) : endContainerH;
            final int startFill = stowingToPill ? activePalette.surface() : Color.WHITE;
            final int endFill = stowingToPill ? Color.WHITE : activePalette.surface();
            final int startStroke = stowingToPill ? activePalette.border() : STOWED_PILL_BORDER;
            final int endStroke = stowingToPill ? STOWED_PILL_BORDER : pendingMorphTargetBorderColor;
            final int strokeWidthPx = pendingMorphTargetBorderStrokePx > 0 ? pendingMorphTargetBorderStrokePx : dp(1);
            final Drawable finalBg = pendingMorphFinalBackground;
            final GradientDrawable morphCapsule;
            final LayerDrawable morphLayer;
            if (capsuleMorph) {
                morphCapsule = roundedRect(startFill, startStroke, strokeWidthPx, Math.max(1, startVisH / 2));
                morphLayer = new LayerDrawable(new Drawable[] { morphCapsule });
                morphLayer.setLayerSize(0, startVisW, startVisH);
                morphLayer.setLayerGravity(0, Gravity.CENTER);
                pillContainer.setBackground(morphLayer);
                pillContainer.setMinimumHeight(startContainerH);
            } else {
                morphCapsule = null;
                morphLayer = null;
            }
            if (expandingFromStowed) {
                applyDockChromeAlpha(0f);
            } else {
                restoreDockChromeAlpha();
            }
            ValueAnimator animator = ValueAnimator.ofInt(currentWidthPx, targetWidthPx);
            animator.setDuration(morphDur);
            animator.setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator());
            animator.addUpdateListener(anim -> {
                if (pillContainer != null) {
                    int animW = (Integer) anim.getAnimatedValue();
                    float f = anim.getAnimatedFraction();
                    applyPillWidthPx(animW);
                    pillContainer.setAlpha(1f);
                    if (capsuleMorph && morphCapsule != null && morphLayer != null) {
                        int visW = Math.max(dp(STOWED_PILL_WIDTH_DP), Math.min(animW, Math.round(startVisW + (endVisW - startVisW) * f)));
                        int visH = Math.max(dp(STOWED_PILL_HEIGHT_DP), Math.round(startVisH + (endVisH - startVisH) * f));
                        int touchH = Math.max(dp(STOWED_PILL_TOUCH_HEIGHT_DP), Math.round(startContainerH + (endContainerH - startContainerH) * f));
                        setDockRingInset(Math.round(startInset + (targetInset - startInset) * f));
                        morphCapsule.setColor(blendArgb(startFill, endFill, f));
                        morphCapsule.setStroke(strokeWidthPx, blendArgb(startStroke, endStroke, f));
                        morphCapsule.setCornerRadius(visH * 0.5f);
                        morphLayer.setLayerSize(0, visW, visH);
                        morphLayer.invalidateSelf();
                        if (pillContainer.getMinimumHeight() != touchH) {
                            pillContainer.setMinimumHeight(touchH);
                        }
                    }
                    if (pillRingFrame != null && Math.abs(startTransY) > 0.1f) {
                        pillRingFrame.setTranslationY(startTransY * (1f - f));
                    }
                    if (expandingFromStowed) {
                        float reveal = Math.max(0f, Math.min(1f, (f - 0.30f) / 0.55f));
                        applyDockChromeAlpha(reveal);
                    }
                }
            });
            animator.addListener(new AnimatorListenerAdapter() {
                private boolean cancelled;

                private void finishMorph() {
                    setDockRingInset(targetInset);
                    if (pillContainer != null && capsuleMorph) {
                        if (finalBg != null) {
                            pillContainer.setBackground(finalBg);
                        }
                        pillContainer.setMinimumHeight(endContainerH);
                    }
                    if (pillRingFrame != null && Math.abs(startTransY) > 0.1f) {
                        pillRingFrame.setTranslationY(0f);
                    }
                    restoreDockChromeAlpha();
                }

                @Override public void onAnimationCancel(Animator animation) {
                    cancelled = true;
                    finishMorph();
                    if (pillWidthAnimator == animator) {
                        pillWidthAnimator = null;
                    }
                }

                @Override public void onAnimationEnd(Animator animation) {
                    if (pillWidthAnimator == animator) {
                        pillWidthAnimator = null;
                    }
                    if (!cancelled && pillContainer != null) {
                        applyPillWidthPx(targetWidthPx);
                        pillContainer.setAlpha(1f);
                    }
                    finishMorph();
                }
            });
            pillWidthAnimator = animator;
            animator.start();
        }

        if (centerChanged && !expandingFromStowed && mode != Mode.SHEET) {
            View entering = nextCenterKind == 4 ? pillKeyboardButton : pillContentRow;
            animateInnerCenterCrossfade(entering);
        } else if (!expandingFromStowed) {
            if (pillContentRow != null) {
                pillContentRow.animate().cancel();
                pillContentRow.setAlpha(1f);
            }
            if (pillKeyboardButton != null) {
                pillKeyboardButton.animate().cancel();
                pillKeyboardButton.setAlpha(1f);
            }
        }
    }

    private void applyDockChromeAlpha(float alpha) {
        if (pillMarkBadge != null) pillMarkBadge.setAlpha(alpha);
        if (pillContentRow != null) pillContentRow.setAlpha(alpha);
        if (pillKeyboardButton != null) pillKeyboardButton.setAlpha(alpha);
        if (pillMicButton != null) pillMicButton.setAlpha(alpha);
    }

    private void restoreDockChromeAlpha() {
        applyDockChromeAlpha(1f);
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
    }

    private void updatePrivacyBadge() {
        updateAttachScreenshotTileState();
        if (screenPreviewChipRow != null) {
            screenPreviewChipRow.setVisibility(View.GONE);
        }
        if (sheetPrivacyBadge == null) return;
        boolean showPrivate = coreAssistVisit == null && capturedScreen != null && capturedScreen.protectedScreen;
        sheetPrivacyBadge.setVisibility(showPrivate ? View.VISIBLE : View.GONE);
        if (showPrivate) {
            sheetPrivacyBadge.setTextColor(activePalette.secondary());
            sheetPrivacyBadge.setBackground(roundedRect(activePalette.subtle(), activePalette.border(), dp(1), dp(14)));
        }
    }

    private boolean isAssistantForeground() {
        return assistantForegroundHidden
            || isFullScreenAssistantSurface(AlphaContextRegistryService.currentForegroundRegisteredPackage());
    }

    private boolean isAssistantSurfaceActive() {
        return AlphaContextRegistryService.assistantOwnsRestingDock() || isAssistantForeground();
    }

    private void reconcileAssistantSheet() {
        if (mode != Mode.SHEET) return;
        if (sheetOverAssistant) sheetOverAssistant = isAssistantSurfaceActive();
        else if (isAssistantForeground()) collapseSheet();
    }

    private boolean shouldDetachDock(Mode candidate) {
        return shouldHideAmbientPillForSurface(
            isOverlayWindowReady() && !keyguardHidden,
            isSensitiveHidden(),
            isAssistantSurfaceActive() && messageEntries.isEmpty() && !composerBusy(),
            controlActive,
            isVoiceSessionActive(),
            candidate
        );
    }

    private boolean isWindowHiddenPassThrough() {
        return keyguardHidden
            || isSensitiveHidden()
            || isSystemOverlayHidden()
            || (mode == Mode.PILL && !controlActive && !isVoiceSessionActive()
                && (isAssistantSurfaceActive() || (activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    && AlphaContextRegistryService.splitSheetOwnsRestingDock())))
            || cameraHidesDock()
            || (externalImeVisible && mode != Mode.SHEET)
            || dodging
            || pickerHidden || screenConsentHidden;
    }

    void applyVisibilityState() {
        applyVisibilityState(sheetWantsKeyboard);
    }

    private void applyVisibilityState(boolean showKeyboard) {
        keyguardHidden = isDeviceLocked();
        if (keyguardHidden || isSensitiveHidden()) {
            dismissStandaloneReviewCards();
        }
        if (rootView == null) return;
        if (keyguardHidden || isSensitiveHidden()) clearLeasePrompt();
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
        if (shouldDetachDock(mode) && mode != Mode.SHEET && !pendingTransientSurface && pendingExpand == null) {
            detachWindow();
            return;
        }
        boolean hidden = isWindowHiddenPassThrough() || externalScreenReveal != null;
        int targetVisibility = hidden ? View.INVISIBLE : View.VISIBLE;
        if (hidden) {
            cancelDockTouch();
            stopBreathingRingAnimator();
            if (pillLabel != null) {
                pillLabel.setShimmerActive(false, false);
            }
            if (pillWaveform != null) {
                pillWaveform.setPhase(AlphaDockWaveformView.Phase.IDLE);
            }
        }
        boolean wasDockHidden = rootView.getVisibility() != View.VISIBLE;
        if (mode == Mode.SHEET && sheetWindowRoot != null) {
            updateWindowParamsForCurrentMode(showKeyboard);
            if (sheetWindowRoot.getVisibility() != targetVisibility) {
                sheetWindowRoot.setVisibility(targetVisibility);
            }
            updateReplyChoices();
            if (hidden && rootView != null && rootView.getVisibility() != View.INVISIBLE) {
                rootView.setVisibility(View.INVISIBLE);
            }
            return;
        }
        if (!hidden && wasDockHidden && mode != Mode.SHEET) {
            cancelPendingPlacementSettle();
            cancelDockAnchorTransition();
            updatePillAppearance(false);
        }
        updateWindowParamsForCurrentMode(showKeyboard);
        if (rootView != null && rootView.getVisibility() != targetVisibility) {
            rootView.setVisibility(targetVisibility);
        }
        updateReplyChoices();
        if (!hidden && wasDockHidden && mode != Mode.SHEET && voiceListening && !controlActive) {
            startBreathingRingAnimator();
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
        if (pillChatActions != null) pillChatActions.setImageTintList(ColorStateList.valueOf(palette.ink()));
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
            applyScrimBackdropAlpha(currentScrimAlphaFraction);
        }
        if (sheetFooterContainer != null) {
            sheetFooterContainer.setBackgroundColor(palette.sheetSurface());
        }
        if (sheetCard != null) {
            AlphaOverlaySheetPhysics.SheetBounds bounds = computeSheetBounds();
            syncSheetFullContainerLayout(bounds);
            DisplayMetrics dm = appContext.getResources().getDisplayMetrics();
            float density = dm.density > 0f ? dm.density : 1f;
            float offsetY = Math.max(0f, Math.min((float) bounds.fullPx(), sheetCard.getTranslationY()));
            applySheetGpuOffset(offsetY, bounds, density, computeSheetFloorPx(), false);
        }
        if (sheetGrabberBar != null) {
            sheetGrabberBar.setBackground(roundedRect(palette.border(), palette.border(), 0, dp(2)));
        }
        if (sheetHeaderMarkBadge != null) {
            sheetHeaderMarkBadge.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(17)));
        }
        if (sheetHistoryButton != null) {
            sheetHistoryButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (sheetExpandButton != null) {
            sheetExpandButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (sheetCollapseButton != null) {
            sheetCollapseButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (attachMediaSheet != null) {
            attachMediaSheet.setBackground(roundedRect(palette.surface(), palette.border(), dp(1), dp(20)));
        }
        if (sheetSearchBar != null) {
            sheetSearchBar.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(16)));
        }
        if (sheetSearchInput != null) {
            sheetSearchInput.setHintTextColor(palette.secondary());
            sheetSearchInput.setTextColor(palette.ink());
        }
        if (sheetSearchCount != null) {
            sheetSearchCount.setTextColor(palette.secondary());
        }
        if (sheetSearchPrevButton != null) {
            sheetSearchPrevButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (sheetSearchNextButton != null) {
            sheetSearchNextButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (sheetSearchCloseButton != null) {
            sheetSearchCloseButton.setImageTintList(ColorStateList.valueOf(palette.secondary()));
        }
        if (quoteEditBar != null) {
            quoteEditBar.setBackground(roundedRect(palette.subtle(), palette.border(), dp(1), dp(14)));
        }
        if (quoteEditAccent != null) {
            quoteEditAccent.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(2)));
        }
        if (quoteEditLabel != null) {
            quoteEditLabel.setTextColor(palette.secondary());
        }
        if (quoteEditDismiss != null) {
            quoteEditDismiss.setImageTintList(ColorStateList.valueOf(palette.secondary()));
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
        if (attachButton != null) {
            attachButton.setImageTintList(ColorStateList.valueOf(palette.ink()));
        }
        if (inputField != null) {
            inputField.setHintTextColor(palette.secondary());
            inputField.setTextColor(palette.ink());
        }
        if (sheetVoiceStopButton != null) {
            sheetVoiceStopButton.setImageTintList(ColorStateList.valueOf(palette.onAlphaBlue()));
            sheetVoiceStopButton.setBackground(roundedRect(palette.alphaBlue(), palette.alphaBlue(), 0, dp(21)));
        }
        updateComposerActionButton();
        updateSheetComposerMode();
        updatePillAppearance();
        updatePrivacyBadge();
    }

    private OverlayPalette readCurrentPalette() {
        String rawThemeId = queryActiveThemeModeId();
        int uiMode = appContext.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        boolean systemNight = uiMode == Configuration.UI_MODE_NIGHT_YES;
        return resolvePalette(rawThemeId, systemNight);
    }

    private void refreshSeeScreenPreference() {
        applySeeScreenPreference(querySeeScreenEnabled());
    }

    private void applySeeScreenPreference(boolean next) {
        if (next == seeScreenEnabled) return;
        seeScreenEnabled = next;
        if (isAttachMediaSheetOpen()) hideScreenOptions();
        if (!seeScreenEnabled) {
            screenConsent = new Object();
            chatClient.retireScreenSpeech();
            AlphaControlRuntimeBridge.withdrawScreenContent();
            if (screenConsentHidden) AlphaScreenContextActivity.cancel();
            stopFollowingScreen();
            AlphaAccessibilityService.clearAssistWebUri();
            if (capturedScreen != null) capturedScreen = capturedScreen.withoutContent();
            if (coreAssistVisit != null) {
                coreAssistVisit.cancelCameraRetarget();
                coreAssistVisit.retireUnderlyingScreen();
            }
            finishCoreScreenReview();
            clearLeasePrompt();
        }
        updatePrivacyBadge();
    }

    static boolean parseSeeScreenEnabled(String rawValue, boolean fallback) {
        if (rawValue == null) return fallback;
        String clean = rawValue.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return fallback;
        if ("0".equals(clean) || "false".equals(clean) || "off".equals(clean) || "no".equals(clean)) {
            return false;
        }
        if ("1".equals(clean) || "true".equals(clean) || "on".equals(clean) || "yes".equals(clean)) {
            return true;
        }
        return fallback;
    }

    private boolean isUserSetupIncomplete() {
        try {
            return Settings.Secure.getInt(
                appContext.getContentResolver(),
                SETTING_USER_SETUP_COMPLETE,
                1
            ) == 0;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static boolean queryOobeIncomplete(Context context) {
        if (context == null || !AlphaIpcContract.hasCoreSignature(context, NATIVE_SETTINGS_PACKAGE)) {
            return false;
        }
        try (Cursor cursor = context.getContentResolver().query(
            OOBE_STATUS_URI,
            new String[] { COLUMN_OOBE_COMPLETED, COLUMN_OOBE_CONFIGURED },
            null,
            null,
            null
        )) {
            if (cursor == null || !cursor.moveToFirst()) return false;
            int completedCol = cursor.getColumnIndex(COLUMN_OOBE_COMPLETED);
            int configuredCol = cursor.getColumnIndex(COLUMN_OOBE_CONFIGURED);
            boolean completed = completedCol >= 0 && !cursor.isNull(completedCol) && cursor.getInt(completedCol) != 0;
            boolean configured = configuredCol >= 0 && !cursor.isNull(configuredCol) && cursor.getInt(configuredCol) != 0;
            return !completed && !configured;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean isCurrentSurfaceOnboarding(String packageName, String activityName) {
        if (isUserSetupIncomplete()) return true;
        if (isOnboardingOrSetupSurface(packageName, activityName)) return true;
        String pkg = packageName == null ? "" : packageName.trim().toLowerCase(Locale.ROOT);
        String act = activityName == null ? "" : activityName.trim().toLowerCase(Locale.ROOT);
        if (!foregroundConfirmed) return queryOobeIncomplete(appContext);
        if (pkg.isEmpty() || (NATIVE_SETTINGS_PACKAGE.equals(pkg) && !act.endsWith("alphasettingshubactivity"))) {
            return isOnboardingOrSetupSurface(packageName, activityName, false, queryOobeIncomplete(appContext));
        }
        return false;
    }

    private boolean querySeeScreenEnabled() {
        try {
            var provider = appContext.getPackageManager().resolveContentProvider(ACTIVE_THEME_URI.getAuthority(), 0);
            if (provider == null || !NATIVE_SETTINGS_PACKAGE.equals(provider.packageName)
                || !AlphaIpcContract.hasCoreSignature(appContext, NATIVE_SETTINGS_PACKAGE)) return false;
            try (Cursor cursor = appContext.getContentResolver().query(
                ACTIVE_THEME_URI, new String[] { COLUMN_SEE_SCREEN_ENABLED }, null, null, null
            )) {
                if (cursor == null || !cursor.moveToFirst()) return false;
                int col = cursor.getColumnIndex(COLUMN_SEE_SCREEN_ENABLED);
                if (col < 0 || cursor.isNull(col)) return false;
                if (cursor.getType(col) == Cursor.FIELD_TYPE_INTEGER) return cursor.getLong(col) == 1L;
                return parseSeeScreenEnabled(cursor.getString(col), false);
            }
        } catch (RuntimeException unavailable) {
            return false;
        }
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
        if (!textObserverRegistered) {
            try {
                appContext.getContentResolver().registerContentObserver(
                    AlphaIpcContract.preferenceKeyUri(AlphaIpcContract.KEY_TEXT_SCALE), false, textObserver);
                textObserverRegistered = true;
            } catch (RuntimeException unavailable) {
            }
        }
        updateTextSize();
        if (themeObserverRegistered) return;
        if (!AlphaIpcContract.hasCoreSignature(appContext, NATIVE_SETTINGS_PACKAGE)) return;
        try {
            appContext.getContentResolver().registerContentObserver(ACTIVE_THEME_URI, false, themeObserver);
            themeObserverRegistered = true;
            appContext.getContentResolver().registerContentObserver(OOBE_STATUS_URI, false, setupObserver);
        } catch (RuntimeException ignored) {
        }
    }

    private void scheduleKeyguardPoll() {
        if (keyguardPollTask != null) return;
        keyguardPollTask = () -> {
            keyguardPollTask = null;
            if (!isDeviceLocked()) restoreAwakeSurface();
            else if (rootView != null) applyVisibilityState();
        };
        mainHandler.postDelayed(keyguardPollTask, KEYGUARD_POLL_MS);
    }

    private Insets readDisplayBars(WindowManager wm) {
        Insets fallback = Insets.of(0, dp(FALLBACK_STATUS_BAR_HEIGHT_DP), 0, dp(AlphaIpcContract.DOCK_NAV_MIN_DP));
        if (wm == null || Build.VERSION.SDK_INT < 30) return fallback;
        try {
            WindowInsets insets = wm.getCurrentWindowMetrics().getWindowInsets();
            int bars = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
            return Insets.max(fallback, Insets.toCompatInsets(insets.getInsetsIgnoringVisibility(bars)));
        } catch (RuntimeException unavailable) {
            return fallback;
        }
    }

    private WindowManager.LayoutParams createPillLayoutParams(int windowType) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            windowType,
            DOCK_WINDOW_FLAGS,
            PixelFormat.TRANSLUCENT
        );
        applyPlacementToLayoutParams(params, activePlacement);
        params.windowAnimations = 0;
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
        clearPendingKeyboardFocus();
        sheetWantsKeyboard = false;
        screenFocusYield = permit;
        updateWindowParamsForCurrentMode(false);
        return () -> {
            if (screenFocusYield != permit) return;
            screenFocusYield = null;
            if (mode == Mode.SHEET && rootView == window) updateWindowParamsForCurrentMode(false);
        };
    }

    static Region sheetTouches(int width, int height, Region slider) {
        Region touches = new Region(0, 0, width, height);
        touches.op(slider, Region.Op.DIFFERENCE);
        return touches;
    }

    private void syncVolumeRegion() {
        if (Build.VERSION.SDK_INT < 33 || sheetWindowRoot == null) return;
        var host = sheetWindowRoot;
        var rail = activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            && externalScreenReveal == null && !isWindowHiddenPassThrough() ? volumeRail : null;
        if (rail == null && sheetTouchRegion == null) return;
        var surface = host.getRootSurfaceControl();
        int width = host.getWidth();
        int height = host.getHeight();
        if (surface == null || width <= 0 || height <= 0) return;
        int[] origin = new int[2];
        host.getLocationOnScreen(origin);
        Region slider = rail == null ? null : rail.localRegion(origin[0], origin[1], width, height);
        Region next = slider == null || slider.isEmpty() ? null : sheetTouches(width, height, slider);
        if (java.util.Objects.equals(next, sheetTouchRegion)) return;
        surface.setTouchableRegion(next);
        sheetTouchRegion = next;
        int left = next != null && rail.left() ? slider.getBounds().right : 0;
        int right = next != null && !rail.left() ? width - slider.getBounds().left : 0;
        host.setPadding(left, 0, right, 0);
    }

    private boolean configureSheetWindow(boolean showKeyboard, boolean revealingExternal, boolean hidden) {
        int size = revealingExternal ? 1 : ViewGroup.LayoutParams.MATCH_PARENT;
        var rail = !hidden && activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY ? volumeRail : null;
        boolean narrow = rail != null && Build.VERSION.SDK_INT < 33;
        int width = narrow ? rail.availableWidth() : size;
        int gravity = revealingExternal ? Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL : !narrow ? Gravity.FILL
            : Gravity.FILL_VERTICAL | (rail.left() ? Gravity.RIGHT : Gravity.LEFT);
        int flags = revealingExternal ? 0 : WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | (rail == null ? WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH : WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        if (screenFocusYield != null || hidden) flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        if (hidden) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        int softInputMode = revealingExternal ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                | (screenFocusYield != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    : showKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        if (sheetLayoutParams == null) {
            sheetLayoutParams = new WindowManager.LayoutParams(width, size, activeWindowType, flags, PixelFormat.TRANSLUCENT);
            if (Build.VERSION.SDK_INT >= 30) sheetLayoutParams.setFitInsetsTypes(0);
            sheetLayoutParams.setTitle("AskAlphaOverlaySheet");
        } else if (!retrySheetLayout && sheetLayoutParams.width == width && sheetLayoutParams.height == size
            && sheetLayoutParams.gravity == gravity && sheetLayoutParams.x == 0 && sheetLayoutParams.y == 0
            && sheetLayoutParams.flags == flags && sheetLayoutParams.softInputMode == softInputMode
            && sheetLayoutParams.windowAnimations == 0) {
            return false;
        }
        sheetLayoutParams.width = width;
        sheetLayoutParams.height = size;
        sheetLayoutParams.gravity = gravity;
        sheetLayoutParams.x = 0;
        sheetLayoutParams.y = 0;
        sheetLayoutParams.flags = flags;
        sheetLayoutParams.softInputMode = softInputMode;
        sheetLayoutParams.windowAnimations = 0;
        return true;
    }

    private void cancelPendingWindowHandover() {
        windowHandoverGeneration++;
        sheetDetachPending = false;
        dockHideBehindSheetPending = false;
        if (pendingWindowHandoverFallback != null) {
            mainHandler.removeCallbacks(pendingWindowHandoverFallback);
            pendingWindowHandoverFallback = null;
        }
        if (pendingWindowHandoverTarget != null && pendingWindowHandoverPreDraw != null) {
            ViewTreeObserver vto = pendingWindowHandoverTarget.getViewTreeObserver();
            if (vto != null && vto.isAlive()) {
                vto.removeOnPreDrawListener(pendingWindowHandoverPreDraw);
            }
        }
        pendingWindowHandoverTarget = null;
        pendingWindowHandoverPreDraw = null;
    }

    private void scheduleAfterFirstDraw(View target, long generation, Runnable action) {
        if (target == null) {
            action.run();
            return;
        }
        final boolean[] executed = { false };
        Runnable executeOnce = () -> {
            if (executed[0] || generation != windowHandoverGeneration) return;
            executed[0] = true;
            if (pendingWindowHandoverFallback != null) {
                mainHandler.removeCallbacks(pendingWindowHandoverFallback);
                pendingWindowHandoverFallback = null;
            }
            if (pendingWindowHandoverTarget != null && pendingWindowHandoverPreDraw != null) {
                ViewTreeObserver vto = pendingWindowHandoverTarget.getViewTreeObserver();
                if (vto != null && vto.isAlive()) {
                    vto.removeOnPreDrawListener(pendingWindowHandoverPreDraw);
                }
            }
            pendingWindowHandoverTarget = null;
            pendingWindowHandoverPreDraw = null;
            action.run();
        };
        pendingWindowHandoverFallback = executeOnce;
        mainHandler.postDelayed(executeOnce, WINDOW_HANDOVER_FALLBACK_MS);
        ViewTreeObserver vto = target.getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            ViewTreeObserver.OnPreDrawListener preDraw = new ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    ViewTreeObserver currentVto = target.getViewTreeObserver();
                    if (currentVto != null && currentVto.isAlive()) {
                        currentVto.removeOnPreDrawListener(this);
                    }
                    if (pendingWindowHandoverPreDraw == this) {
                        pendingWindowHandoverPreDraw = null;
                        pendingWindowHandoverTarget = null;
                    }
                    if (generation == windowHandoverGeneration) {
                        target.postOnAnimation(executeOnce);
                    }
                    return true;
                }
            };
            pendingWindowHandoverTarget = target;
            pendingWindowHandoverPreDraw = preDraw;
            vto.addOnPreDrawListener(preDraw);
        }
    }

    private void hideDockWindowBehindSheet() {
        dockHideBehindSheetPending = false;
        if (mode != Mode.SHEET || rootView == null || layoutParams == null || activeWindowManager == null) {
            return;
        }
        rootView.setVisibility(View.INVISIBLE);
        int hiddenFlags = layoutParams.flags
            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        if (layoutParams.flags != hiddenFlags) {
            layoutParams.flags = hiddenFlags;
            try {
                activeWindowManager.updateViewLayout(rootView, layoutParams);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void detachSheetWindowNow() {
        sheetDetachPending = false;
        if (activeWindowManager != null && sheetWindowRoot != null && sheetWindowAttached) {
            try {
                activeWindowManager.removeViewImmediate(sheetWindowRoot);
            } catch (RuntimeException ignored) {
            }
        }
        sheetWindowAttached = false;
        sheetTouchRegion = null;
        if (sheetWindowRoot != null) sheetWindowRoot.setPadding(0, 0, 0, 0);
        if (rootView != null && mode != Mode.SHEET && rootView.isAttachedToWindow()) {
            ViewCompat.requestApplyInsets(rootView);
        }
        notifyBackCollapseSettledIfReady();
    }

    private int computeTargetWindowY(AlphaDockLayoutPolicy.ResolvedPlacement placement) {
        AlphaDockLayoutPolicy.ResolvedPlacement effective = placement != null ? placement : resolveCurrentPlacement();
        int gravity = effective.gravity();
        return (gravity & Gravity.TOP) == Gravity.TOP
            ? statusTopInsetPx + dp(effective.yMarginDp())
            : navBottomInsetPx + dp(effective.yMarginDp());
    }

    private void animateDockWindowYIfNeeded(int targetY, long durationMs) {
        if (activeWindowManager == null || rootView == null || layoutParams == null || mode == Mode.SHEET) {
            return;
        }
        cancelDockYAnimator();
        int startY = layoutParams.y;
        boolean hiddenPassThrough = isWindowHiddenPassThrough() || externalScreenReveal != null;
        if (startY == targetY || durationMs <= 0L || !rootView.isLaidOut()
            || rootView.getVisibility() != View.VISIBLE || hiddenPassThrough) {
            updateWindowParamsForCurrentMode(false);
            return;
        }
        updateWindowParamsForCurrentModeInternal(false, true);
        ValueAnimator animator = ValueAnimator.ofInt(startY, targetY);
        animator.setDuration(durationMs);
        animator.setInterpolator(AlphaOverlayMotion.dynamicIslandInterpolator());
        animator.addUpdateListener(anim -> {
            if (activeWindowManager == null || rootView == null || layoutParams == null || mode == Mode.SHEET) {
                return;
            }
            int nextY = (Integer) anim.getAnimatedValue();
            if (layoutParams.y != nextY) {
                layoutParams.y = nextY;
                try {
                    activeWindowManager.updateViewLayout(rootView, layoutParams);
                } catch (RuntimeException ignored) {
                }
            }
        });
        animator.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override public void onAnimationCancel(Animator animation) {
                cancelled = true;
                if (dockYAnimator == animator) {
                    dockYAnimator = null;
                }
            }

            @Override public void onAnimationEnd(Animator animation) {
                if (dockYAnimator == animator) {
                    dockYAnimator = null;
                }
                if (!cancelled && activeWindowManager != null && rootView != null && layoutParams != null && mode != Mode.SHEET) {
                    if (layoutParams.y != targetY) {
                        layoutParams.y = targetY;
                        try {
                            activeWindowManager.updateViewLayout(rootView, layoutParams);
                        } catch (RuntimeException ignored) {
                        }
                    }
                }
            }
        });
        dockYAnimator = animator;
        animator.start();
    }

    private void updateWindowParamsForCurrentMode() {
        updateWindowParamsForCurrentMode(sheetWantsKeyboard);
    }

    private void updateWindowParamsForCurrentMode(boolean showKeyboard) {
        updateWindowParamsForCurrentModeInternal(showKeyboard, false);
    }

    private void updateWindowParamsForCurrentModeInternal(boolean showKeyboard, boolean preserveCurrentDockY) {
        if (activeWindowManager == null || rootView == null || layoutParams == null) return;
        boolean revealingExternal = externalScreenReveal != null;
        boolean hiddenPassThrough = isWindowHiddenPassThrough() || revealingExternal;
        syncTalkScreenHold(hiddenPassThrough);
        if (sheetWindowRoot != null) {
            if (mode == Mode.SHEET) {
                if (sheetDetachPending) {
                    cancelPendingWindowHandover();
                }
                boolean changed = configureSheetWindow(showKeyboard, revealingExternal, hiddenPassThrough);
                sheetWindowRoot.setVisibility(hiddenPassThrough ? View.INVISIBLE : View.VISIBLE);
                try {
                    if (!sheetWindowAttached) {
                        activeWindowManager.addView(sheetWindowRoot, sheetLayoutParams);
                        sheetWindowAttached = true;
                        syncTalkScreenHold(hiddenPassThrough);
                        cancelPendingWindowHandover();
                        long gen = windowHandoverGeneration;
                        if (hiddenPassThrough) {
                            hideDockWindowBehindSheet();
                        } else if (sheetRising) {
                            revealDockBehindDismissingSheet();
                        } else {
                            dockHideBehindSheetPending = true;
                            scheduleAfterFirstDraw(sheetWindowRoot, gen, this::hideDockWindowBehindSheet);
                        }
                    } else {
                        if (changed) activeWindowManager.updateViewLayout(sheetWindowRoot, sheetLayoutParams);
                        if (rootView.getVisibility() == View.VISIBLE && !dockHideBehindSheetPending) {
                            if (hiddenPassThrough) {
                                hideDockWindowBehindSheet();
                            } else if (sheetRising) {
                                revealDockBehindDismissingSheet();
                            } else {
                                cancelPendingWindowHandover();
                                long gen = windowHandoverGeneration;
                                dockHideBehindSheetPending = true;
                                scheduleAfterFirstDraw(sheetWindowRoot, gen, this::hideDockWindowBehindSheet);
                            }
                        }
                    }
                    syncVolumeRegion();
                    retrySheetLayout = false;
                } catch (RuntimeException failed) {
                    retrySheetLayout = true;
                    Log.w(TAG, "Failed to update sheet overlay window: " + failed.getMessage());
                }
                return;
            }

            if (activePlacement == null) {
                activePlacement = resolveCurrentPlacement();
            }
            boolean held = deferDockPlacement();
            int gravity = held ? layoutParams.gravity : activePlacement.gravity();
            int x = held ? layoutParams.x : dp(activePlacement.xMarginDp());
            int y = preserveCurrentDockY || held ? layoutParams.y : computeTargetWindowY(activePlacement);
            int dockFlags = DOCK_WINDOW_FLAGS | (hiddenPassThrough ? WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE : 0);
            boolean dockChanged = layoutParams.width != ViewGroup.LayoutParams.WRAP_CONTENT
                || layoutParams.height != ViewGroup.LayoutParams.WRAP_CONTENT
                || layoutParams.gravity != gravity
                || layoutParams.x != x
                || layoutParams.y != y
                || layoutParams.flags != dockFlags
                || layoutParams.softInputMode != WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
            if (dockChanged) {
                layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                layoutParams.gravity = gravity;
                layoutParams.x = x;
                layoutParams.y = y;
                layoutParams.flags = dockFlags;
                layoutParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
                layoutParams.windowAnimations = 0;
                if (Build.VERSION.SDK_INT >= 30) {
                    layoutParams.setFitInsetsTypes(0);
                }
                try {
                    activeWindowManager.updateViewLayout(rootView, layoutParams);
                } catch (RuntimeException failed) {
                    Log.w(TAG, "Failed to update dock overlay window layout: " + failed.getMessage());
                }
            }
            if (dockHideBehindSheetPending) {
                cancelPendingWindowHandover();
            }
            if (!hiddenPassThrough && rootView.getVisibility() != View.VISIBLE) {
                rootView.setVisibility(View.VISIBLE);
            }
            if (sheetWindowAttached) {
                if (hiddenPassThrough) {
                    cancelPendingWindowHandover();
                    detachSheetWindowNow();
                } else if (!sheetDetachPending) {
                    if (sheetLayoutParams != null) {
                        sheetLayoutParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                        try {
                            activeWindowManager.updateViewLayout(sheetWindowRoot, sheetLayoutParams);
                        } catch (RuntimeException ignored) {
                            retrySheetLayout = true;
                        }
                    }
                    cancelPendingWindowHandover();
                    long gen = windowHandoverGeneration;
                    sheetDetachPending = true;
                    scheduleAfterFirstDraw(rootView, gen, this::detachSheetWindowNow);
                }
            }
            return;
        }

        int width;
        int height;
        int gravity;
        int x;
        int y;
        int flags;
        int softInputMode;
        if (revealingExternal) {
            width = 1;
            height = 1;
            gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            x = 0;
            y = 0;
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        } else {
            width = mode == Mode.SHEET ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT;
            height = mode == Mode.SHEET ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT;
            gravity = mode == Mode.SHEET ? Gravity.FILL : activePlacement.gravity();
            x = mode == Mode.SHEET ? 0 : dp(activePlacement.xMarginDp());
            y = mode == Mode.SHEET ? 0 : ((gravity & Gravity.TOP) == Gravity.TOP
                ? statusTopInsetPx + dp(activePlacement.yMarginDp())
                : navBottomInsetPx + dp(activePlacement.yMarginDp()));
            flags = mode == Mode.SHEET
                ? (WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                    | (screenFocusYield != null ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : 0))
                : DOCK_WINDOW_FLAGS;
            if (hiddenPassThrough) {
                flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            }
            softInputMode = mode == Mode.SHEET
                ? (WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | (screenFocusYield != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                        : showKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED))
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
        }
        if (deferDockPlacement()) {
            gravity = layoutParams.gravity;
            x = layoutParams.x;
            y = layoutParams.y;
        }
        layoutParams.width = width;
        layoutParams.height = height;
        layoutParams.gravity = gravity;
        layoutParams.x = x;
        layoutParams.y = y;
        layoutParams.flags = flags;
        layoutParams.softInputMode = softInputMode;
        try {
            activeWindowManager.updateViewLayout(rootView, layoutParams);
        } catch (RuntimeException failed) {
            Log.w(TAG, "Failed to update overlay window layout: " + failed.getMessage());
        }
    }

    private void registerBackCallback() {
        View host = activeSheetHostView();
        if (Build.VERSION.SDK_INT < 33 || host == null) return;
        if (backInvokedCallback != null && backCallbackHostView == host) return;
        unregisterBackCallback();
        OnBackInvokedDispatcher dispatcher = host.findOnBackInvokedDispatcher();
        if (dispatcher == null) return;
        OnBackInvokedCallback callback = this::handleSheetBackAction;
        backInvokedCallback = callback;
        backCallbackHostView = host;
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
    }

    private void unregisterBackCallback() {
        if (Build.VERSION.SDK_INT < 33 || backInvokedCallback == null) return;
        OnBackInvokedCallback callback = backInvokedCallback;
        View host = backCallbackHostView != null ? backCallbackHostView : activeSheetHostView();
        backInvokedCallback = null;
        backCallbackHostView = null;
        if (host != null) {
            OnBackInvokedDispatcher dispatcher = host.findOnBackInvokedDispatcher();
            if (dispatcher != null) {
                dispatcher.unregisterOnBackInvokedCallback(callback);
            }
        }
    }

    private void hideSoftKeyboard() {
        clearPendingKeyboardFocus();
        sheetWantsKeyboard = false;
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
        filter.addAction(Intent.ACTION_USER_UNLOCKED);
        try {
            AlphaApplication.registerWithUserPresent(appContext, screenReceiver, filter);
            screenReceiverRegistered = true;
        } catch (RuntimeException ignored) {
        }
    }

    private boolean isDeviceLocked() {
        return !AlphaIpcContract.isInteractiveAndUnlocked(appContext);
    }

    private String str(int resId) {
        return appContext.getString(resId);
    }

    private String str(int resId, Object... args) {
        return appContext.getString(resId, args);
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
