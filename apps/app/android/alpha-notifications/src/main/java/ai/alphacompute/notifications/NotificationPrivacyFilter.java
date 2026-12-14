package ai.alphacompute.notifications;

import java.text.Normalizer;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Fail-closed privacy classifier for incoming Android notifications.
 *
 * <p>Guarantees that 2FA/OTP codes, password managers, authenticators, banking/payment alerts,
 * lockscreen-private notifications, and owner-excluded packages are redacted before any local
 * LLM inference, cloud fallback, or digest persistence.
 */
public final class NotificationPrivacyFilter {
    /** Matches {@code android.app.Notification.VISIBILITY_SECRET}. */
    public static final int VISIBILITY_SECRET = -1;

    /** Matches {@code android.app.Notification.VISIBILITY_PRIVATE}. */
    public static final int VISIBILITY_PRIVATE = 0;

    /** Matches {@code android.app.Notification.VISIBILITY_PUBLIC}. */
    public static final int VISIBILITY_PUBLIC = 1;

    /** Privacy classification of one notification before anything reads its content. */
    public enum Sensitivity {
        CLEAR,
        OTP_CODE,
        CREDENTIAL,
        FINANCIAL,
        LOCKSCREEN_PRIVATE,
        OPTED_OUT
    }

    /** Normalized notification payload inspected by the privacy filter. */
    public static final class NotificationInput {
        public final String packageName;
        public final String title;
        public final String text;
        public final String bigText;
        public final String category;
        public final int visibility;
        public final boolean deviceLocked;
        public final boolean userUnlocked;

        public NotificationInput(
                String packageName,
                String title,
                String text,
                String bigText,
                String category,
                int visibility,
                boolean deviceLocked,
                boolean userUnlocked) {
            this.packageName = packageName == null ? "" : packageName.trim();
            this.title = title == null ? "" : title.trim();
            this.text = text == null ? "" : text.trim();
            this.bigText = bigText == null ? "" : bigText.trim();
            this.category = category == null ? "" : category.trim();
            this.visibility = visibility;
            this.deviceLocked = deviceLocked;
            this.userUnlocked = userUnlocked;
        }
    }

    /** Immutable result of fail-closed privacy screening. */
    public static final class FilterDecision {
        public final boolean allowed;
        public final Sensitivity sensitivity;
        public final String reason;

        public FilterDecision(boolean allowed, Sensitivity sensitivity, String reason) {
            this.allowed = allowed;
            this.sensitivity = sensitivity;
            this.reason = reason;
        }
    }

    private static final Set<String> CREDENTIAL_PACKAGE_TOKENS = Set.of(
            "1password", "onepassword", "bitwarden", "keepass", "proton.android.pass",
            "protonpass", "dashlane", "lastpass", "enpass", "nordpass", "roboform",
            "keychain", "authenticator", "authy", "duomobile", "yubico", "aegis", "2fas",
            "freeotp", "ente.auth", "permissioncontroller", "packageinstaller",
            "credentialmanager", "vpndialogs", "certinstaller", "managedprovisioning",
            "samsungpass", "okta.android", "pingid", "com.android.settings");

    private static final Set<String> FINANCIAL_PACKAGE_TOKENS = Set.of(
            "wallet", "bank", "chase", "wellsfargo", "bofa", "bankofamerica",
            "citibank", "citi.mobile", "amex", "americanexpress", "capitalone",
            "paypal", "venmo", "cashapp", "squareup.cash", "coinbase", "robinhood",
            "schwab", "fidelity", "vanguard", "stripe", "wise", "transferwise",
            "revolut", "monzo", "chime", "zelle", "metamask", "phantom",
            "com.google.android.apps.nbu.paisa",
            "com.usbank.", "com.pnc.", "com.discover.", "com.tdbank", "com.truist",
            "com.ally.", "com.sofi.", "com.etrade.", "com.kraken.", "com.binance.",
            "com.ledger.", "com.trezor.", "com.trustwallet", "com.exodus",
            "com.barclays.", "com.hsbc.", "com.santander.", "com.nubank",
            "com.klarna.", "com.affirm.", "com.creditkarma.", "com.mercury.",
            "com.brex.", "com.wealthfront", "com.betterment");

    private static final Pattern OTP_DIGITS_PATTERN = Pattern.compile(
            "(?:^|[^0-9A-Za-z])(?:[A-Za-z]-)?\\d{4,8}(?:$|[^0-9A-Za-z])|"
                    + "(?:^|[^0-9])\\d{3}[-\\s]\\d{3}(?:$|[^0-9])|"
                    + "(?:^|[^0-9])\\d{4}[-\\s]\\d{4}(?:$|[^0-9])");

    private static final Pattern GROUPED_OTP_PATTERN = Pattern.compile(
            "(?<![0-9a-zA-Z])[0-9](?:[ -]?[0-9]){3,7}(?![0-9a-zA-Z])");

    private static final String OTP_LABEL =
            "(?:(?:otp|2fa|mfa|totp)(?:\\s+code)?|passcode|(?:verification|security|login|"
                    + "sign[-\\s]?in|auth(?:entication)?|confirm(?:ation)?|access|recovery|backup|one[-\\s]?time)\\s+code)";

    private static final Pattern OTP_CONTEXT_PATTERN = Pattern.compile(
            "(?i)\\b(?:" + OTP_LABEL + "|one[-\\s]?time|"
                    + "do\\s+not\\s+share\\s+(?:this|your)\\s+code|"
                    + "enter\\s+(?:this|the)\\s+code|verify\\s+your\\s+(?:account|login|identity|phone|email|number|device))\\b");

    private static final String MIXED_OTP =
            "(?=[a-z-]{0,12}[0-9])(?=[0-9-]{0,12}[a-z])[a-z0-9](?:-?[a-z0-9]){3,11}";

    private static final Pattern OTP_DIRECT_PHRASE_PATTERN = Pattern.compile(
            "(?i)(?:(?-i:\\bG-\\d{6}\\b)|"
                    + "\\b(?:" + OTP_LABEL + "|your\\s+code)\\b(?:\\s+is\\b)?[\\s:=#-]+"
                    + "(?:(?:please\\s+)?(?:enter|use)\\s+(?:(?:the\\s+)?code[\\s:=#-]+)?)?" + MIXED_OTP + "\\b|"
                    + "\\b" + MIXED_OTP + "\\s+is\\s+your\\s+(?:" + OTP_LABEL + "|code)\\b|"
                    + "<#>\\s+.*?(?:(?:[A-Za-z]-)?\\d{4,8}|\\d{3}[-\\s]\\d{3}|\\d{4}[-\\s]\\d{4})|"
                    + "\\byour\\s+(?:(?!(?:zip|postal|area|promo|coupon|discount|tracking|referral|voucher|gift|dress|source|error|status|exit|country|dialing|bar|qr)\\b)[a-z0-9]+\\s+){0,2}code\\s*(?:is\\s*:?|[:])\\s*(?:[a-z]-)?(?:\\d{4,8}|\\d{3}[-\\s]\\d{3}|\\d{4}[-\\s]\\d{4})\\b|"
                    + "(?:^|[^0-9a-z])(?:[a-z]-)?(?:\\d{4,8}|\\d{3}[-\\s]\\d{3}|\\d{4}[-\\s]\\d{4})\\s+is\\s+your\\s+(?:(?!(?:zip|postal|area|promo|coupon|discount|tracking|referral|voucher|gift|dress|source|error|status|exit|country|dialing|bar|qr)\\b)[a-z0-9]+\\s+){0,2}code\\b|"
                    + "\\b(?:use|enter)\\s+(?:code\\s+)?(?:" + MIXED_OTP
                    + "|(?:[a-z]-)?(?:\\d{4,8}|\\d{3}[-\\s]\\d{3}|\\d{4}[-\\s]\\d{4}))\\s+(?:to\\s+(?:sign[-\\s]?in|log[-\\s]?in|verify|confirm|authenticate)|as\\s+your\\b)|"
                    + "\\b(?:one[-\\s]?time\\s+pin|(?:your\\s+)?pin\\s*(?:is\\s*:?|[:])\\s*\\d{4,8})\\b)");

    private static final Pattern PAIRING_URI_PATTERN = Pattern.compile(
            "(?i)(?:sgnl://(?:linkdevice|transfer)\\?|signalcaptcha://|tg://login\\?)");

    private static final Pattern CREDENTIAL_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(password\\s+reset|reset\\s+your\\s+password|temporary\\s+password|"
                    + "password\\s+changed|your\\s+password\\s+is|one[-\\s]?time\\s+password|"
                    + "recovery\\s+(?:code|phrase|key)|account\\s+recovery|backup\\s+codes?|"
                    + "seed\\s+phrase|private\\s+key|secret\\s+key|api\\s+key|access\\s+token|"
                    + "passkey|passphrase|authenticator\\s+code|magic\\s+link|"
                    + "approve\\s+(?:this\\s+)?(?:sign[-\\s]?in|log[-\\s]?in)|"
                    + "(?:login|sign[-\\s]?in)\\s+request|two[-\\s]?factor|credential\\s+manager)\\b");

    private static final Pattern FINANCIAL_CONTENT_PATTERN = Pattern.compile(
            "(?i)\\b(wire\\s+transfer|direct\\s+deposit|bank\\s+account|routing\\s+number|"
                    + "account\\s+number|account\\s+balance|low\\s+balance|overdraft|"
                    + "card\\s+ending\\s+in|card\\s+number|credit\\s+card|debit\\s+card|"
                    + "cvv|cvc|iban|pin\\s+(?:number|changed)|ssn|social\\s+security|"
                    + "fraud\\s+alert|suspicious\\s+charge|atm\\s+withdrawal|"
                    + "payment\\s+(?:sent|received|declined|authorized)|withdrawal|ach\\s+transfer|"
                    + "(?:payment|deposit(?:\\s+(?:received|of))?|balance)\\s*(?::\\s*)?(?:[+-]\\s*)?\\p{Sc}\\s*(?:[+-]\\s*)?\\d+|"
                    + "transaction\\s+alert|(?:(?:charge|transfer)\\s+of|balance\\s+is|deposited|withdrawn|charged|"
                    + "spent(?!\\s+\\d+(?:[.,]\\d+)?\\s*(?:seconds?|minutes?|hours?|days?|weeks?|months?|years?)\\b))"
                    + "\\s+(?:[+-]\\s*)?(?:\\p{Sc}\\s*(?:[+-]\\s*)?)?\\d+)\\b");

    private NotificationPrivacyFilter() {}

    /** Evaluates whether {@code input} may be summarized, failing closed on any sensitive signal. */
    public static FilterDecision evaluate(NotificationInput input) {
        return evaluate(input, Collections.emptySet());
    }

    /** Evaluates whether {@code input} may be summarized given the owner's opted-out packages. */
    public static FilterDecision evaluate(NotificationInput input, Set<String> optedOutPackages) {
        if (input == null || input.packageName.isEmpty()) {
            return new FilterDecision(false, Sensitivity.LOCKSCREEN_PRIVATE, "missing_input");
        }
        if (isPackageOptedOut(input.packageName, optedOutPackages)) {
            return new FilterDecision(false, Sensitivity.OPTED_OUT, "package_opted_out");
        }
        if (!input.userUnlocked) {
            return new FilterDecision(false, Sensitivity.LOCKSCREEN_PRIVATE, "user_locked");
        }
        if (input.visibility <= VISIBILITY_SECRET) {
            return new FilterDecision(false, Sensitivity.LOCKSCREEN_PRIVATE, "visibility_secret");
        }
        if (input.visibility > VISIBILITY_PUBLIC) {
            return new FilterDecision(false, Sensitivity.LOCKSCREEN_PRIVATE, "unknown_visibility");
        }
        if (input.deviceLocked && input.visibility != VISIBILITY_PUBLIC) {
            return new FilterDecision(false, Sensitivity.LOCKSCREEN_PRIVATE, "lockscreen_private");
        }
        final Sensitivity packageSensitivity = classifyPackage(input.packageName);
        if (packageSensitivity != Sensitivity.CLEAR) {
            return new FilterDecision(false, packageSensitivity, "sensitive_package");
        }
        final String combined = joinNonEmpty(input.title, input.text, input.bigText);
        final Sensitivity textSensitivity = classifyText(combined);
        if (textSensitivity != Sensitivity.CLEAR) {
            return new FilterDecision(false, textSensitivity, "sensitive_content");
        }
        return new FilterDecision(true, Sensitivity.CLEAR, "clear");
    }

    /** Classifies sensitivity from package identity alone. */
    public static Sensitivity classifyPackage(String packageName) {
        if (packageName == null || packageName.trim().isEmpty()) {
            return Sensitivity.LOCKSCREEN_PRIVATE;
        }
        final String normalized = normalizeText(packageName, false).toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return Sensitivity.LOCKSCREEN_PRIVATE;
        }
        if (containsAnyToken(normalized, CREDENTIAL_PACKAGE_TOKENS)) {
            return Sensitivity.CREDENTIAL;
        }
        if (containsAnyToken(normalized, FINANCIAL_PACKAGE_TOKENS)) {
            return Sensitivity.FINANCIAL;
        }
        return Sensitivity.CLEAR;
    }

    /** Classifies sensitivity from notification text or model output. */
    public static Sensitivity classifyText(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Sensitivity.CLEAR;
        }
        String canonical = Normalizer.normalize(text, Normalizer.Form.NFKC);
        final String stripped = normalizeText(canonical, false);
        final String spaced = normalizeText(canonical, true);
        if (stripped.isEmpty() && spaced.isEmpty()) {
            return Sensitivity.CLEAR;
        }
        final String alternate = stripped.equals(spaced) ? null : spaced;
        if (matchesEither(OTP_DIRECT_PHRASE_PATTERN, stripped, alternate)
                || (matchesEither(OTP_CONTEXT_PATTERN, stripped, alternate)
                    && (matchesEither(OTP_DIGITS_PATTERN, stripped, alternate)
                        || matchesEither(GROUPED_OTP_PATTERN, stripped, alternate)))) {
            return Sensitivity.OTP_CODE;
        }
        if (matchesEither(PAIRING_URI_PATTERN, stripped, alternate)
                || matchesEither(CREDENTIAL_CONTENT_PATTERN, stripped, alternate)) {
            return Sensitivity.CREDENTIAL;
        }
        return matchesEither(FINANCIAL_CONTENT_PATTERN, stripped, alternate)
                ? Sensitivity.FINANCIAL : Sensitivity.CLEAR;
    }

    private static boolean matchesEither(Pattern pattern, String text, String alternate) {
        return pattern.matcher(text).find() || (alternate != null && pattern.matcher(alternate).find());
    }

    /** Returns true when {@code text} contains OTP, credential, or financial indicators. */
    public static boolean isSensitiveText(String text) {
        return classifyText(text) != Sensitivity.CLEAR;
    }

    /** Returns true when {@code packageName} belongs to a protected credential or financial app. */
    public static boolean isSensitivePackage(String packageName) {
        return classifyPackage(packageName) != Sensitivity.CLEAR;
    }

    private static boolean isPackageOptedOut(String packageName, Set<String> optedOutPackages) {
        if (optedOutPackages == null || optedOutPackages.isEmpty()) {
            return false;
        }
        if (optedOutPackages.contains(packageName)) {
            return true;
        }
        final String normalizedTarget = normalizeText(packageName, false);
        for (String entry : optedOutPackages) {
            if (entry != null && normalizedTarget.equals(normalizeText(entry, false))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeText(String raw, boolean replaceHiddenWithSpace) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            final char ch = raw.charAt(i);
            final int type = Character.getType(ch);
            if (type == Character.FORMAT || type == Character.CONTROL || ch == '\u00AD') {
                if (replaceHiddenWithSpace || ch == '\n' || ch == '\r' || ch == '\t') {
                    sb.append(' ');
                }
                continue;
            }
            if (type == Character.DASH_PUNCTUATION || ch == '\u2212') {
                sb.append('-');
                continue;
            }
            if (Character.isWhitespace(ch) || Character.isSpaceChar(ch)) {
                sb.append(' ');
                continue;
            }
            if (ch > 127 && Character.isDigit(ch)) {
                final int digit = Character.digit(ch, 10);
                if (digit >= 0 && digit <= 9) {
                    sb.append((char) ('0' + digit));
                    continue;
                }
            }
            sb.append(ch);
        }
        return sb.toString().trim();
    }

    private static boolean containsAnyToken(String haystack, Set<String> tokens) {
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
}
