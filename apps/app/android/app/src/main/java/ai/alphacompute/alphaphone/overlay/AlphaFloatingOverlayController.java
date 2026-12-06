package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaUiControlExecutor;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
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
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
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
    private static final int COLOR_SURFACE = 0xFFFFFFFF;
    private static final int COLOR_SUBTLE = 0xFFF3F4F6;
    private static final int COLOR_COBALT = 0xFF0000FF;
    private static final int COLOR_COBALT_TINT = 0xFFEEF2FF;
    private static final int COLOR_INK = 0xFF111111;
    private static final int COLOR_SECONDARY = 0xFF6B7280;
    private static final int COLOR_BORDER = 0xFFE5E7EB;
    private static final int COLOR_SCRIM = 0x4D000000;
    private static final int COLOR_DANGER = 0xFFDC2626;
    private static final int COLOR_DANGER_TINT = 0xFFFEF2F2;
    private static final int PILL_MARGIN_ABOVE_NAV_DP = 14;
    private static final int FALLBACK_NAV_BAR_HEIGHT_DP = 24;
    private static final long KEYGUARD_POLL_MS = 1_000L;
    private static final long PILL_ASSIST_WAIT_MS = 1_500L;

    private static final Set<String> PERMISSION_CONTROLLERS = Set.of(
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller"
    );
    private static final Set<String> ALWAYS_HIDE_PACKAGES = Set.of(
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

    static boolean isPermissionController(String packageName) {
        return packageName != null && PERMISSION_CONTROLLERS.contains(packageName);
    }

    /** Explicit mode of the floating Ask Alpha surface. */
    public enum Mode {
        HIDDEN,
        PILL,
        SHEET,
        LEASE_PROMPT,
        CONTROL_ACTIVE
    }

    record PillEntry(String token, boolean startVoice, long expires) {}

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
                    endAssist();
                    applyVisibilityState();
                });
            } else if (Intent.ACTION_USER_PRESENT.equals(action) || Intent.ACTION_SCREEN_ON.equals(action)) {
                keyguardHidden = isDeviceLocked();
                mainHandler.post(() -> applyVisibilityState());
            }
        }
    };

    private AlphaAccessibilityService accessibilityHost;
    private Context fallbackServiceHost;
    private WindowManager activeWindowManager;
    private int activeWindowType;
    private View rootView;
    private WindowManager.LayoutParams layoutParams;
    private OnBackInvokedCallback backInvokedCallback;

    private LinearLayout pillContainer;
    private TextView pillLabel;
    private View pillActiveDot;
    private ImageButton pillMicButton;
    private TextView pillCancelButton;

    private FrameLayout sheetScrim;
    private LinearLayout sheetCard;
    private TextView hideSheetControl;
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
    private AlphaOverlayChatClient.ScreenSnapshot capturedScreen;
    private volatile AlphaVoiceInteractionSession.CoreAssistVisit coreAssistVisit;
    private PillEntry pillEntry;
    private LinearLayout screenReviewRow;
    private Consumer<Boolean> pendingScreenReview;
    private Object screenFocusYield;
    private Mode mode = Mode.HIDDEN;
    private volatile boolean seeScreenEnabled = true;
    private boolean keyguardHidden;
    private boolean sensitiveHidden;
    private boolean dodging;
    private boolean turnInFlight;
    private int navBottomInsetPx;
    private int imeBottomInsetPx;
    private String pendingLeasePackage = "";
    private String controlAppLabel = "";
    private boolean controlActive;
    private int controlUsedOps;
    private int controlMaxOps;
    private boolean screenReceiverRegistered;
    private Runnable restoreDodgeTask;
    private Runnable keyguardPollTask;

    private AlphaFloatingOverlayController(Context context) {
        this.appContext = context.getApplicationContext();
        this.chatClient = new AlphaOverlayChatClient(this.appContext, this);
        this.keyguardHidden = isDeviceLocked();
        AlphaAccessibilityService.setOverlayLifecycleListener(this);
        AlphaUiControlExecutor.setOverlayBridge(this);
        registerScreenReceiver();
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
            ensureWindowAttached();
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
        expandFromAssist(initialQuery, startVoice, null);
    }

    private boolean pillVisible() {
        return mode == Mode.PILL && rootView != null && rootView.isShown() && !isDeviceLocked();
    }

    boolean hasPillEntry(String token) {
        return pillEntry != null && pillEntry.token().equals(token) && SystemClock.uptimeMillis() < pillEntry.expires()
            && pillVisible();
    }

    PillEntry takePillEntry(String token) {
        if (!hasPillEntry(token)) return null;
        PillEntry opening = pillEntry;
        pillEntry = null;
        return opening;
    }

    void cancelPillEntry() {
        pillEntry = null;
    }

    private void openPill(boolean startVoice) {
        if (Build.VERSION.SDK_INT < 33 || !pillVisible()) {
            expandFromAssist(null, startVoice, null);
            return;
        }
        PillEntry opening = new PillEntry(UUID.randomUUID().toString(), startVoice, SystemClock.uptimeMillis() + PILL_ASSIST_WAIT_MS);
        pillEntry = opening;
        if (AlphaVoiceInteractionService.showFloatingScreen(appContext, opening.token())) {
            mainHandler.postAtTime(() -> {
                if (pillEntry != opening) return;
                cancelPillEntry();
                if (pillVisible()) expandFromAssist(null, startVoice, null);
            }, opening.expires());
        } else {
            cancelPillEntry();
            expandFromAssist(null, startVoice, null);
        }
    }

    void expandFromAssist(String initialQuery, boolean startVoice, AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        mainHandler.post(() -> {
            if (visit != null && !visit.open()) return;
            endAssist();
            coreAssistVisit = visit;
            keyguardHidden = isDeviceLocked();
            if (!keyguardHidden) {
                sensitiveHidden = false;
            }
            ensureWindowAttached();
            if (rootView == null || keyguardHidden) {
                endAssist();
                return;
            }
            expandSheet(initialQuery, startVoice);
        });
    }

    void endAssist(AlphaVoiceInteractionSession.CoreAssistVisit visit) {
        if (coreAssistVisit != visit) return;
        coreAssistVisit = null;
        collapseSheet();
    }

    private void endAssist() {
        cancelPillEntry();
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

    private void collapseSheet() {
        if (mode != Mode.SHEET) return;
        finishScreenReview(false);
        hideSoftKeyboard();
        chatClient.onSheetCollapsed();
        setMode(controlActive ? Mode.CONTROL_ACTIVE : Mode.PILL);
    }

    @Override public void onAccessibilityConnected(AlphaAccessibilityService service) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || service == null) return;
        mainHandler.post(() -> {
            accessibilityHost = service;
            if (rootView == null) {
                ensureWindowAttached();
            }
        });
    }

    @Override public void onAccessibilityDisconnected() {
        mainHandler.post(() -> {
            accessibilityHost = null;
            if (activeWindowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                detachWindow();
                ensureWindowAttached();
            }
        });
    }

    @Override public void onForegroundWindowChanged(
        String packageName,
        String activityName,
        boolean protectedScreen,
        boolean blockedTarget
    ) {
        boolean shouldHide = protectedScreen
            || isPermissionController(packageName)
            || (packageName != null && ALWAYS_HIDE_PACKAGES.contains(packageName));
        mainHandler.post(() -> {
            keyguardHidden = isDeviceLocked();
            sensitiveHidden = shouldHide;
            if (shouldHide && mode == Mode.SHEET) {
                if (coreAssistVisit != null) collapseSheet();
                else {
                    hideSoftKeyboard();
                    chatClient.onSheetCollapsed();
                }
            }
            applyVisibilityState();
        });
    }

    @Override public void onControlStep(String packageName, String opType, boolean active) {
        String label = chatClient.resolveAppLabel(packageName);
        mainHandler.post(() -> {
            controlActive = active;
            if (active) {
                controlAppLabel = label.isEmpty() ? packageName : label;
                if (mode == Mode.SHEET) {
                    hideSoftKeyboard();
                    chatClient.onSheetCollapsed();
                }
                setMode(Mode.CONTROL_ACTIVE);
                updatePillAppearance();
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
            rootView.setVisibility(View.INVISIBLE);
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
            turnInFlight = false;
            if (finalText != null && !finalText.isEmpty()) {
                if (activeAssistantBubble == null) {
                    appendMessageBubble(false, finalText);
                } else {
                    activeAssistantBubble.setText(finalText);
                }
            } else if (activeAssistantBubble != null && messagesList != null) {
                messagesList.removeView(activeAssistantBubble);
            }
            activeAssistantBubble = null;
            if (sendButton != null) {
                sendButton.setEnabled(true);
                sendButton.setAlpha(1f);
            }
            scrollToLatestMessage();
        });
    }

    @Override public void onAssistantError(String message) {
        mainHandler.post(() -> {
            finishScreenReview(false);
            turnInFlight = false;
            if (activeAssistantBubble == null) {
                appendMessageBubble(false, message);
            } else {
                activeAssistantBubble.setText(message);
            }
            activeAssistantBubble = null;
            if (sendButton != null) {
                sendButton.setEnabled(true);
                sendButton.setAlpha(1f);
            }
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
            screenReviewRow = new LinearLayout(messagesList.getContext());
            screenReviewRow.setOrientation(LinearLayout.VERTICAL);
            TextView summary = new TextView(messagesList.getContext());
            summary.setText(detail.isBlank() ? title : title + "\n" + detail);
            summary.setTextColor(COLOR_INK);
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
            if (voiceStatusView != null) {
                voiceStatusView.setText(statusText == null ? "" : statusText);
                voiceStatusView.setVisibility(statusText == null || statusText.isEmpty() ? View.GONE : View.VISIBLE);
            }
            int tint = listening ? COLOR_DANGER : COLOR_COBALT;
            if (pillMicButton != null) pillMicButton.setImageTintList(ColorStateList.valueOf(tint));
            if (sheetMicButton != null) sheetMicButton.setImageTintList(ColorStateList.valueOf(tint));
        });
    }

    @Override public void onVoiceTranscript(String transcript) {
        mainHandler.post(() -> {
            if (transcript == null || transcript.isBlank()) return;
            if (mode != Mode.SHEET) {
                expandSheet(transcript, false);
            } else if (inputField != null) {
                inputField.setText(transcript);
                inputField.setSelection(transcript.length());
            }
            submitCurrentInput(true);
        });
    }

    @Override public void onLeaseRequested(String packageName, String appLabel) {
        mainHandler.post(() -> {
            pendingLeasePackage = packageName == null ? "" : packageName;
            if (leaseBar != null && leasePromptText != null && !pendingLeasePackage.isEmpty()) {
                String label = appLabel == null || appLabel.isBlank() ? pendingLeasePackage : appLabel;
                leasePromptText.setText("Allow Alpha in " + label + "?");
                leaseBar.setVisibility(View.VISIBLE);
                if (mode == Mode.PILL) {
                    setMode(Mode.LEASE_PROMPT);
                }
            }
        });
    }

    @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {
        mainHandler.post(() -> {
            controlActive = active;
            controlUsedOps = usedOps;
            controlMaxOps = maxOps;
            controlAppLabel = label == null || label.isBlank() ? (packageName == null ? "" : packageName) : label;
            if (active && mode != Mode.SHEET) {
                setMode(Mode.CONTROL_ACTIVE);
            } else if (!active && mode == Mode.CONTROL_ACTIVE) {
                setMode(Mode.PILL);
            }
            updatePillAppearance();
        });
    }

    private void ensureWindowAttached() {
        if (rootView != null) {
            applyVisibilityState();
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
        WindowManager wm = hostContext.getSystemService(WindowManager.class);
        if (wm == null) return;
        keyguardHidden = isDeviceLocked();
        navBottomInsetPx = measureNavBottomInset(wm);
        View built = buildRootHierarchy(hostContext);
        WindowManager.LayoutParams params = createPillLayoutParams(windowType);
        try {
            wm.addView(built, params);
            activeWindowManager = wm;
            activeWindowType = windowType;
            rootView = built;
            layoutParams = params;
            mode = controlActive ? Mode.CONTROL_ACTIVE : Mode.PILL;
            applyVisibilityState();
            Log.i(TAG, "Attached native Ask Alpha overlay (windowType=" + windowType + ", navBottomPx=" + navBottomInsetPx + ")");
        } catch (RuntimeException failed) {
            Log.w(TAG, "Failed to attach floating overlay (windowType=" + windowType + "): " + failed.getMessage());
        }
    }

    private void detachWindow() {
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
        pillMicButton = null;
        pillCancelButton = null;
        sheetScrim = null;
        sheetCard = null;
        hideSheetControl = null;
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
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            var nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            var ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            int measuredNav = Math.max(measureNavBottomInset(activeWindowManager), nav.bottom);
            boolean navChanged = measuredNav != navBottomInsetPx;
            navBottomInsetPx = measuredNav;
            imeBottomInsetPx = ime.bottom;
            if (sheetCard != null) {
                sheetCard.setPadding(
                    dp(16),
                    dp(12),
                    dp(16),
                    Math.max(navBottomInsetPx, imeBottomInsetPx) + dp(12)
                );
            }
            if (navChanged && mode != Mode.SHEET) {
                updateWindowParamsForCurrentMode();
            }
            applyVisibilityState();
            return insets;
        });

        pillContainer = buildPillView(hostContext);
        root.addView(pillContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
        ));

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
        pill.setContentDescription("Ask Alpha");
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setMinimumHeight(dp(48));
        pill.setPadding(dp(14), dp(8), dp(10), dp(8));
        pill.setElevation(dp(6));
        pill.setBackground(roundedRect(COLOR_SURFACE, COLOR_BORDER, dp(1), dp(28)));
        pill.setClickable(true);
        pill.setOnClickListener(view -> openPill(false));

        ImageView mark = new ImageView(hostContext);
        mark.setImageResource(R.drawable.app_icon);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(22), dp(22));
        markLp.setMarginEnd(dp(8));
        pill.addView(mark, markLp);

        View activeDot = new View(hostContext);
        activeDot.setBackground(roundedRect(COLOR_COBALT, COLOR_COBALT, 0, dp(4)));
        activeDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(6));
        pill.addView(activeDot, dotLp);
        pillActiveDot = activeDot;

        TextView label = new TextView(hostContext);
        label.setText("Ask Alpha");
        label.setTextColor(COLOR_INK);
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

        ImageButton mic = new ImageButton(hostContext);
        mic.setId(R.id.alpha_overlay_mic);
        mic.setContentDescription("Voice input");
        mic.setImageResource(R.drawable.alpha_widget_mic);
        mic.setImageTintList(ColorStateList.valueOf(COLOR_COBALT));
        mic.setBackground(roundedRect(COLOR_COBALT_TINT, COLOR_COBALT_TINT, 0, dp(16)));
        mic.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        mic.setPadding(dp(6), dp(6), dp(6), dp(6));
        mic.setOnClickListener(view -> openPill(true));
        pill.addView(mic, new LinearLayout.LayoutParams(dp(32), dp(32)));
        pillMicButton = mic;

        TextView cancel = new TextView(hostContext);
        cancel.setId(R.id.alpha_overlay_cancel_control);
        cancel.setContentDescription("Cancel control");
        cancel.setText("Cancel");
        cancel.setTextColor(COLOR_DANGER);
        cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cancel.setTypeface(Typeface.DEFAULT_BOLD);
        cancel.setPadding(dp(10), dp(6), dp(10), dp(6));
        cancel.setBackground(roundedRect(COLOR_DANGER_TINT, COLOR_DANGER, dp(1), dp(16)));
        cancel.setVisibility(View.GONE);
        cancel.setOnClickListener(view -> chatClient.cancelControl());
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cancelLp.setMarginStart(dp(8));
        pill.addView(cancel, cancelLp);
        pillCancelButton = cancel;
        return pill;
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
        card.setBackground(topRoundedRect(COLOR_SURFACE, COLOR_BORDER, dp(1), dp(24)));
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
        title.setTextColor(COLOR_INK);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(title, titleLp);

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
            if (!seeScreenEnabled) finishScreenReview(false);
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
        collapseBtn.setTextColor(COLOR_SECONDARY);
        collapseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        collapseBtn.setPadding(dp(10), dp(6), dp(6), dp(6));
        collapseBtn.setOnClickListener(view -> collapseSheet());
        header.addView(collapseBtn);
        hideSheetControl = collapseBtn;
        card.addView(header);

        LinearLayout lease = new LinearLayout(hostContext);
        lease.setOrientation(LinearLayout.HORIZONTAL);
        lease.setGravity(Gravity.CENTER_VERTICAL);
        lease.setPadding(dp(12), dp(8), dp(12), dp(8));
        lease.setBackground(roundedRect(COLOR_COBALT_TINT, COLOR_BORDER, dp(1), dp(14)));
        lease.setVisibility(View.GONE);
        TextView leaseText = new TextView(hostContext);
        leaseText.setTextColor(COLOR_INK);
        leaseText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lease.addView(leaseText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView denyBtn = new TextView(hostContext);
        denyBtn.setText("Deny");
        denyBtn.setTextColor(COLOR_SECONDARY);
        denyBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        denyBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        denyBtn.setOnClickListener(view -> {
            pendingLeasePackage = "";
            lease.setVisibility(View.GONE);
        });
        lease.addView(denyBtn);
        TextView allowBtn = new TextView(hostContext);
        allowBtn.setText("Allow");
        allowBtn.setTextColor(COLOR_SURFACE);
        allowBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        allowBtn.setTypeface(Typeface.DEFAULT_BOLD);
        allowBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        allowBtn.setBackground(roundedRect(COLOR_COBALT, COLOR_COBALT, 0, dp(12)));
        allowBtn.setOnClickListener(view -> {
            String pkg = pendingLeasePackage;
            pendingLeasePackage = "";
            lease.setVisibility(View.GONE);
            chatClient.approveControlLease(pkg);
            collapseToPill();
        });
        lease.addView(allowBtn);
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
        voiceStatus.setTextColor(COLOR_COBALT);
        voiceStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        voiceStatus.setPadding(dp(4), 0, dp(4), dp(6));
        voiceStatus.setVisibility(View.GONE);
        card.addView(voiceStatus);
        voiceStatusView = voiceStatus;

        LinearLayout composer = new LinearLayout(hostContext);
        composer.setOrientation(LinearLayout.HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(10), dp(6), dp(6), dp(6));
        composer.setBackground(roundedRect(COLOR_SUBTLE, COLOR_BORDER, dp(1), dp(24)));

        EditText input = new EditText(hostContext);
        input.setId(R.id.alpha_overlay_input);
        input.setContentDescription("Message Alpha");
        input.setHint("Message Alpha");
        input.setHintTextColor(COLOR_SECONDARY);
        input.setTextColor(COLOR_INK);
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
        composer.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inputField = input;

        ImageButton mic = new ImageButton(hostContext);
        mic.setContentDescription("Voice dictation");
        mic.setImageResource(R.drawable.alpha_widget_mic);
        mic.setImageTintList(ColorStateList.valueOf(COLOR_COBALT));
        mic.setBackgroundColor(Color.TRANSPARENT);
        mic.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        mic.setPadding(dp(6), dp(6), dp(6), dp(6));
        mic.setOnClickListener(view -> chatClient.toggleVoiceInput());
        composer.addView(mic, new LinearLayout.LayoutParams(dp(36), dp(36)));
        sheetMicButton = mic;

        TextView send = new TextView(hostContext);
        send.setId(R.id.alpha_overlay_send);
        send.setContentDescription("Send");
        send.setText("Send");
        send.setTextColor(COLOR_SURFACE);
        send.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        send.setTypeface(Typeface.DEFAULT_BOLD);
        send.setGravity(Gravity.CENTER);
        send.setPadding(dp(14), dp(8), dp(14), dp(8));
        send.setBackground(roundedRect(COLOR_COBALT, COLOR_COBALT, 0, dp(18)));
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

    private void expandSheet(String initialQuery, boolean startVoice) {
        if (rootView == null) return;
        capturedScreen = chatClient.captureUnderlyingScreen();
        setMode(Mode.SHEET);
        updateSeeScreenChip();
        chatClient.onSheetVisible();
        chatClient.refreshControlState();
        if (initialQuery != null && !initialQuery.isBlank() && inputField != null) {
            inputField.setText(initialQuery);
            inputField.setSelection(initialQuery.length());
        }
        if (startVoice) {
            chatClient.toggleVoiceInput();
        } else if (inputField != null) {
            inputField.requestFocus();
            showSoftKeyboard(inputField);
        }
    }

    private void submitCurrentInput(boolean speakReply) {
        if (inputField == null || turnInFlight) return;
        String text = inputField.getText() == null ? "" : inputField.getText().toString().trim();
        if (text.isEmpty()) return;
        if (handleLocalSheetRequest(text)) return;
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
        AlphaOverlayChatClient.NotesReader notes = visit == null ? null : reply ->
            mainHandler.post(() -> {
                if (coreAssistVisit != visit || mode != Mode.SHEET || !seeScreenEnabled || rootView == null || !rootView.isShown()) {
                    reply.accept(null);
                    return;
                }
                visit.describe(description -> reply.accept(description == null ? null
                    : new AlphaNativeScreen.Description(description.metadata(),
                        () -> seeScreenEnabled && description.current().getAsBoolean())));
            });
        AlphaOverlayChatClient.CoreScreenAccess core = visit == null ? null
            : new AlphaOverlayChatClient.CoreScreenAccess(() -> seeScreenEnabled && coreAssistVisit == visit,
                visit::hasAdmittedOwnedApp, visit::run,
                () -> yieldScreenFocus(visit));
        chatClient.sendPrompt(text, capturedScreen, seeScreenEnabled, speakReply, notes, core);
    }

    private boolean handleLocalSheetRequest(String request) {
        boolean hide = "Hide Ask Alpha".equalsIgnoreCase(request) || "Press Hide Ask Alpha".equalsIgnoreCase(request);
        boolean read = "What controls are on the Ask Alpha sheet?".equalsIgnoreCase(request)
            || "What controls are on the Ask Alpha sheet".equalsIgnoreCase(request);
        if (!hide && !read) return false;
        if (mode != Mode.SHEET || pendingScreenReview != null || screenFocusYield != null || keyguardHidden
            || sensitiveHidden || isDeviceLocked() || !shownOnSheet(inputField)) return true;
        if (hide) {
            if (shownOnSheet(hideSheetControl) && hideSheetControl.isEnabled()) {
                inputField.setText("");
                hideSheetControl.performClick();
            }
            return true;
        }
        var controls = new StringJoiner(", ", "The Ask Alpha sheet shows ", ".");
        if (shownOnSheet(seeScreenChip)) {
            controls.add("Screen hidden".contentEquals(seeScreenChip.getText()) ? "Screen hidden"
                : seeScreenEnabled ? "See screen (on)" : "See screen (off)");
        }
        if (shownOnSheet(hideSheetControl)) controls.add("Hide Ask Alpha");
        controls.add("Message Alpha");
        if (shownOnSheet(sheetMicButton)) controls.add("Voice dictation");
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
        bubble.setTextColor(user ? COLOR_SURFACE : COLOR_INK);
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        bubble.setBackground(roundedRect(
            user ? COLOR_COBALT : COLOR_SUBTLE,
            user ? COLOR_COBALT : COLOR_BORDER,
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
        if (mode == Mode.SHEET && next != Mode.SHEET) endAssist();
        mode = next;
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
        updateWindowParamsForCurrentMode();
        updatePillAppearance();
        applyVisibilityState();
    }

    private void updatePillAppearance() {
        if (pillLabel == null || pillActiveDot == null || pillCancelButton == null || pillMicButton == null) return;
        if (controlActive) {
            String target = controlAppLabel.isEmpty() ? "app" : controlAppLabel;
            String progress = controlMaxOps > 0 ? " (" + controlUsedOps + "/" + controlMaxOps + ")" : "";
            pillLabel.setText("Acting in " + target + progress);
            pillActiveDot.setVisibility(View.VISIBLE);
            pillCancelButton.setVisibility(View.VISIBLE);
            pillMicButton.setVisibility(View.GONE);
        } else {
            pillLabel.setText("Ask Alpha");
            pillActiveDot.setVisibility(View.GONE);
            pillCancelButton.setVisibility(View.GONE);
            pillMicButton.setVisibility(View.VISIBLE);
        }
    }

    private void updateSeeScreenChip() {
        if (seeScreenChip == null) return;
        if (coreAssistVisit == null && capturedScreen != null && !capturedScreen.canShare()) {
            seeScreenChip.setText("Screen hidden");
            seeScreenChip.setTextColor(COLOR_SECONDARY);
            seeScreenChip.setBackground(roundedRect(COLOR_SUBTLE, COLOR_BORDER, dp(1), dp(14)));
            return;
        }
        String label = capturedScreen != null && !capturedScreen.appLabel.isEmpty()
            ? "See " + capturedScreen.appLabel
            : "See screen";
        seeScreenChip.setText(seeScreenEnabled ? label : "Screen off");
        seeScreenChip.setTextColor(seeScreenEnabled ? COLOR_COBALT : COLOR_SECONDARY);
        seeScreenChip.setBackground(roundedRect(
            seeScreenEnabled ? COLOR_COBALT_TINT : COLOR_SUBTLE,
            seeScreenEnabled ? COLOR_COBALT : COLOR_BORDER,
            dp(1),
            dp(14)
        ));
    }

    private void applyVisibilityState() {
        if (rootView == null) return;
        keyguardHidden = isDeviceLocked();
        if (keyguardHidden) {
            endAssist();
            scheduleKeyguardPoll();
        } else if (keyguardPollTask != null) {
            mainHandler.removeCallbacks(keyguardPollTask);
            keyguardPollTask = null;
        }
        boolean hidden = keyguardHidden
            || (sensitiveHidden && mode != Mode.SHEET)
            || dodging
            || mode == Mode.HIDDEN;
        rootView.setVisibility(hidden ? View.GONE : View.VISIBLE);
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
        if (mode == Mode.SHEET) {
            layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
            layoutParams.height = ViewGroup.LayoutParams.MATCH_PARENT;
            layoutParams.gravity = Gravity.FILL;
            layoutParams.y = 0;
            layoutParams.flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
            if (screenFocusYield != null) layoutParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            layoutParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | (screenFocusYield != null ? WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    : showKeyboard ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE : WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
            if (Build.VERSION.SDK_INT >= 30) {
                layoutParams.setFitInsetsTypes(0);
            }
        } else {
            layoutParams.width = ViewGroup.LayoutParams.WRAP_CONTENT;
            layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            layoutParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            layoutParams.y = navBottomInsetPx + dp(PILL_MARGIN_ABOVE_NAV_DP);
            layoutParams.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
            layoutParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN;
            if (Build.VERSION.SDK_INT >= 30) {
                layoutParams.setFitInsetsTypes(0);
            }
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
