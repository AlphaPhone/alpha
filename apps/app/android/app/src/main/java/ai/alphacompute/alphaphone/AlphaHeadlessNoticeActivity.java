package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.plugins.notifications.MailNoticePoster;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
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

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            if (state == null) {
                routeNoticeIntent(getIntent());
            }
        } finally {
            finish();
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        try {
            routeNoticeIntent(intent);
        } finally {
            finish();
        }
    }

    private void routeNoticeIntent(Intent incoming) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || incoming == null) {
            return;
        }
        var owner = AlphaAgentService.servingSession(this);
        if (!current(this, owner)) return;
        AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(this);
        InboxNoticeDelivery inbox = InboxNoticeDelivery.get(this);
        MailNoticePoster.Tap gmailTap = inbox.peekTap(incoming);
        if (gmailTap != null) {
            String key = inbox.offerNativeTap(gmailTap, owner);
            if (key != null) {
                AlphaCorePluginDispatch.launchSiblingApp(this, policy, "inbox", "alpha://inbox/notice/" + key, null, owner);
            }
            return;
        }

        Uri verifiedLink = AlphaAgentNoticesPlugin.openedVerifiedLink(this, incoming);
        NativeNoticeTarget target = resolveNativeTarget(verifiedLink);
        if (target != null) {
            AlphaCorePluginDispatch.launchSiblingApp(this, policy, target.view(), target.alphaUri(), null, owner);
        }
    }

    static boolean current(Context context, AlphaAgentService.Session expected) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return expected != null && power != null && power.isInteractive() && AlphaAssistActivity.unlocked(context)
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
