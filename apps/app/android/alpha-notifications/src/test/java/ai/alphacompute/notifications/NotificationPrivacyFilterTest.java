package ai.alphacompute.notifications;

import java.util.Set;
import org.junit.Test;

/**
 * Pure JVM unit tests for {@link NotificationPrivacyFilter}.
 */
public final class NotificationPrivacyFilterTest {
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
}
