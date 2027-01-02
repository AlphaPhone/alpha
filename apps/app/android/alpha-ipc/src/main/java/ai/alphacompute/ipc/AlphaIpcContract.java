package ai.alphacompute.ipc;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import android.os.UserManager;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared IPC constants, authorities, actions, size limits, and signature verification for the Alpha OS app suite. */
public final class AlphaIpcContract {
    public static final int DOCK_NAV_MIN_DP = 24;
    public static final int DOCK_BOTTOM_MARGIN_DP = 8;
    public static final int DOCK_APP_BAR_CLEARANCE_DP = 64;
    public static final int DOCK_STOWED_TOUCH_HEIGHT_DP = 44;
    public static final int DOCK_SHADOW_TOP_DP = 8;
    public static final int DOCK_SHADOW_BOTTOM_DP = 10;
    public static final int DOCK_RING_DP = 2;
    public static final int DOCK_BAR_HEIGHT_DP = 58;
    public static final String CORE_PACKAGE = "ai.alphacompute.alphaphone";
    public static final String WORKFLOWS_PACKAGE = "ai.alphacompute.workflows";
    public static final String NATIVE_WORKFLOWS_PACKAGE = "ai.alphacompute.native.workflows";
    public static final String WORKFLOW_NOTICE_OPEN = CORE_PACKAGE + ".OPEN_WORKFLOW_NOTICE";
    public static final String WORKFLOW_NOTICE_ASK = CORE_PACKAGE + ".ASK_WORKFLOW_NOTICE";
    public static final String WORKFLOW_NOTICE_PREFIX = "alpha-workflow-notice:";
    public static final String NATIVE_BROWSER_PACKAGE = "ai.alphacompute.native.browser";
    public static final String NATIVE_CAMERA_PACKAGE = "ai.alphacompute.native.camera";
    public static final String CORE_RECORDS_ACTIVITY = CORE_PACKAGE + ".AlphaRecordsActivity";
    public static final String EXTRA_RECORDS_TICKET = "alpha.recordsTicket";
    public static final String RECORDS_REVIEW_PREFIX = "records-";
    public static final String RECORDS_RESTART_REQUIRED = "restart-phone";
    public static final String CORE_UPDATE_CONFIRMATION_ACTIVITY = CORE_PACKAGE + ".AlphaUpdateConfirmationActivity";
    public static final String EXTRA_UPDATE_ACTIVATION_ID = "alpha.updateActivationId";
    public static final String OS_OVERLAY_PACKAGE = "ai.alphacompute.os.overlay";
    public static final String IMPORTED_MESSAGES_DRAFT_PLUGIN = "AlphaImportedMessagesDraft";
    public static final String IMPORTED_MESSAGES_DRAFT_PRESENCE = "presence";
    public static final String PERMISSION_AGENT_IPC = "ai.alphacompute.permission.AGENT_IPC";

    public static final String ACTION_AGENT_BROKER = "ai.alphacompute.ipc.ACTION_AGENT_BROKER";
    public static final String REPLY_CHOICE_HEADER = "X-Alpha-Reply-Choice";
    public static final String ACTION_PLATFORM_BROKER = "ai.alphacompute.ipc.ACTION_PLATFORM_BROKER";
    public static final String ACTION_CONTEXT_REGISTRY = "ai.alphacompute.ipc.ACTION_CONTEXT_REGISTRY";

    public static final String CREDENTIAL_RETIRED = "alpha-credential-retired";
    public static final String CREDENTIAL_RETIRED_SCRIPT = "window.dispatchEvent(new Event('" + CREDENTIAL_RETIRED + "'))";

    public static final String ACTION_AGENT_OPEN = "ai.alphacompute.action.AGENT_OPEN";
    public static final String ACTION_STAGE_ATTACHMENT = "ai.alphacompute.action.STAGE_ATTACHMENT";
    public static final String ACTION_SETTINGS = "ai.alphacompute.action.SETTINGS";
    public static final String SCHEME_ALPHA = "alpha";

    public static final String EXTRA_CLAIM_ID = "alpha.claimId";
    public static final String EXTRA_TICKET = "alpha.ticket";
    public static final String EXTRA_OWNER_SCOPE = "alpha.ownerScope";
    public static final String EXTRA_OWNER_EPOCH = "alpha.epoch";
    public static final String EXTRA_REQUESTED_ELAPSED_MS = "alpha.requestedElapsedMs";
    public static final String EXTRA_NONCE = "alpha.nonce";
    public static final String EXTRA_PAYLOAD = "alpha.payload";
    public static final String EXTRA_CALLBACK = "alpha.callback";
    public static final String EXTRA_ATTACHMENT_KIND = "alpha.kind";
    public static final String EXTRA_ATTACHMENT_META = "alpha.meta";

    public static final String PREFERENCES_AUTHORITY = "ai.alphacompute.alphaphone.preferences";
    public static final String PREFERENCES_URI_STRING = "content://" + PREFERENCES_AUTHORITY;
    public static final String PREF_METHOD_GET = "get";
    public static final String PREF_METHOD_SET = "set";
    public static final String PREF_METHOD_REMOVE = "remove";
    public static final String PREF_METHOD_SNAPSHOT = "snapshot";
    public static final String PREF_ARG_VALUE = "value";
    public static final String LOCAL_PII_READ = "readLocalPii";
    public static final String LOCAL_PII_CHOOSE = "chooseLocalPii";
    public static final String CONTROL_UPGRADE_READ = "readMissingPhoneControls";
    public static final String CONTROL_UPGRADE_CONFIRM = "confirmMissingPhoneControls";
    public static final String CONTROL_UPGRADE_ERROR = "error";
    public static final String CONTROL_ACTIVITY_READ = "readPhoneControlActivity";
    public static final String CONTROL_ACTIVITY_DECIDE = "decidePhoneControlActivity";
    public static final String CONTROL_UPGRADE_ROUTE = "/api/client-devices/upgrade";
    public static final String PREF_RESULT_FOUND = "found";
    public static final String PREF_RESULT_OK = "ok";
    public static final String PREF_RESULT_PROPOSALS = "proposals";
    public static final String PREF_RESULT_SNAPSHOT = "snapshot";

    public static final String APPEARANCE_APPLY = "applyReviewedAppearance";
    public static final String APPEARANCE_CLAIM = "appearanceClaim";
    public static final String APPEARANCE_CONFIRMED = "confirmedTheme";
    public static final String KEY_APPEARANCE = "alpha.appearance";
    public static final String KEY_PREFERENCES = "alpha.preferences";
    public static final String KEY_TEXT_SCALE = "alpha.textScale";
    public static final String KEY_INSTALL = "alpha.install";
    public static final String KEY_AI_MODE = "alpha.aiMode";
    public static final String KEY_LLM_MODE = "alpha.llmMode";
    public static final String KEY_VOICE_MODE = "alpha.voiceMode";
    public static final String KEY_LLM_MODE_CHOSEN = "alpha.llmModeChosen";
    public static final String KEY_VOICE_MODE_CHOSEN = "alpha.voiceModeChosen";
    public static final String KEY_LOCAL_MODEL = "alpha.localModel";
    public static final String KEY_STORED_APPEARANCE = "alpha.appearance.v1";
    public static final String KEY_STORED_PREFERENCES = "alpha.browser.device.v1";

    public static final Set<String> SHARED_PREFERENCE_KEYS = Set.of(
        KEY_APPEARANCE,
        KEY_PREFERENCES,
        KEY_TEXT_SCALE,
        KEY_INSTALL,
        KEY_AI_MODE,
        KEY_LLM_MODE,
        KEY_VOICE_MODE,
        KEY_LLM_MODE_CHOSEN,
        KEY_VOICE_MODE_CHOSEN,
        KEY_LOCAL_MODEL
    );

    public static final Set<String> READABLE_PREFERENCE_KEYS = Set.of(
        KEY_APPEARANCE,
        KEY_PREFERENCES,
        KEY_TEXT_SCALE,
        KEY_INSTALL,
        KEY_AI_MODE,
        KEY_LLM_MODE,
        KEY_VOICE_MODE,
        KEY_LLM_MODE_CHOSEN,
        KEY_VOICE_MODE_CHOSEN,
        KEY_LOCAL_MODEL,
        KEY_STORED_APPEARANCE,
        KEY_STORED_PREFERENCES
    );

    public static final int INLINE_BODY_LIMIT_BYTES = 65_536;
    public static final int MAX_STREAM_CHUNK_BYTES = 32_768;
    public static final int MAX_CONTEXT_SNAPSHOT_BYTES = 32_768;
    public static final int MAX_SCREEN_CONTROLS = 80;
    public static final int MAX_RETAINED_BROWSER_PAGES = 8;
    public static final String REVIEWED_ROW_ROLE = "reviewed-row";
    public static final int MAX_INTENT_PAYLOAD_BYTES = 32_768;
    public static final int MAX_PFD_BODY_BYTES = 16 * 1024 * 1024;
    /** Leave space for the image data URL and JSON frame inside a single 256 KiB vault request. */
    public static final int MAX_CHAT_IMAGE_BYTES = 180 * 1024;
    public static final int MAX_CHAT_IMAGE_BASE64_CHARS = (MAX_CHAT_IMAGE_BYTES + 2) / 3 * 4;
    public static final long DEFAULT_CONTEXT_LEASE_MS = 30_000L;
    public static final long MAX_CONTEXT_LEASE_MS = 300_000L;

    public static final String FAIL_ROUTE_REFUSED = "RouteRefused";
    public static final String FAIL_TOO_LARGE = "TooLarge";
    public static final String FAIL_NOT_READY = "NotReady";
    public static final String FAIL_BROKEN = "Broken";
    public static final String FAIL_UNAUTHORIZED = "Unauthorized";

    public static final String CLOUD_NOT_LISTED = "not-listed";
    public static final String CLOUD_NOT_CONFIGURED = "not-configured";
    public static final String CLOUD_INVALID_REQUEST = "invalid-request";

    public static final String SECURE_DENIED = "denied";
    public static final String SECURE_UNAVAILABLE = "unavailable";

    private static final Pattern CONVERSATION_ID = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9_.:-]{0,255}");

    public static boolean isConversationId(String id) {
        return id != null && CONVERSATION_ID.matcher(id).matches();
    }

    public static final String SHEET_SUFFIX = " on the Ask Alpha sheet";
    private static final String SCREEN = " (?:(?:the current|the|this|my) )?screen";
    private static final Pattern EXPLICIT_SCREEN_READ = Pattern.compile(
        "(?i)(?:(?:(?:Please |Can you )?Describe|What (?:is|(?:do|can) you see) on|What['’]s on)" + SCREEN
            + "|Look at my screen|What (?:do|can) you see|What am I looking at)(?: right now)?[?.!]?"
    );
    private static final Pattern EDITABLE_FIELDS = Pattern.compile(
        "(?i)(?:please )?(?:(?:list|name|show) (?:the )?editable fields|(?:what|which) fields "
            + "(?:are editable|can (?:I|you) (?:fill(?: in)?|edit|type in)))(?: here| on" + SCREEN + ")?(?: right now)?[?.!]?"
    );
    private static final Pattern CONTROL_QUESTION = Pattern.compile(
        "(?i)(?:(?:please )?(?:list|name) (?:the )?(?:visible|available|enabled) (?:controls|buttons|fields)(?: here)?"
            + "|(?:what|which) (?:(?:controls|buttons|fields) (?:are (?:visible|available|enabled|shown)|can you see|can I (?:tap|press|use)|"
            + "(?:are (?:(?:visible|available|enabled|shown) )?on|can you see on|can I (?:tap|press|use) on)" + SCREEN + ")(?: here)?(?: right now)?"
            + "|(?:panel|screen|view) is (?:open|visible)(?: right now)?(?: and which fields are on it"
            + "|,? and what (?:is the (?:exact )?label of its (?:text )?field|are the (?:exact )?labels of its (?:text )?fields))?))[?.!]?"
    );

    private static final Pattern SCREEN_FOLLOW_UP = Pattern.compile(
        "(?i)(?:please )?(scroll (?:down|up)(?: *[-–—,.] *| (?:and|then) ))?"
            + "what else (?:is (?:visible )?on|can you see on) (?:(?:this|the|my) )?screen\\??"
    );
    private static final Pattern SELECTED_TAB_QUESTION = Pattern.compile(
        "(?i)(?:which|what) tab is (?:currently )?(?:selected|active)(?: (?:here|right now))?[?.!]?"
    );
    private static final Pattern OPEN_MENU_QUESTION = Pattern.compile(
        "(?i)(?:which|what) menu is (?:open|visible|in front)(?: right now)?[?.!]?"
    );
    private static final Pattern TIMER_PRESET_QUESTION = Pattern.compile(
        "(?i)(?:please )?(?:(?:which|what) (?:(?:timer )?preset durations|timer presets) (?:can I choose|are available)"
            + "|(?:list|name) (?:the )?(?:available )?(?:(?:timer )?preset durations|timer presets))(?: here)?[?.!]?"
    );

    private static final Pattern NAMED_SCREEN_REQUEST = Pattern.compile(
        "(?i:please )?(?:(?i:press|tap|click) (\\S.{0,119})|(?i:fill) (\\S.{0,119}?) (?i:with) (\\S.*))"
    );
    private static final Pattern POLITE_COMMAND = Pattern.compile("(?i)^(?:please[ ,]+|(?:can|could|would) you (?:please[ ,]+)?)");
    private static final Pattern FIELD_PREFIX = Pattern.compile(POLITE_COMMAND.pattern() + "(?=fill |type |enter )");
    private static final Pattern TYPED_FIELD_REQUEST = Pattern.compile("(?i)(?:type|enter) .+? in(?:to)? (?:the )?.{1,120} field[.!?]*");
    private static final Pattern SCREEN_REQUEST_BREAK = Pattern.compile("[\\p{Cc}\\p{Zl}\\p{Zp}]");
    private static final Pattern CHAT_PHRASE_PREFIX = Pattern.compile("^(?i:(?:please )?(?:press release|tap into|fill me in))\\b");

    private AlphaIpcContract() {}

    public static boolean isInteractiveAndUnlocked(Context context) {
        if (context == null) return false;
        try {
            PowerManager power = context.getSystemService(PowerManager.class);
            KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
            UserManager users = context.getSystemService(UserManager.class);
            return power != null && power.isInteractive()
                && keyguard != null && !keyguard.isKeyguardLocked() && !keyguard.isDeviceLocked()
                && users != null && users.isSystemUser() && users.isUserUnlocked()
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || users.isUserForeground());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Both forms of Message Alpha address the local sheet, including when the literal is invalid. */
    public static String localComposerDraft(String request) {
        String literal = localDraft(request, "Message Alpha");
        return literal == null ? localDraft(request, "Message Alpha" + SHEET_SUFFIX) : literal;
    }

    /** Remove a single courtesy prefix only from a field command, preserving its literal. */
    public static String localFieldCommand(String request) {
        return FIELD_PREFIX.matcher(request).replaceFirst("");
    }

    /** A local fill's exact literal, empty for a missing or invalid separator, null for a different request. */
    public static String localDraft(String request, String field) {
        String command = localFieldCommand(request.stripLeading());
        String prefix = "Fill " + field + " with";
        if (!command.regionMatches(true, 0, prefix, 0, prefix.length())) return null;
        int end = prefix.length();
        if (end == command.length()) return "";
        int separator = command.codePointAt(end);
        if (separator == ' ') return command.substring(end + 1);
        return Character.isLetter(separator) ? null : "";
    }

    public enum ScreenRead {
        NONE, CURRENT, WITH_SCROLL_REQUEST, CONTROLS, AVAILABLE_CONTROLS, FIELDS, AVAILABLE_FIELDS, BUTTONS, AVAILABLE_BUTTONS,
        SELECTED_TAB, OPEN_MENU, TIMER_PRESETS;

        public boolean forAnyApp() {
            return this != NONE && this != TIMER_PRESETS;
        }

        public boolean controlsOnly() {
            return this == CONTROLS || this == AVAILABLE_CONTROLS || this == SELECTED_TAB || this == OPEN_MENU
                || this == TIMER_PRESETS || role() != null;
        }

        public boolean enabledOnly() {
            return this == AVAILABLE_CONTROLS || this == AVAILABLE_FIELDS || this == AVAILABLE_BUTTONS || this == TIMER_PRESETS;
        }

        public String role() {
            return switch (this) {
                case FIELDS, AVAILABLE_FIELDS -> "field";
                case BUTTONS, AVAILABLE_BUTTONS -> "button";
                default -> null;
            };
        }

        public String reply(String outcome) {
            return this == WITH_SCROLL_REQUEST ? "I haven’t scrolled. " + outcome : outcome;
        }
    }

    public static boolean asksForScreenControls(String request) {
        ScreenRead read = screenRead(request);
        return read.controlsOnly() && read != ScreenRead.SELECTED_TAB && read != ScreenRead.TIMER_PRESETS;
    }

    public static ScreenRead screenRead(String request) {
        if (request == null) return ScreenRead.NONE;
        String command = request.trim();
        if (EXPLICIT_SCREEN_READ.matcher(command).matches()) return ScreenRead.CURRENT;
        if (EDITABLE_FIELDS.matcher(command).matches()) return ScreenRead.AVAILABLE_FIELDS;
        if (CONTROL_QUESTION.matcher(command).matches()) {
            String words = command.toLowerCase(Locale.ROOT);
            boolean enabled = words.contains("available") || words.contains("enabled") || words.contains("can i ");
            if (words.contains("field")) return enabled ? ScreenRead.AVAILABLE_FIELDS : ScreenRead.FIELDS;
            if (words.contains("buttons")) return enabled ? ScreenRead.AVAILABLE_BUTTONS : ScreenRead.BUTTONS;
            return enabled ? ScreenRead.AVAILABLE_CONTROLS : ScreenRead.CONTROLS;
        }
        if (command.length() > 160) return ScreenRead.NONE;
        if (SELECTED_TAB_QUESTION.matcher(command).matches()) return ScreenRead.SELECTED_TAB;
        if (OPEN_MENU_QUESTION.matcher(command).matches()) return ScreenRead.OPEN_MENU;
        if (TIMER_PRESET_QUESTION.matcher(command).matches()) return ScreenRead.TIMER_PRESETS;
        var followUp = SCREEN_FOLLOW_UP.matcher(command);
        if (!followUp.matches()) return ScreenRead.NONE;
        return followUp.group(1) == null ? ScreenRead.CURRENT : ScreenRead.WITH_SCROLL_REQUEST;
    }

    public static boolean isExplicitScreenRead(String request) {
        return screenRead(request).forAnyApp();
    }

    public static Matcher namedScreenRequest(String prompt) {
        if (prompt == null || SCREEN_REQUEST_BREAK.matcher(prompt).find() || CHAT_PHRASE_PREFIX.matcher(prompt).find()) return null;
        var match = NAMED_SCREEN_REQUEST.matcher(prompt);
        return match.matches() ? match : null;
    }

    public static boolean isTypedFieldRequest(String prompt) {
        return prompt != null && !SCREEN_REQUEST_BREAK.matcher(prompt).find()
            && TYPED_FIELD_REQUEST.matcher(POLITE_COMMAND.matcher(prompt).replaceFirst("")).matches();
    }

    // spec/app/assistant/reply.md, "A recognized tool block outside a fence becomes its card; inside a fence every line stays code"
    public static boolean isScreenCommandChoice(String value) {
        return value != null && (screenRead(value) != ScreenRead.NONE || namedScreenRequest(POLITE_COMMAND.matcher(value).replaceFirst("")) != null
            || isTypedFieldRequest(value) || localComposerDraft(value) != null);
    }

    /** Whether {@code key} is one of the writable shared cross-app preference keys. */
    public static boolean isSharedPreferenceKey(String key) {
        return key != null && SHARED_PREFERENCE_KEYS.contains(key);
    }

    /** Whether {@code key} may be read from {@code AlphaPreferencesProvider}, including stored preference keys. */
    public static boolean isReadablePreferenceKey(String key) {
        return key != null && READABLE_PREFERENCE_KEYS.contains(key);
    }

    /** Content URI for observing or addressing a specific shared preference key. */
    public static Uri preferenceKeyUri(String key) {
        return Uri.parse(PREFERENCES_URI_STRING).buildUpon().appendPath("kv").appendPath(key).build();
    }

    /** Resolves and signature-verifies the calling package for {@code callingUid} against {@code AlphaCore}. */
    public static String verifySameSignaturePackage(Context context, int callingUid, AlphaSuitePolicy policy) {
        if (context == null || policy == null || callingUid < 0) return null;
        PackageManager packages = context.getPackageManager();
        if (packages == null) return null;
        String[] names = packages.getPackagesForUid(callingUid);
        if (names == null || names.length == 0) return null;
        for (String name : names) {
            if (!policy.isKnownPackage(name)) continue;
            if (packages.checkSignatures(CORE_PACKAGE, name) == PackageManager.SIGNATURE_MATCH) {
                return name;
            }
        }
        return null;
    }

    /** Verifies that the calling app package itself shares the signing certificate of {@code AlphaCore}. */
    public static boolean hasSameSignatureAsCore(Context context) {
        if (context == null) return false;
        String ownPackage = context.getPackageName();
        PackageManager packages = context.getPackageManager();
        if (packages == null || ownPackage == null || ownPackage.isEmpty()) return false;
        return isSignatureMatchForCore(ownPackage, CORE_PACKAGE, packages.checkSignatures(ownPackage, CORE_PACKAGE));
    }

    /** Verifies that both the current app and {@code packageName} match the signing certificate of {@code AlphaCore}. */
    public static boolean hasCoreSignature(Context context, String packageName) {
        if (context == null || packageName == null || packageName.isEmpty()) return false;
        if (!hasSameSignatureAsCore(context)) return false;
        PackageManager packages = context.getPackageManager();
        return packages != null && packages.checkSignatures(CORE_PACKAGE, packageName) == PackageManager.SIGNATURE_MATCH;
    }

    /** Evaluates a {@link PackageManager#checkSignatures} result between {@code ownPackage} and {@code corePackage}. */
    public static boolean isSignatureMatchForCore(String ownPackage, String corePackage, int signatureResult) {
        if (ownPackage == null || ownPackage.isEmpty() || corePackage == null || corePackage.isEmpty()) {
            return false;
        }
        return signatureResult == PackageManager.SIGNATURE_MATCH;
    }
}
