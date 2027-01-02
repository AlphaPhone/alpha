package ai.alphacompute.ipc;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Least-privilege IPC authorization policy mapping each Alpha suite package to its allowed routes, slots, and capabilities. */
public final class AlphaSuitePolicy {
    public static final String SUITE_ACTIVITY = "ai.alphacompute.suiteapp.SuiteAppActivity";
    public static final String LOCAL_PII_PATH = "/api/alpha/privacy/local-pii";
    private static final String OVERLAY_PACKAGE = "ai.alphacompute.os.overlay";
    private static final String CONTROL_LEASE_PATH = "/api/alpha/control/lease";
    public static final String CALENDAR_REOPEN = "/api/alpha/calendar/reopen-reminder";
    public static final String CALENDAR_SYNC = "/api/calendar/sync-control";
    private static final String SETTINGS_PACKAGE = "ai.alphacompute.os.settings";
    private static final String CALENDAR_DAYS = "/api/alpha/calendar/reminder-days";
    private static final java.util.regex.Pattern DAYS_REQUEST = java.util.regex.Pattern.compile(
        CALENDAR_DAYS + "[?]from=([0-9]{4}-[0-9]{2}-[0-9]{2})&until=([0-9]{4}-[0-9]{2}-[0-9]{2})");
    private static final String NOTIFICATIONS_PATH = "/api/notifications";
    private static final String RESUME_PREFIX = "{\"resumeTakeover\":true,\"takeoverId\":\"";
    private static final String RESUME_SUFFIX = "\"}";
    private static final java.util.regex.Pattern TAKEOVER_ID = java.util.regex.Pattern.compile("[a-f0-9]{32}");
    private static final Set<String> READ_ONLY_SIGN_IN_METHODS = Set.of("status", "serviceInfo");
    private static final Set<String> MAIL_LEASE_SIGN_IN_METHODS = Set.of("upgradeMailLease", "cancelMailLeaseUpgrade");
    private static final Set<String> COMMUNICATIONS_BAR_APP_IDS = Set.of(
        "phone", "messages", "contacts", "native_phone", "native_messages", "native_contacts"
    );
    private static final Set<String> PRIV_PREFERENCE_WRITERS = Set.of(
        AlphaIpcContract.CORE_PACKAGE,
        "ai.alphacompute.settings",
        "ai.alphacompute.os.settings"
    );
    private static final Set<String> MAIL_LEASE_PACKAGES = Set.of(
        AlphaIpcContract.CORE_PACKAGE,
        "ai.alphacompute.settings",
        "ai.alphacompute.os.settings",
        "ai.alphacompute.inbox",
        "ai.alphacompute.native.inbox",
        "ai.alphacompute.calendar",
        "ai.alphacompute.native.calendar"
    );

    /** Per-package authorization rule parsed from the suite registry. */
    public record AppRule(
        String id,
        String view,
        String surface,
        String applicationId,
        Set<String> agentRoutePrefixes,
        Set<String> cloudRoutePrefixes,
        Set<String> secureStoreSlots,
        boolean imageOnly
    ) {
        public AppRule {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(surface, "surface");
            Objects.requireNonNull(applicationId, "applicationId");
            agentRoutePrefixes = Collections.unmodifiableSet(new HashSet<>(agentRoutePrefixes));
            cloudRoutePrefixes = Collections.unmodifiableSet(new HashSet<>(cloudRoutePrefixes));
            secureStoreSlots = Collections.unmodifiableSet(new HashSet<>(secureStoreSlots));
        }
    }

    private static final AlphaSuitePolicy DEFAULTS = buildDefaults();

    private final Map<String, AppRule> byPackage;
    private final Map<String, AppRule> byView;
    private final Map<String, AppRule> byId;

    private AlphaSuitePolicy(Map<String, AppRule> rulesByPackage) {
        Map<String, AppRule> pkgMap = new HashMap<>(rulesByPackage);
        Map<String, AppRule> viewMap = new HashMap<>();
        Map<String, AppRule> idMap = new HashMap<>();
        for (AppRule rule : pkgMap.values()) {
            idMap.put(rule.id(), rule);
            if (rule.view() != null && !rule.view().isEmpty()) {
                viewMap.put(rule.view(), rule);
            }
        }
        this.byPackage = Collections.unmodifiableMap(pkgMap);
        this.byView = Collections.unmodifiableMap(viewMap);
        this.byId = Collections.unmodifiableMap(idMap);
    }

    /** Built-in authoritative policy matching {@code apps/app/android/suite/apps.json}. */
    public static AlphaSuitePolicy defaults() {
        return DEFAULTS;
    }

    /** Parses a suite registry JSON document into an immutable policy table. */
    public static AlphaSuitePolicy fromJson(String json) {
        if (json == null || json.isBlank()) throw new IllegalArgumentException("Suite policy JSON is empty");
        try {
            JSONObject root = new JSONObject(json);
            if (root.optInt("schemaVersion", -1) != 1) {
                throw new IllegalArgumentException("Unsupported suite policy schemaVersion");
            }
            JSONArray apps = root.getJSONArray("apps");
            Map<String, AppRule> rules = new HashMap<>();
            for (int index = 0; index < apps.length(); index++) {
                JSONObject item = apps.getJSONObject(index);
                String id = requireNonEmpty(item, "id");
                String applicationId = requireNonEmpty(item, "applicationId");
                String surface = requireNonEmpty(item, "surface");
                String view = item.isNull("view") ? null : item.optString("view", null);
                Set<String> agentPrefixes = stringSet(item.optJSONArray("allowedAgentRoutePrefixes"));
                Set<String> cloudPrefixes = stringSet(item.optJSONArray("allowedCloudRoutePrefixes"));
                Set<String> slots = stringSet(item.optJSONArray("allowedSecureStoreSlots"));
                boolean imageOnly = item.optBoolean("imageOnly", false);
                if (rules.containsKey(applicationId)) {
                    throw new IllegalArgumentException("Duplicate applicationId: " + applicationId);
                }
                rules.put(applicationId, new AppRule(id, view, surface, applicationId, agentPrefixes, cloudPrefixes, slots, imageOnly));
            }
            if (!rules.containsKey(AlphaIpcContract.CORE_PACKAGE)) {
                throw new IllegalArgumentException("Suite policy must include " + AlphaIpcContract.CORE_PACKAGE);
            }
            return new AlphaSuitePolicy(rules);
        } catch (JSONException malformed) {
            throw new IllegalArgumentException("Malformed suite policy JSON", malformed);
        }
    }

    public boolean isKnownPackage(String packageName) {
        return packageName != null && byPackage.containsKey(packageName);
    }

    public AppRule ruleForPackage(String packageName) {
        return packageName == null ? null : byPackage.get(packageName);
    }

    /** Whether a suite app supplies its own bottom bar while Ask Alpha is resting. */
    public boolean ownsCommunicationsBar(String packageName) {
        AppRule rule = ruleForPackage(packageName);
        return rule != null && COMMUNICATIONS_BAR_APP_IDS.contains(rule.id());
    }

    // spec/app/shell/index.md, "Standalone Camera keeps the resting dock off its controls"
    public static boolean isStandaloneCamera(String packageName) {
        return AlphaIpcContract.NATIVE_CAMERA_PACKAGE.equals(packageName)
            || AlphaCameraCaptureHandoff.CAMERA_PACKAGE.equals(packageName);
    }

    public AppRule ruleForSuiteActivity(String packageName, String className) {
        AppRule rule = ruleForPackage(packageName);
        return rule != null && "app".equals(rule.surface()) && SUITE_ACTIVITY.equals(className) ? rule : null;
    }

    public AppRule ruleForView(String view) {
        return view == null ? null : byView.get(view);
    }

    public AppRule ruleForId(String id) {
        return id == null ? null : byId.get(id);
    }

    public Map<String, AppRule> allRules() {
        return byPackage;
    }

    /** Whether {@code packageName} may invoke the resident agent route {@code rawPath}. */
    public boolean isAgentRouteAllowed(String packageName, String rawPath) {
        AppRule rule = ruleForPackage(packageName);
        String normalized = normalizePath(rawPath);
        if (rule == null || normalized == null) return false;
        if (SETTINGS_PACKAGE.equals(packageName)
            && (normalized.equals(CALENDAR_SYNC) || normalized.startsWith(CALENDAR_SYNC + "/"))) return false;
        if (normalized.equals(CALENDAR_DAYS) || normalized.startsWith(CALENDAR_DAYS + "/")
            || normalized.equals(CALENDAR_REOPEN) || normalized.startsWith(CALENDAR_REOPEN + "/")) return false;
        if (normalized.equals(AlphaIpcContract.CONTROL_UPGRADE_ROUTE)
            || normalized.startsWith(AlphaIpcContract.CONTROL_UPGRADE_ROUTE + "/")) return false;
        if (normalized.equals(LOCAL_PII_PATH) || normalized.startsWith(LOCAL_PII_PATH + "/")) {
            return LOCAL_PII_PATH.equals(rawPath) && (AlphaIpcContract.CORE_PACKAGE.equals(packageName)
                || "ai.alphacompute.os.settings".equals(packageName) && rule.agentRoutePrefixes().contains(LOCAL_PII_PATH));
        }
        return matchesPrefix(normalized, rule.agentRoutePrefixes());
    }

    public static boolean isTakeoverId(String id) {
        return id != null && TAKEOVER_ID.matcher(id).matches();
    }

    public static byte[] controlResumeBody(String id) {
        if (!isTakeoverId(id)) throw new IllegalArgumentException("Invalid takeover id");
        return (RESUME_PREFIX + id + RESUME_SUFFIX).getBytes(StandardCharsets.UTF_8);
    }

    private static boolean isControlResumeBody(byte[] body) {
        if (body == null || body.length != RESUME_PREFIX.length() + 32 + RESUME_SUFFIX.length()) return false;
        String text = new String(body, StandardCharsets.US_ASCII);
        return text.startsWith(RESUME_PREFIX) && text.endsWith(RESUME_SUFFIX)
            && isTakeoverId(text.substring(RESUME_PREFIX.length(), text.length() - RESUME_SUFFIX.length()));
    }

    // spec/app/calendar/link.md, "Story: Disconnect Google from Calendar without leaving sync running"
    public static String calendarSyncBody(boolean pause, long revision) {
        if (revision < 0 || revision > 9_007_199_254_740_991L) throw new IllegalArgumentException("Invalid revision");
        String action = pause ? "pause" : "resume";
        return "{\"operation\":\"" + action + "\",\"expectedRevision\":" + revision
            + ",\"idempotencyKey\":\"alpha.calendar.link:" + action + ":" + revision + "\"}";
    }

    private static boolean calendarSyncChange(byte[] body) {
        if (body == null || body.length == 0 || body.length > 160) return false;
        String text = new String(body, StandardCharsets.US_ASCII);
        try {
            JSONObject request = new JSONObject(text);
            long revision = request.getLong("expectedRevision");
            return text.equals(calendarSyncBody("pause".equals(request.opt("operation")), revision));
        } catch (JSONException | IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean settingsCalendarSync(String packageName, String path) {
        return SETTINGS_PACKAGE.equals(packageName) && CALENDAR_SYNC.equals(path);
    }

    public boolean isAgentUnaryRequestAllowed(
        String packageName, String method, String path, byte[] inlineBody, boolean hasBodyDescriptor
    ) {
        String normalized = normalizePath(path);
        if (settingsCalendarSync(packageName, normalized)) {
            var rule = ruleForPackage(packageName);
            return rule != null && "os_settings".equals(rule.id()) && rule.agentRoutePrefixes().contains(CALENDAR_SYNC)
                && CALENDAR_SYNC.equals(path) && !hasBodyDescriptor
                && (("GET".equals(method) && (inlineBody == null || inlineBody.length == 0))
                    || ("POST".equals(method) && calendarSyncChange(inlineBody)));
        }
        if (CALENDAR_REOPEN.equals(normalized)) {
            var rule = ruleForPackage(packageName);
            return rule != null && "native_calendar".equals(rule.id()) && rule.agentRoutePrefixes().contains(CALENDAR_REOPEN)
                && CALENDAR_REOPEN.equals(path) && "POST".equals(method) && !hasBodyDescriptor
                && inlineBody != null && inlineBody.length > 0 && inlineBody.length <= 1024;
        }
        if (CALENDAR_DAYS.equals(normalized)) {
            var rule = ruleForPackage(packageName);
            if (rule == null || !"native_calendar".equals(rule.id()) || !rule.agentRoutePrefixes().contains(CALENDAR_DAYS)
                || !"GET".equals(method) || hasBodyDescriptor || (inlineBody != null && inlineBody.length != 0)) return false;
            var range = DAYS_REQUEST.matcher(path);
            if (!range.matches()) return false;
            try {
                var from = java.time.LocalDate.parse(range.group(1));
                var until = java.time.LocalDate.parse(range.group(2));
                return from.getYear() >= 1970 && from.isBefore(until) && until.toEpochDay() - from.toEpochDay() <= 92;
            } catch (java.time.format.DateTimeParseException invalidDate) {
                return false;
            }
        }
        if (LOCAL_PII_PATH.equals(normalized)) {
            int length = inlineBody == null ? 0 : inlineBody.length;
            return !hasBodyDescriptor && isAgentRouteAllowed(packageName, path)
                && (("GET".equals(method) && length == 0) || ("POST".equals(method) && length > 0 && length <= 1024));
        }
        if (OVERLAY_PACKAGE.equals(packageName) && CONTROL_LEASE_PATH.equals(normalized)) {
            return isKnownPackage(packageName)
                && "POST".equals(method)
                && CONTROL_LEASE_PATH.equals(path)
                && !hasBodyDescriptor
                && isControlResumeBody(inlineBody);
        }
        if (OVERLAY_PACKAGE.equals(packageName) && NOTIFICATIONS_PATH.equals(normalized)) {
            return isKnownPackage(packageName)
                && "GET".equals(method)
                && !hasBodyDescriptor
                && (inlineBody == null || inlineBody.length == 0);
        }
        return isAgentRouteAllowed(packageName, path);
    }

    /** Whether {@code packageName} may invoke the Alpha Cloud route {@code rawPath}. */
    public boolean isCloudRouteAllowed(String packageName, String rawPath) {
        AppRule rule = ruleForPackage(packageName);
        String normalized = normalizePath(rawPath);
        return rule != null && normalized != null && matchesPrefix(normalized, rule.cloudRoutePrefixes());
    }

    /** Whether {@code packageName} may access {@code slot} in {@code ElizaSecureStore}. */
    public boolean isSecureStoreSlotAllowed(String packageName, String slot) {
        AppRule rule = ruleForPackage(packageName);
        if (rule == null || slot == null || slot.isEmpty() || slot.length() > 256 || hasUnsafeChars(slot)) {
            return false;
        }
        for (String pattern : rule.secureStoreSlots()) {
            if ("*".equals(pattern)) return true;
            if (pattern.endsWith("*")) {
                String prefix = pattern.substring(0, pattern.length() - 1);
                if (slot.startsWith(prefix) && slot.length() > prefix.length()) return true;
            } else if (pattern.equals(slot)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code packageName} may execute agent lifecycle commands (start, stop, restart, recovery). */
    public boolean isLifecycleCommandAllowed(String packageName) {
        return packageName != null && PRIV_PREFERENCE_WRITERS.contains(packageName);
    }

    /** Whether {@code packageName} may update the agent's Google consent preferences. */
    public boolean isGoogleConsentAllowed(String packageName) {
        return packageName != null && PRIV_PREFERENCE_WRITERS.contains(packageName);
    }

    /** Whether {@code packageName} may read the currently active foreground app context snapshot. */
    public boolean isActiveContextReadAllowed(String packageName) {
        return AlphaIpcContract.CORE_PACKAGE.equals(packageName);
    }

    public boolean isImportedMessagesDraftPresenceAllowed(String packageName, String method) {
        AppRule messages = ruleForId("messages");
        return AlphaIpcContract.IMPORTED_MESSAGES_DRAFT_PRESENCE.equals(method)
            && messages != null && "app".equals(messages.surface()) && messages.applicationId().equals(packageName);
    }

    /** Whether {@code packageName} may invoke the named {@code ElizaSignIn} broker method. */
    public boolean isSignInMethodAllowed(String packageName, String method) {
        if (!isKnownPackage(packageName) || method == null || method.isEmpty()) return false;
        if (PRIV_PREFERENCE_WRITERS.contains(packageName)) return true;
        if (READ_ONLY_SIGN_IN_METHODS.contains(method)) return true;
        return MAIL_LEASE_SIGN_IN_METHODS.contains(method) && MAIL_LEASE_PACKAGES.contains(packageName);
    }

    /** Whether {@code packageName} may write or remove {@code key} in {@code AlphaPreferencesProvider}. */
    public boolean isSharedPreferenceWriteAllowed(String packageName, String key) {
        if (!isKnownPackage(packageName) || !AlphaIpcContract.isSharedPreferenceKey(key)) return false;
        if (AlphaIpcContract.KEY_INSTALL.equals(key)) return AlphaIpcContract.CORE_PACKAGE.equals(packageName);
        return PRIV_PREFERENCE_WRITERS.contains(packageName);
    }

    /** Validates and strips query from a request path, rejecting traversal, fragments, encoded delimiters, or control characters anywhere in {@code rawPath}. */
    public static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || rawPath.length() > 2048 || hasUnsafeChars(rawPath)) return null;
        if (rawPath.indexOf('#') >= 0) return null;
        int query = rawPath.indexOf('?');
        String path = query >= 0 ? rawPath.substring(0, query) : rawPath;
        if (!isSafeRawPath(path)) return null;
        String decoded = path;
        for (int pass = 0; pass < 3; pass++) {
            String next = decodePathPercentPass(decoded, pass == 0);
            if (next == null || !hasSafeSegments(next)) return null;
            if (next.equals(decoded)) return path;
            decoded = next;
        }
        return containsPercentHexPair(decoded) ? null : path;
    }

    private static boolean isSafeRawPath(String path) {
        if (!path.startsWith("/") || path.contains("\\") || path.contains("//") || path.indexOf(';') >= 0) {
            return false;
        }
        for (int index = 0; index < path.length(); index++) {
            char ch = path.charAt(index);
            if (ch <= 0x20 || ch == 0x7f) return false;
        }
        return hasSafeSegments(path);
    }

    private static boolean hasSafeSegments(String path) {
        if (path.contains("\\") || path.contains("//") || path.indexOf(';') >= 0
            || path.indexOf('?') >= 0 || path.indexOf('#') >= 0) {
            return false;
        }
        for (String segment : path.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) return false;
        }
        return true;
    }

    private static String decodePathPercentPass(String input, boolean strictSyntax) {
        int len = input.length();
        StringBuilder out = null;
        for (int index = 0; index < len; index++) {
            char ch = input.charAt(index);
            if (ch != '%') {
                if (out != null) out.append(ch);
                continue;
            }
            int hi = index + 1 < len ? hexDigit(input.charAt(index + 1)) : -1;
            int lo = index + 2 < len ? hexDigit(input.charAt(index + 2)) : -1;
            if (hi < 0 || lo < 0) {
                if (strictSyntax) return null;
                if (out != null) out.append(ch);
                continue;
            }
            int decodedByte = (hi << 4) | lo;
            if (decodedByte < 0x20 || decodedByte == 0x7f
                || decodedByte == '/' || decodedByte == '\\'
                || decodedByte == '?' || decodedByte == '#' || decodedByte == ';') {
                return null;
            }
            if (out == null) {
                out = new StringBuilder(len);
                out.append(input, 0, index);
            }
            out.append((char) decodedByte);
            index += 2;
        }
        return out == null ? input : out.toString();
    }

    private static boolean containsPercentHexPair(String value) {
        for (int index = 0; index + 2 < value.length(); index++) {
            if (value.charAt(index) == '%'
                && hexDigit(value.charAt(index + 1)) >= 0
                && hexDigit(value.charAt(index + 2)) >= 0) {
                return true;
            }
        }
        return false;
    }

    private static int hexDigit(char ch) {
        if (ch >= '0' && ch <= '9') return ch - '0';
        if (ch >= 'a' && ch <= 'f') return ch - 'a' + 10;
        if (ch >= 'A' && ch <= 'F') return ch - 'A' + 10;
        return -1;
    }

    private static boolean matchesPrefix(String normalizedPath, Set<String> prefixes) {
        for (String prefix : prefixes) {
            if ("*".equals(prefix)) return true;
            if (prefix.endsWith("/")) {
                if (normalizedPath.startsWith(prefix)) return true;
            } else if (normalizedPath.equals(prefix) || normalizedPath.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasUnsafeChars(String value) {
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch < 0x20 || ch == 0x7f) return true;
        }
        return false;
    }

    private static String requireNonEmpty(JSONObject obj, String key) throws JSONException {
        String value = obj.getString(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing required field: " + key);
        return value;
    }

    private static Set<String> stringSet(JSONArray array) throws JSONException {
        if (array == null) return Set.of();
        Set<String> result = new HashSet<>();
        for (int index = 0; index < array.length(); index++) {
            result.add(array.getString(index));
        }
        return result;
    }

    private static AlphaSuitePolicy buildDefaults() {
        Map<String, AppRule> rules = new HashMap<>();
        put(rules, "core", null, "overlay", AlphaIpcContract.CORE_PACKAGE,
            Set.of("*"), Set.of("*"), Set.of("*"), false);
        put(rules, "phone", "Phone", "app", "ai.alphacompute.phone",
            Set.of("/api/health", "/api/status", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), true);
        put(rules, "messages", "Messages", "app", "ai.alphacompute.messages",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft", "/api/views/", "/api/client-devices/"),
            Set.of(), Set.of("sms-draft:v2:*", "sms-outgoing:v2:device"), true);
        put(rules, "contacts", "Contacts", "app", "ai.alphacompute.contacts",
            Set.of("/api/health", "/api/status", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), true);
        put(rules, "browser", "Browser", "app", "ai.alphacompute.browser",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "inbox", "Inbox", "app", "ai.alphacompute.inbox",
            Set.of("/api/health", "/api/status", "/api/views/", "/api/client-devices/"),
            Set.of("/api/v1/user", "/api/v1/eliza/google/status", "/api/v1/eliza/google/accounts", "/api/v1/eliza/google/connect/initiate", "/api/v1/eliza/google/disconnect", "/api/v1/eliza/google/gmail/"),
            Set.of("inbox-saved-bodies"), false);
        put(rules, "telegram", "Telegram", "app", "ai.alphacompute.telegram",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft", "/api/telegram/account/", "/api/views/", "/api/client-devices/"), Set.of(), Set.of("messaging-sessions:telegram:v2"), false);
        put(rules, "slack", "Slack", "app", "ai.alphacompute.slack",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft", "/api/slack/", "/api/views/", "/api/client-devices/"), Set.of(), Set.of("messaging-sessions:slack:v2"), false);
        put(rules, "calendar", "Calendar", "app", "ai.alphacompute.calendar",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/calendar", "/api/approvals", "/api/notes/", "/api/views/", "/api/client-devices/"),
            Set.of("/api/v1/user", "/api/v1/eliza/google/status", "/api/v1/eliza/google/accounts", "/api/v1/eliza/google/calendar/"), Set.of(), false);
        put(rules, "clock", "Clock", "app", "ai.alphacompute.clock",
            Set.of("/api/health", "/api/status", "/api/alpha/clock", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "reminders", "Reminders", "app", "ai.alphacompute.reminders",
            Set.of("/api/health", "/api/status", "/api/alpha/reminders", "/api/scheduled-tasks", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "camera", "Camera", "app", AlphaCameraCaptureHandoff.CAMERA_PACKAGE,
            Set.of("/api/health", "/api/status", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "photos", "Photos", "app", "ai.alphacompute.photos",
            Set.of("/api/health", "/api/status", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "maps", "Maps", "app", "ai.alphacompute.maps",
            Set.of("/api/health", "/api/status", "/api/views/", "/api/client-devices/"),
            Set.of("/api/v1/user", "/api/v1/maps/"), Set.of(), false);
        put(rules, "notes", "Notes", "app", "ai.alphacompute.notes",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/notes/", "/api/alpha/notes/", "/api/views/", "/api/client-devices/"),
            Set.of(), Set.of("notes-draft:*", "notes-folders:*"), false);
        put(rules, "files", "Files", "app", "ai.alphacompute.files",
            Set.of("/api/health", "/api/status", "/api/notes/", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "workflows", "Workflows", "app", "ai.alphacompute.workflows",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/workflow/", "/api/triggers", "/api/scheduled-tasks", "/api/notifications", "/api/approvals", "/api/notes/", "/api/calendar", "/api/alpha/reminders", "/api/views/", "/api/client-devices/"),
            Set.of(), Set.of(), false);
        put(rules, "wallet", "Wallet", "app", "ai.alphacompute.wallet",
            Set.of("/api/health", "/api/status", "/api/wallet", "/api/approvals", "/api/views/", "/api/client-devices/"), Set.of(), Set.of(), false);
        put(rules, "settings", "Settings", "app", "ai.alphacompute.settings",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/approvals", "/api/notifications", "/api/conversations", "/api/agents", "/api/turns/", "/api/calendar", "/api/alpha/local-llm", "/api/views/", "/api/client-devices/"),
            Set.of("/api/v1/user", "/api/v1/referrals", "/api/v1/subscriptions/", "/api/v1/subscription/", "/api/v1/billing/", "/api/v1/eliza/google/accounts", "/api/v1/eliza/google/status",
                "/api/v1/eliza/google/connect/initiate", "/api/v1/eliza/google/disconnect"),
            Set.of(), false);
        put(rules, "native_assistant", null, "native", "ai.alphacompute.native.assistant",
            Set.of("/api/health", "/api/status", "/api/conversations", "/api/chat", "/api/alpha/control/state", "/api/alpha/notifications/status"), Set.of(), Set.of(), false);
        put(rules, "native_phone", null, "native", "ai.alphacompute.native.phone",
            Set.of("/api/health", "/api/status"), Set.of(), Set.of(), false);
        put(rules, "native_messages", null, "native", "ai.alphacompute.native.messages",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft"), Set.of(), Set.of(), false);
        put(rules, "native_notes", null, "native", "ai.alphacompute.native.notes",
            Set.of("/api/health", "/api/status", "/api/notes/state", "/api/notes/interact", "/api/notes/trash", "/api/notes/ask"), Set.of(), Set.of(), false);
        put(rules, "os_overlay", null, "native", OVERLAY_PACKAGE,
            Set.of("/api/health", "/api/status", "/api/conversations", "/api/chat", "/api/alpha/control/state", "/api/alpha/control/stop", "/api/alpha/notifications/status"), Set.of(), Set.of(), false);
        put(rules, "os_settings", null, "native", "ai.alphacompute.os.settings",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/alpha/local-llm", LOCAL_PII_PATH, CALENDAR_SYNC),
            Set.of("/api/v1/user", "/api/v1/referrals", "/api/v1/subscriptions/", "/api/v1/subscription/", "/api/v1/billing/", "/api/v1/eliza/google/accounts", "/api/v1/eliza/google/status",
                "/api/v1/eliza/google/connect/initiate", "/api/v1/eliza/google/disconnect"),
            Set.of(), false);
        put(rules, "native_contacts", null, "native", "ai.alphacompute.native.contacts",
            Set.of("/api/health", "/api/status"), Set.of(), Set.of(), false);
        put(rules, "native_browser", null, "native", "ai.alphacompute.native.browser",
            Set.of("/api/health", "/api/status", "/api/auth/me"), Set.of(), Set.of(), false);
        put(rules, "native_inbox", null, "native", "ai.alphacompute.native.inbox",
            Set.of("/api/health", "/api/status"),
            Set.of("/api/v1/user", "/api/v1/eliza/google/status", "/api/v1/eliza/google/accounts", "/api/v1/eliza/google/connect/initiate", "/api/v1/eliza/google/disconnect", "/api/v1/eliza/google/gmail/"),
            Set.of(), false);
        put(rules, "native_telegram", null, "native", "ai.alphacompute.native.telegram",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft", "/api/telegram/account"), Set.of(), Set.of(), false);
        put(rules, "native_slack", null, "native", "ai.alphacompute.native.slack",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft", "/api/slack"), Set.of(), Set.of(), false);
        put(rules, "native_signal", null, "native", "ai.alphacompute.native.signal",
            Set.of("/api/health", "/api/status", "/api/messages/reply-draft", "/api/signal/account"), Set.of(), Set.of(), false);
        put(rules, "native_calendar", null, "native", "ai.alphacompute.native.calendar",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/calendar", CALENDAR_DAYS, CALENDAR_REOPEN),
            Set.of("/api/v1/user", "/api/v1/eliza/google/status", "/api/v1/eliza/google/accounts", "/api/v1/eliza/google/calendar/"),
            Set.of(), false);
        put(rules, "native_clock", null, "native", "ai.alphacompute.native.clock",
            Set.of("/api/health", "/api/status", "/api/alpha/clock"), Set.of(), Set.of(), false);
        put(rules, "native_reminders", null, "native", "ai.alphacompute.native.reminders",
            Set.of("/api/health", "/api/status", "/api/alpha/reminders", "/api/scheduled-tasks"), Set.of(), Set.of(), false);
        put(rules, "native_camera", null, "native", AlphaIpcContract.NATIVE_CAMERA_PACKAGE,
            Set.of("/api/health", "/api/status"), Set.of(), Set.of(), false);
        put(rules, "native_photos", null, "native", "ai.alphacompute.native.photos",
            Set.of("/api/health", "/api/status"), Set.of(), Set.of(), false);
        put(rules, "native_maps", null, "native", "ai.alphacompute.native.maps",
            Set.of("/api/health", "/api/status"),
            Set.of("/api/v1/user", "/api/v1/maps/"),
            Set.of(), false);
        put(rules, "native_files", null, "native", "ai.alphacompute.native.files",
            Set.of("/api/health", "/api/status"),
            Set.of("/api/v1/eliza/google/accounts", "/api/v1/eliza/google/status", "/api/v1/eliza/google/drive/"),
            Set.of(), false);
        put(rules, "native_workflows", null, "native", "ai.alphacompute.native.workflows",
            Set.of("/api/health", "/api/status", "/api/auth/me", "/api/workflow/", "/api/triggers", "/api/scheduled-tasks", "/api/notifications", "/api/approvals", "/api/calendar", "/api/alpha/reminders"),
            Set.of(), Set.of(), false);
        put(rules, "native_wallet", null, "native", "ai.alphacompute.native.wallet",
            Set.of("/api/health", "/api/status", "/api/wallet", "/api/approvals"), Set.of(), Set.of(), false);
        return new AlphaSuitePolicy(rules);
    }

    private static void put(
        Map<String, AppRule> map,
        String id,
        String view,
        String surface,
        String applicationId,
        Set<String> agent,
        Set<String> cloud,
        Set<String> slots,
        boolean imageOnly
    ) {
        map.put(applicationId, new AppRule(id, view, surface, applicationId, agent, cloud, slots, imageOnly));
    }
}
