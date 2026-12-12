package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.eliza.plugins.notifications.MailNoticePoster;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.content.ContextCompat;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Private Headless Core trampoline activity for Gmail and Resident Agent notifications.
 * Verifies the notification tap and routes directly to the signed pure-native Alpha APK
 * instead of mounting the legacy WebView {@link MainActivity}.
 */
public final class AlphaHeadlessNoticeActivity extends Activity {
    public record NativeNoticeTarget(String view, String alphaUri) {}

    static final long MAX_WAIT_MS = 15_000L;
    enum Decision { WAIT, OPEN, EXPIRED, DISCARD }

    static final class Opening {
        private final AlphaAgentCredentials.Owner owner;
        private final long started;
        private boolean retired;

        Opening(AlphaAgentCredentials.Owner owner, long started) {
            this.owner = owner;
            this.started = started;
        }

        Decision check(AlphaAgentCredentials.Owner current, AlphaAgentService.Session session, boolean unlocked, long now) {
            if (retired) return Decision.DISCARD;
            retired = true;
            if (!unlocked || owner == null || owner.device() || !owner.equals(current) || now < started) {
                return Decision.DISCARD;
            }
            if (now - started >= MAX_WAIT_MS) return Decision.EXPIRED;
            if (session != null) {
                return session.epoch() > 0 && owner.scope().equals(session.ownerScope()) ? Decision.OPEN : Decision.DISCARD;
            }
            retired = false;
            return Decision.WAIT;
        }

        void cancel() { retired = true; }
    }

    private record Pending(Opening opening, NativeNoticeTarget target, MailNoticePoster.Tap mail) {}
    private final Handler main = new Handler(Looper.getMainLooper());
    private Pending pending;
    private AutoCloseable readiness;
    private final BroadcastReceiver lock = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { dismiss(); }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_BACKGROUND);
        ContextCompat.registerReceiver(this, lock, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
        if (state == null) accept(getIntent());
        else dismiss();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        retire();
        accept(intent);
    }

    private void accept(Intent incoming) {
        setIntent(new Intent());
        if (!BuildConfig.ALPHA_CORE_HEADLESS || incoming == null || !foregroundUnlocked()) {
            dismiss();
            return;
        }
        var owner = AlphaAgentCredentials.owner(this);
        if (owner == null || owner.device()) {
            dismiss();
            return;
        }
        var mail = InboxNoticeDelivery.get(this).peekTap(incoming);
        NativeNoticeTarget target = mail == null
            ? resolveNativeTarget(AlphaAgentNoticesPlugin.openedVerifiedLink(this, incoming)) : null;
        if ((mail == null && target == null) || (mail != null && (mail.key == null || !mail.key.matches("[a-f0-9]{64}")))) {
            dismiss();
            return;
        }
        pending = new Pending(new Opening(owner, SystemClock.elapsedRealtime()), target, mail);
    }

    @Override protected void onResume() {
        super.onResume();
        if (pending == null) finish();
        else tryOpen(pending);
    }

    private boolean foregroundUnlocked() {
        return !isFinishing() && !isDestroyed() && AlphaAssistActivity.unlocked(this);
    }

    private void tryOpen(Pending request) {
        if (pending != request) return;
        var session = AlphaAgentService.servingSession(this);
        Decision decision = request.opening().check(
            AlphaAgentCredentials.owner(this), session, foregroundUnlocked(), SystemClock.elapsedRealtime()
        );
        if (decision == Decision.WAIT) {
            if (readiness == null) {
                showWaiting();
                readiness = AlphaAgentService.onReady(() -> main.post(() -> tryOpen(request)));
                main.postDelayed(() -> {
                    if (pending == request) unavailable();
                }, MAX_WAIT_MS);
                try {
                    AlphaAgentService.ensureAgentStarted(this);
                } catch (IllegalStateException | SecurityException denied) {
                    unavailable();
                }
            }
            return;
        }
        retire();
        if (decision == Decision.EXPIRED) {
            unavailable();
            return;
        }
        try {
            if (decision != Decision.OPEN || !current(this, session)) return;
            NativeNoticeTarget target = request.target();
            if (request.mail() != null) {
                String key = InboxNoticeDelivery.get(this).offerNativeTap(request.mail(), session);
                if (key == null) return;
                target = new NativeNoticeTarget("inbox", "alpha://inbox/notice/" + key);
            }
            var policy = AlphaSuitePolicyLoader.load(this);
            if (current(this, session) && !AlphaCorePluginDispatch.launchSiblingApp(
                this, policy, target.view(), target.alphaUri(), null, session
            )) unavailable();
        } finally {
            finish();
        }
    }

    private void showWaiting() {
        var box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        var progress = new ProgressBar(this);
        progress.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        box.addView(progress, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        var status = new TextView(this);
        status.setText(R.string.alpha_notice_opening);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(status, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        var cancel = new Button(this);
        cancel.setText(android.R.string.cancel);
        cancel.setOnClickListener(v -> dismiss());
        box.addView(cancel, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        setContentView(box);
    }

    private void unavailable() {
        if (foregroundUnlocked()) Toast.makeText(this, R.string.alpha_notice_unavailable, Toast.LENGTH_LONG).show();
        dismiss();
    }

    private void dismiss() {
        retire();
        finish();
    }

    private void retire() {
        if (pending != null) pending.opening().cancel();
        pending = null;
        main.removeCallbacksAndMessages(null);
        if (readiness != null) {
            try { readiness.close(); } catch (Exception ignored) {}
            readiness = null;
        }
    }

    @Override protected void onPause() {
        retire();
        super.onPause();
    }

    @Override protected void onDestroy() {
        retire();
        unregisterReceiver(lock);
        super.onDestroy();
    }

    static boolean current(Context context, AlphaAgentService.Session expected) {
        return expected != null && AlphaAssistActivity.unlocked(context)
            && expected.equals(AlphaAgentService.servingSession(context));
    }

    /** Translates a verified notification URI into a signed native Alpha app target and {@code alpha://} URI. */
    public static NativeNoticeTarget resolveNativeTarget(Uri noticeUri) {
        if (noticeUri == null) return null;
        return resolveNativeTarget(noticeUri.toString());
    }

    /** Pure string overload translating a verified notification URI into a native Alpha app route. */
    public static NativeNoticeTarget resolveNativeTarget(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) return null;
        java.net.URI parsed;
        try {
            parsed = java.net.URI.create(rawUri.trim());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        String scheme = parsed.getScheme();
        if (!"alphaphone".equalsIgnoreCase(scheme) && !"alpha".equalsIgnoreCase(scheme)) {
            return null;
        }
        String host = parsed.getHost();
        if (host == null || host.isBlank()) return null;
        String normalizedHost = host.trim().toLowerCase(Locale.ROOT);
        List<String> segments = splitSegments(parsed.getPath());

        return switch (normalizedHost) {
            case "slack" -> resolveSlackTarget(segments);
            case "telegram" -> resolveTelegramTarget(segments);
            case "signal" -> resolveSignalTarget(segments);
            case "chat", "assistant" -> resolveAssistantTarget(parsed.getRawQuery());
            case "reminders" -> new NativeNoticeTarget("reminders", "alpha://reminders/");
            case "calendar" -> new NativeNoticeTarget("calendar", "alpha://calendar/");
            case "inbox", "mail", "gmail" -> new NativeNoticeTarget("inbox", "alpha://inbox/");
            default -> null;
        };
    }

    private static NativeNoticeTarget resolveSlackTarget(List<String> segments) {
        if (segments.size() >= 3 && "conversations".equalsIgnoreCase(segments.get(0))) {
            String channelId = safeSegment(segments.get(2));
            if (channelId != null) {
                String uri = "alpha://slack/channel/" + encodePathSegment(channelId);
                if (segments.size() >= 4) {
                    String threadTs = safeSegment(segments.get(3));
                    if (threadTs != null) {
                        uri += "?thread=" + encodeQueryValue(threadTs);
                    }
                }
                return new NativeNoticeTarget("slack", uri);
            }
        }
        if (segments.size() >= 2 && "channel".equalsIgnoreCase(segments.get(0))) {
            String channelId = safeSegment(segments.get(1));
            if (channelId != null) {
                return new NativeNoticeTarget("slack", "alpha://slack/channel/" + encodePathSegment(channelId));
            }
        }
        return new NativeNoticeTarget("slack", "alpha://slack/");
    }

    private static NativeNoticeTarget resolveTelegramTarget(List<String> segments) {
        if (segments.size() >= 2 && ("chats".equalsIgnoreCase(segments.get(0)) || "chat".equalsIgnoreCase(segments.get(0)))) {
            String chatId = safeSegment(segments.get(1));
            if (chatId != null) {
                return new NativeNoticeTarget("telegram", "alpha://telegram/chats/" + encodePathSegment(chatId));
            }
        }
        return new NativeNoticeTarget("telegram", "alpha://telegram/");
    }

    private static NativeNoticeTarget resolveSignalTarget(List<String> segments) {
        if (segments.size() >= 2 && ("chats".equalsIgnoreCase(segments.get(0)) || "chat".equalsIgnoreCase(segments.get(0)))) {
            String chatId = safeSegment(segments.get(1));
            if (chatId != null) {
                return new NativeNoticeTarget("signal", "alpha://signal/chats/" + encodePathSegment(chatId));
            }
        }
        return new NativeNoticeTarget("signal", "alpha://signal/");
    }

    private static NativeNoticeTarget resolveAssistantTarget(String rawQuery) {
        String conversationId = readQueryParam(rawQuery, "conversationId");
        if (conversationId != null && conversationId.matches("[0-9a-fA-F-]{8,64}")) {
            return new NativeNoticeTarget("assistant", "alpha://assistant/thread/" + encodePathSegment(conversationId));
        }
        return new NativeNoticeTarget("assistant", "alpha://assistant/");
    }

    private static List<String> splitSegments(String path) {
        if (path == null || path.isBlank()) return List.of();
        String[] parts = path.split("/");
        java.util.ArrayList<String> out = new java.util.ArrayList<>(parts.length);
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }

    private static String safeSegment(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 128) return null;
        if (raw.contains("..") || raw.indexOf('/') >= 0 || raw.indexOf('\\') >= 0) return null;
        return raw;
    }

    private static String readQueryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isBlank() || key == null) return null;
        String[] pairs = rawQuery.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String k = pair.substring(0, eq);
            if (key.equals(k)) {
                String value = pair.substring(eq + 1).trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20").replace("%3A", ":");
    }

    private static String encodeQueryValue(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
