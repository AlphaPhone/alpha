package ai.alphacompute.notifications.aosp;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.UserManager;
import android.service.notification.Adjustment;
import android.service.notification.NotificationAssistantService;
import android.service.notification.NotificationStats;
import android.service.notification.StatusBarNotification;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Zero-GMS Android 17 NotificationAssistantService for Alpha OS.
 *
 * <p>Applies fail-closed in-process privacy redaction before any IPC or summarization,
 * classifies bundle types onto {@link Adjustment#KEY_TYPE}, and attaches bounded concise
 * single-line summaries onto {@link Adjustment#KEY_SUMMARIZATION} via signature-verified
 * Binder IPC to Alpha's resident hybrid inference router with deterministic offline fallback.
 */
public final class AlphaNotificationAssistantService extends NotificationAssistantService {
    /** Sole authorized resident Alpha host package for summary IPC. */
    public static final String ALPHA_PACKAGE = "ai.alphacompute.alphaphone";

    /** Binder action exposed by Alpha's resident notification summary bridge. */
    public static final String ACTION_NOTIFICATION_SUMMARY_BRIDGE =
            "ai.alphacompute.notifications.ACTION_NOTIFICATION_SUMMARY_BRIDGE";

    /** Binder transaction descriptor shared with Alpha's summary bridge. */
    public static final String SUMMARY_BRIDGE_DESCRIPTOR =
            "ai.alphacompute.notifications.IAlphaNotificationSummaryBridge";

    /** Binder transaction code for synchronous single-batch summary requests. */
    public static final int TRANSACTION_SUMMARIZE = IBinder.FIRST_CALL_TRANSACTION;

    /** Maximum length of an attached notification summary line. */
    public static final int MAX_SUMMARY_CHARS = 140;

    /** Maximum tracked notification threads retained in bounded memory. */
    public static final int MAX_TRACKED_THREADS = 64;

    /** Maximum recent messages retained per thread for conversation summarization. */
    public static final int MAX_MESSAGES_PER_THREAD = 6;

    /** Minimum text length before a single notification warrants summarization. */
    public static final int MIN_SUMMARIZE_CHARS = 48;

    /** Strict latency budget in milliseconds for async IPC summary requests. */
    public static final long IPC_TIMEOUT_MS = 1_200L;

    /** Strict upper bound on concurrent in-flight IPC summarization jobs. */
    public static final int MAX_PENDING_IPC_TASKS = 16;

    /** SHA-256 certificate digest of Alpha's canonical release signer. */
    static final byte[] ALPHA_SIGNER_SHA256 = new byte[] {
        (byte) 0xed, (byte) 0xbf, (byte) 0xca, (byte) 0xcb,
        (byte) 0x1d, (byte) 0xa6, (byte) 0x89, (byte) 0x00,
        (byte) 0x8b, (byte) 0xf4, (byte) 0xe7, (byte) 0xd6,
        (byte) 0x75, (byte) 0x17, (byte) 0x6c, (byte) 0x30,
        (byte) 0x2d, (byte) 0xec, (byte) 0xf8, (byte) 0x31,
        (byte) 0x61, (byte) 0xa8, (byte) 0x77, (byte) 0xeb,
        (byte) 0x8b, (byte) 0x1d, (byte) 0xe4, (byte) 0xff,
        (byte) 0xae, (byte) 0x04, (byte) 0x45, (byte) 0xed,
    };

    /**
     * SHA-256 certificate digest of the development signer permitted exclusively on
     * {@code userdebug}/{@code eng} builds ({@code Build.IS_DEBUGGABLE}).
     */
    static final String ALPHA_DEBUG_SIGNER_HEX =
            "227ddd0bf51116a69fb6f8f8ceb32ee2df9ed086471bceec4f9a26f48f31d5d5";

    private static final byte[] ALPHA_DEBUG_SIGNER_SHA256 =
            decodeHexDigest(ALPHA_DEBUG_SIGNER_HEX);

    /** Fail-closed privacy classification for incoming notifications. */
    public enum Sensitivity {
        CLEAR,
        OTP_CODE,
        CREDENTIAL,
        FINANCIAL,
        LOCKSCREEN_PRIVATE
    }

    /** Immutable summary payload attached to a notification adjustment. */
    public static final class SummaryAdjustmentPlan {
        public final int bundleType;
        public final String summary;
        public final String source;

        public SummaryAdjustmentPlan(int bundleType, String summary, String source) {
            this.bundleType = bundleType;
            this.summary = summary;
            this.source = source;
        }
    }

    private static final Set<String> CREDENTIAL_PACKAGE_TOKENS = Set.of(
            "1password", "onepassword", "bitwarden", "keepass", "proton.android.pass",
            "dashlane", "lastpass", "enpass", "nordpass", "roboform", "keychain",
            "authenticator", "authy", "duomobile", "yubico", "aegis", "2fas",
            "freeotp", "ente.auth", "permissioncontroller", "packageinstaller",
            "com.android.settings");

    private static final Set<String> FINANCIAL_PACKAGE_TOKENS = Set.of(
            "wallet", "bank", "chase", "wellsfargo", "bofa", "bankofamerica",
            "citibank", "citi.mobile", "amex", "americanexpress", "capitalone",
            "paypal", "venmo", "cashapp", "squareup.cash", "coinbase", "robinhood",
            "schwab", "fidelity", "vanguard", "stripe", "wise", "transferwise",
            "revolut", "monzo", "chime", "zelle", "metamask", "phantom",
            "ai.alphacompute.wallet");

    private static final Set<String> SOCIAL_PACKAGE_TOKENS = Set.of(
            "instagram", "twitter", "x.android", "tiktok", "reddit", "facebook.katana",
            "threads", "bsky", "bluesky", "mastodon", "linkedin", "snapchat", "pinterest");

    private static final Set<String> NEWS_PACKAGE_TOKENS = Set.of(
            "nytimes", "wsj", "washingtonpost", "bbc.news", "reuters", "apnews",
            "bloomberg", "theguardian", "economist", "substack", "feedly", "flipboard",
            "apple.news", "news");

    private static final Set<String> RECOMMENDATION_PACKAGE_TOKENS = Set.of(
            "youtube", "spotify", "netflix", "twitch", "hulu", "disneyplus",
            "max.android", "audible", "pocketcasts", "overcast", "medium");

    private static final Set<String> SKIPPED_CATEGORIES = Set.of(
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_ALARM,
            Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_SYSTEM);

    private static final Pattern OTP_DIGITS_PATTERN = Pattern.compile(
            "(?:^|[^0-9A-Za-z])(?:[A-Za-z]-)?\\d{4,8}(?:$|[^0-9A-Za-z])|"
                    + "(?:^|[^0-9])\\d{3}[-\\s]\\d{3}(?:$|[^0-9])");

    private static final Pattern OTP_CONTEXT_PATTERN = Pattern.compile(
            "(?i)\\b(otp|2fa|mfa|totp|one[-\\s]?time|passcode|verification\\s+code|"
                    + "security\\s+code|login\\s+code|sign[-\\s]?in\\s+code|auth(?:entication)?\\s+code|"
                    + "confirm(?:ation)?\\s+code|do\\s+not\\s+share\\s+this\\s+code|"
                    + "enter\\s+(?:this\\s+)?code|verify\\s+your\\s+(?:account|login|identity))\\b");

    private static final Pattern CREDENTIAL_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(password\\s+reset|reset\\s+your\\s+password|temporary\\s+password|"
                    + "recovery\\s+(?:code|phrase|key)|seed\\s+phrase|private\\s+key|passkey|"
                    + "magic\\s+link|approve\\s+(?:this\\s+)?sign[-\\s]?in|login\\s+request|"
                    + "two[-\\s]?factor|credential\\s+manager)\\b");

    private static final Pattern FINANCIAL_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(wire\\s+transfer|direct\\s+deposit|bank\\s+account|routing\\s+number|"
                    + "account\\s+balance|card\\s+ending\\s+in|credit\\s+card|debit\\s+card|"
                    + "cvv|pin\\s+number|ssn|social\\s+security|fraud\\s+alert|suspicious\\s+charge|"
                    + "payment\\s+(?:sent|received|declined|authorized)|withdrawal|ach\\s+transfer|"
                    + "transaction\\s+alert|charge\\s+of\\s+\\$?\\d)\\b");

    private static final Pattern PROMO_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(\\d{1,2}%\\s*off|promo\\s+code|coupon|flash\\s+sale|limited[-\\s]?time\\s+offer|"
                    + "free\\s+shipping|clearance|special\\s+offer|save\\s+\\$\\d|deal\\s+of\\s+the\\s+day|"
                    + "shop\\s+now|subscribe\\s+and\\s+save|exclusive\\s+discount)\\b");

    private static final Pattern NEWS_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(breaking\\s+news|developing\\s+story|top\\s+stories|morning\\s+briefing|"
                    + "evening\\s+briefing|headline|live\\s+updates|editorial|newsletter)\\b");

    private static final Pattern SOCIAL_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(liked\\s+your|commented\\s+on|replied\\s+to\\s+your\\s+post|"
                    + "started\\s+following|followed\\s+you|mentioned\\s+you|reposted|retweeted|"
                    + "tagged\\s+you|reacted\\s+to\\s+your)\\b");

    private static final Pattern RECOMMENDATION_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(recommended\\s+for\\s+you|trending\\s+now|new\\s+episode|watch\\s+now|"
                    + "listen\\s+now|just\\s+uploaded|picked\\s+for\\s+you|because\\s+you\\s+watched|"
                    + "top\\s+picks)\\b");

    private static final Pattern SLOP_PREFIX_PATTERN = Pattern.compile(
            "(?i)^(?:(?:ai\\s+)?summary|tl;?dr|here(?:'s|\\s+is)\\s+(?:a\\s+)?summary|"
                    + "sure,?\\s+here(?:'s|\\s+is)[^:]*|certainly[,!]?)\\s*[:\\-\\u2013\\u2014]?\\s*");

    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("[\\r\\n\\t\\s]+");

    private final ExecutorService workerPool = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "alpha-nas-worker");
        thread.setDaemon(true);
        return thread;
    });

    private final AtomicInteger pendingTasks = new AtomicInteger(0);
    private final Set<String> activeKeys = ConcurrentHashMap.newKeySet();
    private final Set<String> optedOutPackages = ConcurrentHashMap.newKeySet();

    private final Map<String, Deque<String>> threadHistory =
            Collections.synchronizedMap(new LinkedHashMap<String, Deque<String>>(MAX_TRACKED_THREADS, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Deque<String>> eldest) {
                    return size() > MAX_TRACKED_THREADS;
                }
            });

    private final AtomicReference<IBinder> bridgeBinderRef = new AtomicReference<>();
    private volatile boolean bridgeBound;
    private volatile CountDownLatch bridgeLatch = new CountDownLatch(1);

    private final ServiceConnection bridgeConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            bridgeBinderRef.set(service);
            bridgeLatch.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bridgeBinderRef.set(null);
        }

        @Override
        public void onBindingDied(ComponentName name) {
            bridgeBinderRef.set(null);
            bridgeBound = false;
            bridgeLatch.countDown();
        }

        @Override
        public void onNullBinding(ComponentName name) {
            bridgeBinderRef.set(null);
            bridgeBound = false;
            bridgeLatch.countDown();
        }
    };

    @Override
    public Adjustment onNotificationEnqueued(StatusBarNotification sbn) {
        return handleEnqueued(sbn, null);
    }

    @Override
    public Adjustment onNotificationEnqueued(
            StatusBarNotification sbn, NotificationChannel channel) {
        return handleEnqueued(sbn, channel);
    }

    @Override
    public Adjustment onNotificationEnqueued(
            StatusBarNotification sbn, NotificationChannel channel, RankingMap rankingMap) {
        return handleEnqueued(sbn, channel);
    }

    @Override
    public void onNotificationSnoozedUntilContext(
            StatusBarNotification sbn, String snoozeCriterionId) {
        if (sbn != null && sbn.getKey() != null) {
            activeKeys.remove(sbn.getKey());
        }
    }

    @Override
    public void onNotificationsSeen(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return;
        }
        synchronized (threadHistory) {
            for (String key : keys) {
                if (key != null) {
                    threadHistory.remove(key);
                }
            }
        }
    }

    @Override
    public void onNotificationRemoved(
            StatusBarNotification sbn,
            RankingMap rankingMap,
            NotificationStats stats,
            int reason) {
        if (sbn != null && sbn.getKey() != null) {
            activeKeys.remove(sbn.getKey());
            threadHistory.remove(sbn.getKey());
        }
    }

    @Override
    public void onDestroy() {
        unbindSummaryBridge();
        workerPool.shutdownNow();
        activeKeys.clear();
        threadHistory.clear();
        super.onDestroy();
    }

    private Adjustment handleEnqueued(StatusBarNotification sbn, NotificationChannel channel) {
        if (sbn == null || sbn.getNotification() == null) {
            return null;
        }
        final String pkg = sbn.getPackageName();
        final String key = sbn.getKey();
        if (pkg == null || pkg.isEmpty() || key == null || key.isEmpty()) {
            return null;
        }
        if (optedOutPackages.contains(pkg)) {
            return null;
        }
        final Notification notification = sbn.getNotification();
        if (shouldSkipNotification(notification)) {
            return null;
        }
        final String title = extractExtraText(notification.extras, Notification.EXTRA_TITLE);
        final String text = extractExtraText(notification.extras, Notification.EXTRA_TEXT);
        final String bigText = extractExtraText(notification.extras, Notification.EXTRA_BIG_TEXT);
        final String convTitle = extractExtraText(notification.extras, Notification.EXTRA_CONVERSATION_TITLE);
        final boolean deviceLocked = isDeviceLocked();
        final boolean userUnlocked = isUserUnlockedSafe();

        final Sensitivity sensitivity = classifySensitivity(
                pkg,
                title,
                text,
                bigText,
                notification.category,
                notification.visibility,
                deviceLocked,
                userUnlocked);
        if (sensitivity != Sensitivity.CLEAR) {
            return null;
        }

        final String primaryBody = !bigText.isEmpty() ? bigText : text;
        final String effectiveTitle = !convTitle.isEmpty() ? convTitle : title;
        final boolean isConversation = isConversationNotification(notification, channel, convTitle);
        final int bundleType = classifyBundleType(
                pkg, notification.category, effectiveTitle, primaryBody, isConversation);

        final String threadKey = buildThreadKey(pkg, key, sbn.getGroupKey());
        final List<String> threadMessages = recordThreadMessage(threadKey, effectiveTitle, primaryBody);
        activeKeys.add(key);

        final boolean needsSummary = threadMessages.size() >= 2
                || primaryBody.length() >= MIN_SUMMARIZE_CHARS;
        final String deterministicSummary = needsSummary
                ? buildDeterministicSummary(effectiveTitle, threadMessages, bundleType)
                : "";

        if (needsSummary && !isLowMemoryDevice()) {
            scheduleAsyncInference(
                    sbn,
                    pkg,
                    key,
                    effectiveTitle,
                    threadMessages,
                    bundleType,
                    isConversation);
        }

        return buildAdjustment(sbn, bundleType, deterministicSummary);
    }

    private void scheduleAsyncInference(
            final StatusBarNotification sbn,
            final String pkg,
            final String key,
            final String title,
            final List<String> messages,
            final int fallbackBundleType,
            final boolean isConversation) {
        if (pendingTasks.incrementAndGet() > MAX_PENDING_IPC_TASKS) {
            pendingTasks.decrementAndGet();
            return;
        }
        workerPool.execute(() -> {
            try {
                if (!activeKeys.contains(key)) {
                    return;
                }
                final SummaryAdjustmentPlan plan = requestSummaryViaAlphaIpc(
                        pkg, title, messages, fallbackBundleType, isConversation);
                if (plan == null || !activeKeys.contains(key)) {
                    return;
                }
                if (classifySensitivity(
                        pkg, title, plan.summary, "", null, Notification.VISIBILITY_PUBLIC, false, true)
                        != Sensitivity.CLEAR) {
                    return;
                }
                final Adjustment refined = buildAdjustment(sbn, plan.bundleType, plan.summary);
                if (refined != null) {
                    adjustNotification(refined);
                }
            } catch (RuntimeException ignored) {
                return;
            } finally {
                pendingTasks.decrementAndGet();
            }
        });
    }

    private SummaryAdjustmentPlan requestSummaryViaAlphaIpc(
            String pkg,
            String title,
            List<String> messages,
            int fallbackBundleType,
            boolean isConversation) {
        if (!isVerifiedAlphaHostInstalled()) {
            return null;
        }
        final IBinder binder = ensureBridgeBinder(Math.min(400L, IPC_TIMEOUT_MS));
        if (binder == null || !binder.isBinderAlive()) {
            return null;
        }
        final Parcel data = Parcel.obtain();
        final Parcel reply = Parcel.obtain();
        try {
            final JSONObject request = new JSONObject();
            request.put("packageName", pkg);
            request.put("title", title);
            request.put("isConversation", isConversation);
            request.put("fallbackBundleType", fallbackBundleType);
            request.put("maxSummaryChars", MAX_SUMMARY_CHARS);
            request.put("timeoutMs", IPC_TIMEOUT_MS);
            final JSONArray arr = new JSONArray();
            for (String msg : messages) {
                arr.put(msg);
            }
            request.put("messages", arr);

            data.writeInterfaceToken(SUMMARY_BRIDGE_DESCRIPTOR);
            data.writeString(request.toString());
            if (!binder.transact(TRANSACTION_SUMMARIZE, data, reply, 0)) {
                return null;
            }
            reply.readException();
            final String responseJson = reply.readString();
            if (responseJson == null || responseJson.isEmpty()) {
                return null;
            }
            final JSONObject response = new JSONObject(responseJson);
            if (response.optBoolean("redacted", false)) {
                return null;
            }
            final String rawSummary = response.optString("summary", "");
            final String cleanSummary = sanitizeSummary(rawSummary);
            if (cleanSummary.isEmpty()) {
                return null;
            }
            final int resolvedBundle = normalizeBundleType(
                    response.optInt("bundleType", fallbackBundleType));
            final String source = response.optString("source", "deterministic");
            return new SummaryAdjustmentPlan(resolvedBundle, cleanSummary, source);
        } catch (RemoteException | JSONException | SecurityException failed) {
            return null;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private synchronized IBinder ensureBridgeBinder(long timeoutMs) {
        final IBinder existing = bridgeBinderRef.get();
        if (existing != null && existing.isBinderAlive()) {
            return existing;
        }
        if (!bridgeBound) {
            bridgeLatch = new CountDownLatch(1);
            final Intent intent = new Intent(ACTION_NOTIFICATION_SUMMARY_BRIDGE);
            intent.setPackage(ALPHA_PACKAGE);
            try {
                bridgeBound = bindService(intent, bridgeConnection, Context.BIND_AUTO_CREATE);
            } catch (SecurityException refused) {
                bridgeBound = false;
                return null;
            }
            if (!bridgeBound) {
                return null;
            }
        }
        try {
            bridgeLatch.await(Math.max(50L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        }
        final IBinder connected = bridgeBinderRef.get();
        return connected != null && connected.isBinderAlive() ? connected : null;
    }

    private synchronized void unbindSummaryBridge() {
        if (bridgeBound) {
            try {
                unbindService(bridgeConnection);
            } catch (IllegalArgumentException ignored) {
                bridgeBound = false;
            }
            bridgeBound = false;
        }
        bridgeBinderRef.set(null);
    }

    private boolean isVerifiedAlphaHostInstalled() {
        final PackageManager pm = getPackageManager();
        if (pm == null) {
            return false;
        }
        try {
            final PackageInfo info = pm.getPackageInfo(
                    ALPHA_PACKAGE,
                    PackageManager.MATCH_SYSTEM_ONLY | PackageManager.GET_SIGNING_CERTIFICATES);
            if (info == null || info.applicationInfo == null) {
                return false;
            }
            final int flags = info.applicationInfo.flags;
            final boolean isSystem = (flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            final boolean isSuspended = (flags & ApplicationInfo.FLAG_SUSPENDED) != 0;
            if (!isSystem || isSuspended || !info.applicationInfo.enabled) {
                return false;
            }
            if (info.signingInfo == null || info.signingInfo.hasMultipleSigners()) {
                return false;
            }
            final boolean matchesRelease = pm.hasSigningCertificate(
                    ALPHA_PACKAGE, ALPHA_SIGNER_SHA256, PackageManager.CERT_INPUT_SHA256);
            final boolean debuggable = isDebuggableBuild();
            final boolean matchesDebug = debuggable
                    && pm.hasSigningCertificate(
                            ALPHA_PACKAGE,
                            ALPHA_DEBUG_SIGNER_SHA256,
                            PackageManager.CERT_INPUT_SHA256);
            return isAuthorizedSigner(debuggable, matchesRelease, matchesDebug);
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    static boolean isDebuggableBuild() {
        if (!"userdebug".equals(Build.TYPE) && !"eng".equals(Build.TYPE)) {
            return false;
        }
        try {
            return Build.class.getField("IS_DEBUGGABLE").getBoolean(null);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private boolean isDeviceLocked() {
        final KeyguardManager km = getSystemService(KeyguardManager.class);
        return km != null && (km.isKeyguardLocked() || km.isDeviceLocked());
    }

    private boolean isUserUnlockedSafe() {
        final UserManager um = getSystemService(UserManager.class);
        return um == null || um.isUserUnlocked();
    }

    private boolean isLowMemoryDevice() {
        final ActivityManager am = getSystemService(ActivityManager.class);
        if (am == null) {
            return false;
        }
        final ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        return info.lowMemory;
    }

    private List<String> recordThreadMessage(String threadKey, String title, String body) {
        final String line = buildCompactLine(title, body);
        synchronized (threadHistory) {
            Deque<String> deque = threadHistory.get(threadKey);
            if (deque == null) {
                deque = new ArrayDeque<>(MAX_MESSAGES_PER_THREAD);
                threadHistory.put(threadKey, deque);
            }
            if (!line.isEmpty() && !line.equals(deque.peekLast())) {
                while (deque.size() >= MAX_MESSAGES_PER_THREAD) {
                    deque.removeFirst();
                }
                deque.addLast(line);
            }
            return new ArrayList<>(deque);
        }
    }

    private static Adjustment buildAdjustment(
            StatusBarNotification sbn, int bundleType, String summary) {
        final Bundle signals = new Bundle();
        final int normalizedType = normalizeBundleType(bundleType);
        final String cleanSummary = sanitizeSummary(summary);
        if (normalizedType != Adjustment.TYPE_OTHER) {
            signals.putInt(Adjustment.KEY_TYPE, normalizedType);
        }
        if (!cleanSummary.isEmpty()) {
            signals.putCharSequence(Adjustment.KEY_SUMMARIZATION, cleanSummary);
        }
        if (signals.isEmpty()) {
            return null;
        }
        return new Adjustment(
                sbn.getPackageName(),
                sbn.getKey(),
                signals,
                "alpha-notification-assistant",
                sbn.getUser());
    }

    private static boolean shouldSkipNotification(Notification notification) {
        if ((notification.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            return true;
        }
        if ((notification.flags & Notification.FLAG_ONGOING_EVENT) != 0) {
            return true;
        }
        if (notification.category != null && SKIPPED_CATEGORIES.contains(notification.category)) {
            return true;
        }
        return false;
    }

    private static boolean isConversationNotification(
            Notification notification, NotificationChannel channel, String convTitle) {
        if (Notification.CATEGORY_MESSAGE.equals(notification.category)) {
            return true;
        }
        if (convTitle != null && !convTitle.isEmpty()) {
            return true;
        }
        if (notification.extras != null
                && notification.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) {
            return true;
        }
        return channel != null && channel.getConversationId() != null
                && !channel.getConversationId().isEmpty();
    }

    private static String extractExtraText(Bundle extras, String key) {
        if (extras == null) {
            return "";
        }
        final CharSequence value = extras.getCharSequence(key);
        return value == null ? "" : value.toString().trim();
    }

    private static String buildThreadKey(String pkg, String key, String groupKey) {
        if (groupKey != null && !groupKey.isEmpty()) {
            return pkg + "|" + groupKey;
        }
        return pkg + "|" + key;
    }

    private static String buildCompactLine(String title, String body) {
        final String cleanBody = collapseWhitespace(body);
        final String cleanTitle = collapseWhitespace(title);
        if (cleanBody.isEmpty()) {
            return cleanTitle;
        }
        if (cleanTitle.isEmpty() || cleanBody.startsWith(cleanTitle)) {
            return cleanBody;
        }
        return cleanTitle + ": " + cleanBody;
    }

    /**
     * Classifies a notification's privacy sensitivity fail-closed.
     * Any non-{@link Sensitivity#CLEAR} result MUST suppress summarization, IPC, and storage.
     */
    public static Sensitivity classifySensitivity(
            String packageName,
            String title,
            String text,
            String bigText,
            String category,
            int visibility,
            boolean deviceLocked,
            boolean userUnlocked) {
        if (!userUnlocked) {
            return Sensitivity.LOCKSCREEN_PRIVATE;
        }
        if (visibility == Notification.VISIBILITY_SECRET) {
            return Sensitivity.LOCKSCREEN_PRIVATE;
        }
        if (deviceLocked && visibility == Notification.VISIBILITY_PRIVATE) {
            return Sensitivity.LOCKSCREEN_PRIVATE;
        }
        final String lowerPkg = packageName == null ? "" : packageName.toLowerCase(Locale.ROOT);
        if (containsAnyToken(lowerPkg, CREDENTIAL_PACKAGE_TOKENS)) {
            return Sensitivity.CREDENTIAL;
        }
        if (containsAnyToken(lowerPkg, FINANCIAL_PACKAGE_TOKENS)) {
            return Sensitivity.FINANCIAL;
        }
        final String combined = joinNonEmpty(title, text, bigText);
        if (combined.isEmpty()) {
            return Sensitivity.CLEAR;
        }
        if (OTP_CONTEXT_PATTERN.matcher(combined).find()
                && OTP_DIGITS_PATTERN.matcher(combined).find()) {
            return Sensitivity.OTP_CODE;
        }
        if (CREDENTIAL_CONTENT_PATTERN.matcher(combined).find()) {
            return Sensitivity.CREDENTIAL;
        }
        if (FINANCIAL_CONTENT_PATTERN.matcher(combined).find()) {
            return Sensitivity.FINANCIAL;
        }
        return Sensitivity.CLEAR;
    }

    /** Classifies a clear notification onto an Android 17 {@link Adjustment#KEY_TYPE} bundle id. */
    public static int classifyBundleType(
            String packageName,
            String category,
            String title,
            String body,
            boolean isConversation) {
        if (isConversation || Notification.CATEGORY_MESSAGE.equals(category)) {
            return Adjustment.TYPE_OTHER;
        }
        final String lowerPkg = packageName == null ? "" : packageName.toLowerCase(Locale.ROOT);
        final String combined = joinNonEmpty(title, body, "");
        if (Notification.CATEGORY_PROMO.equals(category)
                || PROMO_CONTENT_PATTERN.matcher(combined).find()) {
            return Adjustment.TYPE_PROMOTION;
        }
        if (Notification.CATEGORY_RECOMMENDATION.equals(category)
                || containsAnyToken(lowerPkg, RECOMMENDATION_PACKAGE_TOKENS)
                || RECOMMENDATION_CONTENT_PATTERN.matcher(combined).find()) {
            return Adjustment.TYPE_CONTENT_RECOMMENDATION;
        }
        if (containsAnyToken(lowerPkg, NEWS_PACKAGE_TOKENS)
                || NEWS_CONTENT_PATTERN.matcher(combined).find()) {
            return Adjustment.TYPE_NEWS;
        }
        if (Notification.CATEGORY_SOCIAL.equals(category)
                || containsAnyToken(lowerPkg, SOCIAL_PACKAGE_TOKENS)
                || SOCIAL_CONTENT_PATTERN.matcher(combined).find()) {
            return Adjustment.TYPE_SOCIAL_MEDIA;
        }
        return Adjustment.TYPE_OTHER;
    }

    /** Produces a clean, concise single-line deterministic fallback summary with zero slop. */
    public static String buildDeterministicSummary(
            String title, List<String> messages, int bundleType) {
        if (messages == null || messages.isEmpty()) {
            return sanitizeSummary(title);
        }
        final int count = messages.size();
        if (count == 1) {
            return sanitizeSummary(messages.get(0));
        }
        final String latest = collapseWhitespace(messages.get(count - 1));
        final String cleanTitle = collapseWhitespace(title);
        final String prefix = cleanTitle.isEmpty()
                ? count + " updates: "
                : cleanTitle + " (" + count + "): ";
        final String strippedLatest = !cleanTitle.isEmpty() && latest.startsWith(cleanTitle + ": ")
                ? latest.substring(cleanTitle.length() + 2)
                : latest;
        return sanitizeSummary(prefix + strippedLatest);
    }

    /** Strips control characters, AI-slop prefixes, and enforces {@link #MAX_SUMMARY_CHARS}. */
    public static String sanitizeSummary(String raw) {
        if (raw == null) {
            return "";
        }
        String clean = collapseWhitespace(raw);
        clean = SLOP_PREFIX_PATTERN.matcher(clean).replaceFirst("").trim();
        if (clean.length() > MAX_SUMMARY_CHARS) {
            int cut = MAX_SUMMARY_CHARS - 1;
            int lastSpace = clean.lastIndexOf(' ', cut);
            if (lastSpace > MAX_SUMMARY_CHARS / 2) {
                cut = lastSpace;
            }
            clean = clean.substring(0, cut).trim() + "\u2026";
        }
        return clean;
    }

    /** Clamps any incoming bundle type integer to a known Android 17 {@code Adjustment.TYPE_*}. */
    public static int normalizeBundleType(int type) {
        switch (type) {
            case Adjustment.TYPE_PROMOTION:
            case Adjustment.TYPE_NEWS:
            case Adjustment.TYPE_SOCIAL_MEDIA:
            case Adjustment.TYPE_CONTENT_RECOMMENDATION:
                return type;
            default:
                return Adjustment.TYPE_OTHER;
        }
    }

    /** Enforces release-only signing on user builds while allowing debug signing on debuggable builds. */
    static boolean isAuthorizedSigner(
            boolean isDebuggableBuild, boolean matchesRelease, boolean matchesDebug) {
        if (matchesRelease) {
            return true;
        }
        return isDebuggableBuild && matchesDebug;
    }

    /** Decodes a lowercase hexadecimal SHA-256 certificate digest into bytes. */
    static byte[] decodeHexDigest(String hex) {
        final int len = hex.length();
        final byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            out[i / 2] = (byte) Integer.parseInt(hex.substring(i, i + 2), 16);
        }
        return out;
    }

    private static boolean containsAnyToken(String haystack, Set<String> tokens) {
        if (haystack.isEmpty()) {
            return false;
        }
        for (String token : tokens) {
            if (haystack.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static String joinNonEmpty(String a, String b, String c) {
        final StringBuilder sb = new StringBuilder();
        appendPiece(sb, a);
        appendPiece(sb, b);
        appendPiece(sb, c);
        return sb.toString();
    }

    private static void appendPiece(StringBuilder sb, String piece) {
        if (piece == null) {
            return;
        }
        final String trimmed = piece.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(trimmed);
    }

    private static String collapseWhitespace(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        final StringBuilder filtered = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            final char ch = value.charAt(i);
            if (ch == '\r' || ch == '\n' || ch == '\t') {
                filtered.append(' ');
            } else if (!Character.isISOControl(ch)) {
                filtered.append(ch);
            }
        }
        return MULTI_SPACE_PATTERN.matcher(filtered.toString()).replaceAll(" ").trim();
    }
}
