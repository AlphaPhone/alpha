// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"; spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import android.text.InputType;
import android.view.KeyEvent;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure policy checks mirroring spec/app/control/index.md and apps/agent/src/plugins/control.ts. */
public final class AlphaControlPolicy {
    /** Minimum interval between Tier-1 AccessibilityService.takeScreenshot() calls to avoid OS throttling. */
    public static final long TIER1_SCREENSHOT_MIN_INTERVAL_MS = 1_100L;

    /** Maximum operations allowed under one owner-approved lease. */
    public static final int MAX_LEASE_OPS = 12;

    /** Maximum nodes serialized per observation snapshot. */
    public static final int MAX_OBSERVED_NODES = 250;

    /** Foreground screen protection states matching spec/app/control/index.md. */
    public enum ScreenProtection {
        ScreenClear,
        ScreenLocked,
        SecureFlag,
        PrivateTab,
        SensitiveView
    }

    /** Capability tiers matching spec/app/control/index.md. */
    public enum ControlTier {
        TierNone,
        TierAccessibility,
        TierPrivileged
    }

    /** Hard-blocked packages that the agent may never observe or actuate. */
    public static final Set<String> BLOCKED_PACKAGES;

    /** Activity substring markers blocked inside packages such as Play Store and GMS. */
    public static final Map<String, List<String>> BLOCKED_ACTIVITY_SUBSTRINGS;
    public static final String FILES_PACKAGE = "ai.alphacompute.native.files";
    static final String FILES_ACTIVITY = "ai.alphacompute.nativeapp.files.FilesActivity";
    public static final String NATIVE_BROWSER_PACKAGE = "ai.alphacompute.native.browser";
    public static final String STANDALONE_BROWSER_PACKAGE = "ai.alphacompute.browser";

    private static final Set<String> BROWSER_DOM_OPS = Set.of(
        "browser_snapshot",
        "browser_click",
        "browser_fill",
        "browser_select",
        "browser_scroll",
        "browser_follow",
        "browser_guide"
    );

    /** Allowlisted keycode names mapped to Android KeyEvent constants. */
    public static final Map<String, Integer> ALLOWLISTED_KEY_CODES;

    private static final Pattern PACKAGE_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$");
    private static final Pattern ACRONYM_BOUNDARY = Pattern.compile("([A-Z]+)([A-Z][a-z])");
    private static final Pattern LOWER_UPPER_BOUNDARY = Pattern.compile("([a-z])([A-Z])");
    private static final Pattern LOWER_DIGIT_UPPER_BOUNDARY = Pattern.compile("([a-z])([0-9]+[A-Z])");
    private static final Pattern DIGIT_WORD_BOUNDARY = Pattern.compile("([0-9])([A-Z][a-z])");
    private static final Pattern NON_ALNUM = Pattern.compile("[^a-z0-9]+");
    private static final Set<String> FIREFOX_PACKAGES;
    private static final Set<String> BROWSER_PACKAGES;
    private static final Set<String> SYSTEM_SECURITY_OVERLAY_PACKAGES;
    private static final Set<String> SENSITIVE_EXACT_TOKENS;
    private static final List<String> SENSITIVE_EDITABLE_PHRASES;
    private static final List<String> SENSITIVE_DISPLAY_RESOURCE_PHRASES;
    private static final Set<String> SENSITIVE_DISPLAY_RESOURCE_TOKENS;

    static {
        Set<String> blocked = new HashSet<>();
        blocked.add("com.android.permissioncontroller");
        blocked.add("com.google.android.permissioncontroller");
        blocked.add("com.android.packageinstaller");
        blocked.add("com.google.android.packageinstaller");
        blocked.add("com.android.credentialmanager");
        blocked.add("com.android.vpndialogs");
        blocked.add("com.android.certinstaller");
        blocked.add("com.android.keychain");
        blocked.add("com.android.managedprovisioning");
        blocked.add("com.android.systemui");
        blocked.add("com.android.settings");
        blocked.add("com.google.android.apps.walletnfcrel");
        blocked.add("proton.android.pass");
        blocked.add("com.x8bit.bitwarden");
        blocked.add("com.onepassword.android");
        blocked.add("com.agilebits.onepassword");
        blocked.add("keepass2android.keepass2android");
        blocked.add("org.keepassxc.android");
        blocked.add("com.kunzisoft.keepass.free");
        blocked.add("com.kunzisoft.keepass.libre");
        blocked.add("com.lastpass.lpandroid");
        blocked.add("com.dashlane");
        blocked.add("com.nordpass.android.app.password.manager");
        blocked.add("com.google.android.apps.authenticator2");
        blocked.add("com.authy.authy");
        blocked.add("com.azure.authenticator");
        blocked.add("com.yubico.yubioath");
        blocked.add("com.beemdevelopment.aegis");
        blocked.add("ai.alphacompute.alphaphone");
        blocked.add("ai.alphacompute.calendar");
        blocked.add("ai.alphacompute.workflows");
        blocked.add("ai.alphacompute.wallet");
        blocked.add("ai.alphacompute.settings");
        blocked.add("ai.alphacompute.native.assistant");
        blocked.add("ai.alphacompute.native.calendar");
        blocked.add("ai.alphacompute.native.workflows");
        blocked.add("ai.alphacompute.native.wallet");
        blocked.add("ai.alphacompute.os.overlay");
        blocked.add("ai.alphacompute.os.settings");
        BLOCKED_PACKAGES = Collections.unmodifiableSet(blocked);

        Map<String, List<String>> activities = new HashMap<>();
        activities.put(FILES_PACKAGE, List.of("DriveActivity"));
        activities.put("com.android.vending", List.of("PurchaseActivity", "BillingActivity", "FinskyBilling", "AuthActivity", "VerifyApps"));
        activities.put("com.google.android.gms", List.of("Auth", "Account", "Credential", "Wallet", "TapAndPay", "Fido", "Security", "Lockscreen"));
        BLOCKED_ACTIVITY_SUBSTRINGS = Collections.unmodifiableMap(activities);

        Map<String, Integer> keys = new HashMap<>();
        keys.put("ENTER", KeyEvent.KEYCODE_ENTER);
        keys.put("DEL", KeyEvent.KEYCODE_DEL);
        keys.put("TAB", KeyEvent.KEYCODE_TAB);
        keys.put("ESCAPE", KeyEvent.KEYCODE_ESCAPE);
        keys.put("SPACE", KeyEvent.KEYCODE_SPACE);
        keys.put("BACK", KeyEvent.KEYCODE_BACK);
        keys.put("SEARCH", KeyEvent.KEYCODE_SEARCH);
        keys.put("DPAD_UP", KeyEvent.KEYCODE_DPAD_UP);
        keys.put("DPAD_DOWN", KeyEvent.KEYCODE_DPAD_DOWN);
        keys.put("DPAD_LEFT", KeyEvent.KEYCODE_DPAD_LEFT);
        keys.put("DPAD_RIGHT", KeyEvent.KEYCODE_DPAD_RIGHT);
        keys.put("DPAD_CENTER", KeyEvent.KEYCODE_DPAD_CENTER);
        ALLOWLISTED_KEY_CODES = Collections.unmodifiableMap(keys);

        Set<String> firefox = new HashSet<>();
        firefox.add("org.mozilla.firefox");
        firefox.add("org.mozilla.firefox_beta");
        firefox.add("org.mozilla.fenix");
        firefox.add("org.mozilla.focus");
        FIREFOX_PACKAGES = Collections.unmodifiableSet(firefox);

        Set<String> browsers = new HashSet<>(firefox);
        browsers.add(NATIVE_BROWSER_PACKAGE);
        browsers.add(STANDALONE_BROWSER_PACKAGE);
        browsers.add("com.android.chrome");
        browsers.add("com.chrome.beta");
        browsers.add("com.chrome.dev");
        browsers.add("com.chrome.canary");
        browsers.add("com.brave.browser");
        browsers.add("com.microsoft.emmx");
        browsers.add("com.sec.android.app.sbrowser");
        browsers.add("com.opera.browser");
        browsers.add("com.opera.mini.native");
        browsers.add("com.vivaldi.browser");
        browsers.add("com.duckduckgo.mobile.android");
        BROWSER_PACKAGES = Collections.unmodifiableSet(browsers);

        Set<String> overlays = new HashSet<>();
        overlays.add("com.android.permissioncontroller");
        overlays.add("com.google.android.permissioncontroller");
        overlays.add("com.android.packageinstaller");
        overlays.add("com.google.android.packageinstaller");
        overlays.add("com.android.credentialmanager");
        overlays.add("com.android.vpndialogs");
        overlays.add("com.android.certinstaller");
        overlays.add("com.android.keychain");
        SYSTEM_SECURITY_OVERLAY_PACKAGES = Collections.unmodifiableSet(overlays);

        Set<String> exactTokens = new HashSet<>();
        exactTokens.add("password");
        exactTokens.add("passwd");
        exactTokens.add("passcode");
        exactTokens.add("passphrase");
        exactTokens.add("passkey");
        exactTokens.add("pincode");
        exactTokens.add("otp");
        exactTokens.add("totp");
        exactTokens.add("2fa");
        exactTokens.add("mfa");
        exactTokens.add("cvv");
        exactTokens.add("cvc");
        exactTokens.add("ssn");
        exactTokens.add("iban");
        exactTokens.add("mnemonic");
        SENSITIVE_EXACT_TOKENS = Collections.unmodifiableSet(exactTokens);

        SENSITIVE_EDITABLE_PHRASES = List.of(
            "pin code",
            "enter pin",
            "your pin",
            "card pin",
            "security pin",
            "atm pin",
            "pin input",
            "pin field",
            "pin entry",
            "verification code",
            "one time code",
            "one time password",
            "security code",
            "auth code",
            "authentication code",
            "card number",
            "credit card",
            "debit card",
            "routing number",
            "account number",
            "bank account",
            "social security",
            "tax id",
            "seed phrase",
            "recovery phrase",
            "secret phrase",
            "private key",
            "secret key",
            "api key",
            "access token"
        );

        Set<String> displayTokens = new HashSet<>();
        displayTokens.add("otp");
        displayTokens.add("totp");
        displayTokens.add("2fa");
        displayTokens.add("cvv");
        displayTokens.add("cvc");
        displayTokens.add("ssn");
        displayTokens.add("iban");
        displayTokens.add("mnemonic");
        displayTokens.add("passcode");
        displayTokens.add("pincode");
        SENSITIVE_DISPLAY_RESOURCE_TOKENS = Collections.unmodifiableSet(displayTokens);

        SENSITIVE_DISPLAY_RESOURCE_PHRASES = List.of(
            "seed phrase",
            "recovery phrase",
            "secret phrase",
            "private key",
            "secret key",
            "card number",
            "routing number",
            "account number",
            "pin code"
        );
    }

    private AlphaControlPolicy() {}

    /** Whether {@code packageName} is a syntactically valid Android application package name. */
    public static boolean isValidPackageName(String packageName) {
        if (packageName == null) return false;
        String trimmed = packageName.trim();
        return trimmed.length() <= 160 && PACKAGE_PATTERN.matcher(trimmed).matches();
    }

    /** Whether {@code packageName} (with optional {@code activityName}) is hard-blocked from agent actuation. */
    public static boolean isBlockedTarget(String packageName, String activityName) {
        if (packageName == null) return true;
        String pkg = packageName.trim();
        if (pkg.isEmpty() || BLOCKED_PACKAGES.contains(pkg) || isEmergencySurface(pkg, activityName)) return true;
        List<String> restricted = BLOCKED_ACTIVITY_SUBSTRINGS.get(pkg);
        if (restricted == null || activityName == null) return false;
        String activity = activityName.trim().toLowerCase(Locale.ROOT);
        if (activity.isEmpty()) return false;
        for (String marker : restricted) {
            if (activity.contains(marker.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** An activity-specific exclusion cannot be checked from a package or widget alone. */
    public static boolean isBlockedObservation(String packageName, String activityName) {
        if (isBlockedTarget(packageName, activityName)) return true;
        String pkg = packageName.trim();
        if (FILES_PACKAGE.equals(pkg)) return !FILES_ACTIVITY.equals(activityName);
        return BLOCKED_ACTIVITY_SUBSTRINGS.containsKey(pkg)
            && (activityName == null || activityName.isBlank() || activityName.trim().startsWith("android."));
    }

    /** A known activity is part of the original source even when Android reuses the window ID. */
    public static boolean matchesObservedActivity(String expected, String actual) {
        return expected == null || expected.isBlank() || expected.equals(actual);
    }

    public static boolean isEmergencySurface(String packageName, String activityName) {
        return "com.android.emergency".equals(packageName) || "com.google.android.apps.safetyhub".equals(packageName)
            || (activityName != null && activityName.toLowerCase(Locale.ROOT).contains("emergency"));
    }

    /** Whether {@code rawUrl} is a valid HTTPS URL without embedded userinfo or control bytes. */
    public static boolean isValidHttpsUrl(String rawUrl) {
        if (rawUrl == null) return false;
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || trimmed.length() > 4_096 || trimmed.indexOf('\0') >= 0) return false;
        try {
            URI uri = URI.create(trimmed);
            return "https".equalsIgnoreCase(uri.getScheme())
                && uri.getHost() != null
                && !uri.getHost().isEmpty()
                && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /** Resolve an allowlisted keycode name to its Android KeyEvent integer code, or -1 if refused. */
    public static int resolveAllowlistedKeyCode(String name) {
        if (name == null) return -1;
        Integer code = ALLOWLISTED_KEY_CODES.get(name.trim().toUpperCase(Locale.ROOT));
        return code == null ? -1 : code;
    }

    /** Whether {@code packageName} is a GeckoView-based Firefox browser. */
    public static boolean isFirefoxPackage(String packageName) {
        return packageName != null && FIREFOX_PACKAGES.contains(packageName.trim());
    }

    /** Whether {@code packageName} is a supported browser that may expose private or incognito tabs. */
    public static boolean isBrowserPackage(String packageName) {
        return packageName != null && BROWSER_PACKAGES.contains(packageName.trim());
    }

    /** Whether {@code packageName} is Alpha's standalone native Android Browser. */
    public static boolean isNativeBrowserPackage(String packageName) {
        return packageName != null && NATIVE_BROWSER_PACKAGE.equals(packageName.trim());
    }

    /** Whether {@code opType} is an isolated-world native Browser DOM control operation. */
    public static boolean isBrowserDomOp(String opType) {
        return opType != null && BROWSER_DOM_OPS.contains(opType);
    }

    /** Whether {@code packageName} is an OS security overlay window (permissions, installer, credentials, VPN, certs). */
    public static boolean isSystemSecurityOverlayPackage(String packageName) {
        return packageName != null && (SYSTEM_SECURITY_OVERLAY_PACKAGES.contains(packageName.trim())
            || isEmergencySurface(packageName.trim(), null));
    }

    /** Detect private or incognito browsing windows across Firefox, Chrome, Brave, Edge, Opera, Vivaldi, and Samsung Internet. */
    public static boolean isPrivateBrowserWindow(String packageName, String windowTitle, boolean flagSecure) {
        if (!isBrowserPackage(packageName)) return false;
        if (flagSecure) return true;
        if (windowTitle == null) return false;
        String lower = windowTitle.toLowerCase(Locale.ROOT);
        return lower.contains("private browsing")
            || lower.contains("private tab")
            || lower.contains("incognito")
            || lower.contains("inprivate")
            || lower.contains("secret mode");
    }

    /** Whether an Android {@link InputType} bitmask indicates a password or numeric PIN input (including visible passwords). */
    public static boolean isSensitiveInputType(int inputType) {
        int inputClass = inputType & InputType.TYPE_MASK_CLASS;
        int variation = inputType & InputType.TYPE_MASK_VARIATION;
        if (inputClass == InputType.TYPE_CLASS_TEXT) {
            return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
        }
        if (inputClass == InputType.TYPE_CLASS_NUMBER) {
            return variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return false;
    }

    /**
     * Classify whether an accessibility node carries or collects sensitive credentials, OTP/2FA codes,
     * PINs, payment card details, banking identifiers, or recovery phrases and must be redacted and
     * excluded from automated actuation.
     */
    public static boolean isSensitiveField(
        boolean isPassword,
        boolean accessibilityDataSensitive,
        int inputType,
        boolean editable,
        String resourceId,
        String hintText,
        String contentDescription
    ) {
        if (isPassword || accessibilityDataSensitive || isSensitiveInputType(inputType)) {
            return true;
        }
        String shortId = extractResourceShortId(resourceId);
        if (editable) {
            if (isShortIdPinField(shortId)) return true;
            return matchesSensitiveMetadata(shortId, SENSITIVE_EXACT_TOKENS, SENSITIVE_EDITABLE_PHRASES)
                || matchesSensitiveMetadata(hintText, SENSITIVE_EXACT_TOKENS, SENSITIVE_EDITABLE_PHRASES)
                || matchesSensitiveMetadata(contentDescription, SENSITIVE_EXACT_TOKENS, SENSITIVE_EDITABLE_PHRASES);
        }
        return matchesSensitiveMetadata(shortId, SENSITIVE_DISPLAY_RESOURCE_TOKENS, SENSITIVE_DISPLAY_RESOURCE_PHRASES);
    }

    private static String extractResourceShortId(String resourceId) {
        if (resourceId == null || resourceId.isBlank()) return "";
        int slash = resourceId.lastIndexOf('/');
        return slash >= 0 && slash + 1 < resourceId.length() ? resourceId.substring(slash + 1) : resourceId;
    }

    private static boolean isShortIdPinField(String shortId) {
        String normalized = normalizeFieldTokens(shortId);
        if (normalized.isEmpty()) return false;
        if ("pin".equals(normalized)) return true;
        return normalized.startsWith("pin ") || normalized.endsWith(" pin") || normalized.contains(" pin ");
    }

    private static String normalizeFieldTokens(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String split = ACRONYM_BOUNDARY.matcher(raw).replaceAll("$1 $2");
        split = LOWER_UPPER_BOUNDARY.matcher(split).replaceAll("$1 $2");
        split = LOWER_DIGIT_UPPER_BOUNDARY.matcher(split).replaceAll("$1 $2");
        split = DIGIT_WORD_BOUNDARY.matcher(split).replaceAll("$1 $2");
        String lowered = split.toLowerCase(Locale.ROOT);
        return NON_ALNUM.matcher(lowered).replaceAll(" ").trim();
    }

    private static boolean matchesSensitiveMetadata(
        String raw,
        Set<String> exactTokens,
        List<String> phrases
    ) {
        String normalized = normalizeFieldTokens(raw);
        if (normalized.isEmpty()) return false;
        String[] tokens = normalized.split(" ");
        for (String token : tokens) {
            if (exactTokens.contains(token)) return true;
        }
        String padded = " " + normalized + " ";
        for (String phrase : phrases) {
            if (padded.contains(" " + phrase + " ")) return true;
        }
        return false;
    }

    /** Classify overall foreground screen protection in strict priority order. */
    public static ScreenProtection classifyScreenProtection(
        boolean keyguardLocked,
        boolean deviceLocked,
        boolean userUnlocked,
        boolean flagSecure,
        boolean privateTab,
        boolean sensitiveFocused
    ) {
        if (keyguardLocked || deviceLocked || !userUnlocked) return ScreenProtection.ScreenLocked;
        return classifyUnlockedScreen(flagSecure, privateTab, sensitiveFocused);
    }

    static ScreenProtection classifyUnlockedScreen(boolean flagSecure, boolean privateTab, boolean sensitiveFocused) {
        if (privateTab) return ScreenProtection.PrivateTab;
        if (flagSecure) return ScreenProtection.SecureFlag;
        if (sensitiveFocused) return ScreenProtection.SensitiveView;
        return ScreenProtection.ScreenClear;
    }

    /** Whether a screen capture is permitted at {@code nowElapsedMs} given the last capture timestamp and tier. */
    public static boolean isScreenshotAllowed(long lastShotElapsedMs, long nowElapsedMs, boolean privileged) {
        if (privileged) return true;
        if (lastShotElapsedMs <= 0L) return true;
        return nowElapsedMs - lastShotElapsedMs >= TIER1_SCREENSHOT_MIN_INTERVAL_MS;
    }

    /** Whether {@code opType} requires a live foreground snapshot match prior to dispatch. */
    public static boolean requiresSnapshot(String opType) {
        return opType != null
            && !"app_launch_package".equals(opType)
            && !"app_open_url".equals(opType)
            && !"app_functions_discover".equals(opType)
            && !"virtual_display_create".equals(opType)
            && !"virtual_display_release".equals(opType)
            && !"virtual_display_launch".equals(opType)
            && !"profile_preview".equals(opType)
            && !"profile_apply".equals(opType)
            && !"profile_restore".equals(opType);
    }
}
