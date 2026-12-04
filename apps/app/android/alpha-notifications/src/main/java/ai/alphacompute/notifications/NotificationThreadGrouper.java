package ai.alphacompute.notifications;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java conversation batcher, deduplicator, rate limiter, Android 17 bundle classifier,
 * and deterministic single-line summary builder.
 */
public final class NotificationThreadGrouper {
    /** Maximum characters permitted in a single-line notification summary. */
    public static final int MAX_SUMMARY_CHARS = 140;

    /** Default cap on tracked conversation threads in bounded memory. */
    public static final int DEFAULT_MAX_THREADS = 64;

    /** Default cap on retained messages per thread. */
    public static final int DEFAULT_MAX_MESSAGES_PER_THREAD = 6;

    /** Default minimum interval in milliseconds between LLM inference dispatches per thread. */
    public static final long DEFAULT_RATE_LIMIT_MS = 3_000L;

    /** Minimum body length before a single notification warrants summarization. */
    public static final int MIN_SUMMARIZE_CHARS = 48;

    /**
     * Bundle categories matching Android 17 {@code android.service.notification.Adjustment.TYPE_*}
     * integer constants.
     */
    public enum BundleType {
        OTHER(0, "other"),
        PROMOTION(1, "promotions"),
        NEWS(2, "news"),
        SOCIAL_MEDIA(3, "social"),
        CONTENT_RECOMMENDATION(4, "recs");

        private final int adjustmentType;
        private final String wireName;

        BundleType(int adjustmentType, String wireName) {
            this.adjustmentType = adjustmentType;
            this.wireName = wireName;
        }

        /** Integer value written to {@code Adjustment.KEY_TYPE}. */
        public int adjustmentType() {
            return adjustmentType;
        }

        /** Wire identifier exchanged with the resident Alpha agent. */
        public String wireName() {
            return wireName;
        }

        /** Resolves an Android {@code Adjustment.TYPE_*} integer into a {@link BundleType}. */
        public static BundleType fromAdjustmentType(int value) {
            for (BundleType candidate : values()) {
                if (candidate.adjustmentType == value) {
                    return candidate;
                }
            }
            return OTHER;
        }

        /** Resolves a wire name (or conversation alias) into a {@link BundleType}. */
        public static BundleType fromWireName(String raw) {
            if (raw == null) {
                return OTHER;
            }
            final String normalized = raw.trim().toLowerCase(Locale.ROOT);
            switch (normalized) {
                case "promo":
                case "promotions":
                case "promotion":
                    return PROMOTION;
                case "news":
                    return NEWS;
                case "social":
                case "social_media":
                    return SOCIAL_MEDIA;
                case "recs":
                case "recommendations":
                case "content_recommendation":
                    return CONTENT_RECOMMENDATION;
                default:
                    return OTHER;
            }
        }
    }

    /** Snapshot of a grouped notification thread after ingestion. */
    public static final class ThreadBatch {
        public final String threadKey;
        public final String packageName;
        public final String title;
        public final BundleType bundleType;
        public final boolean conversation;
        public final List<String> messages;
        public final boolean deduplicated;
        public final boolean rateLimited;
        public final boolean warrantsSummary;

        public ThreadBatch(
                String threadKey,
                String packageName,
                String title,
                BundleType bundleType,
                boolean conversation,
                List<String> messages,
                boolean deduplicated,
                boolean rateLimited,
                boolean warrantsSummary) {
            this.threadKey = threadKey;
            this.packageName = packageName;
            this.title = title;
            this.bundleType = bundleType;
            this.conversation = conversation;
            this.messages = Collections.unmodifiableList(new ArrayList<>(messages));
            this.deduplicated = deduplicated;
            this.rateLimited = rateLimited;
            this.warrantsSummary = warrantsSummary;
        }
    }

    private static final class ThreadState {
        final Deque<String> messages = new ArrayDeque<>();
        long lastInferenceAtMs = Long.MIN_VALUE;
    }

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

    private static final Pattern PROMO_PATTERN = Pattern.compile(
            "(?i)\\b(\\d{1,2}%\\s*off|promo\\s+code|coupon|flash\\s+sale|limited[-\\s]?time\\s+offer|"
                    + "free\\s+shipping|clearance|special\\s+offer|save\\s+\\$\\d|deal\\s+of\\s+the\\s+day|"
                    + "shop\\s+now|subscribe\\s+and\\s+save|exclusive\\s+discount)\\b");

    private static final Pattern NEWS_PATTERN = Pattern.compile(
            "(?i)\\b(breaking\\s+news|developing\\s+story|top\\s+stories|morning\\s+briefing|"
                    + "evening\\s+briefing|headline|live\\s+updates|editorial|newsletter)\\b");

    private static final Pattern SOCIAL_PATTERN = Pattern.compile(
            "(?i)\\b(liked\\s+your|commented\\s+on|replied\\s+to\\s+your\\s+post|"
                    + "started\\s+following|followed\\s+you|mentioned\\s+you|reposted|retweeted|"
                    + "tagged\\s+you|reacted\\s+to\\s+your)\\b");

    private static final Pattern RECOMMENDATION_PATTERN = Pattern.compile(
            "(?i)\\b(recommended\\s+for\\s+you|trending\\s+now|new\\s+episode|watch\\s+now|"
                    + "listen\\s+now|just\\s+uploaded|picked\\s+for\\s+you|because\\s+you\\s+watched|"
                    + "top\\s+picks)\\b");

    private static final Pattern SLOP_PREFIX_PATTERN = Pattern.compile(
            "(?i)^(?:(?:ai\\s+)?summary|tl;?dr|here(?:'s|\\s+is)\\s+(?:a\\s+)?summary|"
                    + "sure,?\\s+here(?:'s|\\s+is)[^:]*|certainly[,!]?)\\s*[:\\-\\u2013\\u2014]?\\s*");

    private static final Pattern MULTI_SPACE_PATTERN = Pattern.compile("[\\r\\n\\t\\s]+");

    private final int maxThreads;
    private final int maxMessagesPerThread;
    private final long rateLimitMs;
    private final Map<String, ThreadState> threads;

    public NotificationThreadGrouper() {
        this(DEFAULT_MAX_THREADS, DEFAULT_MAX_MESSAGES_PER_THREAD, DEFAULT_RATE_LIMIT_MS);
    }

    public NotificationThreadGrouper(int maxThreads, int maxMessagesPerThread, long rateLimitMs) {
        this.maxThreads = Math.max(1, maxThreads);
        this.maxMessagesPerThread = Math.max(1, maxMessagesPerThread);
        this.rateLimitMs = Math.max(0L, rateLimitMs);
        this.threads = new LinkedHashMap<String, ThreadState>(this.maxThreads, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, ThreadState> eldest) {
                return size() > NotificationThreadGrouper.this.maxThreads;
            }
        };
    }

    /** Ingests one clear notification into its thread batch, applying dedup and rate limiting. */
    public synchronized ThreadBatch ingest(
            String packageName,
            String key,
            String groupKey,
            String category,
            String title,
            String body,
            boolean isConversation,
            long nowMs) {
        final String safePkg = packageName == null ? "" : packageName.trim();
        final String safeTitle = collapseWhitespace(title);
        final String safeBody = collapseWhitespace(body);
        final String threadKey = buildThreadKey(safePkg, key, groupKey);
        final BundleType bundleType = classifyBundle(safePkg, category, safeTitle, safeBody, isConversation);

        ThreadState state = threads.get(threadKey);
        if (state == null) {
            state = new ThreadState();
            threads.put(threadKey, state);
        }

        final String compactLine = buildCompactLine(safeTitle, safeBody);
        final boolean deduplicated = !compactLine.isEmpty() && compactLine.equals(state.messages.peekLast());
        if (!compactLine.isEmpty() && !deduplicated) {
            while (state.messages.size() >= maxMessagesPerThread) {
                state.messages.removeFirst();
            }
            state.messages.addLast(compactLine);
        }

        final boolean warrantsSummary = state.messages.size() >= 2
                || safeBody.length() >= MIN_SUMMARIZE_CHARS;

        boolean rateLimited = false;
        if (warrantsSummary && !deduplicated) {
            if (state.lastInferenceAtMs != Long.MIN_VALUE
                    && rateLimitMs > 0L
                    && (nowMs - state.lastInferenceAtMs) < rateLimitMs) {
                rateLimited = true;
            } else {
                state.lastInferenceAtMs = nowMs;
            }
        } else if (deduplicated) {
            rateLimited = true;
        }

        return new ThreadBatch(
                threadKey,
                safePkg,
                safeTitle,
                bundleType,
                isConversation || "msg".equals(category),
                new ArrayList<>(state.messages),
                deduplicated,
                rateLimited,
                warrantsSummary);
    }

    /** Removes a thread when dismissed or seen by the user. */
    public synchronized void removeThread(String threadKey) {
        if (threadKey != null) {
            threads.remove(threadKey);
        }
    }

    /** Clears all tracked threads. */
    public synchronized void clear() {
        threads.clear();
    }

    /** Returns the current number of tracked threads. */
    public synchronized int trackedThreadCount() {
        return threads.size();
    }

    /** Classifies a notification into its Android 17 {@link BundleType}. */
    public static BundleType classifyBundle(
            String packageName,
            String category,
            String title,
            String body,
            boolean isConversation) {
        if (isConversation || "msg".equals(category)) {
            return BundleType.OTHER;
        }
        final String lowerPkg = packageName == null ? "" : packageName.toLowerCase(Locale.ROOT);
        final String combined = collapseWhitespace((title == null ? "" : title) + " " + (body == null ? "" : body));
        if ("promo".equals(category) || PROMO_PATTERN.matcher(combined).find()) {
            return BundleType.PROMOTION;
        }
        if ("recommendation".equals(category)
                || containsAnyToken(lowerPkg, RECOMMENDATION_PACKAGE_TOKENS)
                || RECOMMENDATION_PATTERN.matcher(combined).find()) {
            return BundleType.CONTENT_RECOMMENDATION;
        }
        if (containsAnyToken(lowerPkg, NEWS_PACKAGE_TOKENS) || NEWS_PATTERN.matcher(combined).find()) {
            return BundleType.NEWS;
        }
        if ("social".equals(category)
                || containsAnyToken(lowerPkg, SOCIAL_PACKAGE_TOKENS)
                || SOCIAL_PATTERN.matcher(combined).find()) {
            return BundleType.SOCIAL_MEDIA;
        }
        return BundleType.OTHER;
    }

    /** Builds a clean deterministic offline summary for {@code batch}. */
    public static String buildDeterministicSummary(ThreadBatch batch) {
        if (batch == null) {
            return "";
        }
        return buildDeterministicSummary(batch.title, batch.messages);
    }

    /** Builds a concise single-line deterministic summary from {@code title} and recent messages. */
    public static String buildDeterministicSummary(String title, List<String> messages) {
        if (messages == null || messages.isEmpty()) {
            return sanitizeSummary(title);
        }
        final int count = messages.size();
        if (count == 1) {
            return sanitizeSummary(messages.get(0));
        }
        final String cleanTitle = collapseWhitespace(title);
        final String latest = collapseWhitespace(messages.get(count - 1));
        final String strippedLatest = !cleanTitle.isEmpty() && latest.startsWith(cleanTitle + ": ")
                ? latest.substring(cleanTitle.length() + 2)
                : latest;
        final String prefix = cleanTitle.isEmpty()
                ? count + " updates: "
                : cleanTitle + " (" + count + "): ";
        return sanitizeSummary(prefix + strippedLatest);
    }

    /** Sanitizes model or deterministic text into a clean bounded single-line summary. */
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

    /** Computes a stable grouping key from package, notification key, and optional group key. */
    public static String buildThreadKey(String packageName, String key, String groupKey) {
        final String pkg = packageName == null ? "" : packageName.trim();
        if (groupKey != null && !groupKey.trim().isEmpty()) {
            return pkg + "|" + groupKey.trim();
        }
        return pkg + "|" + (key == null ? "" : key.trim());
    }

    private static String buildCompactLine(String title, String body) {
        if (body.isEmpty()) {
            return title;
        }
        if (title.isEmpty() || body.startsWith(title)) {
            return body;
        }
        return title + ": " + body;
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
