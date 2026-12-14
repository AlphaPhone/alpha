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

    @Test
    public void setupLinksAndExcludedPackagesRemainPrivateAtEveryVisibility() {
        for (String body : new String[] {
                "Scan sgnl://linkdevice?uuid=sample&pub_key=example",
                "SGNL://TRANSFER?token=sample", "tg://login?token=sample",
                "si\u200bgnalcaptcha://sample"}) {
            check(NotificationPrivacyFilter.classifyText(body) == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                    "Setup links carry account authorization and must remain hidden");
        }
        for (boolean unlocked : new boolean[] {false, true}) {
            for (int visibility : new int[] {-1, 0, 1}) {
                var input = new NotificationPrivacyFilter.NotificationInput(
                        "com.example.muted", "Title", "Text", "", "msg", visibility, true, unlocked);
                var decision = NotificationPrivacyFilter.evaluate(input, Set.of("com.example.muted"));
                check(!decision.allowed && decision.sensitivity == NotificationPrivacyFilter.Sensitivity.OPTED_OUT,
                        "Even the presence of an excluded package must not be summarized");
            }
        }
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    public void paymentAmountsStayPrivateWhileDurationsRemainReadable() {
        for (String body : new String[] {
                "Spent $5", "Spent $54.20", "Charged $84.13", "Charge of $67.45",
                "Transfer of $1,980", "Your balance is -$14.20", "Deposited 750",
                "Deposit received: $75", "Balance: -$14.20", "Deposit of €34",
                "Withdrawn $90", "Balance is £-35.00", "Spent €91.50",
                "Charged\u200b₹ ९९०", "Transfer of ￥１２３４", "Balance is $80 today"}) {
            var input = new NotificationPrivacyFilter.NotificationInput(
                    "com.example.messages", "Message", "", body, "msg",
                    NotificationPrivacyFilter.VISIBILITY_PUBLIC, false, true);
            var decision = NotificationPrivacyFilter.evaluate(input);
            check(!decision.allowed && decision.sensitivity == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                    "The digest must not show a payment amount: " + body);
            check(NotificationPrivacyFilter.isSensitiveText(body), "The same preview must stay private: " + body);
        }
        for (String body : new String[] {
                "Spent 45 minutes writing", "Spent 1.5 hours at the park", "Balance: 45 minutes",
                "Spent all day outside", "A transfer of ideas", "Charged the phone to 90%"}) {
            check(!NotificationPrivacyFilter.isSensitiveText(body), "Ordinary update hidden: " + body);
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

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    public void testUnicodeObfuscationRealWorldOtpAndFailClosedVisibility() {
        String[] otpSamples = new String[] {
            "Verification code is 4 8 2 9 1 0",
            "Your verification code is A1B2C3",
            "Your Apple ID code is A1B2C3",
            "48 29 10 is your WhatsApp code",
            "Verification code\nEnter A1B2C3 to continue.",
            "Security code: Please use the code A1B2C3.",
            "Security code: ４xｙ-６ｇＴ",
            "OTP: q8\u200bF3m2",
            "Q2W3E4 is your sign-in code",
            "Use A1b2C3 to sign in",
            "Your one-time code is: x7pL",
            "Security code 48-29-10",
            "Ｖｅｒｉｆｉｃａｔｉｏｎ ｃｏｄｅ ｉｓ 𝟜𝟠𝟚𝟡𝟙𝟘",
            "G-482910 is your Google code",
            "Your Apple ID code is: 482910",
            "482910 is your WhatsApp code",
            "A1B2C3 is your Signal code",
            "Your Google code:\nEnter 48-29-10 to continue.",
            "Your PIN is 4 8 2 9",
            "Use 48-29-10 to sign in",
            "<#> Your Signal code: 482-910",
            "Use 482910 to sign in to GitHub",
            "Use 482 910 to verify your phone number",
            "Your one-time PIN is 4829",
            "Security code: 4829 1034",
            "Your\u200Bverification\u200Bcode is 48\u200B29\u200B10",
            "Use passcode 482\u2011910 to sign in",
            "Your verification code is 482\u00A0910",
            "Your verification code is \uFF14\uFF18\uFF12\uFF19\uFF11\uFF10",
            "Your verification code is \u0664\u0668\u0662\u0669\u0661\u0660"
        };
        for (String sample : otpSamples) {
            NotificationPrivacyFilter.FilterDecision decision = NotificationPrivacyFilter.evaluate(
                    new NotificationPrivacyFilter.NotificationInput(
                            "com.example.sms",
                            "Messages",
                            sample,
                            "",
                            "msg",
                            NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                            false,
                            true));
            check(!decision.allowed && decision.sensitivity == NotificationPrivacyFilter.Sensitivity.OTP_CODE,
                    "OTP sample must be redacted as OTP_CODE: " + sample);
        }

        String[] benignSamples = new String[] {
            "Your zip code is 94107",
            "Your promo code is A1B2C3",
            "Order A1B2C3 was sent. Verification code required at pickup.",
            "Verification code required at pickup. Order A1B2C3 has shipped.",
            "Your tracking code is A1B2C3",
            "Your tracking code is 482910",
            "A1B2C3 is your tracking code",
            "Your store discount code: A1B2C3",
            "One-time discount code: A1B2C3",
            "Your verification code is ready",
            "Your US zip code is 94107",
            "Use promo code 2026 for 20% off",
            "Your referral code is 8842",
            "Order #482910 has shipped",
            "Meet me at 1234 Main St at 7:30",
            "HTTP error code 5003 on staging",
            "Flight 482910 boarding at gate B12"
        };
        for (String sample : benignSamples) {
            NotificationPrivacyFilter.FilterDecision decision = NotificationPrivacyFilter.evaluate(
                    new NotificationPrivacyFilter.NotificationInput(
                            "com.example.sms",
                            "Messages",
                            sample,
                            "",
                            "msg",
                            NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                            false,
                            true));
            check(decision.allowed && decision.sensitivity == NotificationPrivacyFilter.Sensitivity.CLEAR,
                    "Benign sample must remain CLEAR: " + sample);
        }

        check(
                NotificationPrivacyFilter.classifyText("Pass\u00ADword reset requested")
                        == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                "soft-hyphen obfuscated password reset must classify as CREDENTIAL");
        check(
                NotificationPrivacyFilter.classifyText("Your backup code was used")
                        == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                "backup code must classify as CREDENTIAL");
        check(
                NotificationPrivacyFilter.classifyText("IBAN DE89370400440532013000 transfer initiated")
                        == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                "IBAN notification must classify as FINANCIAL");
        check(
                NotificationPrivacyFilter.classifyText("ATM withdrawal of $200.00 completed")
                        == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                "ATM withdrawal must classify as FINANCIAL");
        check(
                NotificationPrivacyFilter.classifyText("Low balance alert: balance is $14.20")
                        == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                "low balance must classify as FINANCIAL");

        for (String credPkg : new String[] {
            "com.android.credentialmanager",
            "com.android.vpndialogs",
            "com.android.certinstaller",
            "com.android.managedprovisioning",
            "com.samsung.android.samsungpass",
            "com.okta.android.auth"
        }) {
            check(
                    NotificationPrivacyFilter.classifyPackage(credPkg) == NotificationPrivacyFilter.Sensitivity.CREDENTIAL,
                    credPkg + " must classify as CREDENTIAL");
        }
        for (String finPkg : new String[] {
            "com.google.android.apps.nbu.paisa.user",
            "com.usbank.mobilebanking",
            "com.discover.mobile",
            "com.kraken.trade",
            "com.ledger.live",
            "com.\u200Bchase.sig.android"
        }) {
            check(
                    NotificationPrivacyFilter.classifyPackage(finPkg) == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                    finPkg + " must classify as FINANCIAL");
        }

        NotificationPrivacyFilter.FilterDecision unknownLocked = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.chat",
                        "Alex",
                        "Hello",
                        "",
                        "msg",
                        99,
                        true,
                        true));
        check(
                !unknownLocked.allowed && unknownLocked.sensitivity == NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE,
                "unknown visibility while device locked must fail closed");

        NotificationPrivacyFilter.FilterDecision negativeVisibility = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.chat",
                        "Alex",
                        "Hello",
                        "",
                        "msg",
                        -2,
                        false,
                        true));
        check(
                !negativeVisibility.allowed
                        && negativeVisibility.sensitivity == NotificationPrivacyFilter.Sensitivity.LOCKSCREEN_PRIVATE,
                "negative unknown visibility must fail closed");

        check(!NotificationPrivacyFilter.evaluate(new NotificationPrivacyFilter.NotificationInput(
                "com.example.chat", "Alex", "Hello", "", "msg", 2, false, true)).allowed,
                "unknown positive visibility must fail closed");
        for (String wallet : Set.of("ai.alphacompute.wallet", "ai.alphacompute.native.wallet")) {
            check(NotificationPrivacyFilter.classifyPackage(wallet) == NotificationPrivacyFilter.Sensitivity.FINANCIAL,
                    "wallet alerts must stay private across the suite migration");
        }

        NotificationPrivacyFilter.FilterDecision trimmedOptOut = NotificationPrivacyFilter.evaluate(
                new NotificationPrivacyFilter.NotificationInput(
                        "com.example.chat",
                        "Sam",
                        "Dinner at 7?",
                        "",
                        "msg",
                        NotificationPrivacyFilter.VISIBILITY_PUBLIC,
                        false,
                        true),
                Set.of("  com.example.chat  "));
        check(
                !trimmedOptOut.allowed && trimmedOptOut.sensitivity == NotificationPrivacyFilter.Sensitivity.OPTED_OUT,
                "whitespace-padded opted-out package must still match");
    }
}
