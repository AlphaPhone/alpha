package ai.alphacompute.notifications;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * Pure JVM unit tests for {@link NotificationPrivacyFilter}, {@link NotificationThreadGrouper},
 * and {@link NotificationSummaryClient}.
 */
public final class NotificationIntelligenceTest {
    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    /** Verifies fail-closed privacy redaction across OTP, credentials, financial, lockscreen, and opt-out rules. */
    @Test
    public void testFailClosedPrivacyRedaction() {
        NotificationPrivacyFilter.FilterDecision otp = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.sms",
                        "Security Alert",
                        "Your verification code is 914820. Do not share this code.",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!otp.allowed && otp.sensitivity == NotificationPrivacyFilter.Sensitivity.OTP_CODE,
                "6-digit OTP code must be redacted");

        NotificationPrivacyFilter.FilterDecision hyphenOtp = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.mail",
                        "Sign-in",
                        "Use one-time passcode 482-910 to sign in",
                        "",
                        "email",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!hyphenOtp.allowed && hyphenOtp.sensitivity == NotificationPrivacyFilter.Sensitivity.OTP_CODE,
                "hyphenated OTP code must be redacted");

        NotificationPrivacyFilter.FilterDecision pwMgr = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.onepassword.android",
                        "1Password",
                        "Autofill ready",
                        "",
                        "",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!pwMgr.allowed && pwMgr.sensitivity == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                "password manager package must be redacted");

        NotificationPrivacyFilter.FilterDecision authApp = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.authy.authy",
                        "Authy",
                        "New token",
                        "",
                        "",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!authApp.allowed && authApp.sensitivity == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                "authenticator package must be redacted");

        NotificationPrivacyFilter.FilterDecision resetMail = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.mail",
                        "Account",
                        "Click this magic link to reset your password",
                        "",
                        "email",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!resetMail.allowed && resetMail.sensitivity == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                "password reset magic link must be redacted");

        NotificationPrivacyFilter.FilterDecision bankPkg = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.chase.sig.android",
                        "Chase",
                        "Statement ready",
                        "",
                        "",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!bankPkg.allowed && bankPkg.sensitivity == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                "banking package must be redacted");

        NotificationPrivacyFilter.FilterDecision bankText = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.sms",
                        "Alert",
                        "Suspicious charge of $249.00 on credit card ending in 4242",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true));
        check(!bankText.allowed && bankText.sensitivity == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                "financial charge alert must be redacted");

        NotificationPrivacyFilter.FilterDecision lockPrivate = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "org.thoughtcrime.securesms",
                        "Alex",
                        "Pick up groceries on the way home",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PRIVATE,
                        true,
                        true));
        check(!lockPrivate.allowed && lockPrivate.sensitivity == NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE,
                "VISIBILITY_PRIVATE while device locked must be redacted");

        NotificationPrivacyFilter.FilterDecision unlockedPrivate = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "org.thoughtcrime.securesms",
                        "Alex",
                        "Pick up groceries on the way home",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PRIVATE,
                        false,
                        true));
        check(unlockedPrivate.allowed && unlockedPrivate.sensitivity == NotificationPrivacyFilter.Sensitivity.CLEAR,
                "VISIBILITY_PRIVATE while unlocked is allowed for clear content");

        NotificationPrivacyFilter.FilterDecision secret = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "org.thoughtcrime.securesms",
                        "Alex",
                        "Hello",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_SECRET,
                        false,
                        true));
        check(!secret.allowed && secret.sensitivity == NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE,
                "VISIBILITY_SECRET must always be redacted");

        NotificationPrivacyFilter.FilterDecision directBoot = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "org.thoughtcrime.securesms",
                        "Alex",
                        "Hello",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        false));
        check(!directBoot.allowed && directBoot.sensitivity == NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE,
                "locked user profile must fail closed");

        NotificationPrivacyFilter.FilterDecision optedOut = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.chat",
                        "Sam",
                        "Dinner at 7?",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true),
                Set.of("com.example.chat"));
        check(!optedOut.allowed && optedOut.sensitivity == NotificationPrivacyFilter.Sensitivity.OPTED_OUT,
                "owner-excluded package must be skipped");
    }

    /** Verifies thread batching, deduplication, rate limiting, LRU eviction, bundle classification, and summary sanitization. */
    @Test
    public void testThreadGrouperBundlingRateLimitAndSanitization() {
        NotificationThreadGrouper grouper = new NotificationThreadGrouper(2, 3, 5_000L);

        NotificationThreadGrouper.ThreadBatch first = grouper.ingest(
                "org.thoughtcrime.securesms", "k1", "g1", "msg", "Sam", "On my way", true, 1_000L);
        check(!first.warrantsSummary && !first.deduplicated && !first.rateLimited,
                "single short message does not trigger summarization");
        check(first.bundleType == NotificationThreadGrouper.BundleType.OTHER,
                "conversation stays in OTHER bundle");

        NotificationThreadGrouper.ThreadBatch dup = grouper.ingest(
                "org.thoughtcrime.securesms", "k1", "g1", "msg", "Sam", "On my way", true, 1_500L);
        check(dup.deduplicated && dup.messages.size() == 1,
                "identical consecutive message must deduplicate");

        NotificationThreadGrouper.ThreadBatch second = grouper.ingest(
                "org.thoughtcrime.securesms", "k1", "g1", "msg", "Sam", "Bringing coffee too", true, 2_000L);
        check(second.warrantsSummary && !second.rateLimited && second.messages.size() == 2,
                "second unique message in thread triggers batch summarization");

        NotificationThreadGrouper.ThreadBatch burst = grouper.ingest(
                "org.thoughtcrime.securesms", "k1", "g1", "msg", "Sam", "Be there in 5 minutes", true, 3_000L);
        check(burst.warrantsSummary && burst.rateLimited && burst.messages.size() == 3,
                "rapid third message within 5s cooldown must be rate-limited");

        NotificationThreadGrouper.ThreadBatch afterWindow = grouper.ingest(
                "org.thoughtcrime.securesms", "k1", "g1", "msg", "Sam", "At the front door", true, 8_500L);
        check(afterWindow.warrantsSummary && !afterWindow.rateLimited && afterWindow.messages.size() == 3,
                "message after cooldown passes rate limit and caps thread window at 3");
        check(afterWindow.messages.get(0).contains("Bringing coffee too"),
                "oldest message evicted when maxMessagesPerThread reached");

        grouper.ingest("com.shop.app", "k2", null, "promo", "Shop", "Flash sale 40% off shoes today only across the store", false, 9_000L);
        grouper.ingest("com.nytimes.android", "k3", null, "", "NYT", "Morning briefing: top stories across markets and tech", false, 9_100L);
        check(grouper.trackedThreadCount() == 2, "LRU eviction bounds tracked threads to maxThreads=2");

        check(NotificationThreadGrouper.classifyBundle("com.shop.app", "promo", "Deal", "30% off", false)
                == NotificationThreadGrouper.BundleType.PROMOTION, "promo bundle");
        check(NotificationThreadGrouper.classifyBundle("com.reuters.app", "", "Breaking news", "Rates unchanged", false)
                == NotificationThreadGrouper.BundleType.NEWS, "news bundle");
        check(NotificationThreadGrouper.classifyBundle("com.instagram.android", "social", "Maya", "Maya liked your photo", false)
                == NotificationThreadGrouper.BundleType.SOCIAL_MEDIA, "social bundle");
        check(NotificationThreadGrouper.classifyBundle("com.google.android.youtube", "recommendation", "Video", "Recommended for you", false)
                == NotificationThreadGrouper.BundleType.CONTENT_RECOMMENDATION, "recs bundle");

        String cleaned = NotificationThreadGrouper.sanitizeSummary("AI Summary:\n  Team moved standup to 10:30am\t");
        check("Team moved standup to 10:30am".equals(cleaned), "strips slop prefix and whitespace: " + cleaned);

        String bounded = NotificationThreadGrouper.sanitizeSummary("word ".repeat(60));
        check(bounded.length() <= NotificationThreadGrouper.MAX_SUMMARY_CHARS,
                "summary must never exceed 140 chars");

        String det = NotificationThreadGrouper.buildDeterministicSummary(
                "Design", Arrays.asList("Design: Draft uploaded", "Design: Ready for feedback"));
        check("Design (2): Ready for feedback".equals(det), "deterministic batch summary: " + det);
    }

    /** Verifies loopback guard, pre-transport redaction, agent success, error fallback, timeout fallback, and leaky-output guard. */
    @Test
    public void testSummaryClientRoutingFallbackAndTimeout() throws Exception {
        check(NotificationSummaryClient.isLoopbackUrl("http://127.0.0.1:4310"), "127.0.0.1 allowed");
        check(NotificationSummaryClient.isLoopbackUrl("http://localhost:4310"), "localhost allowed");
        check(!NotificationSummaryClient.isLoopbackUrl("https://evil.example.com"), "remote URL refused");
        check(!NotificationSummaryClient.isLoopbackUrl("file:///etc/passwd"), "file scheme refused");

        boolean rejectedRemote = false;
        try {
            NotificationSummaryClient.forLoopbackUrl("https://api.example.com", 500L);
        } catch (IllegalArgumentException expected) {
            rejectedRemote = true;
        }
        check(rejectedRemote, "forLoopbackUrl must reject non-loopback endpoints");

        AtomicInteger transportCalls = new AtomicInteger(0);
        NotificationSummaryClient.AgentTransport okTransport = (method, path, body, timeoutMs) -> {
            transportCalls.incrementAndGet();
            String json = "{\"summary\":\"Sam is on the way with coffee\",\"bundle\":\"other\",\"source\":\"local\"}";
            return CompletableFuture.completedFuture(
                    new NotificationSummaryClient.TransportResponse(200, json.getBytes(StandardCharsets.UTF_8)));
        };
        NotificationSummaryClient client = new NotificationSummaryClient(okTransport, 500L);

        NotificationPrivacyFilter.NotificationInput otpInput =
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.sms", "Auth", "Your 2FA code is 551092", "", "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC, false, true);
        NotificationThreadGrouper.ThreadBatch otpBatch = new NotificationThreadGrouper.ThreadBatch(
                "com.example.sms|1", "com.example.sms", "Auth",
                NotificationThreadGrouper.BundleType.OTHER, true,
                Collections.singletonList("Auth: Your 2FA code is 551092"), false, false, true);
        NotificationSummaryClient.SummaryResult otpResult = client.summarize(otpInput, otpBatch, Collections.emptySet());
        check(otpResult.redacted && transportCalls.get() == 0,
                "sensitive OTP notification must NEVER invoke transport");

        NotificationPrivacyFilter.NotificationInput clearInput =
                new NotificationPrivacyFilter.NotificationInput(
                        "org.thoughtcrime.securesms", "Sam",
                        "Heading over now, picked up two oat lattes from the corner cafe", "", "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC, false, true);
        NotificationThreadGrouper.ThreadBatch clearBatch = new NotificationThreadGrouper.ThreadBatch(
                "org.thoughtcrime.securesms|g1", "org.thoughtcrime.securesms", "Sam",
                NotificationThreadGrouper.BundleType.OTHER, true,
                Arrays.asList("Sam: On my way", "Sam: Picked up two oat lattes"), false, false, true);
        NotificationSummaryClient.SummaryResult llmResult = client.summarize(clearInput, clearBatch, Collections.emptySet());
        check(!llmResult.redacted && !llmResult.fellBack && "local".equals(llmResult.source)
                && "Sam is on the way with coffee".equals(llmResult.summary)
                && transportCalls.get() == 1,
                "clear batch routes to resident agent and returns clean summary");

        NotificationSummaryClient failingClient = new NotificationSummaryClient(
                (method, path, body, timeoutMs) -> CompletableFuture.completedFuture(
                        new NotificationSummaryClient.TransportResponse(503, "{}".getBytes(StandardCharsets.UTF_8))),
                300L);
        NotificationSummaryClient.SummaryResult errorFallback =
                failingClient.summarize(clearInput, clearBatch, Collections.emptySet());
        check(!errorFallback.redacted && errorFallback.fellBack
                && "deterministic".equals(errorFallback.source)
                && errorFallback.summary.contains("Sam (2):"),
                "HTTP 503 falls back cleanly to deterministic summary");

        NotificationSummaryClient slowClient = new NotificationSummaryClient(
                (method, path, body, timeoutMs) -> new CompletableFuture<>(),
                80L);
        long start = System.nanoTime();
        NotificationSummaryClient.SummaryResult timeoutFallback =
                slowClient.summarize(clearInput, clearBatch, Collections.emptySet());
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        check(!timeoutFallback.redacted && timeoutFallback.fellBack
                && "deterministic".equals(timeoutFallback.source)
                && elapsedMs < 500L,
                "slow transport honors timeout budget and falls back deterministically (elapsed=" + elapsedMs + "ms)");

        NotificationSummaryClient leakyModelClient = new NotificationSummaryClient(
                (method, path, body, timeoutMs) -> CompletableFuture.completedFuture(
                        new NotificationSummaryClient.TransportResponse(
                                200,
                                "{\"summary\":\"Your verification code is 123456\",\"source\":\"cloud\"}"
                                        .getBytes(StandardCharsets.UTF_8))),
                300L);
        NotificationSummaryClient.SummaryResult postGuard =
                leakyModelClient.summarize(clearInput, clearBatch, Collections.emptySet());
        check(postGuard.fellBack && "deterministic".equals(postGuard.source),
                "post-response privacy guard rejects sensitive model output");

        JSONObject bridgeReq = new JSONObject()
                .put("packageName", "org.thoughtcrime.securesms")
                .put("title", "Sam")
                .put("isConversation", true)
                .put("fallbackBundleType", 0)
                .put("messages", new JSONArray().put("Sam: On my way").put("Sam: Bringing coffee"));
        JSONObject bridgeRes = client.handleBridgeRequestJson(bridgeReq.toString(), Collections.emptySet());
        check(!bridgeRes.getBoolean("redacted")
                && "Sam is on the way with coffee".equals(bridgeRes.getString("summary")),
                "Binder JSON bridge contract returns summarized payload");

        JSONObject sensitiveBridgeReq = new JSONObject()
                .put("packageName", "com.x8bit.bitwarden")
                .put("title", "Bitwarden")
                .put("messages", new JSONArray().put("Vault unlocked"));
        JSONObject sensitiveBridgeRes = client.handleBridgeRequestJson(
                sensitiveBridgeReq.toString(), Collections.emptySet());
        check(sensitiveBridgeRes.getBoolean("redacted")
                && sensitiveBridgeRes.getString("summary").isEmpty(),
                "Binder JSON bridge contract redacts sensitive packages fail-closed");
    }

    /** Standalone JVM runner matching AlphaControlPolicyTest for fast CI/local verification. */
    public static void main(String[] args) throws Exception {
        NotificationIntelligenceTest suite = new NotificationIntelligenceTest();
        suite.testFailClosedPrivacyRedaction();
        suite.testThreadGrouperBundlingRateLimitAndSanitization();
        suite.testSummaryClientRoutingFallbackAndTimeout();
        System.out.println("PASS alpha-notifications JUnit suite (3 test methods)");
    }
}
