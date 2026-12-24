package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.ipc.AlphaCalendarCompletionMailbox;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaMediaEnrollmentPlugin;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaSuitePolicyLoader;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.ipc.AlphaCalendarAvailability;
import ai.alphacompute.ipc.AlphaCalendarDelete;
import ai.alphacompute.ipc.AlphaCalendarEdit;
import ai.alphacompute.ipc.AlphaDialHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.SystemAudioControls;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import android.Manifest;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.AudioManager;
import android.net.Uri;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import android.provider.CallLog;
import android.provider.CalendarContract;
import android.provider.ContactsContract;
import android.provider.Telephony;
import android.telephony.PhoneNumberUtils;
import android.util.Log;
import android.widget.Toast;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Headless Core client-device enrollment and owner-reviewed proposal executor for Ask Alpha.
 *
 * <p>Enrolls this device with {@code /api/client-devices/*} using the shared hardware-backed
 * {@link AlphaMediaEnrollmentPlugin} key slot, attaches {@code x-eliza-device-*} headers to
 * Headless Core turns, and polls pending client-device proposals. A system control can skip
 * review only for a matching direct request while Ask before Alpha acts is off.
 * Headless Core never silently sends SMS or places calls.
 */
public final class AlphaHeadlessDeviceActionClient {
    private static final String TAG = "AlphaHeadlessDevAct";
    static final String DEVICE_ORIGIN = "https://device.alpha.invalid";
    static final String DEVICE_LABEL = "Alpha Phone";
    static final String HEADER_DEVICE_ID = "x-eliza-device-id";
    static final String HEADER_DEVICE_KEY = "x-eliza-device-key";
    static final String HEADER_DEVICE_CAPABILITIES = "x-eliza-device-capabilities";

    static final String CAP_SMS_COMPOSE_V1 = "sms.compose.v1";
    static final String CAP_SMS_COMPOSE_V2 = "sms.compose.v2";
    static final String CAP_MESSAGES_RECENT_READ_V1 = "messages.recent-read.v1";
    static final String CAP_SMS_LATEST_SENDER_V1 = "sms.latest-sender.v1";
    static final String CAP_SMS_LATEST_SENDER_V2 = "sms.latest-sender.v2";
    static final String CAP_PHONE_KEYPAD_V1 = "phone.keypad.v1";
    static final String CAP_PHONE_DIAL_V1 = "phone.dial.v1";
    static final String CAP_CONTACTS_LOOKUP_V1 = "contacts.lookup.v1";
    static final String CAP_VIEWS_TELEPHONY_V1 = "views.telephony.v1";
    static final String CAP_CALLS_RECENT_READ_V1 = "calls.recent-read.v1";
    static final String CAP_CONTACTS_SHOW_V1 = "contacts.show.v1";
    static final String CAP_CONTACTS_DRAFT_V1 = "contacts.draft.v1";
    static final String CAP_CONTACTS_WRITE_V1 = "contacts.write.v1";
    static final String CAP_CONTACTS_WRITE_V2 = "contacts.write.v2";
    static final String CAP_CALENDAR_DRAFT_V1 = "calendar.draft.v1";
    static final String CAP_CALENDAR_EDIT_DRAFT_V1 = "calendar.edit-draft.v1";
    static final String CAP_CALENDAR_DAY_READ_V1 = "calendar.day-read.v1";
    static final String CAP_CALENDAR_NEXT_READ_V1 = "calendar.next-read.v1";
    static final String CAP_CALENDAR_AVAILABILITY_READ_V1 = "calendar.availability-read.v1";
    static final String CAP_CALENDAR_LOCAL_EVENT_V1 = "calendar.local-event.v1";
    static final String CAP_DEVICE_NAMED_TARGET_V1 = "device.named-target.v1";
    static final String CAP_BROWSER_OPEN_NEW_TAB_V1 = "browser.open-new-tab.v1";
    static final String CAP_BROWSER_TABS_V1 = "browser.tabs.v1";
    static final String CAP_BROWSER_TABS_SHOW_V1 = "browser.tabs.show.v1";
    static final String CAP_BROWSER_FIND_V1 = "browser.find.v1";
    static final String CAP_BROWSER_HISTORY_V1 = "browser.history.v1";
    static final String CAP_BROWSER_SEARCH_V1 = "browser.search.v1";
    static final String CAP_BROWSER_OPEN_DIRECT_V1 = "browser.open-direct.v1";
    static final String CAP_CAMERA_CAPTURE_PHOTO_V1 = "camera.capture-photo.v1";
    static final String CAP_CAMERA_CAPTURE_LENS_V1 = "camera.capture-lens.v1";
    static final String CAP_FILES_BROWSER_V1 = "files.browser.v1";
    static final String CAP_PHOTOS_VIEW_V1 = "photos.view.v1";
    static final String CAP_PHOTOS_VIEW_NEWEST_V1 = "photos.view-newest.v1";
    static final String CAP_NOTES_ORGANIZE_V1 = "notes.organize.v1";
    static final String CAP_SYSTEM_CONTROLS_V1 = "system.controls.v1";
    static final String CAP_SCREEN_CONTROL = "screen.control.v1";
    static final String CAP_REMINDERS_LOCAL_RECORD_V1 = "reminders.local-record.v1";
    static final String CAP_REMINDERS_LOCAL_RECORD_V2 = "reminders.local-record.v2";
    static final Set<String> OWNER_CONTROL_CAPABILITIES = Set.of(CAP_NOTES_ORGANIZE_V1, CAP_SYSTEM_CONTROLS_V1);

    static final String ROUTE_CAPABILITIES = "/api/client-devices/capabilities";
    static final String ROUTE_CONTEXT = "/api/client-devices/context";
    static final String ROUTE_REGISTER = "/api/client-devices/register";
    static final String ROUTE_REVOKE = "/api/client-devices/revoke";
    static final String ROUTE_PROPOSALS = "/api/client-devices/proposals";
    static final String TRACKED_REVIEW_ID_PREFIX = "device-proposal:";
    static final String TRACKED_REVIEW_KIND = "device_action";
    static final String FILES_NOTICE = "files_notice";
    static final String NOT_DISPATCHED_CODE = "DEVICE_NOT_DISPATCHED";

    private static final long RPC_TIMEOUT_MS = 10_000L;
    private static final long CAMERA_CAPTURE_TIMEOUT_MS = 15_000L;
    private static final long ACTION_RECEIPT_TIMEOUT_MS = 5_000L;
    static final long CALENDAR_EDIT_RECEIPT_TIMEOUT_MS = 20_000L;
    private static final String SYSTEM_PREFS_NAME = "alpha_device_system_controls";
    private static final int[] TEXT_SIZE_STEPS = {75, 100, 115, 130, 150};
    private static final long DAY_MS = 86_400_000L;
    private static final int MAX_TRACKED_PROPOSALS = 128;
    private static final int MAX_CALL_ROWS = 20;
    private static final int MAX_MESSAGE_CONVERSATIONS = 12;
    private static final int MAX_TEXTS_PER_CONVERSATION = 20;
    private static final int MAX_DAY_EVENTS = 200;
    private static final int MAX_EDIT_CANDIDATES = 5;
    private static final int MAX_BUSY_INTERVALS = 200;
    private static final int MAX_TRANSPARENT_IGNORED = 200;
    private static final int MAX_CALENDAR_COUNT = 16;

    private static final Pattern HEX_64 = Pattern.compile("^[a-f0-9]{64}$");
    private static final Pattern PROPOSAL_ID_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$");
    private static final Pattern PHONE_NUMBER_PATTERN = Pattern.compile("^\\+?[0-9]{2,20}$");
    private static final Pattern THREAD_ID_PATTERN = Pattern.compile("^thread:[1-9][0-9]{0,17}$");
    private static final Pattern FOUR_DIGITS_PATTERN = Pattern.compile("^[0-9]{4}$");
    private static final Pattern CIVIL_DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    private static final DateTimeFormatter LOCAL_MINUTE_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
    private static final DateTimeFormatter ISO_MILLIS_UTC_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private static final Set<String> SUPPORTED_OPEN_VIEWS = Set.of(
        "home", "notes", "reminders", "browser", "calendar", "files", "photos",
        "camera", "maps", "inbox", "settings", "workflows", "phone", "messages", "contacts"
    );
    private static final Set<String> UNANSWERED_CALL_DIRECTIONS = Set.of("missed", "rejected", "blocked");
    private static final Set<String> VALID_CALL_DIRECTIONS = Set.of(
        "incoming", "outgoing", "missed", "rejected", "blocked", "voicemail", "other"
    );

    /** Minimal HTTP-over-UDS RPC seam carrying {@code x-eliza-device-*} headers. */
    @FunctionalInterface
    public interface Rpc {
        CompletableFuture<AgentChannel.Response> request(
            String method,
            String path,
            byte[] body,
            Map<String, Object> headers
        );
    }

    /** Key custody provider returning a 64-hex enrollment key for {@code slot}. */
    @FunctionalInterface
    public interface KeyProvider {
        String keyForSlot(String slot) throws Exception;
    }

    /** The contact a query resolved to: a phone number for telephony targets, the saved contact for a change or deletion. */
    public record ResolvedContact(String displayName, String phoneNumber, boolean ambiguous, SavedContact saved) {
        public ResolvedContact(String displayName, String phoneNumber, boolean ambiguous) {
            this(displayName, phoneNumber, ambiguous, null);
        }
    }

    /** One number or address of a contact and the Data row that holds it. */
    public record ContactValue(long rowId, String value) {}

    /** The one contact the owner reviews, as the phone held it when it was shown. */
    public record SavedContact(
        long contactId,
        long nameRawContactId,
        String displayName,
        List<ContactValue> phoneNumbers,
        List<ContactValue> emailAddresses
    ) {}

    // spec/app/contacts/agent.md, "A change is shown line by line, and a removed value never reads as kept"
    private record ContactValuesChange(List<ContactValue> removed, List<String> added, List<ContactValue> kept) {
        static ContactValuesChange phones(SavedContact contact, ContactUpdateOperation op) {
            return of(contact.phoneNumbers(), op.setPhoneNumbers(), op.addPhoneNumbers(), op.removePhoneNumbers(),
                AlphaHeadlessDeviceActionClient::digitsOnly, AlphaHeadlessDeviceActionClient::phoneDigitsMatch);
        }

        static ContactValuesChange emails(SavedContact contact, ContactUpdateOperation op) {
            return of(contact.emailAddresses(), op.setEmailAddresses(), op.addEmailAddresses(), op.removeEmailAddresses(),
                email -> email.trim().toLowerCase(Locale.ROOT), String::equals);
        }

        private static ContactValuesChange of(
            List<ContactValue> saved,
            List<String> set,
            List<String> add,
            List<String> remove,
            Function<String, String> key,
            BiPredicate<String, String> same
        ) {
            List<String> wanted = set != null ? set : add == null ? List.of() : add;
            List<ContactValue> removed = new ArrayList<>();
            List<ContactValue> kept = new ArrayList<>();
            for (ContactValue row : saved) {
                String held = key.apply(row.value());
                boolean drops = set != null
                    ? set.stream().noneMatch(value -> key.apply(value).equals(held))
                    : remove != null && remove.stream().anyMatch(value -> same.test(held, key.apply(value)));
                (drops ? removed : kept).add(row);
            }
            List<String> added = wanted.stream()
                .filter(value -> kept.stream().noneMatch(row -> key.apply(row.value()).equals(key.apply(value))))
                .toList();
            return new ContactValuesChange(removed, added, kept);
        }

        boolean isEmpty() {
            return removed.isEmpty() && added.isEmpty();
        }

        void describe(StringBuilder lines, String label) {
            removed.stream().map(ContactValue::value).distinct()
                .forEach(value -> lines.append("\nRemove ").append(label).append(": ").append(value));
            added.forEach(value -> lines.append("\nAdd ").append(label).append(": ").append(value));
            kept.stream().map(ContactValue::value).distinct()
                .forEach(value -> lines.append("\nKeep ").append(label).append(": ").append(value));
        }
    }

    /** Read-only contact resolver used to turn a contact query into a reviewable phone number. */
    @FunctionalInterface
    public interface ContactResolver {
        ResolvedContact resolve(String query);
    }

    /** Native Messages compose-draft launcher seam (always {@code userInitiatedSend = false}). */
    public interface ComposeLauncher {
        boolean isMessagesInstalled();
        boolean openComposeDraft(String phoneNumber, String recipientName, String body);
    }

    /** Visible owner-review UI callback; {@code choose} takes {@code null} when the owner made no choice. */
    @FunctionalInterface
    public interface ProposalReviewer {
        void review(String title, String detail, String approveLabel, String cancelLabel, Consumer<Boolean> choose);
    }

    /** Tracked owner-review UI callback carrying a stable server-backed {@code reviewId} and {@code kind}. */
    @FunctionalInterface
    public interface TrackedProposalReviewer {
        void review(
            String reviewId,
            String kind,
            String title,
            String detail,
            String approveLabel,
            String cancelLabel,
            Consumer<Boolean> choose
        );
    }

    /** Returns the stable overlay review identifier for a server-backed client-device proposal. */
    public static String reviewIdForProposal(String proposalId) {
        return TRACKED_REVIEW_ID_PREFIX + proposalId;
    }

    /** Active enrolled device identity and headers for the current agent serving epoch. */
    public record EnrollmentState(
        long servingEpoch,
        String agentId,
        String identityId,
        String enrollmentId,
        String key,
        List<String> capabilities,
        Map<String, Object> headers
    ) {}

    /** Supported client-device proposal operation types negotiated by Headless Core. */
    public sealed interface DeviceOperation permits
        SmsComposeOperation,
        PhoneKeypadOperation,
        PhoneDialOperation,
        OpenViewOperation,
        CallsReadRecentOperation,
        MessagesReadRecentOperation,
        SmsLatestSenderOperation,
        ContactShowOperation,
        ContactCreateOperation,
        ContactUpdateOperation,
        ContactDeleteOperation,
        CalendarCreateLocalOperation,
        CalendarEditLocalOperation,
        CalendarReadDayOperation,
        CalendarReadNextOperation,
        CalendarAvailabilityOperation,
        CalendarNamedDeleteOperation,
        BrowserNavigateOperation,
        BrowserSearchOperation,
        BrowserTabOperation,
        BrowserTabsShowOperation,
        BrowserFindOperation,
        BrowserHistoryOperation,
        CameraCapturePhotoOperation,
        FilesFilterOperation,
        FilesOpenOperation,
        FilesFolderCreateOperation,
        PhotosFilterOperation,
        PhotosOpenOperation,
        NotesFolderCreateOperation,
        NotesMoveOperation,
        NotesRestoreOperation,
        SystemVolumeOperation,
        SystemAppearanceOperation,
        SystemTextSizeOperation,
        ScreenPressOperation,
        ScreenFillOperation {
        String type();
    }

    /** Parsed {@code screen_press} operation targeting a visible screen control by label. */
    public record ScreenPressOperation(String label) implements DeviceOperation {
        @Override public String type() {
            return "screen_press";
        }
    }

    /** Parsed {@code screen_fill} operation targeting a visible editable field by label. */
    public record ScreenFillOperation(String label, String value) implements DeviceOperation {
        @Override public String type() {
            return "screen_fill";
        }
    }

    /** Deterministic outcome for {@code screen_press} and {@code screen_fill} execution. */
    public enum ScreenControlOutcome {
        APPLIED,
        NOT_FOUND,
        AMBIGUOUS,
        DISABLED,
        PROTECTED,
        UNCONFIRMED,
        UNAVAILABLE
    }

    /** Parsed {@code sms_compose} operation from a pending client-device proposal. */
    public record SmsComposeOperation(
        String targetKind,
        String targetValue,
        String body,
        boolean draft
    ) implements DeviceOperation {
        @Override public String type() {
            return "sms_compose";
        }

        public boolean isContactTarget() {
            return "contact".equals(targetKind);
        }

        public boolean opensConversation() {
            return draft && (body == null || body.isBlank());
        }
    }

    /** Parsed {@code phone_keypad} operation. */
    public record PhoneKeypadOperation(String number) implements DeviceOperation {
        @Override public String type() {
            return "phone_keypad";
        }
    }

    /** Parsed {@code phone_dial} operation (opens prefilled dialer; never places a silent call). */
    public record PhoneDialOperation(String targetKind, String targetValue) implements DeviceOperation {
        @Override public String type() {
            return "phone_dial";
        }

        public boolean isContactTarget() {
            return "contact".equals(targetKind);
        }
    }

    /** Parsed {@code open_view} operation. */
    public record OpenViewOperation(String view) implements DeviceOperation {
        @Override public String type() {
            return "open_view";
        }
    }

    /** Parsed {@code calls_read_recent} operation. */
    public record CallsReadRecentOperation(boolean missedOnly, String window) implements DeviceOperation {
        @Override public String type() {
            return "calls_read_recent";
        }
    }

    /** Parsed {@code messages_read_recent} operation. */
    public record MessagesReadRecentOperation(String window, boolean unreadOnly, String person) implements DeviceOperation {
        @Override public String type() {
            return "messages_read_recent";
        }
    }

    /** Parsed {@code sms_latest_sender} operation (v1 4-digit ending or v2 full address). */
    public record SmsLatestSenderOperation(boolean includeAddress) implements DeviceOperation {
        @Override public String type() {
            return "sms_latest_sender";
        }
    }

    /** Parsed {@code contact_show} operation. */
    public record ContactShowOperation(String query) implements DeviceOperation {
        @Override public String type() {
            return "contact_show";
        }
    }

    /** Parsed {@code contact_create} operation. */
    public record ContactCreateOperation(
        String displayName,
        List<String> phoneNumbers,
        List<String> emailAddresses
    ) implements DeviceOperation {
        @Override public String type() {
            return "contact_create";
        }
    }

    /** Parsed {@code contact_update} operation (v1 {@code set} and v2 {@code add}/{@code remove}). */
    public record ContactUpdateOperation(
        String query,
        String setDisplayName,
        List<String> setPhoneNumbers,
        List<String> setEmailAddresses,
        List<String> addPhoneNumbers,
        List<String> addEmailAddresses,
        List<String> removePhoneNumbers,
        List<String> removeEmailAddresses
    ) implements DeviceOperation {
        @Override public String type() {
            return "contact_update";
        }
    }

    /** Parsed {@code contact_delete} operation. */
    public record ContactDeleteOperation(String query) implements DeviceOperation {
        @Override public String type() {
            return "contact_delete";
        }
    }

    /** Parsed {@code calendar_create_local} draft operation. */
    public record CalendarCreateLocalOperation(
        String title,
        String description,
        String location,
        String start,
        String end,
        String timeZone
    ) implements DeviceOperation {
        @Override public String type() {
            return "calendar_create_local";
        }
    }

    /** Parsed {@code calendar_edit_local} operation. */
    public record CalendarEditLocalOperation(AlphaCalendarEdit edit) implements DeviceOperation {
        @Override public String type() {
            return "calendar_edit_local";
        }
    }

    /** Parsed {@code calendar_read_day} operation. */
    public record CalendarReadDayOperation(String date, Integer requestedDays) implements DeviceOperation {
        public int days() { return requestedDays == null ? 1 : requestedDays; }

        @Override public String type() {
            return "calendar_read_day";
        }
    }

    /** Parsed {@code calendar_read_next} operation. */
    public record CalendarReadNextOperation() implements DeviceOperation {
        @Override public String type() {
            return "calendar_read_next";
        }
    }

    /** Parsed {@code calendar_availability} operation. */
    public record CalendarAvailabilityOperation(AlphaCalendarAvailability window) implements DeviceOperation {
        @Override public String type() {
            return "calendar_availability";
        }
    }

    /** Parsed {@code calendar_named} delete operation (mandatory owner review + native Calendar delete confirmation). */
    public record CalendarNamedDeleteOperation(AlphaCalendarDelete request) implements DeviceOperation {
        @Override public String type() {
            return "calendar_named";
        }
    }

    /** Parsed {@code browser_navigate} operation (owner-reviewed HTTPS/HTTP browser navigation). */
    public record BrowserNavigateOperation(String url, boolean newTab) implements DeviceOperation {
        @Override public String type() {
            return "browser_navigate";
        }
    }

    /** Parsed {@code browser_search} operation (owner-reviewed browser search). */
    public record BrowserSearchOperation(String query, String site) implements DeviceOperation {
        @Override public String type() {
            return "browser_search";
        }
    }

    // spec/app/browser/index.md, "Story: Let the agent open a page"
    public sealed interface BrowserTabOperation extends DeviceOperation {
        default String target() { return null; }
        default boolean privateTab() { return false; }
    }

    public record BrowserNewTab(boolean privateTab) implements BrowserTabOperation {
        @Override public String type() { return "browser_tab_new"; }
    }

    public record BrowserSwitchTab(String target) implements BrowserTabOperation {
        @Override public String type() { return "browser_tab_switch"; }
    }

    public record BrowserCloseTab(String target) implements BrowserTabOperation {
        @Override public String type() { return "browser_tab_close"; }
    }

    public record BrowserTabsShowOperation() implements DeviceOperation {
        @Override public String type() { return "browser_tabs_show"; }
    }

    public record BrowserFindOperation(String text) implements DeviceOperation {
        @Override public String type() { return "browser_find"; }
    }

    public record BrowserHistoryOperation(String action) implements DeviceOperation {
        @Override public String type() { return "browser_history"; }
    }

    public record CameraCapturePhotoOperation(String lens) implements DeviceOperation {
        @Override public String type() {
            return "camera_capture_photo";
        }
    }

    public record FilesFilterOperation(String text, String kind, String folder) implements DeviceOperation {
        @Override public String type() {
            return "files_filter";
        }
    }

    public record FilesOpenOperation(String path, Integer shown) implements DeviceOperation {
        @Override public String type() {
            return "files_open";
        }
    }

    public record FilesFolderCreateOperation(String parent, String name) implements DeviceOperation {
        @Override public String type() {
            return "files_folder_create";
        }
    }

    public record PhotosFilterOperation(String text, String kind) implements DeviceOperation {
        @Override public String type() {
            return "photos_filter";
        }
    }

    public record PhotosOpenOperation(boolean newest, String kind, String id) implements DeviceOperation {
        @Override public String type() {
            return "photos_open";
        }
    }

    public record NotesFolderCreateOperation(String name) implements DeviceOperation {
        @Override public String type() {
            return "notes_folder_create";
        }
    }

    public record NotesMoveOperation(String noteId, String title, String folder) implements DeviceOperation {
        @Override public String type() {
            return "notes_move";
        }
    }

    public record NotesRestoreOperation(String noteId, String title) implements DeviceOperation {
        @Override public String type() {
            return "notes_restore";
        }
    }

    public record SystemVolumeOperation(String stream, String change, Integer percent) implements DeviceOperation {
        @Override public String type() {
            return "system_volume";
        }
    }

    public record SystemAppearanceOperation(String theme) implements DeviceOperation {
        @Override public String type() {
            return "system_appearance";
        }
    }

    public record SystemTextSizeOperation(String change, Integer percent) implements DeviceOperation {
        @Override public String type() {
            return "system_text_size";
        }
    }

    private record CameraCaptureResult(String mediaId, int width, int height) {
        static CameraCaptureResult read(AlphaHeadlessViewOpenHandler.ActionOpenReceipt receipt) {
            if (receipt == null || !receipt.switched() || receipt.errorCode() != null || receipt.resultJson() == null) {
                return null;
            }
            try {
                JSONObject result = new JSONObject(receipt.resultJson());
                if (result.opt("mediaId") instanceof String id && !id.isBlank()
                    && result.opt("width") instanceof Integer width && width > 0
                    && result.opt("height") instanceof Integer height && height > 0
                    && "image/jpeg".equals(result.opt("mime"))) {
                    return new CameraCaptureResult(id, width, height);
                }
            } catch (JSONException malformed) {
                return null;
            }
            return null;
        }

        static ExecutionOutcome failure(AlphaHeadlessViewOpenHandler.ActionOpenReceipt receipt) {
            if (receipt == null) return ExecutionOutcome.UNAVAILABLE;
            if (receipt.switched() || receipt.resultJson() != null || receipt.errorCode() == null) return ExecutionOutcome.UNKNOWN;
            return switch (receipt.errorCode()) {
                case "Declined" -> ExecutionOutcome.REJECTED_BY_OWNER;
                case "NotReady", "RouteRefused", "Unauthorized", "PermissionDenied", "TooLarge", "Protected" ->
                    ExecutionOutcome.UNAVAILABLE;
                default -> ExecutionOutcome.UNKNOWN;
            };
        }
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    public record PhoneOpen(ExecutionOutcome outcome, String handler) {
        static final PhoneOpen UNAVAILABLE = new PhoneOpen(ExecutionOutcome.UNAVAILABLE, null);
        static final PhoneOpen UNKNOWN = new PhoneOpen(ExecutionOutcome.UNKNOWN, null);

        static PhoneOpen dispatch(
            String installedPackage, String number, boolean dial, BooleanSupplier current,
            Supplier<AlphaHeadlessViewOpenHandler.ActionOpenReceipt> signed, BooleanSupplier system
        ) {
            if (!current.getAsBoolean() || (dial && number == null)) return UNAVAILABLE;
            if (installedPackage == null) {
                if (!dial || !system.getAsBoolean()) return UNAVAILABLE;
                return current.getAsBoolean() ? new PhoneOpen(ExecutionOutcome.APPLIED, Intent.ACTION_DIAL) : UNKNOWN;
            }
            var receipt = signed.get();
            if (receipt == null) return UNAVAILABLE;
            if (!current.getAsBoolean()) return UNKNOWN;
            if (!receipt.switched()) {
                if (receipt.resultJson() != null || receipt.errorCode() == null) return UNKNOWN;
                return switch (receipt.errorCode()) {
                    case "NotReady", "RouteRefused", "Unauthorized", "TooLarge" -> UNAVAILABLE;
                    default -> UNKNOWN;
                };
            }
            if (receipt.errorCode() != null || receipt.resultJson() == null) return UNKNOWN;
            try {
                JSONObject result = new JSONObject(receipt.resultJson());
                if (!"phone".equals(result.opt("view"))) return UNKNOWN;
                boolean exact = number == null ? result.length() == 1
                    : result.length() == 2 && "dial_prefill".equals(result.opt("action"));
                return exact ? new PhoneOpen(ExecutionOutcome.APPLIED, installedPackage) : UNKNOWN;
            } catch (JSONException malformed) {
                return UNKNOWN;
            }
        }
    }

    public record SystemVolumeResult(boolean ok, String stream, int percent, boolean muted) {
        public static SystemVolumeResult unavailable(String stream) {
            return new SystemVolumeResult(false, stream, 0, false);
        }

        static SystemVolumeResult observed(String stream, int level, int max, boolean muted) {
            int percent = (int) ((level * 100L + max / 2) / max);
            return new SystemVolumeResult(true, stream, percent, muted);
        }
    }

    public record SystemAppearanceResult(boolean ok, String theme) {
        public static SystemAppearanceResult unavailable() {
            return new SystemAppearanceResult(false, null);
        }
    }

    public record SystemTextSizeResult(boolean ok, int percent) {
        public static SystemTextSizeResult unavailable() {
            return new SystemTextSizeResult(false, 0);
        }
    }

    /** Pending client-device {@code sms_compose} proposal eligible for owner review. */
    public record PendingSmsProposal(
        String id,
        String digest,
        String enrollmentId,
        String expiresAt,
        SmsComposeOperation operation
    ) {}

    /** Pending client-device proposal across all supported Wave B operation types. */
    public record PendingDeviceProposal(
        String id,
        String digest,
        String enrollmentId,
        String expiresAt,
        DeviceOperation operation,
        boolean workflow,
        String requestMessageId,
        String installationId,
        CalendarOrigin calendarOrigin,
        ReadOrigin readOrigin,
        String originConversationId
    ) {
        public PendingDeviceProposal(
            String id, String digest, String enrollmentId, String expiresAt, DeviceOperation operation,
            boolean workflow, String requestMessageId, String installationId, CalendarOrigin calendarOrigin,
            ReadOrigin readOrigin
        ) {
            this(id, digest, enrollmentId, expiresAt, operation, workflow, requestMessageId, installationId,
                calendarOrigin, readOrigin, calendarOrigin != null ? calendarOrigin.conversationId()
                    : readOrigin != null ? readOrigin.conversationId() : "");
        }

        public PendingDeviceProposal(
            String id, String digest, String enrollmentId, String expiresAt, DeviceOperation operation,
            boolean workflow, String requestMessageId, String installationId
        ) {
            this(id, digest, enrollmentId, expiresAt, operation, workflow, requestMessageId, installationId, null, null, "");
        }

        public PendingDeviceProposal(
            String id, String digest, String enrollmentId, String expiresAt, DeviceOperation operation, boolean workflow
        ) {
            this(id, digest, enrollmentId, expiresAt, operation, workflow, "", "");
        }

        public PendingDeviceProposal(
            String id,
            String digest,
            String enrollmentId,
            String expiresAt,
            DeviceOperation operation
        ) {
            this(id, digest, enrollmentId, expiresAt, operation, false);
        }
    }

    /** Synchronous settlement outcome for deterministic testing and observability. */
    public enum ExecutionOutcome {
        APPLIED,
        REJECTED_BY_OWNER,
        NOT_FOUND,
        AMBIGUOUS,
        UNAVAILABLE,
        ABORTED,
        UNREVIEWED,
        UNKNOWN
    }

    public interface BoundAction {
        boolean current();
        ExecutionOutcome execute();
    }

    public interface FilesAction extends BoundAction {}

    /** Status codes for {@code contact_show} execution. */
    public enum ContactShowStatus {
        SHOWN,
        NOT_FOUND,
        UNAVAILABLE
    }

    /** Status codes for {@code contact_update} / {@code contact_delete} execution. */
    public enum ContactWriteStatus {
        SAVED,
        DELETED,
        NOT_FOUND,
        UNCHANGED,
        UNAVAILABLE,
        FAILED
    }

    /** Single call log row for {@code calls_read_recent}. */
    public record RecentCallItem(
        String direction,
        String name,
        String number,
        long dateEpochMs,
        String atLocalMinute,
        int durationSeconds
    ) {}

    /** Result of {@code calls_read_recent} execution. */
    public record CallsReadResult(
        String status,
        String readAt,
        List<RecentCallItem> calls,
        boolean truncated
    ) {
        public static CallsReadResult read(String readAt, List<RecentCallItem> calls, boolean truncated) {
            return new CallsReadResult("read", readAt, calls == null ? List.of() : List.copyOf(calls), truncated);
        }

        public static CallsReadResult denied() {
            return new CallsReadResult("denied", null, List.of(), false);
        }

        public static CallsReadResult unavailable() {
            return new CallsReadResult("unavailable", null, List.of(), false);
        }
    }

    /** Single SMS entry for {@code messages_read_recent}. */
    public record RecentTextItem(
        String direction,
        String atLocalMinute,
        boolean unread,
        String body
    ) {}

    /** Single conversation bucket for {@code messages_read_recent}. */
    public record RecentConversationItem(
        String participant,
        List<RecentTextItem> texts,
        boolean more
    ) {}

    /** Result of {@code messages_read_recent} execution. */
    public record MessagesReadResult(
        String status,
        String nowLocalMinute,
        String sinceLocalMinute,
        List<RecentConversationItem> conversations,
        boolean more
    ) {
        public static MessagesReadResult read(
            String nowLocalMinute,
            String sinceLocalMinute,
            List<RecentConversationItem> conversations,
            boolean more
        ) {
            return new MessagesReadResult(
                "read",
                nowLocalMinute,
                sinceLocalMinute,
                conversations == null ? List.of() : List.copyOf(conversations),
                more
            );
        }

        public static MessagesReadResult notFound() {
            return new MessagesReadResult("not-found", null, null, List.of(), false);
        }

        public static MessagesReadResult ambiguous() {
            return new MessagesReadResult("ambiguous", null, null, List.of(), false);
        }

        public static MessagesReadResult unavailable() {
            return new MessagesReadResult("unavailable", null, null, List.of(), false);
        }
    }

    /** Result of {@code sms_latest_sender} execution. */
    public record LatestSenderResult(
        String status,
        String numberEnding,
        String address,
        String threadId
    ) {
        public static LatestSenderResult foundEnding(String fourDigits) {
            return new LatestSenderResult("found", fourDigits, null, null);
        }

        public static LatestSenderResult foundAddress(String address, String threadId) {
            return new LatestSenderResult("found", null, address, threadId);
        }

        public static LatestSenderResult empty() {
            return new LatestSenderResult("empty", null, null, null);
        }

        public static LatestSenderResult senderUnavailable() {
            return new LatestSenderResult("sender-unavailable", null, null, null);
        }

        public static LatestSenderResult unavailable() {
            return new LatestSenderResult("unavailable", null, null, null);
        }
    }

    /** Calendar event summary matching Quint {@code DayEvent}. */
    public record CalendarDayEvent(
        String title,
        String startIso,
        String endIso,
        boolean allDay
    ) {}

    /** Result of {@code calendar_read_day} execution. */
    public record CalendarDayReadResult(
        String status,
        String timeZone,
        boolean complete,
        List<CalendarDayEvent> events
    ) {}

    /** Upcoming or ongoing next calendar event matching Quint {@code NextEvent}. */
    public record CalendarNextEvent(
        String title,
        String startIso,
        String endIso,
        boolean allDay,
        String timing,
        String timeZone
    ) {}

    /** Result of {@code calendar_read_next} execution. */
    public record CalendarNextReadResult(
        boolean available,
        String windowStartIso,
        String windowEndIso,
        String timeZone,
        CalendarNextEvent event
    ) {
        public static CalendarNextReadResult unavailable() {
            return new CalendarNextReadResult(false, null, null, null, null);
        }
    }

    /** Injectable device-action execution seam for deterministic JVM tests and live Android execution. */
    public interface DeviceActionExecutor {
        boolean isAppInstalled(String appKey);

        default boolean supportsViewOpen() {
            return false;
        }

        default boolean supportsTelephonyReads() {
            return false;
        }

        default boolean supportsContactWrites() {
            return false;
        }

        default boolean supportsCalendarReads() {
            return false;
        }

        default boolean currentCalendarSession(AlphaAgentService.Session session) {
            return false;
        }

        default Instant now() {
            return Instant.now();
        }

        default ZoneId timeZone() {
            return ZoneId.systemDefault();
        }

        boolean openComposeDraft(String phoneNumber, String recipientName, String body);

        default PhoneOpen openPhone(String number, boolean dial, long servingEpoch) {
            return PhoneOpen.UNAVAILABLE;
        }

        default boolean openView(String viewName) {
            return false;
        }

        default CallsReadResult readRecentCalls(boolean missedOnly, String window) {
            return CallsReadResult.unavailable();
        }

        default MessagesReadResult readRecentMessages(String window, boolean unreadOnly, String person) {
            return MessagesReadResult.unavailable();
        }

        default LatestSenderResult readLatestSmsSender(boolean includeAddress) {
            return LatestSenderResult.unavailable();
        }

        default ContactShowStatus showContact(String query) {
            return ContactShowStatus.UNAVAILABLE;
        }

        default boolean openContactCreateDraft(String displayName, List<String> phoneNumbers, List<String> emailAddresses) {
            return false;
        }

        default ResolvedContact findContact(String query) {
            return null;
        }

        default ContactWriteStatus updateContact(ContactUpdateOperation op, SavedContact contact) {
            return ContactWriteStatus.UNAVAILABLE;
        }

        default ContactWriteStatus deleteContact(SavedContact contact) {
            return ContactWriteStatus.UNAVAILABLE;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt openCalendarCreateDraft(
            CalendarCreateLocalOperation op, long servingEpoch
        ) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt editLocalCalendarEvent(
            CalendarEditLocalOperation op, long servingEpoch
        ) {
            return null;
        }

        default CalendarDayReadResult readCalendarDay(String date, int days, long epoch) {
            return null;
        }

        default CalendarNextReadResult readCalendarNext(long epoch) {
            return CalendarNextReadResult.unavailable();
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt reviewAvailability(AlphaCalendarAvailability window, long epoch) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt deleteLocalCalendarEvent(AlphaCalendarDelete request, long epoch) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt openBrowserUrl(String url, boolean newTab, long epoch) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt searchBrowser(String query, String site, long epoch) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt showBrowserTabs(long epoch) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt findInBrowser(String text, long epoch) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt browserHistory(String action, long epoch) {
            return null;
        }

        default boolean supportsSystemControls() {
            return false;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt capturePhoto(String lens, long servingEpoch) {
            return null;
        }

        default FilesAction prepareFiles(DeviceOperation operation, long epoch, boolean reviewed) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt filterPhotos(PhotosFilterOperation op) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt openPhoto(PhotosOpenOperation op) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt createNotesFolder(NotesFolderCreateOperation op) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt moveNote(NotesMoveOperation op) {
            return null;
        }

        default AlphaHeadlessViewOpenHandler.ActionOpenReceipt restoreNote(NotesRestoreOperation op) {
            return null;
        }

        default SystemVolumeResult applySystemVolume(SystemVolumeOperation op) {
            return SystemVolumeResult.unavailable(op.stream());
        }

        default SystemAppearanceResult applySystemAppearance(SystemAppearanceOperation op, long epoch, BooleanSupplier current) {
            return SystemAppearanceResult.unavailable();
        }

        default SystemTextSizeResult applySystemTextSize(SystemTextSizeOperation op, long epoch, BooleanSupplier current) {
            return SystemTextSizeResult.unavailable();
        }

        default ScreenControlOutcome pressScreenControl(String label) {
            return ScreenControlOutcome.UNAVAILABLE;
        }

        default ScreenControlOutcome fillScreenControl(String label, String value) {
            return ScreenControlOutcome.UNAVAILABLE;
        }
    }

    record BrowserTurn(long epoch, AlphaFilesReply.Mode mode, String words, Function<BrowserTabOperation, BoundAction> bind) {
        boolean eligible() {
            return mode == AlphaFilesReply.Mode.TYPED || mode == AlphaFilesReply.Mode.SPOKEN;
        }

        boolean admits(EnrollmentState state, PendingDeviceProposal proposal, AlphaFilesReply terminal, Instant now) {
            var authority = terminal.actions().get(proposal.id());
            if (mode == AlphaFilesReply.Mode.NONE || terminal.actions().size() != 1 || terminal.messageId().isBlank()
                || (authority != AlphaFilesReply.Authority.DIRECT && authority != AlphaFilesReply.Authority.REVIEW)
                || proposal.workflow() || epoch <= 0 || epoch != state.servingEpoch() || !state.capabilities().contains(CAP_BROWSER_TABS_V1)
                || !state.agentId().equals(proposal.installationId()) || state.enrollmentId() == null
                || state.enrollmentId().isBlank() || !state.enrollmentId().equals(proposal.enrollmentId())) return false;
            if (authority == AlphaFilesReply.Authority.DIRECT || !proposal.requestMessageId().isBlank()) {
                if (!terminal.messageId().equals(proposal.requestMessageId())) return false;
            }
            var expiry = parseProposalExpiryOrMax(proposal.expiresAt());
            return !Instant.MAX.equals(expiry) && expiry.isAfter(now);
        }

        boolean direct(BrowserTabOperation operation) {
            if (!eligible() || operation instanceof BrowserCloseTab) return false;
            if (operation instanceof BrowserNewTab tab) {
                return !tab.privateTab() || Pattern.compile("(?iu)\\b(private|incognito)\\b").matcher(words).find();
            }
            return mode == AlphaFilesReply.Mode.TYPED && Pattern.compile("(?iu)(?<![\\p{L}\\p{N}])"
                + Pattern.quote(operation.target()) + "(?![\\p{L}\\p{N}])").matcher(words).find();
        }
    }

    record CalendarReadSource(BooleanSupplier current, BooleanSupplier availability) {}

    record FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
        BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss, boolean calendarDraftAllowed,
        CalendarRequest calendarRequest, CalendarReadSource calendarSource, ReadTurn readTurn, BrowserTurn tabs,
        String conversationId, String userMessageId) {
        FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
            BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss, boolean calendarDraftAllowed,
            CalendarRequest calendarRequest, CalendarReadSource calendarSource, ReadTurn readTurn, BrowserTurn tabs) {
            this(reply, mode, current, directSource, frame, dismiss, calendarDraftAllowed, calendarRequest, calendarSource, readTurn, tabs, "", "");
        }

        FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
            BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss, boolean calendarDraftAllowed,
            CalendarRequest calendarRequest, CalendarReadSource calendarSource, ReadTurn readTurn) {
            this(reply, mode, current, directSource, frame, dismiss, calendarDraftAllowed, calendarRequest, calendarSource, readTurn, null, "", "");
        }


        FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
            BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss, boolean calendarDraftAllowed,
            CalendarRequest calendarRequest, CalendarReadSource calendarSource) {
            this(reply, mode, current, directSource, frame, dismiss, calendarDraftAllowed, calendarRequest, calendarSource, null);
        }

        FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
            BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss, boolean calendarDraftAllowed,
            CalendarRequest calendarRequest) {
            this(reply, mode, current, directSource, frame, dismiss, calendarDraftAllowed, calendarRequest, null);
        }

        FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
            BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss, boolean calendarDraftAllowed) {
            this(reply, mode, current, directSource, frame, dismiss, calendarDraftAllowed, null, null);
        }

        FilesTurn(AlphaFilesReply reply, AlphaFilesReply.Mode mode, BooleanSupplier current,
            BooleanSupplier directSource, AlphaFilesAction frame, Consumer<String> dismiss) {
            this(reply, mode, current, directSource, frame, dismiss, false);
        }

        boolean requestedDirectly(PendingDeviceProposal proposal) {
            return mode != AlphaFilesReply.Mode.REVIEW && reply.actions().size() == 1
                && reply.actions().get(proposal.id()) == AlphaFilesReply.Authority.DIRECT;
        }

        boolean admits(PendingDeviceProposal proposal, EnrollmentState state, Instant now) {
            var authority = reply.actions().get(proposal.id());
            if (mode == AlphaFilesReply.Mode.NONE || reply.messageId().isBlank() || proposal.workflow()
                || !state.capabilities().contains(CAP_FILES_BROWSER_V1) || !state.agentId().equals(proposal.installationId())
                || state.enrollmentId() == null || state.enrollmentId().isBlank()
                || !state.enrollmentId().equals(proposal.enrollmentId()) || !current.getAsBoolean()) return false;
            if (authority == AlphaFilesReply.Authority.DIRECT) {
                if (mode == AlphaFilesReply.Mode.REVIEW || !reply.messageId().equals(proposal.requestMessageId())
                    || !canExecuteDirectlyWithoutReview(proposal) || !directSource.getAsBoolean()
                    || (frame == null && proposal.operation() instanceof FilesOpenOperation open && open.shown() != null)) return false;
            } else if (authority != AlphaFilesReply.Authority.REVIEW || (!proposal.requestMessageId().isEmpty()
                && !reply.messageId().equals(proposal.requestMessageId()))) {
                return false;
            }
            if (mode == AlphaFilesReply.Mode.SPOKEN && !requestedDirectly(proposal)) return false;
            try {
                return Instant.parse(proposal.expiresAt()).isAfter(now);
            } catch (RuntimeException invalid) {
                return false;
            }
        }
    }

    private static final Pattern READ_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,255}");
    static final String READ_UNCONFIRMED = "I couldn’t get an answer from your phone.";

    // The origin appears on the pending proposal only. It disappears as soon as the owner decides.
    record ReadOrigin(String requestId, String conversationId, String inReplyTo) {
        static ReadOrigin parse(JSONObject value) {
            if (value == null || !Integer.valueOf(1).equals(value.opt("version"))
                || !(value.opt("requestId") instanceof String request) || request.isBlank() || request.length() > 128
                || !(value.opt("conversationId") instanceof String chat) || !READ_ID.matcher(chat).matches()
                || !(value.opt("inReplyTo") instanceof String parent) || !READ_ID.matcher(parent).matches()) return null;
            return new ReadOrigin(request, chat, parent);
        }

        JSONObject hint(PendingDeviceProposal proposal, String attempt) throws JSONException {
            return new JSONObject().put("version", 1).put("requestId", requestId)
                .put("conversationId", conversationId).put("inReplyTo", inReplyTo)
                .put("proposalId", proposal.id()).put("digest", proposal.digest()).put("attemptId", attempt);
        }
    }

    private static String readCapability(DeviceOperation op) {
        if (op instanceof CalendarReadDayOperation) return CAP_CALENDAR_DAY_READ_V1;
        if (op instanceof CalendarReadNextOperation) return CAP_CALENDAR_NEXT_READ_V1;
        if (op instanceof CallsReadRecentOperation) return CAP_CALLS_RECENT_READ_V1;
        if (op instanceof MessagesReadRecentOperation) return CAP_MESSAGES_RECENT_READ_V1;
        return null;
    }

    private static boolean needsResidentReadGuard(PendingDeviceProposal proposal, FilesTurn turn) {
        var request = turn == null ? null : turn.calendarRequest();
        var destination = request == null ? null : request.destination();
        return destination != null && destination.resident() != null
            && readCapability(proposal.operation()) != null && calendarReadCapability(proposal.operation()) != null;
    }

    private static ReadTurn reviewedReply(PendingDeviceProposal proposal, FilesTurn turn) {
        if (turn == null || proposal.workflow() || readCapability(proposal.operation()) == null) return null;
        if (calendarReadCapability(proposal.operation()) != null && turn.calendarRequest() != null
            && turn.calendarRequest().destination() != null) return null;
        return turn.readTurn();
    }

    record ReadTurn(long epoch, ReadOrigin origin, BooleanSupplier current, Consumer<String> publish) {
        boolean matches(PendingDeviceProposal proposal, EnrollmentState state, AlphaFilesReply terminal) {
            var authority = terminal.actions().get(proposal.id());
            return !proposal.workflow() && epoch == state.servingEpoch() && current.getAsBoolean()
                && state.enrollmentId() != null && !state.enrollmentId().isBlank()
                && state.enrollmentId().equals(proposal.enrollmentId()) && state.agentId().equals(proposal.installationId())
                && state.capabilities().contains(readCapability(proposal.operation()))
                && (authority == AlphaFilesReply.Authority.REVIEW || authority == AlphaFilesReply.Authority.DIRECT)
                && origin.equals(proposal.readOrigin()) && origin.inReplyTo().equals(terminal.messageId())
                && (proposal.requestMessageId().isEmpty() || proposal.requestMessageId().equals(origin.inReplyTo()));
        }

        void show(String text) {
            if (current.getAsBoolean()) publish.accept(text);
        }

        private static JSONObject body(AgentChannel.Response response) {
            if (response == null || response.status() != 200 || response.body() == null) return null;
            try {
                return new JSONObject(new String(response.body(), StandardCharsets.UTF_8));
            } catch (JSONException invalid) {
                return null;
            }
        }

        private static JSONObject bound(AgentChannel.Response response, PendingDeviceProposal proposal, String phase) {
            var result = body(response);
            var row = result == null ? null : result.optJSONObject("proposal");
            if (row == null || !proposal.digest().equals(result.opt("digest"))
                || !proposal.id().equals(row.opt("id")) || !phase.equals(row.opt("state"))) {
                throw new IllegalStateException("Unconfirmed read decision");
            }
            return row;
        }

        Rpc admission(Rpc rpc, PendingDeviceProposal proposal) {
            String root = ROUTE_PROPOSALS + "/" + proposal.id();
            return (method, path, bytes, headers) -> {
                boolean deciding = path.equals(root + "/decision");
                if (!current.getAsBoolean() || !"POST".equals(method) || (!deciding && !path.equals(root + "/claim"))) {
                    throw new IllegalStateException("Read retired");
                }
                return rpc.request(method, path, bytes, headers).thenApply(response -> {
                    var row = bound(response, proposal, deciding ? "approved" : "executing");
                    if (!deciding) {
                        var claim = row.optJSONObject("execution");
                        if (claim == null || !proposal.id().equals(claim.opt("providerIdempotencyKey"))
                            || !(claim.opt("attemptId") instanceof String id) || !READ_ID.matcher(id).matches()) {
                            throw new IllegalStateException("Unconfirmed read claim");
                        }
                    }
                    return response;
                });
            };
        }

        // Only the applied receipt from our current claim can start inference. Never resend the read.
        Rpc receipt(Rpc rpc, PendingDeviceProposal proposal, String attempt) {
            return (method, path, bytes, headers) -> {
                if (!current.getAsBoolean() || !"POST".equals(method)
                    || !path.equals(ROUTE_PROPOSALS + "/" + proposal.id() + "/receipt")) {
                    throw new IllegalStateException("Read retired");
                }
                return rpc.request(method, path, bytes, headers).thenApply(response -> {
                    var row = bound(response, proposal, "done");
                    var claim = row.optJSONObject("execution");
                    var provider = claim == null ? null : claim.optJSONObject("providerReceipt");
                    if (provider == null || !proposal.id().equals(claim.opt("providerIdempotencyKey"))
                        || !attempt.equals(claim.opt("attemptId"))
                        || !"applied".equals(provider.opt("outcome"))
                        || !proposal.id().equals(provider.opt("operationId"))) throw new IllegalStateException("Read receipt unconfirmed");
                    return response;
                });
            };
        }

        void complete(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal, String attempt) throws JSONException {
            complete(rpc, state, proposal, attempt, null);
        }

        void complete(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal, String attempt, Runnable onCompleted) throws JSONException {
            if (!current.getAsBoolean()) return;
            var hint = origin.hint(proposal, attempt);
            var response = rpc.request("POST", ROUTE_PROPOSALS + "/" + proposal.id() + "/read-completion",
                hint.toString().getBytes(StandardCharsets.UTF_8), state.headers());
            // Completion may run a model. Do not hold the single device-action worker during inference.
            CompletableFuture.runAsync(() -> {
                String answer = READ_UNCONFIRMED;
                boolean delivered = false;
                try {
                    var result = body(response.get(180, TimeUnit.SECONDS));
                    var reply = result == null ? null : result.optJSONObject("reply");
                    if (reply != null && reply.length() == 6 && origin.equals(ReadOrigin.parse(reply))
                        && reply.opt("messageId") instanceof String id && READ_ID.matcher(id).matches()
                        && !origin.inReplyTo().equals(id) && reply.opt("text") instanceof String text && !text.isBlank()) {
                        answer = text;
                        delivered = true;
                    }
                } catch (InterruptedException stopped) {
                    response.cancel(true);
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.TimeoutException timeout) {
                    response.cancel(true);
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.CancellationException unavailable) {
                    // A lost response is not permission to repeat the read.
                }
                show(answer);
                if (delivered && onCompleted != null) onCompleted.run();
            });
        }
    }

    /** Durable Core-private store preserving prior owner-control grants across idle revoke->register refreshes. */
    interface PreservedOwnerControlStore {
        Set<String> load(String agentId);
        boolean save(String agentId, Set<String> preservedOwnerControls);
        void clear(String agentId);
    }

    private static final String PRESERVED_OWNER_CONTROLS_PREFS = "alpha_device_refresh_owner_controls_v1";

    private final AtomicReference<Runnable> waitingForFiles = new AtomicReference<>();
    private final KeyProvider keyProvider;
    private final ContactResolver contactResolver;
    private final DeviceActionExecutor actionExecutor;
    private final ExecutorService executor;
    private final BooleanSupplier askFirstSupplier;
    private final CalendarDelivery calendarDelivery;
    private final PreservedOwnerControlStore preservedOwnerControlStore;
    private final Object enrollmentLock = new Object();
    private volatile EnrollmentState cachedEnrollment;
    private final Set<String> handledProposalIds = Collections.synchronizedSet(
        Collections.newSetFromMap(new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_TRACKED_PROPOSALS;
            }
        })
    );

    public AlphaHeadlessDeviceActionClient(Context context) {
        Context appContext = context.getApplicationContext();
        this.keyProvider = slot -> AlphaMediaEnrollmentPlugin.keyForSlot(appContext, slot);
        this.contactResolver = query -> resolveAndroidContact(appContext, query, false);
        this.actionExecutor = createAndroidDeviceActionExecutor(appContext);
        this.askFirstSupplier = () -> AlphaOverlayChatClient.queryAskBeforeActingEnabled(appContext);
        this.calendarDelivery = (destination, origin, response) -> {
            if (new AlphaCalendarCompletionMailbox(appContext).remember(destination.session(), destination.caller(),
                origin.requestId(), origin.conversationId(), origin.inReplyTo(), response)) {
                AlphaAgentService.calendarReplyReady(destination.caller(), destination.session());
            }
        };
        this.preservedOwnerControlStore = sharedPreferencesOwnerControlStore(appContext);
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "AlphaHeadlessDeviceAction");
            thread.setDaemon(true);
            return thread;
        });
    }

    AlphaHeadlessDeviceActionClient(
        KeyProvider keyProvider,
        ContactResolver contactResolver,
        ComposeLauncher composeLauncher,
        ExecutorService executor
    ) {
        this(keyProvider, contactResolver, adaptComposeLauncher(composeLauncher), executor, () -> true);
    }

    AlphaHeadlessDeviceActionClient(
        KeyProvider keyProvider,
        ContactResolver contactResolver,
        DeviceActionExecutor actionExecutor,
        ExecutorService executor
    ) {
        this(keyProvider, contactResolver, actionExecutor, executor, () -> true);
    }

    AlphaHeadlessDeviceActionClient(
        KeyProvider keyProvider,
        ContactResolver contactResolver,
        DeviceActionExecutor actionExecutor,
        ExecutorService executor,
        BooleanSupplier askFirstSupplier
    ) {
        this(keyProvider, contactResolver, actionExecutor, executor, askFirstSupplier, null);
    }

    AlphaHeadlessDeviceActionClient(
        KeyProvider keyProvider, ContactResolver contactResolver, DeviceActionExecutor actionExecutor,
        ExecutorService executor, BooleanSupplier askFirstSupplier, CalendarDelivery calendarDelivery
    ) {
        this(keyProvider, contactResolver, actionExecutor, executor, askFirstSupplier, calendarDelivery, inMemoryOwnerControlStore());
    }

    AlphaHeadlessDeviceActionClient(
        KeyProvider keyProvider, ContactResolver contactResolver, DeviceActionExecutor actionExecutor,
        ExecutorService executor, BooleanSupplier askFirstSupplier, CalendarDelivery calendarDelivery,
        PreservedOwnerControlStore preservedOwnerControlStore
    ) {
        this.calendarDelivery = calendarDelivery;
        this.keyProvider = keyProvider;
        this.contactResolver = contactResolver;
        this.actionExecutor = actionExecutor;
        this.executor = executor;
        this.askFirstSupplier = askFirstSupplier != null ? askFirstSupplier : () -> true;
        this.preservedOwnerControlStore = preservedOwnerControlStore != null
            ? preservedOwnerControlStore : inMemoryOwnerControlStore();
    }

    static PreservedOwnerControlStore inMemoryOwnerControlStore() {
        return new PreservedOwnerControlStore() {
            private final Map<String, Set<String>> entries = new LinkedHashMap<>();

            @Override public synchronized Set<String> load(String agentId) {
                return agentId == null ? null : entries.get(agentId);
            }

            @Override public synchronized boolean save(String agentId, Set<String> preservedOwnerControls) {
                if (agentId == null || agentId.isBlank() || preservedOwnerControls == null) return false;
                entries.put(agentId, Set.copyOf(preservedOwnerControls));
                return true;
            }

            @Override public synchronized void clear(String agentId) {
                if (agentId != null) entries.remove(agentId);
            }
        };
    }

    static PreservedOwnerControlStore sharedPreferencesOwnerControlStore(Context appContext) {
        return new PreservedOwnerControlStore() {
            @Override public synchronized Set<String> load(String agentId) {
                if (agentId == null || agentId.isBlank()) return null;
                try {
                    android.content.SharedPreferences prefs = appContext.getSharedPreferences(
                        PRESERVED_OWNER_CONTROLS_PREFS, Context.MODE_PRIVATE);
                    String raw = prefs == null ? null : prefs.getString(agentId, null);
                    if (raw == null) return null;
                    JSONArray array = new JSONArray(raw);
                    Set<String> restored = new LinkedHashSet<>();
                    for (int i = 0; i < array.length(); i++) {
                        if (array.opt(i) instanceof String cap && OWNER_CONTROL_CAPABILITIES.contains(cap.trim())) {
                            restored.add(cap.trim());
                        }
                    }
                    return Set.copyOf(restored);
                } catch (Exception corrupt) {
                    // Fail closed: withhold unconfirmed owner controls rather than auto-granting on a corrupt marker.
                    return Set.of();
                }
            }

            @Override public synchronized boolean save(String agentId, Set<String> preservedOwnerControls) {
                if (agentId == null || agentId.isBlank() || preservedOwnerControls == null) return false;
                try {
                    android.content.SharedPreferences prefs = appContext.getSharedPreferences(
                        PRESERVED_OWNER_CONTROLS_PREFS, Context.MODE_PRIVATE);
                    if (prefs == null) return false;
                    JSONArray array = new JSONArray();
                    for (String cap : preservedOwnerControls) {
                        if (OWNER_CONTROL_CAPABILITIES.contains(cap)) array.put(cap);
                    }
                    return prefs.edit().putString(agentId, array.toString()).commit();
                } catch (RuntimeException unavailable) {
                    return false;
                }
            }

            @Override public synchronized void clear(String agentId) {
                if (agentId == null || agentId.isBlank()) return;
                try {
                    android.content.SharedPreferences prefs = appContext.getSharedPreferences(
                        PRESERVED_OWNER_CONTROLS_PREFS, Context.MODE_PRIVATE);
                    if (prefs != null) prefs.edit().remove(agentId).commit();
                } catch (RuntimeException ignored) {
                }
            }
        };
    }

    private static DeviceActionExecutor adaptComposeLauncher(ComposeLauncher composeLauncher) {
        return new DeviceActionExecutor() {
            @Override public boolean isAppInstalled(String appKey) {
                return "messages".equals(appKey) && composeLauncher != null && composeLauncher.isMessagesInstalled();
            }

            @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                return composeLauncher != null && composeLauncher.openComposeDraft(phoneNumber, recipientName, body);
            }
        };
    }

    /** Computes the exact slot identifier shared with {@code media-review.vibe} ({@code device:<sha256>}). */
    public static String slotForDevice(String agentId) {
        String json = formatJsStringArray(DEVICE_ORIGIN, agentId, agentId);
        return "device:" + sha256Hex(json);
    }

    /** Formats a JSON string array matching JS {@code JSON.stringify} without escaping forward slashes. */
    static String formatJsStringArray(String... values) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append(',');
            appendJsJsonString(sb, values[i] == null ? "" : values[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private static void appendJsJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }

    static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) {
                hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
                hex.append(Character.forDigit(b & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    List<String> supportedControlAdditions(Set<String> offered) {
        List<String> supported = new ArrayList<>();
        if (offered.contains(CAP_NOTES_ORGANIZE_V1) && actionExecutor.isAppInstalled("notes")) supported.add(CAP_NOTES_ORGANIZE_V1);
        if (offered.contains(CAP_SYSTEM_CONTROLS_V1) && actionExecutor.supportsSystemControls()) supported.add(CAP_SYSTEM_CONTROLS_V1);
        return List.copyOf(supported);
    }

    List<String> reviewableControlAdditions(long epoch, Set<String> offered) {
        var local = supportedControlAdditions(offered);
        var enrolled = cachedEnrollment;
        if (enrolled == null || enrolled.servingEpoch() != epoch) return local;
        return local.stream().filter(enrolled.capabilities()::contains).toList();
    }

    /** Returns enrolled {@code x-eliza-device-*} headers for a live Headless Core turn, or an empty map if unavailable. */
    public Map<String, Object> prepareTurnHeaders(AgentChannel channel) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || channel == null) {
            return Map.of();
        }
        long epoch = channel.policy() == null ? 0L : channel.policy().servingEpoch();
        return prepareTurnHeaders(channel, epoch, () -> true);
    }

    Map<String, Object> prepareTurnHeaders(AgentChannel channel, long epoch, BooleanSupplier current) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || epoch <= 0 || !current.getAsBoolean()) return Map.of();
        Rpc rpc = rpcForChannel(channel, epoch);
        EnrollmentState state = ensureEnrolled((method, path, body, headers) -> {
            synchronized (channel.policy()) {
                if (!current.getAsBoolean() || channel.policy().servingEpoch() != epoch) return CompletableFuture.completedFuture(null);
                return rpc.request(method, path, body, headers);
            }
        }, epoch);
        return state == null || !current.getAsBoolean() || channel.policy().servingEpoch() != epoch ? Map.of() : state.headers();
    }

    boolean offersBrowserTabs(Map<String, Object> headers) {
        EnrollmentState state = cachedEnrollment;
        return state != null && headers != null && state.agentId().equals(headers.get(HEADER_DEVICE_ID))
            && state.capabilities().contains(CAP_BROWSER_TABS_V1);
    }

    Map<String, Object> browserTurnHeaders(Map<String, Object> headers, AlphaFilesReply.Mode mode) {
        return browserTurnHeaders(headers, mode, null);
    }

    Map<String, Object> browserTurnHeaders(Map<String, Object> headers, AlphaFilesReply.Mode mode, BrowserTurn tabs) {
        EnrollmentState state = cachedEnrollment;
        if (state == null || headers == null || !state.agentId().equals(headers.get(HEADER_DEVICE_ID))
            || !(headers.get(HEADER_DEVICE_CAPABILITIES) instanceof String offered) || offered.isBlank()) return headers;
        String scoped = offered;
        boolean bound = tabs != null && tabs.epoch() == state.servingEpoch() && state.capabilities().contains(CAP_BROWSER_TABS_V1);
        if (bound) scoped += "," + CAP_BROWSER_TABS_V1;
        boolean direct = mode == AlphaFilesReply.Mode.TYPED || mode == AlphaFilesReply.Mode.SPOKEN
            || (bound && tabs.eligible());
        if (direct && state.capabilities().contains(CAP_BROWSER_OPEN_DIRECT_V1)
            && !offered.contains(CAP_BROWSER_OPEN_DIRECT_V1) && askFirstSupplier != null && !askFirstSupplier.getAsBoolean()) {
            scoped += "," + CAP_BROWSER_OPEN_DIRECT_V1;
        }
        if (offered.equals(scoped)) return headers;
        var updated = new LinkedHashMap<>(headers);
        updated.put(HEADER_DEVICE_CAPABILITIES, scoped);
        return Collections.unmodifiableMap(updated);
    }

    /** Computes the ordered list of safe, locally supported capabilities offered by the agent. */
    List<String> computeNegotiatedCapabilities(Set<String> offered) {
        if (offered == null || offered.isEmpty() || actionExecutor == null) {
            return List.of();
        }
        boolean hasMessages = actionExecutor.isAppInstalled("messages");
        boolean hasPhone = actionExecutor.isAppInstalled("phone");
        boolean hasContacts = actionExecutor.isAppInstalled("contacts");
        boolean hasCalendar = actionExecutor.isAppInstalled("calendar");
        boolean hasBrowser = actionExecutor.isAppInstalled("browser");
        Set<String> negotiated = new LinkedHashSet<>();

        if (hasMessages) {
            addIfOffered(negotiated, offered, CAP_SMS_COMPOSE_V1);
            addIfOffered(negotiated, offered, CAP_SMS_COMPOSE_V2);
            if (actionExecutor.supportsTelephonyReads()) {
                addIfOffered(negotiated, offered, CAP_MESSAGES_RECENT_READ_V1);
                addIfOffered(negotiated, offered, CAP_SMS_LATEST_SENDER_V1);
                addIfOffered(negotiated, offered, CAP_SMS_LATEST_SENDER_V2);
            }
        }
        if (hasPhone) {
            addIfOffered(negotiated, offered, CAP_PHONE_KEYPAD_V1);
            addIfOffered(negotiated, offered, CAP_PHONE_DIAL_V1);
            addIfOffered(negotiated, offered, CAP_CONTACTS_LOOKUP_V1);
            if (actionExecutor.supportsTelephonyReads()) {
                addIfOffered(negotiated, offered, CAP_CALLS_RECENT_READ_V1);
            }
        }
        if ((hasPhone || hasMessages || hasContacts) && actionExecutor.supportsViewOpen()) {
            addIfOffered(negotiated, offered, CAP_VIEWS_TELEPHONY_V1);
        }
        if (hasContacts) {
            addIfOffered(negotiated, offered, CAP_CONTACTS_LOOKUP_V1);
            addIfOffered(negotiated, offered, CAP_CONTACTS_SHOW_V1);
            addIfOffered(negotiated, offered, CAP_CONTACTS_DRAFT_V1);
            if (actionExecutor.supportsContactWrites()) {
                addIfOffered(negotiated, offered, CAP_CONTACTS_WRITE_V1);
                addIfOffered(negotiated, offered, CAP_CONTACTS_WRITE_V2);
            }
        }
        if (hasCalendar) {
            addIfOffered(negotiated, offered, CAP_CALENDAR_DRAFT_V1);
            if (actionExecutor.supportsCalendarReads()) {
                addIfOffered(negotiated, offered, CAP_CALENDAR_EDIT_DRAFT_V1);
                addIfOffered(negotiated, offered, CAP_CALENDAR_DAY_READ_V1);
                addIfOffered(negotiated, offered, CAP_CALENDAR_NEXT_READ_V1);
                addIfOffered(negotiated, offered, CAP_CALENDAR_AVAILABILITY_READ_V1);
                addIfOffered(negotiated, offered, CAP_CALENDAR_LOCAL_EVENT_V1);
                addIfOffered(negotiated, offered, CAP_DEVICE_NAMED_TARGET_V1);
            }
        }
        if (hasBrowser) {
            addIfOffered(negotiated, offered, CAP_BROWSER_OPEN_NEW_TAB_V1);
            addIfOffered(negotiated, offered, CAP_BROWSER_SEARCH_V1);
            addIfOffered(negotiated, offered, CAP_BROWSER_TABS_V1);
            addIfOffered(negotiated, offered, CAP_BROWSER_TABS_SHOW_V1);
            addIfOffered(negotiated, offered, CAP_BROWSER_FIND_V1);
            addIfOffered(negotiated, offered, CAP_BROWSER_HISTORY_V1);
            addIfOffered(negotiated, offered, CAP_BROWSER_OPEN_DIRECT_V1);
        }
        if (actionExecutor.isAppInstalled("camera")) {
            addIfOffered(negotiated, offered, CAP_CAMERA_CAPTURE_PHOTO_V1);
            addIfOffered(negotiated, offered, CAP_CAMERA_CAPTURE_LENS_V1);
        }
        if (actionExecutor.isAppInstalled("files")) {
            addIfOffered(negotiated, offered, CAP_FILES_BROWSER_V1);
        }
        if (actionExecutor.isAppInstalled("photos")) {
            addIfOffered(negotiated, offered, CAP_PHOTOS_VIEW_V1);
            addIfOffered(negotiated, offered, CAP_PHOTOS_VIEW_NEWEST_V1);
        }
        negotiated.addAll(supportedControlAdditions(offered));
        return List.copyOf(negotiated);
    }

    private boolean hasAnySupportedApp() {
        if (actionExecutor == null) return false;
        return actionExecutor.isAppInstalled("messages")
            || actionExecutor.isAppInstalled("phone")
            || actionExecutor.isAppInstalled("contacts")
            || actionExecutor.isAppInstalled("calendar")
            || actionExecutor.isAppInstalled("browser")
            || actionExecutor.isAppInstalled("camera")
            || actionExecutor.isAppInstalled("files")
            || actionExecutor.isAppInstalled("photos")
            || actionExecutor.isAppInstalled("notes")
            || actionExecutor.supportsSystemControls();
    }

    private static void addIfOffered(Set<String> target, Set<String> offered, String capability) {
        if (offered.contains(capability)) {
            target.add(capability);
        }
    }

    /** Ensures the phone is enrolled for supported client-device capabilities over {@code rpc}. */
    public EnrollmentState ensureEnrolled(Rpc rpc, long servingEpoch) {
        if (rpc == null || !hasAnySupportedApp()) {
            return null;
        }
        EnrollmentState current = cachedEnrollment;
        if (current != null && current.servingEpoch() == servingEpoch) {
            return current;
        }
        synchronized (enrollmentLock) {
            current = cachedEnrollment;
            if (current != null && current.servingEpoch() == servingEpoch) {
                return current;
            }
            try {
                AgentChannel.Response capResp = rpc.request("GET", ROUTE_CAPABILITIES, null, Map.of())
                    .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (capResp == null || capResp.status() != 200 || capResp.body() == null) {
                    return null;
                }
                JSONObject capJson = new JSONObject(new String(capResp.body(), StandardCharsets.UTF_8));
                String agentId = capJson.optString("agentId", "").trim();
                String identityId = capJson.optString("identityId", "").trim();
                JSONObject deviceActions = capJson.optJSONObject("deviceActions");
                JSONArray offeredArray = deviceActions == null ? null : deviceActions.optJSONArray("capabilities");
                if (agentId.isEmpty() || offeredArray == null) {
                    return null;
                }
                Set<String> offered = new LinkedHashSet<>();
                for (int i = 0; i < offeredArray.length(); i++) {
                    String cap = offeredArray.optString(i, "").trim();
                    if (!cap.isEmpty()) offered.add(cap);
                }
                List<String> negotiated = computeNegotiatedCapabilities(offered);
                if (negotiated.isEmpty()) {
                    return null;
                }
                String slot = slotForDevice(agentId);
                String key = keyProvider.keyForSlot(slot);
                if (key == null || !HEX_64.matcher(key).matches()) {
                    return null;
                }
                Map<String, Object> headers = new LinkedHashMap<>();
                headers.put(HEADER_DEVICE_ID, agentId);
                headers.put(HEADER_DEVICE_KEY, key);
                List<String> ordinary = new ArrayList<>(negotiated);
                ordinary.remove(CAP_BROWSER_OPEN_DIRECT_V1);
                ordinary.remove(CAP_BROWSER_TABS_V1);
                headers.put(HEADER_DEVICE_CAPABILITIES, String.join(",", ordinary));
                Map<String, Object> immutableHeaders = Collections.unmodifiableMap(headers);

                ContextEnrollment context = readContextEnrollment(rpc, immutableHeaders, agentId);
                String enrollmentId = context.enrollmentId();
                boolean refreshed = false;
                if (enrollmentId != null && !enrollmentId.isEmpty() && context.registeredCapabilities() != null) {
                    boolean missingNonOwner = false;
                    for (String cap : negotiated) {
                        if (!OWNER_CONTROL_CAPABILITIES.contains(cap) && !context.registeredCapabilities().contains(cap)) {
                            missingNonOwner = true;
                            break;
                        }
                    }
                    if (missingNonOwner && isIdleForEnrollmentRefresh(rpc, agentId, key, offered, currentNow())) {
                        Set<String> preservedOwner = new LinkedHashSet<>();
                        for (String ownerCap : OWNER_CONTROL_CAPABILITIES) {
                            if (context.registeredCapabilities().contains(ownerCap) && negotiated.contains(ownerCap)) {
                                preservedOwner.add(ownerCap);
                            }
                        }
                        if (preservedOwnerControlStore.save(agentId, preservedOwner)) {
                            if (revokeEnrollment(rpc, agentId, key)) {
                                enrollmentId = null;
                                refreshed = true;
                            } else {
                                preservedOwnerControlStore.clear(agentId);
                            }
                        }
                    }
                }
                if (!refreshed && enrollmentId != null && !enrollmentId.isEmpty()) {
                    preservedOwnerControlStore.clear(agentId);
                }
                if (enrollmentId == null) {
                    Set<String> preservedOwner = preservedOwnerControlStore.load(agentId);
                    JSONArray regCaps = new JSONArray();
                    List<String> regOrdinary = new ArrayList<>();
                    for (String cap : negotiated) {
                        if (preservedOwner != null && OWNER_CONTROL_CAPABILITIES.contains(cap)
                            && !preservedOwner.contains(cap)) {
                            continue;
                        }
                        regCaps.put(cap);
                        if (!CAP_BROWSER_OPEN_DIRECT_V1.equals(cap) && !CAP_BROWSER_TABS_V1.equals(cap)) {
                            regOrdinary.add(cap);
                        }
                    }
                    if (offered.contains(CAP_SCREEN_CONTROL)) {
                        regCaps.put(CAP_SCREEN_CONTROL);
                    }
                    Map<String, Object> regHeaders = preservedOwner == null
                        ? immutableHeaders
                        : Map.of(
                            HEADER_DEVICE_ID, agentId,
                            HEADER_DEVICE_KEY, key,
                            HEADER_DEVICE_CAPABILITIES, String.join(",", regOrdinary)
                        );
                    JSONObject regBody = new JSONObject()
                        .put("label", DEVICE_LABEL)
                        .put("capabilities", regCaps);
                    AgentChannel.Response regResp = rpc.request(
                        "POST",
                        ROUTE_REGISTER,
                        regBody.toString().getBytes(StandardCharsets.UTF_8),
                        regHeaders
                    ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (regResp == null || regResp.status() != 200 || regResp.body() == null) {
                        return null;
                    }
                    JSONObject regJson = new JSONObject(new String(regResp.body(), StandardCharsets.UTF_8));
                    if (!agentId.equals(regJson.optString("installationId", "").trim())) {
                        return null;
                    }
                    preservedOwnerControlStore.clear(agentId);
                    enrollmentId = regJson.optString("enrollmentId", "").trim();
                    if (enrollmentId.isEmpty()) {
                        enrollmentId = readContextEnrollmentId(rpc, immutableHeaders, agentId);
                    }
                }
                if (enrollmentId == null || enrollmentId.isEmpty()) {
                    return null;
                }
                EnrollmentState enrolled = new EnrollmentState(
                    servingEpoch,
                    agentId,
                    identityId,
                    enrollmentId,
                    key,
                    List.copyOf(negotiated),
                    immutableHeaders
                );
                cachedEnrollment = enrolled;
                return enrolled;
            } catch (Exception unavailable) {
                warnQuietly("Client-device enrollment unavailable: " + unavailable.getMessage());
                return null;
            }
        }
    }

    private record ContextEnrollment(String enrollmentId, Set<String> registeredCapabilities) {}

    /** Reads enrollment context with registered capabilities when supported by the local host. */
    private static ContextEnrollment readContextEnrollment(Rpc rpc, Map<String, Object> headers, String expectedAgentId) {
        try {
            Map<String, Object> detailHeaders = new LinkedHashMap<>(headers);
            detailHeaders.put(AlphaControlUpgrade.DETAIL, "registered-capabilities-v1");
            var reply = rpc.request("GET", ROUTE_CONTEXT, null, Collections.unmodifiableMap(detailHeaders))
                .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (reply != null && reply.status() == 400) {
                return new ContextEnrollment(readContextEnrollmentId(rpc, headers, expectedAgentId, null), null);
            }
            if (reply != null && reply.status() == 401) return new ContextEnrollment(null, null);
            if (reply == null || reply.status() != 200 || reply.body() == null) return new ContextEnrollment("", null);
            var context = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            if (!expectedAgentId.equals(context.opt("agentId")) || !expectedAgentId.equals(context.opt("installationId"))
                || !(context.opt("enrollmentId") instanceof String id) || id.isBlank() || !id.equals(id.trim())) {
                return new ContextEnrollment("", null);
            }
            Set<String> registered = parseRegisteredCapabilities(context.optJSONArray("registeredCapabilities"));
            return new ContextEnrollment(id, registered);
        } catch (Exception unavailable) {
            return new ContextEnrollment("", null);
        }
    }

    private static Set<String> parseRegisteredCapabilities(JSONArray array) {
        if (array == null) return null;
        Set<String> names = new LinkedHashSet<>();
        for (int i = 0; i < array.length(); i++) {
            if (!(array.opt(i) instanceof String name) || name.isBlank() || !names.add(name.trim())) {
                return null;
            }
        }
        return Set.copyOf(names);
    }

    private Instant currentNow() {
        Instant now = actionExecutor != null ? actionExecutor.now() : null;
        return now != null ? now : Instant.now();
    }

    /**
     * Shapes an offered capability set into a server-admitted {@code x-eliza-device-capabilities}
     * header list for proposal reads and settlement. Eliza's capability negotiation refuses any
     * header that advertises both {@code reminders.local-record.v1} and
     * {@code reminders.local-record.v2}; keeping v2 satisfies both v1 and v2 reminder operations
     * while preserving v1 when v2 is absent.
     */
    static List<String> admittedProposalCapabilities(Collection<String> offered) {
        if (offered == null || offered.isEmpty()) {
            return List.of();
        }
        Set<String> admitted = new LinkedHashSet<>();
        for (String raw : offered) {
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (!trimmed.isEmpty()) {
                admitted.add(trimmed);
            }
        }
        if (admitted.contains(CAP_REMINDERS_LOCAL_RECORD_V2)) {
            admitted.remove(CAP_REMINDERS_LOCAL_RECORD_V1);
        }
        return List.copyOf(admitted);
    }

    private static boolean isIdleForEnrollmentRefresh(Rpc rpc, String agentId, String key, Set<String> offered, Instant now) {
        try {
            List<String> headerCapabilities = admittedProposalCapabilities(offered);
            if (headerCapabilities.isEmpty()) return false;
            Map<String, Object> headers = Map.of(
                HEADER_DEVICE_ID, agentId,
                HEADER_DEVICE_KEY, key,
                HEADER_DEVICE_CAPABILITIES, String.join(",", headerCapabilities)
            );
            var reply = rpc.request("GET", ROUTE_PROPOSALS, null, headers).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (reply == null || reply.status() != 200 || reply.body() == null) return false;
            JSONObject body = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            return isIdleForEnrollmentRefresh(body.optJSONArray("proposals"), now);
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    /** True only when the proposals list contains zero unsettled or unexpired open rows. */
    static boolean isIdleForEnrollmentRefresh(JSONArray proposals, Instant now) {
        if (proposals == null || now == null) return false;
        for (int i = 0; i < proposals.length(); i++) {
            JSONObject entry = proposals.optJSONObject(i);
            if (entry == null) return false;
            String state = entry.optString("state", "").trim();
            switch (state) {
                case "done", "rejected", "expired" -> { }
                case "pending", "approved" -> {
                    String expiresAt = entry.optString("expiresAt", "").trim();
                    if (expiresAt.isEmpty() || !isExpired(expiresAt, now)) {
                        return false;
                    }
                }
                default -> {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean revokeEnrollment(Rpc rpc, String agentId, String key) {
        try {
            Map<String, Object> headers = Map.of(
                HEADER_DEVICE_ID, agentId,
                HEADER_DEVICE_KEY, key
            );
            var reply = rpc.request("POST", ROUTE_REVOKE, "{}".getBytes(StandardCharsets.UTF_8), headers)
                .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (reply == null) return false;
            if (reply.status() == 401) return true;
            if (reply.status() != 200 || reply.body() == null) return false;
            JSONObject body = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            return Boolean.TRUE.equals(body.opt("revoked"));
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Only an explicit missing authorization permits a registration attempt. */
    private static String readContextEnrollmentId(Rpc rpc, Map<String, Object> headers, String expectedAgentId) {
        return readContextEnrollmentId(rpc, headers, expectedAgentId, null);
    }

    private static String readContextEnrollmentId(
        Rpc rpc, Map<String, Object> headers, String expectedAgentId, String expectedOwner
    ) {
        try {
            var reply = rpc.request("GET", ROUTE_CONTEXT, null, headers).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (reply != null && reply.status() == 401) return null;
            if (reply == null || reply.status() != 200 || reply.body() == null) return "";
            var context = new JSONObject(new String(reply.body(), StandardCharsets.UTF_8));
            if (!expectedAgentId.equals(context.opt("agentId")) || !expectedAgentId.equals(context.opt("installationId"))
                || (expectedOwner != null && !expectedOwner.equals(context.opt("subjectUserId")))
                || !(context.opt("enrollmentId") instanceof String id) || id.isBlank() || !id.equals(id.trim())) return "";
            return id;
        } catch (Exception unavailable) {
            return "";
        }
    }

    /** Polls {@code GET /api/client-devices/proposals} asynchronously and presents any pending proposal for owner review. */
    public void pollAndReviewPendingProposalsAsync(AgentChannel channel, ProposalReviewer reviewer) {
        if (reviewer == null) {
            return;
        }
        pollAndReviewPendingProposalsAsync(channel, asTrackedReviewer(reviewer));
    }

    /** Polls {@code GET /api/client-devices/proposals} asynchronously using tracked review identifiers. */
    public void pollAndReviewPendingProposalsAsync(AgentChannel channel, TrackedProposalReviewer reviewer) {
        pollAndReviewPendingProposalsAsync(channel, reviewer, null);
    }

    void pollAndReviewPendingProposalsAsync(AgentChannel channel, TrackedProposalReviewer reviewer, FilesTurn turn) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || channel == null || reviewer == null) {
            return;
        }
        long epoch = channel.policy() == null ? 0L : channel.policy().servingEpoch();
        Rpc rpc = rpcForChannel(channel, epoch);
        try {
            executor.execute(() -> pollAndReviewPendingProposals(rpc, epoch, reviewer, turn));
        } catch (RejectedExecutionException ignored) {
        }
    }

    /** Polls pending client-device proposals and gates execution strictly behind {@code reviewer}. */
    public List<CompletableFuture<ExecutionOutcome>> pollAndReviewPendingProposals(
        Rpc rpc,
        long servingEpoch,
        ProposalReviewer reviewer
    ) {
        if (reviewer == null) {
            return List.of();
        }
        return pollAndReviewPendingProposals(rpc, servingEpoch, asTrackedReviewer(reviewer));
    }

    /** Polls pending client-device proposals oldest-to-newest and gates execution behind tracked {@code reviewer}. */
    public List<CompletableFuture<ExecutionOutcome>> pollAndReviewPendingProposals(
        Rpc rpc,
        long servingEpoch,
        TrackedProposalReviewer reviewer
    ) {
        return pollAndReviewPendingProposals(rpc, servingEpoch, reviewer, null);
    }

    List<CompletableFuture<ExecutionOutcome>> pollAndReviewPendingProposals(
        Rpc rpc, long servingEpoch, TrackedProposalReviewer reviewer, FilesTurn turn
    ) {
        if (rpc == null || reviewer == null) {
            return List.of();
        }
        EnrollmentState state = ensureEnrolled(rpc, servingEpoch);
        if (state == null) {
            return List.of();
        }
        boolean includeBrowserTabs = turn != null && turn.tabs() != null
            && turn.tabs().epoch() == state.servingEpoch()
            && state.capabilities().contains(CAP_BROWSER_TABS_V1);
        List<PendingDeviceProposal> proposals = orderProposalsOldestFirst(
            fetchPendingProposals(rpc, state, headersForBrowserTabs(state, includeBrowserTabs)));
        if (proposals.isEmpty()) {
            return List.of();
        }
        Set<String> priorNamedDeleteIds = new LinkedHashSet<>();
        for (PendingDeviceProposal existing : proposals) {
            if (existing.operation() instanceof CalendarNamedDeleteOperation) {
                priorNamedDeleteIds.add(existing.id());
            }
        }
        boolean competingReads = turn != null && turn.calendarRequest() != null && turn.calendarRequest().destination() != null
            && proposals.stream().filter(p -> matchesCalendarTurn(p, state, turn)).limit(2).count() > 1;
        List<CompletableFuture<ExecutionOutcome>> outcomes = new ArrayList<>();
        for (PendingDeviceProposal proposal : proposals) {
            // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
            if (proposal.operation() instanceof ScreenPressOperation || proposal.operation() instanceof ScreenFillOperation) continue;
            if (!proposalBelongsToTurn(proposal, turn)) continue;
            if (proposal.operation() instanceof BrowserTabOperation && (turn == null || turn.tabs() == null
                || !turn.tabs().admits(state, proposal, turn.reply(), actionExecutor.now()))) continue;
            if (isFilesOperation(proposal.operation()) && (turn == null || !turn.admits(proposal, state, actionExecutor.now()))) continue;
            if (proposal.calendarOrigin() == null && calendarReadCapability(proposal.operation()) != null) continue;
            if (proposal.calendarOrigin() != null && (competingReads || !currentProposalTurn(rpc, proposal, state, turn))) continue;
            ReadTurn read = reviewedReply(proposal, turn);
            if (read != null && !read.matches(proposal, state, turn.reply())) {
                if (turn.reply().actions().containsKey(proposal.id())) read.show(READ_UNCONFIRMED);
                continue;
            }
            if (!handledProposalIds.add(proposal.id())) {
                continue;
            }
            Runnable followUp = proposal.operation() instanceof CalendarReadDayOperation
                ? () -> scheduleCalendarDeleteFollowUp(rpc, state, reviewer, turn, Set.copyOf(priorNamedDeleteIds))
                : null;
            outcomes.add(reviewAndExecuteDeviceProposal(rpc, state, proposal, reviewer, turn, false, followUp));
        }
        return outcomes;
    }

    private void scheduleCalendarDeleteFollowUp(
        Rpc rpc,
        EnrollmentState state,
        TrackedProposalReviewer reviewer,
        FilesTurn turn,
        Set<String> priorNamedDeleteIds
    ) {
        if (rpc == null || state == null || reviewer == null || turn == null) return;
        try {
            executor.execute(() -> {
                if (cachedEnrollment != state || !turn.current().getAsBoolean()) return;
                List<PendingDeviceProposal> latest = orderProposalsOldestFirst(fetchPendingProposals(rpc, state));
                for (PendingDeviceProposal candidate : latest) {
                    if (!(candidate.operation() instanceof CalendarNamedDeleteOperation)) continue;
                    if (priorNamedDeleteIds.contains(candidate.id())) continue;
                    if (!followUpMatchesTurn(candidate, turn)) continue;
                    if (!turn.current().getAsBoolean() || cachedEnrollment != state) return;
                    if (!handledProposalIds.add(candidate.id())) continue;
                    reviewAndExecuteDeviceProposal(rpc, state, candidate, reviewer, turn, false, null);
                }
            });
        } catch (RejectedExecutionException ignored) {
        }
    }

    private static boolean followUpMatchesTurn(PendingDeviceProposal candidate, FilesTurn turn) {
        if (turn == null) return true;
        String turnConversation = turn.conversationId() == null ? "" : turn.conversationId().trim();
        String proposalConversation = candidate.originConversationId() == null ? "" : candidate.originConversationId().trim();
        if (!turnConversation.isEmpty() && !proposalConversation.isEmpty()
            && !turnConversation.equals(proposalConversation)) {
            return false;
        }
        String turnUserMessage = turn.userMessageId() == null ? "" : turn.userMessageId().trim();
        String proposalRequest = candidate.requestMessageId() == null ? "" : candidate.requestMessageId().trim();
        if (!turnUserMessage.isEmpty() && !proposalRequest.isEmpty()
            && !turnUserMessage.equals(proposalRequest)) {
            return false;
        }
        return true;
    }

    void onFilesListing() {
        Runnable waiting = waitingForFiles.getAndSet(null);
        if (waiting == null) return;
        try {
            executor.execute(waiting);
        } catch (RejectedExecutionException closed) {
        }
    }

    private static boolean proposalBelongsToTurn(PendingDeviceProposal proposal, FilesTurn turn) {
        if (turn == null) return true;
        String turnConversation = turn.conversationId() == null ? "" : turn.conversationId().trim();
        String proposalConversation = proposal.originConversationId() == null ? "" : proposal.originConversationId().trim();
        if (!turnConversation.isEmpty() && !proposalConversation.isEmpty()
            && !turnConversation.equals(proposalConversation)) {
            return false;
        }
        String turnUserMessage = turn.userMessageId() == null ? "" : turn.userMessageId().trim();
        if (turnUserMessage.isEmpty()) return true;
        String proposalRequest = proposal.requestMessageId() == null ? "" : proposal.requestMessageId().trim();
        if (!proposalRequest.isEmpty() && !turnUserMessage.equals(proposalRequest)) {
            return false;
        }
        if (!proposal.workflow() && (turn.reply() == null || !turn.reply().actions().containsKey(proposal.id()))) {
            return false;
        }
        return true;
    }

    private static boolean isFilesOperation(DeviceOperation op) {
        return op instanceof FilesFolderCreateOperation || op instanceof FilesOpenOperation || op instanceof FilesFilterOperation;
    }

    private static boolean isSystemControl(DeviceOperation op) {
        return op instanceof SystemVolumeOperation || op instanceof SystemAppearanceOperation || op instanceof SystemTextSizeOperation;
    }

    private static TrackedProposalReviewer asTrackedReviewer(ProposalReviewer reviewer) {
        return (reviewId, kind, title, detail, approveLabel, cancelLabel, choose) ->
            reviewer.review(title, detail, approveLabel, cancelLabel, choose);
    }

    static List<PendingDeviceProposal> orderProposalsOldestFirst(List<PendingDeviceProposal> proposals) {
        if (proposals == null || proposals.size() <= 1) {
            return proposals == null ? List.of() : proposals;
        }
        List<PendingDeviceProposal> ordered = new ArrayList<>(proposals);
        Collections.reverse(ordered);
        ordered.sort(Comparator.comparing(proposal -> parseProposalExpiryOrMax(proposal.expiresAt())));
        return ordered;
    }

    private static Instant parseProposalExpiryOrMax(String expiresAt) {
        if (expiresAt == null || expiresAt.isBlank()) {
            return Instant.MAX;
        }
        try {
            return Instant.parse(expiresAt.trim());
        } catch (Exception invalid) {
            return Instant.MAX;
        }
    }

    /** Fetches pending {@code sms_compose} proposals matching the active enrollment. */
    public List<PendingSmsProposal> fetchPendingSmsProposals(Rpc rpc, EnrollmentState state) {
        List<PendingDeviceProposal> all = fetchPendingProposals(rpc, state);
        if (all.isEmpty()) return List.of();
        List<PendingSmsProposal> sms = new ArrayList<>();
        for (PendingDeviceProposal item : all) {
            if (item.operation() instanceof SmsComposeOperation op) {
                sms.add(new PendingSmsProposal(item.id(), item.digest(), item.enrollmentId(), item.expiresAt(), op));
            }
        }
        return sms;
    }

    /** Fetches all pending supported client-device proposals matching the active enrollment. */
    public List<PendingDeviceProposal> fetchPendingProposals(Rpc rpc, EnrollmentState state) {
        return fetchPendingProposals(rpc, state, state == null ? Map.of() : state.headers());
    }

    private List<PendingDeviceProposal> fetchPendingProposals(
        Rpc rpc,
        EnrollmentState state,
        Map<String, Object> headers
    ) {
        JSONArray rows = fetchProposals(rpc, state, headers);
        if (rows == null) return List.of();
        Instant now = actionExecutor == null ? Instant.now() : actionExecutor.now();
        return parsePendingProposals(rows, state.enrollmentId(), now);
    }

    private JSONArray fetchProposals(Rpc rpc, EnrollmentState state) {
        return fetchProposals(rpc, state, state == null ? Map.of() : state.headers());
    }

    private JSONArray fetchProposals(Rpc rpc, EnrollmentState state, Map<String, Object> headers) {
        if (rpc == null || state == null) {
            return null;
        }
        try {
            AgentChannel.Response resp = rpc.request("GET", ROUTE_PROPOSALS, null, headers)
                .get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (resp == null) {
                return null;
            }
            if (resp.status() == 401) {
                invalidateEnrollment(state);
                return null;
            }
            if (resp.status() != 200 || resp.body() == null) {
                return null;
            }
            return new JSONObject(new String(resp.body(), StandardCharsets.UTF_8)).optJSONArray("proposals");
        } catch (Exception failed) {
            if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
            warnQuietly("Polling client-device proposals failed: " + failed.getMessage());
            return null;
        }
    }

    /** Parses pending, unexpired {@code sms_compose} proposals from a {@code GET /proposals} array. */
    public static List<PendingSmsProposal> parsePendingSmsProposals(
        JSONArray proposals,
        String expectedEnrollmentId,
        Instant now
    ) {
        List<PendingDeviceProposal> all = parsePendingProposals(proposals, expectedEnrollmentId, now);
        if (all.isEmpty()) return List.of();
        List<PendingSmsProposal> found = new ArrayList<>();
        for (PendingDeviceProposal item : all) {
            if (item.operation() instanceof SmsComposeOperation op) {
                found.add(new PendingSmsProposal(item.id(), item.digest(), item.enrollmentId(), item.expiresAt(), op));
            }
        }
        return found;
    }

    /** Parses pending, unexpired supported client-device proposals from a {@code GET /proposals} array. */
    public static List<PendingDeviceProposal> parsePendingProposals(
        JSONArray proposals,
        String expectedEnrollmentId,
        Instant now
    ) {
        if (proposals == null || proposals.length() == 0) {
            return List.of();
        }
        List<PendingDeviceProposal> found = new ArrayList<>();
        for (int i = 0; i < proposals.length(); i++) {
            JSONObject entry = proposals.optJSONObject(i);
            if (entry == null) continue;
            if (!"pending".equals(entry.optString("state", ""))) continue;
            String id = entry.optString("id", "").trim();
            String digest = entry.optString("digest", "").trim();
            if (!PROPOSAL_ID_PATTERN.matcher(id).matches() || !HEX_64.matcher(digest).matches()) {
                continue;
            }
            String expiresAt = entry.optString("expiresAt", "").trim();
            if (!expiresAt.isEmpty() && now != null && isExpired(expiresAt, now)) {
                continue;
            }
            JSONObject payload = entry.optJSONObject("payload");
            if (payload == null) continue;
            String enrollmentId = payload.optString("enrollmentId", "").trim();
            if (expectedEnrollmentId != null && !expectedEnrollmentId.isEmpty()
                && !enrollmentId.isEmpty() && !expectedEnrollmentId.equals(enrollmentId)) {
                continue;
            }
            JSONObject operation = payload.optJSONObject("operation");
            DeviceOperation op = parseDeviceOperation(operation);
            if (op == null) continue;
            boolean workflow = payload.has("workflow") && !payload.isNull("workflow");
            String request = payload.opt("requestMessageId") instanceof String message ? message : "";
            String installation = payload.opt("installationId") instanceof String device ? device : "";
            boolean exactEnvelope = "device_action".equals(payload.opt("action")) && Integer.valueOf(1).equals(payload.opt("version"))
                && id.equals(entry.opt("id")) && enrollmentId.equals(payload.opt("enrollmentId")) && !payload.has("workflow");
            if (op instanceof BrowserTabOperation && (!exactEnvelope || !digest.equals(entry.opt("digest"))
                || installation.isBlank() || (payload.has("requestMessageId") && request.isBlank()))) continue;
            if ((isFilesOperation(op) || calendarReadCapability(op) != null) && (!exactEnvelope || (payload.has("requestMessageId") && request.isBlank()))) continue;
            if (!exactEnvelope && isSystemControl(op)) request = "";
            if (op instanceof CalendarCreateLocalOperation && (!exactEnvelope || !plainCalendarDraft(operation))) request = "";
            if ((op instanceof BrowserNavigateOperation || op instanceof BrowserSearchOperation
                || op instanceof BrowserTabsShowOperation || op instanceof BrowserFindOperation
                || op instanceof BrowserHistoryOperation)
                && (!exactEnvelope || !plainBrowserOpen(operation))) request = "";
            CalendarOrigin origin = null;
            if (calendarReadCapability(op) != null
                || op instanceof CalendarEditLocalOperation && (entry.has("readReplyOrigin") || payload.has("requestMessageId"))) {
                origin = CalendarOrigin.parse(entry);
                if (!exactEnvelope || origin == null || !digest.equals(entry.opt("digest")) || !expiresAt.equals(entry.opt("expiresAt"))
                    || installation.isBlank() || enrollmentId.isBlank() || payload.has("calendarAgendaSource")
                    || (payload.has("requestMessageId") && (op instanceof CalendarAvailabilityOperation
                        || !origin.inReplyTo().equals(request)))) continue;
            }
            var reply = entry.optJSONObject("readReplyOrigin");
            String originConversation = reply != null && reply.opt("conversationId") instanceof String cid
                ? cid.trim() : (origin != null ? origin.conversationId() : "");
            boolean exactRead = readCapability(op) != null && exactEnvelope && digest.equals(entry.opt("digest"))
                && !payload.has("calendarAgendaSource") && (!payload.has("requestMessageId") || !request.isBlank())
                && reply != null && reply.length() == 4;
            found.add(new PendingDeviceProposal(id, digest, enrollmentId, expiresAt, op, workflow, request, installation,
                origin, exactRead ? ReadOrigin.parse(reply) : null, originConversation));
        }
        return found;
    }

    /** Parses any supported Wave B client-device operation; returns {@code null} for unsupported or disallowed ops. */
    public static DeviceOperation parseDeviceOperation(JSONObject operation) {
        if (operation == null) return null;
        String type = operation.optString("type", "").trim();
        return switch (type) {
            case "sms_compose" -> parseSmsComposeOperation(operation);
            case "phone_keypad" -> parsePhoneKeypadOperation(operation);
            case "phone_dial" -> parsePhoneDialOperation(operation);
            case "open_view" -> parseOpenViewOperation(operation);
            case "calls_read_recent" -> parseCallsReadRecentOperation(operation);
            case "messages_read_recent" -> parseMessagesReadRecentOperation(operation);
            case "sms_latest_sender" -> parseSmsLatestSenderOperation(operation);
            case "contact_show" -> parseContactShowOperation(operation);
            case "contact_create" -> parseContactCreateOperation(operation);
            case "contact_update" -> parseContactUpdateOperation(operation);
            case "contact_delete" -> parseContactDeleteOperation(operation);
            case "calendar_create_local" -> parseCalendarCreateLocalOperation(operation);
            case "calendar_edit_local" -> parseCalendarEditLocalOperation(operation);
            case "calendar_read_day" -> parseCalendarReadDayOperation(operation);
            case "calendar_read_next" -> operation.length() == 1 && type.equals(operation.opt("type"))
                ? new CalendarReadNextOperation() : null;
            case "calendar_availability" -> parseCalendarAvailabilityOperation(operation);
            case "calendar_named" -> parseCalendarNamedDeleteOperation(operation);
            case "browser_navigate" -> parseBrowserNavigateOperation(operation);
            case "browser_search" -> parseBrowserSearchOperation(operation);
            case "browser_tab_new", "browser_tab_close", "browser_tab_switch" -> parseBrowserTab(operation, type);
            case "browser_tabs_show" -> operation.length() == 1 && type.equals(operation.opt("type"))
                ? new BrowserTabsShowOperation() : null;
            case "browser_find" -> parseBrowserFindOperation(operation);
            case "browser_history" -> parseBrowserHistoryOperation(operation);
            case "camera_capture_photo" -> parseCameraCapturePhotoOperation(operation);
            case "files_filter" -> parseFilesFilterOperation(operation);
            case "files_open" -> parseFilesOpenOperation(operation);
            case "files_folder_create" -> parseFilesFolderCreateOperation(operation);
            case "photos_filter" -> parsePhotosFilterOperation(operation);
            case "photos_open" -> parsePhotosOpenOperation(operation);
            case "notes_folder_create" -> parseNotesFolderCreateOperation(operation);
            case "notes_move" -> parseNotesMoveOperation(operation);
            case "notes_restore" -> parseNotesRestoreOperation(operation);
            case "system_volume" -> parseSystemVolumeOperation(operation);
            case "system_appearance" -> parseSystemAppearanceOperation(operation);
            case "system_text_size" -> parseSystemTextSizeOperation(operation);
            case "screen_press" -> parseScreenPressOperation(operation);
            case "screen_fill" -> parseScreenFillOperation(operation);
            default -> null;
        };
    }

    /** Parses an {@code sms_compose} v1 or v2 operation object. */
    public static SmsComposeOperation parseSmsComposeOperation(JSONObject operation) {
        if (operation == null || !"sms_compose".equals(operation.optString("type", ""))) {
            return null;
        }
        String body = optTrimmedString(operation, "body");
        if (operation.has("target")) {
            JSONObject target = operation.optJSONObject("target");
            if (target == null) return null;
            String kind = target.optString("kind", "").trim();
            boolean draft = Boolean.TRUE.equals(operation.opt("draft"));
            if (body == null && !draft) {
                return null;
            }
            if ("number".equals(kind)) {
                String number = optTrimmedString(target, "number");
                return number == null ? null : new SmsComposeOperation("number", number, body, draft);
            }
            if ("contact".equals(kind)) {
                String query = optTrimmedString(target, "query");
                return query == null ? null : new SmsComposeOperation("contact", query, body, draft);
            }
            return null;
        }
        String query = optTrimmedString(operation, "query");
        if (query == null || body == null) {
            return null;
        }
        return new SmsComposeOperation("contact", query, body, false);
    }

    // spec/app/phone/index.md, "A number handed to Phone opens the keypad with it filled in, and never dials"
    private static PhoneKeypadOperation parsePhoneKeypadOperation(JSONObject operation) {
        if (operation.length() == 1) return new PhoneKeypadOperation(null);
        return operation.length() == 2 && operation.opt("number") instanceof String number
            && PHONE_NUMBER_PATTERN.matcher(number).matches() ? new PhoneKeypadOperation(number) : null;
    }

    private static PhoneDialOperation parsePhoneDialOperation(JSONObject operation) {
        JSONObject target = operation.optJSONObject("target");
        if (operation.length() != 2 || target == null || target.length() != 2) return null;
        if ("number".equals(target.opt("kind")) && target.opt("number") instanceof String number
            && PHONE_NUMBER_PATTERN.matcher(number).matches()) {
            return new PhoneDialOperation("number", number);
        }
        if ("contact".equals(target.opt("kind")) && target.opt("query") instanceof String query
            && !query.isBlank() && query.equals(sanitizeSafeText(query, 128))) {
            return new PhoneDialOperation("contact", query);
        }
        return null;
    }

    private static OpenViewOperation parseOpenViewOperation(JSONObject operation) {
        String view = optTrimmedString(operation, "view");
        if (view == null || !SUPPORTED_OPEN_VIEWS.contains(view)) {
            return null;
        }
        return new OpenViewOperation(view);
    }

    private static CallsReadRecentOperation parseCallsReadRecentOperation(JSONObject operation) {
        boolean missedOnly = Boolean.TRUE.equals(operation.opt("missedOnly"));
        String window = optTrimmedString(operation, "window");
        if (window != null && !"today".equals(window) && !"yesterday".equals(window) && !"week".equals(window)) {
            return null;
        }
        return new CallsReadRecentOperation(missedOnly, window);
    }

    private static MessagesReadRecentOperation parseMessagesReadRecentOperation(JSONObject operation) {
        String window = optTrimmedString(operation, "window");
        if (!"today".equals(window) && !"week".equals(window) && !"all".equals(window)) {
            return null;
        }
        boolean unreadOnly = Boolean.TRUE.equals(operation.opt("unreadOnly"));
        String person = optTrimmedString(operation, "person");
        return new MessagesReadRecentOperation(window, unreadOnly, person);
    }

    private static SmsLatestSenderOperation parseSmsLatestSenderOperation(JSONObject operation) {
        boolean includeAddress = operation.has("includeAddress") && Boolean.TRUE.equals(operation.opt("includeAddress"));
        return new SmsLatestSenderOperation(includeAddress);
    }

    private static ContactShowOperation parseContactShowOperation(JSONObject operation) {
        String query = optTrimmedString(operation, "query");
        return query == null ? null : new ContactShowOperation(query);
    }

    private static ContactCreateOperation parseContactCreateOperation(JSONObject operation) {
        JSONObject contact = operation.optJSONObject("contact");
        if (contact == null) return null;
        String displayName = optTrimmedString(contact, "displayName");
        List<String> phones = readStringList(contact.optJSONArray("phoneNumbers"));
        List<String> emails = readStringList(contact.optJSONArray("emailAddresses"));
        return new ContactCreateOperation(displayName, phones, emails);
    }

    private static ContactUpdateOperation parseContactUpdateOperation(JSONObject operation) {
        String query = optTrimmedString(operation, "query");
        if (query == null) return null;
        JSONObject set = operation.optJSONObject("set");
        JSONObject add = operation.optJSONObject("add");
        JSONObject remove = operation.optJSONObject("remove");
        if (set == null && add == null && remove == null) return null;
        String setName = set == null ? null : optTrimmedString(set, "displayName");
        List<String> setPhones = set != null && set.has("phoneNumbers") ? readStringList(set.optJSONArray("phoneNumbers")) : null;
        List<String> setEmails = set != null && set.has("emailAddresses") ? readStringList(set.optJSONArray("emailAddresses")) : null;
        List<String> addPhones = add != null && add.has("phoneNumbers") ? readStringList(add.optJSONArray("phoneNumbers")) : null;
        List<String> addEmails = add != null && add.has("emailAddresses") ? readStringList(add.optJSONArray("emailAddresses")) : null;
        List<String> remPhones = remove != null && remove.has("phoneNumbers") ? readStringList(remove.optJSONArray("phoneNumbers")) : null;
        List<String> remEmails = remove != null && remove.has("emailAddresses") ? readStringList(remove.optJSONArray("emailAddresses")) : null;
        if (setName == null && setPhones == null && setEmails == null
            && (addPhones == null || addPhones.isEmpty()) && (addEmails == null || addEmails.isEmpty())
            && (remPhones == null || remPhones.isEmpty()) && (remEmails == null || remEmails.isEmpty())) {
            return null;
        }
        return new ContactUpdateOperation(query, setName, setPhones, setEmails, addPhones, addEmails, remPhones, remEmails);
    }

    private static ContactDeleteOperation parseContactDeleteOperation(JSONObject operation) {
        String query = optTrimmedString(operation, "query");
        return query == null ? null : new ContactDeleteOperation(query);
    }

    private static final Set<String> LOCAL_DRAFT_FIELDS = Set.of(
        "title", "description", "location", "start", "end", "timeZone"
    );

    private static boolean plainCalendarDraft(JSONObject operation) {
        if (operation == null || operation.length() != 2 || !"calendar_create_local".equals(operation.opt("type"))) return false;
        JSONObject fields = operation.optJSONObject("fields");
        if (fields == null) return false;
        for (var keys = fields.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!LOCAL_DRAFT_FIELDS.contains(key) || !(fields.opt(key) instanceof String)) return false;
        }
        return true;
    }

    private static CalendarCreateLocalOperation parseCalendarCreateLocalOperation(JSONObject operation) {
        JSONObject fields = operation.optJSONObject("fields");
        if (fields == null) return null;
        String title = optTrimmedString(fields, "title");
        String description = optTrimmedString(fields, "description");
        String location = optTrimmedString(fields, "location");
        String start = optTrimmedString(fields, "start");
        String end = optTrimmedString(fields, "end");
        String timeZone = optTrimmedString(fields, "timeZone");
        if ((start != null) != (end != null)) return null;
        if (start != null && (parseInstantOrNull(start) == null || parseInstantOrNull(end) == null)) return null;
        return new CalendarCreateLocalOperation(title, description, location, start, end, timeZone);
    }

    private static CalendarEditLocalOperation parseCalendarEditLocalOperation(JSONObject operation) {
        var edit = AlphaCalendarEdit.parse(operation.toString());
        return edit == null ? null : new CalendarEditLocalOperation(edit);
    }

    private static CalendarReadDayOperation parseCalendarReadDayOperation(JSONObject operation) {
        if (!"calendar_read_day".equals(operation.opt("type")) || !(operation.opt("date") instanceof String date)
            || !CIVIL_DATE_PATTERN.matcher(date).matches() || parseLocalDateOrNull(date) == null) return null;
        if (operation.length() == 2) return new CalendarReadDayOperation(date, null);
        if (operation.length() != 3 || !(operation.opt("days") instanceof Integer days) || days < 1 || days > 31) return null;
        return new CalendarReadDayOperation(date, days);
    }

    private static CalendarAvailabilityOperation parseCalendarAvailabilityOperation(JSONObject operation) {
        var window = AlphaCalendarAvailability.parse(operation.toString());
        return window == null ? null : new CalendarAvailabilityOperation(window);
    }

    private static CalendarNamedDeleteOperation parseCalendarNamedDeleteOperation(JSONObject operation) {
        var request = AlphaCalendarDelete.parse(operation.toString());
        return request == null ? null : new CalendarNamedDeleteOperation(request);
    }

    /** Unknown fields or a normalized type cannot grant permission to bypass Browser review. */
    private static boolean plainBrowserOpen(JSONObject operation) {
        Object type = operation.opt("type");
        if ("browser_navigate".equals(type)) return operation.length() == (operation.has("newTab") ? 3 : 2);
        if ("browser_search".equals(type)) return operation.length() == (operation.has("site") ? 3 : 2);
        if ("browser_tabs_show".equals(type)) return operation.length() == 1;
        return ("browser_find".equals(type) || "browser_history".equals(type)) && operation.length() == 2;
    }

    private static BrowserNavigateOperation parseBrowserNavigateOperation(JSONObject operation) {
        if (!(operation.opt("url") instanceof String)
            || (operation.has("newTab") && !(operation.opt("newTab") instanceof Boolean))) return null;
        String rawUrl = optTrimmedString(operation, "url");
        String safeUrl = AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl(rawUrl);
        if (safeUrl == null) return null;
        boolean newTab = Boolean.TRUE.equals(operation.opt("newTab"));
        return new BrowserNavigateOperation(safeUrl, newTab);
    }

    private static BrowserTabOperation parseBrowserTab(JSONObject operation, String type) {
        if (!type.equals(operation.opt("type"))) return null;
        if ("browser_tab_new".equals(type)) {
            if (operation.length() == 1) return new BrowserNewTab(false);
            return operation.length() == 2 && Boolean.TRUE.equals(operation.opt("private")) ? new BrowserNewTab(true) : null;
        }
        boolean close = "browser_tab_close".equals(type);
        if (close && operation.length() == 1) return new BrowserCloseTab(null);
        if (operation.length() != 2 || !(operation.opt("target") instanceof String words)
            || words.isBlank() || words.length() > 128 || hasDisallowedControlChars(words, false)
            || words.codePoints().anyMatch(cp -> Character.getType(cp) == Character.FORMAT)) return null;
        String target = words.strip();
        return close ? new BrowserCloseTab(target) : new BrowserSwitchTab(target);
    }

    private static BrowserSearchOperation parseBrowserSearchOperation(JSONObject operation) {
        if (!(operation.opt("query") instanceof String)) return null;
        String query = optTrimmedString(operation, "query");
        if (query == null || query.length() > 512) return null;
        String site = optTrimmedString(operation, "site");
        if (operation.has("site") && (!(operation.opt("site") instanceof String) || site == null
            || site.length() > 512 || buildBrowserSearchUri(query, site) == null)) return null;
        return new BrowserSearchOperation(query, site);
    }

    private static BrowserFindOperation parseBrowserFindOperation(JSONObject operation) {
        if (!"browser_find".equals(operation.opt("type")) || operation.length() != 2
            || !(operation.opt("text") instanceof String raw)) return null;
        String text = raw.strip();
        if (text.isEmpty() || text.length() > 256 || hasDisallowedControlChars(raw, false)
            || raw.codePoints().anyMatch(cp -> Character.getType(cp) == Character.FORMAT)) return null;
        return new BrowserFindOperation(text);
    }

    private static BrowserHistoryOperation parseBrowserHistoryOperation(JSONObject operation) {
        if (!"browser_history".equals(operation.opt("type")) || operation.length() != 2
            || !(operation.opt("action") instanceof String action)) return null;
        return switch (action) {
            case "back", "forward", "reload", "stop" -> new BrowserHistoryOperation(action);
            default -> null;
        };
    }

    private static CameraCapturePhotoOperation parseCameraCapturePhotoOperation(JSONObject operation) {
        String rawLens = optTrimmedString(operation, "lens");
        if (!operation.has("lens")) return new CameraCapturePhotoOperation(null);
        if (!(operation.opt("lens") instanceof String) || rawLens == null) return null;
        String norm = rawLens.toLowerCase(Locale.ROOT);
        if ("front".equals(norm)) return new CameraCapturePhotoOperation("front");
        if ("back".equals(norm) || "rear".equals(norm)) return new CameraCapturePhotoOperation("back");
        return null;
    }

    private static FilesFilterOperation parseFilesFilterOperation(JSONObject operation) {
        String text = optTrimmedString(operation, "text");
        if (text == null) text = optTrimmedString(operation, "query");
        String kind = optTrimmedString(operation, "kind");
        String folder = optTrimmedString(operation, "folder");
        if (folder == null) folder = optTrimmedString(operation, "place");
        if ("".equals(operation.opt("folder"))) folder = "";
        if (operation.has("from") || operation.has("to")) return null;
        if (text != null && text.length() > 120) return null;
        if (folder != null && folder.length() > 1024) return null;
        if (kind != null && !Set.of("folder", "image", "video", "audio", "document", "pdf").contains(kind)) return null;
        if (text == null && folder == null && kind == null) return null;
        return new FilesFilterOperation(text, kind, folder);
    }

    private static FilesOpenOperation parseFilesOpenOperation(JSONObject operation) {
        String path = optTrimmedString(operation, "path");
        Integer shown = operation.has("shown") && !operation.isNull("shown") ? operation.optInt("shown", -1) : null;
        if (shown != null && shown <= 0) return null;
        if ((path == null) == (shown == null)) return null;
        if (path != null && path.length() > 1024) return null;
        return new FilesOpenOperation(path, shown);
    }

    private static FilesFolderCreateOperation parseFilesFolderCreateOperation(JSONObject operation) {
        String name = optTrimmedString(operation, "name");
        if (name == null || name.length() > 255 || name.contains("/") || name.contains("\\")
            || name.equals(".") || name.equals("..") || name.chars().anyMatch(Character::isISOControl)) return null;
        if (!(operation.opt("parent") instanceof String parent) || parent.length() > 1024) return null;
        return new FilesFolderCreateOperation(parent, name);
    }

    private static PhotosFilterOperation parsePhotosFilterOperation(JSONObject operation) {
        String text = optTrimmedString(operation, "text");
        String kind = optTrimmedString(operation, "kind");
        if (operation.has("from") || operation.has("to") || operation.has("favorite") || operation.has("album")) return null;
        if (kind != null && !"video".equals(kind)) return null;
        if (text != null && text.length() > 256) return null;
        return new PhotosFilterOperation(text, kind);
    }

    private static PhotosOpenOperation parsePhotosOpenOperation(JSONObject operation) {
        boolean newest = operation.optBoolean("newest", false);
        String kind = optTrimmedString(operation, "kind");
        if (kind != null && !"image".equals(kind) && !"video".equals(kind)) return null;
        String id = optTrimmedString(operation, "id");
        if (!newest && id == null) newest = true;
        return new PhotosOpenOperation(newest, kind, id);
    }

    private static NotesFolderCreateOperation parseNotesFolderCreateOperation(JSONObject operation) {
        String name = optTrimmedString(operation, "name");
        if (name == null || name.length() > 128) return null;
        return new NotesFolderCreateOperation(name);
    }

    private static NotesMoveOperation parseNotesMoveOperation(JSONObject operation) {
        String noteId = optTrimmedString(operation, "noteId");
        if (noteId == null) noteId = optTrimmedString(operation, "id");
        String title = optTrimmedString(operation, "title");
        String folder = optTrimmedString(operation, "folder");
        if (noteId == null && title == null) return null;
        return new NotesMoveOperation(noteId, title, folder);
    }

    private static NotesRestoreOperation parseNotesRestoreOperation(JSONObject operation) {
        String noteId = optTrimmedString(operation, "noteId");
        if (noteId == null) noteId = optTrimmedString(operation, "id");
        String title = optTrimmedString(operation, "title");
        if (noteId == null && title == null) return null;
        return new NotesRestoreOperation(noteId, title);
    }

    private static SystemVolumeOperation parseSystemVolumeOperation(JSONObject operation) {
        String stream = optTrimmedString(operation, "stream");
        if (stream == null) return null;
        String normStream = stream.toLowerCase(Locale.ROOT);
        if (!"media".equals(normStream) && !"ring".equals(normStream) && !"alarm".equals(normStream)) return null;
        String change = optTrimmedString(operation, "change");
        if (change != null) {
            change = change.toLowerCase(Locale.ROOT);
            if (!"up".equals(change) && !"down".equals(change) && !"max".equals(change)
                && !"mute".equals(change) && !"unmute".equals(change)) return null;
        }
        Integer percent = null;
        if (operation.has("percent") && !operation.isNull("percent")) {
            int p = operation.optInt("percent", -1);
            if (p < 0 || p > 100) return null;
            percent = p;
        }
        if (change == null && percent == null) return null;
        return new SystemVolumeOperation(normStream, change, percent);
    }

    private static SystemAppearanceOperation parseSystemAppearanceOperation(JSONObject operation) {
        String theme = optTrimmedString(operation, "theme");
        if (theme == null) return null;
        String norm = theme.toLowerCase(Locale.ROOT);
        if (!"light".equals(norm) && !"dark".equals(norm) && !"system".equals(norm)) return null;
        return new SystemAppearanceOperation(norm);
    }

    private static SystemTextSizeOperation parseSystemTextSizeOperation(JSONObject operation) {
        String change = optTrimmedString(operation, "change");
        if (change != null) {
            change = change.toLowerCase(Locale.ROOT);
            if (!"smaller".equals(change) && !"larger".equals(change)) return null;
        }
        Integer percent = null;
        if (operation.has("percent") && !operation.isNull("percent")) {
            int p = operation.optInt("percent", -1);
            if (p < 50 || p > 200) return null;
            percent = p;
        }
        if ((change == null) == (percent == null) || (percent != null && !(operation.opt("percent") instanceof Integer))) return null;
        return new SystemTextSizeOperation(change, percent);
    }

    private static ScreenPressOperation parseScreenPressOperation(JSONObject operation) {
        String label = optTrimmedString(operation, "label");
        if (label == null || label.length() > 200 || hasDisallowedControlChars(label, false)) {
            return null;
        }
        return new ScreenPressOperation(label);
    }

    private static ScreenFillOperation parseScreenFillOperation(JSONObject operation) {
        String label = optTrimmedString(operation, "label");
        if (label == null || label.length() > 200 || hasDisallowedControlChars(label, false)) {
            return null;
        }
        if (!operation.has("value") || operation.isNull("value")) {
            return null;
        }
        Object rawValue = operation.opt("value");
        if (!(rawValue instanceof String value) || value.length() > 4000 || hasDisallowedControlChars(value, true)) {
            return null;
        }
        return new ScreenFillOperation(label, value);
    }

    private static boolean hasDisallowedControlChars(String text, boolean allowNewlineAndTab) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\u2028' || c == '\u2029' || c == 0x7F) {
                return true;
            }
            if (c < 0x20) {
                if (!allowNewlineAndTab || (c != '\n' && c != '\t')) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Surfaces the mandatory owner-review card for an SMS {@code proposal} and settles only after owner decision. */
    public CompletableFuture<ExecutionOutcome> reviewAndExecuteProposal(
        Rpc rpc,
        EnrollmentState state,
        PendingSmsProposal proposal,
        ProposalReviewer reviewer
    ) {
        if (proposal == null) {
            return CompletableFuture.completedFuture(ExecutionOutcome.ABORTED);
        }
        PendingDeviceProposal wrapped = new PendingDeviceProposal(
            proposal.id(),
            proposal.digest(),
            proposal.enrollmentId(),
            proposal.expiresAt(),
            proposal.operation()
        );
        return reviewAndExecuteDeviceProposal(rpc, state, wrapped, reviewer);
    }

    /** Surfaces the mandatory owner-review card for any supported {@code proposal} and settles only after owner decision. */
    public CompletableFuture<ExecutionOutcome> reviewAndExecuteDeviceProposal(
        Rpc rpc,
        EnrollmentState state,
        PendingDeviceProposal proposal,
        ProposalReviewer reviewer
    ) {
        if (reviewer == null) {
            return CompletableFuture.completedFuture(ExecutionOutcome.ABORTED);
        }
        return reviewAndExecuteDeviceProposal(rpc, state, proposal, asTrackedReviewer(reviewer));
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    public record CalendarOrigin(String requestId, String conversationId, String inReplyTo, String agentId, String owner) {
        static CalendarOrigin parse(JSONObject entry) {
            var origin = entry.optJSONObject("readReplyOrigin");
            if (origin == null || origin.length() != 4 || !Integer.valueOf(1).equals(origin.opt("version"))
                || !(origin.opt("requestId") instanceof String request) || !validRequest(request)
                || !(origin.opt("conversationId") instanceof String conversation) || !AlphaIpcContract.isConversationId(conversation)
                || !(origin.opt("inReplyTo") instanceof String message) || !PROPOSAL_ID_PATTERN.matcher(message).matches()
                || !"device_action".equals(entry.opt("action"))
                || !(entry.opt("agentId") instanceof String agent) || agent.isBlank() || !agent.equals(entry.opt("requestedBy"))
                || !(entry.opt("subjectUserId") instanceof String owner) || owner.isBlank()) return null;
            return new CalendarOrigin(request, conversation, message, agent, owner);
        }

        private static boolean validRequest(String id) {
            return id != null && !id.isBlank() && id.length() <= 128 && id.trim().equals(id) && !id.contains("\0");
        }
    }

    private static final Pattern CALENDAR_REQUEST_KEY = Pattern.compile(
        "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"
    );

    record CalendarDestination(AlphaAgentService.Session session, String caller, boolean directAllowed,
        String questionDigest, Consumer<String> resident) {}

    @FunctionalInterface
    interface CalendarDelivery {
        void deliver(CalendarDestination destination, CalendarOrigin origin, AgentChannel.Response response);
    }

    record CalendarRequest(String requestId, String conversationId, long epoch, String agent, String owner,
        String enrollment, CalendarDestination destination, BooleanSupplier sheetSource, Set<String> capabilities) {
        // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
        CalendarRequest confirmedBy(long status, JSONObject terminal) {
            if (destination == null) return this;
            if (status != 200 || terminal == null || Boolean.FALSE.equals(terminal.opt("ok")) || Boolean.FALSE.equals(terminal.opt("success"))
                || terminal.has("failureKind") || terminal.has("error") || terminal.has("cutOffEffect") || terminal.has("abortCause")
                || terminal.has("cloudCode") || terminal.has("planAction")
                || !(terminal.opt("userMessageId") instanceof String user) || !PROPOSAL_ID_PATTERN.matcher(user).matches()
                || !(terminal.opt("messageId") instanceof String reply) || !PROPOSAL_ID_PATTERN.matcher(reply).matches()
                || user.equals(reply) || requestId.equals(user) || requestId.equals(reply)
                || terminal.has("conversationId") && !conversationId.equals(terminal.opt("conversationId"))
                || terminal.has("clientMessageId") && !requestId.equals(terminal.opt("clientMessageId"))
                || terminal.has("requestId") && !requestId.equals(terminal.opt("requestId"))) return null;
            var actions = terminal.optJSONArray("actionResults");
            if (destination.directAllowed() && (actions == null || actions.length() != 1
                || terminal.has("review") || terminal.has("proposal"))) {
                return addressedTo(destination.session(), destination.caller(), false, null);
            }
            return this;
        }

        CalendarRequest forResident(AlphaAgentService.Session session, String question, Consumer<String> receive) {
            if (session == null || session.epoch() != epoch || session.ownerScope() == null || session.ownerScope().isBlank()
                || !CALENDAR_REQUEST_KEY.matcher(requestId).matches()
                || question == null || question.isBlank() || receive == null || destination != null) return null;
            return new CalendarRequest(requestId, conversationId, epoch, agent, owner, enrollment,
                new CalendarDestination(session, null, false, AlphaCalendarCompletionMailbox.questionDigest(question), receive),
                null, capabilities);
        }

        CalendarRequest addressedTo(AlphaAgentService.Session session, String caller, boolean directAllowed,
            BooleanSupplier sheetSource) {
            if (session == null || session.epoch() != epoch || session.ownerScope() == null || session.ownerScope().isBlank()
                || !CALENDAR_REQUEST_KEY.matcher(requestId).matches() || !AlphaCalendarCompletionMailbox.allowed(caller)) return this;
            return new CalendarRequest(requestId, conversationId, epoch, agent, owner, enrollment,
                new CalendarDestination(session, caller, directAllowed && !AlphaPreferencesProvider.hasUnconfirmedChoices(), null, null), sheetSource, capabilities);
        }
    }

    CalendarRequest calendarRequest(String requestId, String conversationId, long epoch, Map<String, Object> headers) {
        var state = cachedEnrollment;
        if (state == null || headers == null || epoch <= 0 || epoch != state.servingEpoch() || !CalendarOrigin.validRequest(requestId)
            || !AlphaIpcContract.isConversationId(conversationId) || state.identityId().isBlank() || state.enrollmentId().isBlank()
            || !state.agentId().equals(headers.get(HEADER_DEVICE_ID)) || !state.key().equals(headers.get(HEADER_DEVICE_KEY))
            || !(headers.get(HEADER_DEVICE_CAPABILITIES) instanceof String offered)) return null;
        var capabilities = new LinkedHashSet<>(List.of(offered.split(",")));
        capabilities.retainAll(state.capabilities());
        capabilities.retainAll(Set.of(CAP_CALENDAR_EDIT_DRAFT_V1, CAP_CALENDAR_DAY_READ_V1,
            CAP_CALENDAR_NEXT_READ_V1, CAP_CALENDAR_AVAILABILITY_READ_V1));
        if (capabilities.isEmpty()) return null;
        return new CalendarRequest(requestId, conversationId, epoch, state.agentId(), state.identityId(),
            state.enrollmentId(), null, null, Set.copyOf(capabilities));
    }

    private boolean currentCalendarRead(PendingDeviceProposal proposal, EnrollmentState state, FilesTurn turn) {
        if (proposal.calendarOrigin() == null) return proposal.requestMessageId().isEmpty();
        try {
            return matchesCalendarTurn(proposal, state, turn)
                && Instant.parse(proposal.expiresAt()).isAfter(actionExecutor.now()) && turn.current().getAsBoolean();
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private boolean matchesCalendarTurn(PendingDeviceProposal proposal, EnrollmentState state, FilesTurn turn) {
        CalendarOrigin origin = proposal.calendarOrigin();
        if (origin == null) return false;
        if (state != cachedEnrollment || turn == null || turn.reply() == null
            || turn.calendarRequest() == null || proposal.workflow()) return false;
        CalendarRequest call = turn.calendarRequest();
        var authority = turn.reply().actions().get(proposal.id());
        if (proposal.requestMessageId().isEmpty() ? authority != AlphaFilesReply.Authority.REVIEW
            : authority != AlphaFilesReply.Authority.DIRECT || !origin.inReplyTo().equals(proposal.requestMessageId())) return false;
        String required = proposal.operation() instanceof CalendarEditLocalOperation
            ? CAP_CALENDAR_EDIT_DRAFT_V1 : calendarReadCapability(proposal.operation());
        return required != null && state.capabilities().contains(required) && call.capabilities().contains(required)
            && state.servingEpoch() == call.epoch() && call.agent().equals(state.agentId())
            && call.owner().equals(state.identityId()) && call.enrollment().equals(state.enrollmentId())
            && call.agent().equals(origin.agentId()) && call.agent().equals(proposal.installationId())
            && call.owner().equals(origin.owner()) && call.enrollment().equals(proposal.enrollmentId())
            && call.requestId().equals(origin.requestId()) && call.conversationId().equals(origin.conversationId())
            && turn.reply().messageId().equals(origin.inReplyTo());
    }

    private static String calendarReadCapability(DeviceOperation op) {
        if (op instanceof CalendarReadDayOperation) return CAP_CALENDAR_DAY_READ_V1;
        if (op instanceof CalendarReadNextOperation) return CAP_CALENDAR_NEXT_READ_V1;
        if (op instanceof CalendarAvailabilityOperation) return CAP_CALENDAR_AVAILABILITY_READ_V1;
        return null;
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    private boolean visibleCalendarRead(PendingDeviceProposal proposal, EnrollmentState state, FilesTurn turn) {
        if (turn == null || turn.calendarSource() == null || proposal.calendarOrigin() == null) return false;
        try {
            var source = turn.calendarSource();
            boolean resident = needsResidentReadGuard(proposal, turn);
            var read = resident ? turn.readTurn() : reviewedReply(proposal, turn);
            return currentCalendarRead(proposal, state, turn)
                && (read == null ? !resident : read.matches(proposal, state, turn.reply()))
                && source.current().getAsBoolean()
                && (!(proposal.operation() instanceof CalendarAvailabilityOperation) || source.availability().getAsBoolean())
                && turn.current().getAsBoolean() && cachedEnrollment == state;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private boolean currentProposalTurn(Rpc rpc, PendingDeviceProposal proposal, EnrollmentState state, FilesTurn turn) {
        if (calendarReadCapability(proposal.operation()) != null) {
            return visibleCalendarRead(proposal, state, turn) && currentCalendarSettlement(rpc, state)
                && visibleCalendarRead(proposal, state, turn);
        }
        if (proposal.calendarOrigin() == null) return turn == null || admitsDirectOpen(proposal, state, turn);
        return currentCalendarRead(proposal, state, turn)
            && state.enrollmentId().equals(readContextEnrollmentId(rpc, state.headers(), state.agentId(), state.identityId()))
            && currentCalendarRead(proposal, state, turn);
    }

    /** A prompt can veto a shortcut. The signed turn supplies authority. */
    private static final Pattern CALENDAR_REVIEW_REQUEST = Pattern.compile(
        "\\b(?:review(?:ing)?|approv(?:e|al|ing)|confirm(?:ation)?|permission|ask\\s+(?:me|first|before)|"
            + "check\\s+with\\s+me|wait\\s+for|hold\\s+off|do\\s+not|don['’]?t|guests?|attendees?|invit\\w*)\\b",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    static boolean calendarPromptAllowsDraft(String prompt) {
        if (prompt == null || prompt.isBlank()) return false;
        String request = prompt.trim().replaceFirst("(?i)\\bwith no guests[.!?]?$", "").trim();
        return !request.isEmpty() && !CALENDAR_REVIEW_REQUEST.matcher(request).find();
    }

    /** Checks the live owner, consent and request before and after claiming a proposal. */
    private boolean admitsDirectOpen(PendingDeviceProposal proposal, EnrollmentState state, FilesTurn turn) {
        if (proposal.workflow() || turn == null
            || (turn.mode() != AlphaFilesReply.Mode.TYPED && turn.mode() != AlphaFilesReply.Mode.SPOKEN)
            || !turn.requestedDirectly(proposal) || turn.reply().messageId().isBlank()
            || !turn.reply().messageId().equals(proposal.requestMessageId())
            || state.enrollmentId() == null || state.enrollmentId().isBlank()
            || !state.enrollmentId().equals(proposal.enrollmentId())
            || !state.agentId().equals(proposal.installationId())) return false;
        BooleanSupplier source = turn.directSource();
        if (proposal.operation() instanceof CalendarCreateLocalOperation) {
            if (!turn.calendarDraftAllowed() || !state.capabilities().contains(CAP_CALENDAR_DRAFT_V1)) return false;
        } else if (proposal.operation() instanceof CalendarEditLocalOperation) {
            if (!turn.calendarDraftAllowed() || proposal.calendarOrigin() == null || calendarDelivery == null
                || !currentCalendarRead(proposal, state, turn) || turn.calendarRequest().destination() == null
                || !turn.calendarRequest().destination().directAllowed() || AlphaPreferencesProvider.hasUnconfirmedChoices()) return false;
            if (AlphaIpcContract.OS_OVERLAY_PACKAGE.equals(turn.calendarRequest().destination().caller())) {
                source = turn.calendarRequest().sheetSource();
                if (source == null) return false;
            }
        } else if (proposal.operation() instanceof BrowserNavigateOperation
            || proposal.operation() instanceof BrowserSearchOperation
            || proposal.operation() instanceof BrowserTabsShowOperation
            || proposal.operation() instanceof BrowserFindOperation
            || proposal.operation() instanceof BrowserHistoryOperation) {
            if (!state.capabilities().contains(CAP_BROWSER_OPEN_DIRECT_V1)) return false;
        } else {
            return false;
        }
        try {
            return Instant.parse(proposal.expiresAt()).isAfter(actionExecutor.now())
                && !askFirstSupplier.getAsBoolean() && turn.current().getAsBoolean() && source.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static boolean systemControlCurrent(EnrollmentState state, PendingDeviceProposal proposal, FilesTurn turn, Instant now) {
        try {
            return state.servingEpoch() > 0 && state.capabilities().contains(CAP_SYSTEM_CONTROLS_V1)
                && state.enrollmentId() != null && !state.enrollmentId().isBlank()
                && state.enrollmentId().equals(proposal.enrollmentId())
                && (proposal.installationId().isBlank() || state.agentId().equals(proposal.installationId()))
                && Instant.parse(proposal.expiresAt()).isAfter(now)
                && (turn == null || turn.current().getAsBoolean());
        } catch (RuntimeException stale) {
            return false;
        }
    }

    /** System controls carry the owner's message independently of the negotiated Files mode. */
    private static boolean directlyRequestedSystemControl(EnrollmentState state, PendingDeviceProposal proposal, FilesTurn turn) {
        if (turn == null || !state.agentId().equals(proposal.installationId())) return false;
        var reply = turn.reply();
        return !reply.messageId().isBlank() && reply.messageId().equals(proposal.requestMessageId())
            && reply.actions().size() == 1 && reply.actions().get(proposal.id()) == AlphaFilesReply.Authority.DIRECT;
    }

    static boolean canExecuteDirectlyWithoutReview(PendingDeviceProposal proposal) {
        if (proposal == null || proposal.workflow() || proposal.operation() == null) {
            return false;
        }
        DeviceOperation op = proposal.operation();
        if (op instanceof OpenViewOperation
            || op instanceof PhoneKeypadOperation
            || op instanceof ContactShowOperation
            || op instanceof FilesFilterOperation
            || op instanceof FilesOpenOperation
            || op instanceof PhotosFilterOperation
            || op instanceof PhotosOpenOperation
            || isSystemControl(op)) {
            return true;
        }
        if (op instanceof SmsComposeOperation sms) {
            return sms.opensConversation();
        }
        return false;
    }

    /** Surfaces a tracked owner-review card for {@code proposal}, or runs eligible non-destructive opens directly when Ask-before-acting is off. */
    public CompletableFuture<ExecutionOutcome> reviewAndExecuteDeviceProposal(
        Rpc rpc,
        EnrollmentState state,
        PendingDeviceProposal proposal,
        TrackedProposalReviewer reviewer
    ) {
        return reviewAndExecuteDeviceProposal(rpc, state, proposal, reviewer, null, false, null);
    }

    private CompletableFuture<ExecutionOutcome> reviewAndExecuteDeviceProposal(
        Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal, TrackedProposalReviewer reviewer,
        FilesTurn turn, boolean refreshed
    ) {
        return reviewAndExecuteDeviceProposal(rpc, state, proposal, reviewer, turn, refreshed, null);
    }

    private CompletableFuture<ExecutionOutcome> reviewAndExecuteDeviceProposal(
        Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal, TrackedProposalReviewer reviewer,
        FilesTurn turn, boolean refreshed, Runnable afterDayReadCompletion
    ) {
        CompletableFuture<ExecutionOutcome> settled = new CompletableFuture<>();
        if (rpc == null || state == null || proposal == null || proposal.operation() == null || reviewer == null) {
            settled.complete(ExecutionOutcome.ABORTED);
            return settled;
        }
        DeviceOperation op = proposal.operation();
        boolean files = isFilesOperation(op);
        BrowserTabOperation tab = op instanceof BrowserTabOperation change ? change : null;
        BrowserTurn tabs = turn == null ? null : turn.tabs();
        boolean calendarRead = calendarReadCapability(op) != null;
        ReadTurn read = reviewedReply(proposal, turn);
        boolean systemControl = isSystemControl(op);
        BooleanSupplier live;
        if (tab != null) {
            live = () -> tabs != null && turn.current().getAsBoolean()
                && tabs.admits(state, proposal, turn.reply(), actionExecutor.now());
        } else if (read != null) {
            live = () -> (!calendarRead || visibleCalendarRead(proposal, state, turn))
                && read.matches(proposal, state, turn.reply())
                && !Instant.MAX.equals(parseProposalExpiryOrMax(proposal.expiresAt()))
                && parseProposalExpiryOrMax(proposal.expiresAt()).isAfter(actionExecutor.now());
        } else if (calendarRead) {
            live = () -> visibleCalendarRead(proposal, state, turn);
        } else if (systemControl) {
            live = () -> systemControlCurrent(state, proposal, turn, actionExecutor.now());
        } else if (op instanceof CalendarEditLocalOperation) {
            live = () -> currentCalendarRead(proposal, state, turn);
        } else if (op instanceof CalendarNamedDeleteOperation) {
            live = () -> turn == null || turn.current().getAsBoolean();
        } else {
            live = () -> !files || (turn != null && turn.admits(proposal, state, actionExecutor.now()));
        }
        if (!live.getAsBoolean()) {
            if (read != null) read.show(READ_UNCONFIRMED);
            return CompletableFuture.completedFuture(ExecutionOutcome.UNREVIEWED);
        }
        boolean askFirst = askFirstSupplier == null || askFirstSupplier.getAsBoolean();
        boolean directOpen = !askFirst && admitsDirectOpen(proposal, state, turn);
        boolean directTab = tab != null && !askFirst && state.capabilities().contains(CAP_BROWSER_OPEN_DIRECT_V1)
            && turn.reply().actions().get(proposal.id()) == AlphaFilesReply.Authority.DIRECT && tabs.direct(tab);
        boolean direct = directOpen || directTab ||
            (!askFirst && canExecuteDirectlyWithoutReview(proposal) && (!files || turn.requestedDirectly(proposal))
                && (!systemControl || directlyRequestedSystemControl(state, proposal, turn)));
        if (files && !direct && turn.mode() == AlphaFilesReply.Mode.SPOKEN) {
            handledProposalIds.remove(proposal.id());
            return CompletableFuture.completedFuture(ExecutionOutcome.UNREVIEWED);
        }
        BoundAction prepared = tab != null ? tabs.bind().apply(tab) : !files ? null : direct && turn.frame() != null
            ? turn.frame().prepareBound(op) : actionExecutor.prepareFiles(op, state.servingEpoch(), !direct);
        AtomicBoolean answered = new AtomicBoolean();
        if (!live.getAsBoolean()) {
            handledProposalIds.remove(proposal.id());
            return CompletableFuture.completedFuture(ExecutionOutcome.UNREVIEWED);
        }
        if (tab != null && (prepared == null || !prepared.current())) {
            return CompletableFuture.completedFuture(ExecutionOutcome.UNAVAILABLE);
        }
        if (files && prepared == null) {
            boolean waitForFiles = op instanceof FilesFolderCreateOperation
                || (!direct && op instanceof FilesOpenOperation open && open.path() != null && open.shown() == null);
            if (refreshed || !waitForFiles) {
                handledProposalIds.remove(proposal.id());
                return CompletableFuture.completedFuture(ExecutionOutcome.UNAVAILABLE);
            }
            String reviewId = reviewIdForProposal(proposal.id());
            Runnable reread = () -> {
                boolean valid = live.getAsBoolean() && fetchPendingProposals(rpc, state).contains(proposal) && live.getAsBoolean();
                if (!answered.compareAndSet(false, true)) return;
                turn.dismiss().accept(reviewId);
                if (!valid) {
                    handledProposalIds.remove(proposal.id());
                    settled.complete(ExecutionOutcome.UNREVIEWED);
                    return;
                }
                reviewAndExecuteDeviceProposal(rpc, state, proposal, reviewer, turn, true)
                    .whenComplete((outcome, failure) -> settled.complete(failure == null ? outcome : ExecutionOutcome.ABORTED));
            };
            waitingForFiles.set(reread);
            reviewer.review(reviewId, FILES_NOTICE, "Open Files to review this action.",
                "Return to the requested listing in Files.", "", "Decline", approved -> {
                    if (!answered.compareAndSet(false, true)) return;
                    waitingForFiles.compareAndSet(reread, null);
                    if (!Boolean.FALSE.equals(approved) || !live.getAsBoolean()) {
                        handledProposalIds.remove(proposal.id());
                        settled.complete(ExecutionOutcome.UNREVIEWED);
                        return;
                    }
                    try {
                        executor.execute(() -> settled.complete(live.getAsBoolean()
                            ? settleOwnerDecision(rpc, state, proposal, null, false, null, null, live, null)
                            : ExecutionOutcome.UNREVIEWED));
                    } catch (RejectedExecutionException closed) {
                        settled.complete(ExecutionOutcome.ABORTED);
                    }
                });
            return settled;
        }
        BoundAction bound = prepared == null ? null : new BoundAction() {
            private boolean permitted() {
                return live.getAsBoolean() && (!direct || (askFirstSupplier != null && !askFirstSupplier.getAsBoolean()));
            }
            @Override public boolean current() {
                return permitted() && prepared.current() && permitted();
            }
            @Override public ExecutionOutcome execute() {
                return permitted() ? prepared.execute() : ExecutionOutcome.UNAVAILABLE;
            }
        };
        ResolvedContact preResolved = preResolveForReview(op);
        if (direct) {
            BooleanSupplier directLive = () -> live.getAsBoolean()
                && askFirstSupplier != null && !askFirstSupplier.getAsBoolean();
            FilesTurn source = directOpen && op instanceof CalendarEditLocalOperation
                ? new FilesTurn(turn.reply(), turn.mode(), () -> admitsDirectOpen(proposal, state, turn),
                    turn.directSource(), null, turn.dismiss(), turn.calendarDraftAllowed(), turn.calendarRequest(), null)
                : directOpen ? turn : null;
            try {
                executor.execute(() -> {
                    ExecutionOutcome outcome = settleOwnerDecision(rpc, state, proposal, preResolved, true, bound, source, directLive, null, afterDayReadCompletion);
                    settled.complete(outcome);
                });
            } catch (RejectedExecutionException closed) {
                settled.complete(ExecutionOutcome.ABORTED);
            }
            return settled;
        }
        ReviewPrompt prompt = buildReviewPrompt(op, preResolved);
        reviewer.review(
            reviewIdForProposal(proposal.id()),
            prompt.approveLabel().isEmpty() ? FILES_NOTICE : TRACKED_REVIEW_KIND,
            prompt.title(),
            prompt.detail(),
            prompt.approveLabel(),
            prompt.cancelLabel(),
            approved -> {
                if (!answered.compareAndSet(false, true)) return;
                if (approved == null) {
                    handledProposalIds.remove(proposal.id());
                    settled.complete(ExecutionOutcome.UNREVIEWED);
                    return;
                }
                try {
                    executor.execute(() -> {
                        ExecutionOutcome outcome = live.getAsBoolean()
                            ? settleOwnerDecision(rpc, state, proposal, preResolved, approved, bound,
                                calendarRead || proposal.calendarOrigin() != null ? turn : null, live, read, afterDayReadCompletion)
                            : ExecutionOutcome.UNREVIEWED;
                        if (outcome == ExecutionOutcome.UNREVIEWED) handledProposalIds.remove(proposal.id());
                        if (read != null && approved && outcome != ExecutionOutcome.APPLIED) read.show(READ_UNCONFIRMED);
                        settled.complete(outcome);
                    });
                } catch (RejectedExecutionException closed) {
                    settled.complete(ExecutionOutcome.ABORTED);
                }
            }
        );
        return settled;
    }

    private ResolvedContact preResolveForReview(DeviceOperation op) {
        if (op instanceof SmsComposeOperation sms) {
            return resolveRecipient(sms.isContactTarget(), sms.targetValue());
        }
        if (op instanceof PhoneDialOperation dial) {
            return resolveRecipient(dial.isContactTarget(), dial.targetValue());
        }
        if (op instanceof ContactUpdateOperation update) {
            return actionExecutor.findContact(update.query());
        }
        if (op instanceof ContactDeleteOperation del) {
            return actionExecutor.findContact(del.query());
        }
        return null;
    }

    private ResolvedContact resolveRecipient(boolean contactTarget, String targetValue) {
        if (!contactTarget) {
            return new ResolvedContact(targetValue, targetValue, false);
        }
        return contactResolver == null ? null : contactResolver.resolve(targetValue);
    }

    private record ReviewPrompt(String title, String detail, String approveLabel, String cancelLabel) {}

    /** Shows the dates and offsets the Calendar editor displays in the device zone. */
    private static String calendarDraftWhen(CalendarCreateLocalOperation draft, ZoneId zone) {
        Instant start = parseInstantOrNull(draft.start());
        Instant end = parseInstantOrNull(draft.end());
        if (start == null || end == null) return draft.start() + " to " + draft.end();
        var from = start.atZone(zone);
        var until = end.atZone(zone);
        var date = DateTimeFormatter.ofPattern("MMM d, uuuu, ", Locale.US);
        var time = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
        var offset = DateTimeFormatter.ofPattern(" O", Locale.US);
        boolean sameDay = from.toLocalDate().equals(until.toLocalDate());
        boolean sameOffset = from.getOffset().equals(until.getOffset());
        return date.format(from) + time.format(from) + (sameOffset ? "" : offset.format(from))
            + " to " + (sameDay ? "" : date.format(until)) + time.format(until) + offset.format(until);
    }

    // spec/app/contacts/agent.md, "A request is shown only for exactly one number or contact, and a choice is offered only when several or more matched"
    private static ReviewPrompt unmatchedContact(String title, String query, ResolvedContact resolved) {
        return new ReviewPrompt(title, resolved != null && resolved.ambiguous()
            ? "Several contacts match \"" + query + "\". Ask again with the full name."
            : "Couldn’t find a contact matching \"" + query + "\" on your phone.", "", "Cancel");
    }

    private static boolean renames(SavedContact contact, ContactUpdateOperation op) {
        return op.setDisplayName() != null && !op.setDisplayName().equals(contact.displayName());
    }

    private ReviewPrompt buildReviewPrompt(DeviceOperation op, ResolvedContact resolved) {
        if (op instanceof SmsComposeOperation sms) {
            String title = sms.opensConversation() ? "Open text conversation?" : "Open text message draft?";
            String approve = sms.opensConversation() ? "Open Messages" : "Open draft";
            return new ReviewPrompt(title, buildReviewDetail(sms, resolved), approve, "Cancel");
        }
        if (op instanceof PhoneKeypadOperation keypad) {
            String detail = keypad.number() == null
                ? "Open the Phone keypad."
                : "Open the Phone keypad prefilled with " + keypad.number() + " (does not place a call).";
            return new ReviewPrompt("Open phone keypad?", detail, "Open keypad", "Cancel");
        }
        if (op instanceof PhoneDialOperation dial) {
            StringBuilder sb = new StringBuilder("Dialer target: ");
            appendResolvedRecipient(sb, dial.isContactTarget(), dial.targetValue(), resolved);
            sb.append("\n\nOpens the dialer with this number prefilled. No call will be placed automatically.");
            return new ReviewPrompt("Open dialer?", sb.toString(), "Open dialer", "Cancel");
        }
        if (op instanceof OpenViewOperation openView) {
            String label = capitalizeViewLabel(openView.view());
            return new ReviewPrompt("Open " + label + "?", "Switch to " + label + " on your phone.", "Open app", "Cancel");
        }
        if (op instanceof CallsReadRecentOperation calls) {
            String scope = calls.missedOnly() ? "recent missed calls" : "recent calls";
            String win = calls.window() == null ? "" : " from " + calls.window();
            return new ReviewPrompt(
                "Share recent call history?",
                "Read " + scope + win + " from your phone's call log and share them with Ask Alpha.",
                "Share calls",
                "Cancel"
            );
        }
        if (op instanceof MessagesReadRecentOperation msgs) {
            StringBuilder sb = new StringBuilder("Read ");
            sb.append(msgs.unreadOnly() ? "unread " : "recent ");
            sb.append("text messages (window: ").append(msgs.window()).append(')');
            if (msgs.person() != null) {
                sb.append(" with ").append(msgs.person());
            }
            sb.append(" and share them with Ask Alpha.");
            return new ReviewPrompt("Share recent text messages?", sb.toString(), "Share messages", "Cancel");
        }
        if (op instanceof SmsLatestSenderOperation sender) {
            String detail = sender.includeAddress()
                ? "Read the phone number of the latest incoming SMS sender and share it with Ask Alpha."
                : "Read the last 4 digits of the latest incoming SMS sender and share them with Ask Alpha.";
            return new ReviewPrompt("Share latest SMS sender?", detail, "Share sender", "Cancel");
        }
        if (op instanceof ContactShowOperation show) {
            return new ReviewPrompt(
                "Open contact?",
                "Open contact details for " + show.query() + " in Contacts.",
                "Open contact",
                "Cancel"
            );
        }
        if (op instanceof ContactCreateOperation create) {
            StringBuilder sb = new StringBuilder("Open a new contact draft in Contacts:");
            if (create.displayName() != null) sb.append("\nName: ").append(create.displayName());
            if (!create.phoneNumbers().isEmpty()) sb.append("\nPhone: ").append(String.join(", ", create.phoneNumbers()));
            if (!create.emailAddresses().isEmpty()) sb.append("\nEmail: ").append(String.join(", ", create.emailAddresses()));
            return new ReviewPrompt("Open new contact draft?", sb.toString(), "Open draft", "Cancel");
        }
        if (op instanceof ContactUpdateOperation update) {
            if (resolved == null || resolved.saved() == null) {
                return unmatchedContact("Update contact?", update.query(), resolved);
            }
            SavedContact contact = resolved.saved();
            var phones = ContactValuesChange.phones(contact, update);
            var emails = ContactValuesChange.emails(contact, update);
            boolean renames = renames(contact, update);
            if (!renames && phones.isEmpty() && emails.isEmpty()) {
                return new ReviewPrompt("Update contact?",
                    "\"" + contact.displayName() + "\" would stay as it is. Nothing to change.", "", "Cancel");
            }
            StringBuilder sb = new StringBuilder("Update contact \"").append(contact.displayName()).append("\":");
            if (renames) {
                sb.append("\nRename from: ").append(contact.displayName()).append("\nRename to: ").append(update.setDisplayName());
            }
            phones.describe(sb, "phone");
            emails.describe(sb, "email");
            return new ReviewPrompt("Update contact?", sb.toString(), "Save changes", "Cancel");
        }
        if (op instanceof ContactDeleteOperation del) {
            if (resolved == null || resolved.saved() == null) {
                return unmatchedContact("Delete contact?", del.query(), resolved);
            }
            SavedContact contact = resolved.saved();
            StringBuilder sb = new StringBuilder("Permanently delete contact \"").append(contact.displayName())
                .append("\" from your phone.");
            new ContactValuesChange(contact.phoneNumbers(), List.of(), List.of()).describe(sb, "phone");
            new ContactValuesChange(contact.emailAddresses(), List.of(), List.of()).describe(sb, "email");
            return new ReviewPrompt("Delete contact?", sb.toString(), "Delete contact", "Cancel");
        }
        if (op instanceof CalendarCreateLocalOperation cal) {
            StringBuilder sb = new StringBuilder("Open a new event draft in Calendar:");
            if (cal.title() != null) sb.append("\nTitle: ").append(cal.title());
            if (cal.start() != null && cal.end() != null) sb.append("\nWhen: ").append(calendarDraftWhen(cal, actionExecutor.timeZone()));
            if (cal.location() != null) sb.append("\nLocation: ").append(cal.location());
            if (cal.description() != null) sb.append("\nNotes: ").append(cal.description());
            return new ReviewPrompt("Open new calendar event draft?", sb.toString(), "Open draft", "Cancel");
        }
        if (op instanceof CalendarEditLocalOperation action) {
            var edit = action.edit();
            StringBuilder sb = new StringBuilder("Find and open local calendar event to edit:");
            if (edit.eventTitle() != null) sb.append("\nEvent: ").append(edit.eventTitle());
            if (edit.eventDate() != null) sb.append("\nDate: ").append(edit.eventDate());
            if (edit.eventTime() != null) sb.append("\nTime: ").append(edit.eventTime());
            if (edit.changeTitle() != null) sb.append("\nNew title: ").append(edit.changeTitle());
            if (edit.changeDate() != null) sb.append("\nNew date: ").append(edit.changeDate());
            if (edit.changeTime() != null) sb.append("\nNew time: ").append(edit.changeTime());
            if (edit.changeDurationMinutes() != null) sb.append("\nNew length in minutes: ").append(edit.changeDurationMinutes());
            if (edit.changeLocation() != null) sb.append(edit.changeLocation().isEmpty()
                ? "\nClear location" : "\nNew location: " + edit.changeLocation());
            if (edit.changeDescription() != null) sb.append(edit.changeDescription().isEmpty()
                ? "\nClear notes" : "\nNew notes: " + edit.changeDescription());
            sb.append("\nCalendar will share matching titles and times. Review the edit in Calendar before saving.");
            return new ReviewPrompt("Open calendar event to edit?", sb.toString(), "Open event", "Cancel");
        }
        if (op instanceof CalendarReadDayOperation day) {
            String span = day.days() == 1 ? day.date() : (day.date() + " (" + day.days() + " days)");
            return new ReviewPrompt(
                "Share calendar events?",
                "Read your phone calendar for " + span + " and share events with Ask Alpha.",
                "Share schedule",
                "Cancel"
            );
        }
        if (op instanceof CalendarReadNextOperation) {
            return new ReviewPrompt(
                "Share next calendar event?",
                "Read your next upcoming calendar event (within 30 days) and share it with Ask Alpha.",
                "Share next event",
                "Cancel"
            );
        }
        if (op instanceof CalendarNamedDeleteOperation del) {
            var request = del.request();
            StringBuilder sb = new StringBuilder("Review deleting \"").append(request.name()).append("\"");
            if (request.date() != null) {
                sb.append(" on ").append(request.date());
                if (request.time() != null) {
                    sb.append(" at ").append(String.format(Locale.ROOT, "%02d:%02d",
                        request.time().getHour(), request.time().getMinute()));
                }
            }
            sb.append(" in Calendar. You will confirm inside Calendar before anything is deleted.");
            return new ReviewPrompt("Delete calendar event?", sb.toString(), "Open Calendar", "Cancel");
        }
        if (op instanceof BrowserNewTab tab) {
            return new ReviewPrompt(tab.privateTab() ? "Open a private tab?" : "Open a new tab?", "Browser", "Open", "Cancel");
        }
        if (op instanceof BrowserSwitchTab tab) {
            return new ReviewPrompt("Switch tabs?", tab.target(), "Switch", "Cancel");
        }
        if (op instanceof BrowserCloseTab tab) {
            return new ReviewPrompt("Close tab?", tab.target() == null ? "Current tab in Browser" : tab.target(), "Close tab", "Cancel");
        }
        if (op instanceof BrowserNavigateOperation nav) {
            String title = nav.newTab() ? "Open website in new tab?" : "Open website in Browser?";
            return new ReviewPrompt(title, nav.url(), "Open link", "Cancel");
        }
        if (op instanceof BrowserSearchOperation search) {
            String detail = search.site() == null
                ? "Search for: " + search.query()
                : "Search " + search.site() + " for: " + search.query();
            return new ReviewPrompt("Search in Browser?", detail, "Search", "Cancel");
        }
        if (op instanceof BrowserTabsShowOperation) {
            return new ReviewPrompt("Show open tabs?", "Browser", "Show tabs", "Cancel");
        }
        if (op instanceof BrowserFindOperation find) {
            return new ReviewPrompt("Find on page?", find.text(), "Find", "Cancel");
        }
        if (op instanceof BrowserHistoryOperation hist) {
            String title = switch (hist.action()) {
                case "back" -> "Go back?";
                case "forward" -> "Go forward?";
                case "stop" -> "Stop loading?";
                default -> "Reload page?";
            };
            String confirm = switch (hist.action()) {
                case "back" -> "Go back";
                case "forward" -> "Go forward";
                case "stop" -> "Stop";
                default -> "Reload";
            };
            return new ReviewPrompt(title, "The tab showing in Browser", confirm, "Cancel");
        }
        if (op instanceof CameraCapturePhotoOperation cam) {
            String detail = cam.lens() == null
                ? "Review the photo in the viewfinder before taking it."
                : "Review the " + ("front".equals(cam.lens()) ? "front" : "rear") + " camera view before taking the photo.";
            return new ReviewPrompt("Open Camera?", detail, "Open Camera", "Cancel");
        }
        if (op instanceof FilesFilterOperation filter) {
            StringBuilder sb = new StringBuilder("Show matching files");
            if (filter.folder() != null) sb.append(" in the requested folder");
            if (filter.kind() != null) sb.append(" (").append(filter.kind()).append(')');
            if (filter.text() != null) sb.append(": ").append(filter.text());
            return new ReviewPrompt("Filter Files?", sb.toString(), "Filter", "Cancel");
        }
        if (op instanceof FilesOpenOperation open) {
            String detail = open.path() != null ? open.path().substring(open.path().lastIndexOf('/') + 1) :
                "Item " + open.shown() + " in the current Files listing";
            return new ReviewPrompt("Open file?", detail, "Open file", "Cancel");
        }
        if (op instanceof FilesFolderCreateOperation folder) {
            return new ReviewPrompt("Create folder?", "Create “" + folder.name() + "” in the folder showing in Files.", "Create folder", "Cancel");
        }
        if (op instanceof PhotosFilterOperation filter) {
            String detail = filter.text() != null ? filter.text()
                : ("video".equals(filter.kind()) ? "Show videos in Photos." : "Show photos in Photos.");
            return new ReviewPrompt("Filter Photos?", detail, "Show", "Cancel");
        }
        if (op instanceof PhotosOpenOperation) {
            return new ReviewPrompt("Open photo?", "Show the requested item in Photos.", "Open", "Cancel");
        }
        if (op instanceof NotesFolderCreateOperation folder) {
            return new ReviewPrompt("Create Notes folder?", "Folder: " + folder.name(), "Create", "Cancel");
        }
        if (op instanceof NotesMoveOperation move) {
            String dest = move.folder() == null ? "All notes" : move.folder();
            return new ReviewPrompt("Move note?", "Move note to " + dest + ".", "Move", "Cancel");
        }
        if (op instanceof NotesRestoreOperation) {
            return new ReviewPrompt("Restore note?", "Restore the deleted note in Notes.", "Restore", "Cancel");
        }
        if (op instanceof SystemVolumeOperation vol) {
            String target = vol.percent() != null ? (vol.percent() + "%") : vol.change();
            return new ReviewPrompt("Change volume?", "Set " + vol.stream() + " volume (" + target + ").", "Apply", "Cancel");
        }
        if (op instanceof SystemAppearanceOperation app) {
            return new ReviewPrompt("Change theme?", "Switch appearance to " + app.theme() + ".", "Apply", "Cancel");
        }
        if (op instanceof SystemTextSizeOperation size) {
            String target = size.percent() != null ? (size.percent() + "%") : size.change();
            return new ReviewPrompt("Change Alpha text size?", "Adjust text in Alpha apps (" + target + ").", "Apply", "Cancel");
        }
        if (op instanceof ScreenPressOperation press) {
            return new ReviewPrompt(
                "Press on screen?",
                "Press \"" + press.label() + "\" on the current screen.",
                "Press",
                "Cancel"
            );
        }
        if (op instanceof ScreenFillOperation fill) {
            String preview = fill.value().length() > 80
                ? fill.value().substring(0, 80) + "..."
                : fill.value();
            return new ReviewPrompt(
                "Fill screen field?",
                "Enter text into \"" + fill.label() + "\":\n" + preview,
                "Fill",
                "Cancel"
            );
        }
        var window = ((CalendarAvailabilityOperation) op).window();
        return new ReviewPrompt(
            "Check calendar availability?",
            "Choose calendars for " + window.start() + " to " + window.end() + " (" + window.timeZone()
                + "). You can review the times before sharing.",
            "Choose calendars",
            "Cancel"
        );
    }

    private ExecutionOutcome settleOwnerDecision(
        Rpc rpc,
        EnrollmentState state,
        PendingDeviceProposal proposal,
        ResolvedContact preResolved,
        boolean approved,
        BoundAction bound,
        FilesTurn originatingTurn,
        BooleanSupplier current,
        ReadTurn read
    ) {
        return settleOwnerDecision(rpc, state, proposal, preResolved, approved, bound, originatingTurn, current, read, null);
    }

    private ExecutionOutcome settleOwnerDecision(
        Rpc rpc,
        EnrollmentState state,
        PendingDeviceProposal proposal,
        ResolvedContact preResolved,
        boolean approved,
        BoundAction bound,
        FilesTurn originatingTurn,
        BooleanSupplier current,
        ReadTurn read,
        Runnable afterDayReadCompletion
    ) {
        try {
            if ((approved && bound != null && !bound.current())
                || (current != null && !current.getAsBoolean())
                || !currentProposalTurn(rpc, proposal, state, originatingTurn)) {
                handledProposalIds.remove(proposal.id());
                return ExecutionOutcome.UNREVIEWED;
            }
            Map<String, Object> proposalHeaders = headersForBrowserTabs(
                state, proposal.operation() instanceof BrowserTabOperation);
            if (!approved) {
                postDecision(rpc, proposalHeaders, proposal.id(), proposal.digest(), "reject");
                return ExecutionOutcome.REJECTED_BY_OWNER;
            }
            ReadTurn guard = needsResidentReadGuard(proposal, originatingTurn) ? originatingTurn.readTurn() : read;
            Rpc admission = guard == null ? rpc : guard.admission(rpc, proposal);
            if (!postDecision(admission, proposalHeaders, proposal.id(), proposal.digest(), "approve")) {
                return ExecutionOutcome.ABORTED;
            }
            boolean calendarRead = calendarReadCapability(proposal.operation()) != null;
            if (calendarRead ? !visibleCalendarRead(proposal, state, originatingTurn)
                : proposal.calendarOrigin() != null && !currentCalendarRead(proposal, state, originatingTurn)) {
                return ExecutionOutcome.UNAVAILABLE;
            }
            String attemptId = postClaim(admission, state, proposalHeaders, proposal);
            if (attemptId == null || attemptId.isEmpty()) {
                return ExecutionOutcome.ABORTED;
            }
            if ((current != null && !current.getAsBoolean())
                || !currentProposalTurn(rpc, proposal, state, originatingTurn)) {
                postNotDispatchedReceipt(rpc, proposalHeaders, proposal.id(), proposal.digest(), attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            if (bound != null) {
                ExecutionOutcome outcome = bound.current() ? bound.execute() : ExecutionOutcome.UNAVAILABLE;
                switch (outcome) {
                    case APPLIED -> postNoResultAppliedReceipt(rpc, proposalHeaders, proposal.id(), proposal.digest(), attemptId);
                    case UNAVAILABLE -> postNotDispatchedReceipt(rpc, proposalHeaders, proposal.id(), proposal.digest(), attemptId);
                    default -> postReceiptBody(rpc, proposalHeaders, proposal.id(), proposal.digest(), attemptId,
                        new JSONObject().put("outcome", "unknown").put("operationId", proposal.id()));
                }
                return outcome;
            }
            if (proposal.operation() instanceof CalendarEditLocalOperation edit) {
                CalendarDestination destination = proposal.calendarOrigin() == null ? null : originatingTurn.calendarRequest().destination();
                return executeCalendarEditLocal(rpc, state, proposal, attemptId, edit, destination);
            }
            if (guard != null && !READ_ID.matcher(attemptId).matches()) return ExecutionOutcome.ABORTED;
            if (calendarRead) {
                Runnable onceFollowUp = afterDayReadCompletion == null ? null : new Runnable() {
                    private final AtomicBoolean ran = new AtomicBoolean(false);
                    @Override public void run() {
                        if (ran.compareAndSet(false, true)) afterDayReadCompletion.run();
                    }
                };
                var outcome = executeCalendarRead(rpc, state, proposal, attemptId, originatingTurn, onceFollowUp);
                if (read != null && outcome == ExecutionOutcome.APPLIED
                    && currentProposalTurn(rpc, proposal, state, originatingTurn)
                    && read.matches(proposal, state, originatingTurn.reply())) {
                    read.complete(rpc, state, proposal, attemptId, onceFollowUp);
                }
                return outcome;
            }
            try {
                if (read == null) return executeApprovedOperation(rpc, state, proposal, attemptId, preResolved, current);
                var outcome = executeApprovedOperation(read.receipt(rpc, proposal, attemptId),
                    state, proposal, attemptId, preResolved, current);
                if (outcome == ExecutionOutcome.APPLIED) read.complete(rpc, state, proposal, attemptId);
                return outcome;
            } catch (AlphaDisplayRequest.Unconfirmed uncertain) {
                postReceiptBody(rpc, state, proposal.id(), proposal.digest(), attemptId,
                    new JSONObject().put("outcome", "unknown").put("operationId", proposal.id()));
                return ExecutionOutcome.UNKNOWN;
            }
        } catch (Exception failed) {
            warnQuietly("Settling client-device proposal failed: " + failed.getMessage());
            return ExecutionOutcome.ABORTED;
        }
    }

    private ExecutionOutcome executeApprovedOperation(
        Rpc rpc,
        EnrollmentState state,
        PendingDeviceProposal proposal,
        String attemptId,
        ResolvedContact preResolved,
        BooleanSupplier current
    ) throws Exception {
        DeviceOperation op = proposal.operation();
        String id = proposal.id();
        String digest = proposal.digest();

        if (op instanceof SmsComposeOperation sms) {
            return executeSmsCompose(rpc, state, id, digest, attemptId, sms, preResolved);
        }
        if (op instanceof PhoneKeypadOperation keypad) {
            PhoneOpen opened = actionExecutor.openPhone(keypad.number(), false, state.servingEpoch());
            if (opened.outcome() == ExecutionOutcome.UNKNOWN) {
                postReceiptBody(rpc, state, id, digest, attemptId,
                    new JSONObject().put("outcome", "unknown").put("operationId", id));
                return ExecutionOutcome.UNKNOWN;
            }
            if (opened.outcome() != ExecutionOutcome.APPLIED) {
                postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                    new JSONObject().put("kind", "phone-keypad").put("status", "unavailable"));
                return ExecutionOutcome.UNAVAILABLE;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "phone-keypad").put("status", "opened"));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof PhoneDialOperation dial) {
            return executePhoneDial(rpc, state, id, digest, attemptId, dial, preResolved);
        }
        if (op instanceof OpenViewOperation openView) {
            if (!actionExecutor.openView(openView.view())) {
                postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            postNoResultAppliedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof CallsReadRecentOperation calls) {
            return executeCallsReadRecent(rpc, state, id, digest, attemptId, calls);
        }
        if (op instanceof MessagesReadRecentOperation msgs) {
            return executeMessagesReadRecent(rpc, state, id, digest, attemptId, msgs);
        }
        if (op instanceof SmsLatestSenderOperation sender) {
            return executeSmsLatestSender(rpc, state, id, digest, attemptId, sender);
        }
        if (op instanceof ContactShowOperation show) {
            ContactShowStatus status = actionExecutor.showContact(show.query());
            if (status == ContactShowStatus.SHOWN) {
                postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                    new JSONObject().put("kind", "contact-show").put("status", "shown"));
                return ExecutionOutcome.APPLIED;
            }
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return status == ContactShowStatus.NOT_FOUND ? ExecutionOutcome.NOT_FOUND : ExecutionOutcome.UNAVAILABLE;
        }
        if (op instanceof ContactCreateOperation create) {
            boolean opened = actionExecutor.openContactCreateDraft(
                create.displayName(),
                create.phoneNumbers(),
                create.emailAddresses()
            );
            if (!opened) {
                postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "contact-draft").put("status", "opened"));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof ContactUpdateOperation update) {
            return executeContactUpdate(rpc, state, id, digest, attemptId, update, preResolved);
        }
        if (op instanceof ContactDeleteOperation) {
            return executeContactDelete(rpc, state, id, digest, attemptId, preResolved);
        }
        if (op instanceof CalendarNamedDeleteOperation del) {
            var reply = actionExecutor.deleteLocalCalendarEvent(del.request(), state.servingEpoch());
            JSONObject result = reply != null && reply.switched() && reply.errorCode() == null
                ? del.request().checkedResult(reply.resultJson()) : null;
            if (result == null) return settleUnapplied(rpc, state, id, digest, attemptId, reply);
            postResultReceipt(rpc, state, id, digest, attemptId, "applied", result);
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof CalendarCreateLocalOperation
            || op instanceof BrowserNavigateOperation
            || op instanceof BrowserSearchOperation
            || op instanceof BrowserTabsShowOperation
            || op instanceof BrowserFindOperation
            || op instanceof BrowserHistoryOperation) {
            AlphaHeadlessViewOpenHandler.ActionOpenReceipt acknowledgment;
            if (op instanceof CalendarCreateLocalOperation draft) {
                acknowledgment = actionExecutor.openCalendarCreateDraft(draft, state.servingEpoch());
            } else if (op instanceof BrowserNavigateOperation nav) {
                acknowledgment = actionExecutor.openBrowserUrl(nav.url(), nav.newTab(), state.servingEpoch());
            } else if (op instanceof BrowserSearchOperation search) {
                acknowledgment = actionExecutor.searchBrowser(search.query(), search.site(), state.servingEpoch());
            } else if (op instanceof BrowserTabsShowOperation) {
                acknowledgment = actionExecutor.showBrowserTabs(state.servingEpoch());
            } else if (op instanceof BrowserFindOperation find) {
                acknowledgment = actionExecutor.findInBrowser(find.text(), state.servingEpoch());
            } else {
                var hist = (BrowserHistoryOperation) op;
                acknowledgment = actionExecutor.browserHistory(hist.action(), state.servingEpoch());
            }
            var outcome = acknowledgedOpen(op, acknowledgment);
            switch (outcome) {
                case APPLIED -> {
                    if (op instanceof CalendarCreateLocalOperation) {
                        postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                            new JSONObject().put("kind", "calendar-draft").put("status", "opened"));
                    } else {
                        postNoResultAppliedReceipt(rpc, state, id, digest, attemptId);
                    }
                }
                case UNAVAILABLE -> postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                default -> postReceiptBody(rpc, state, id, digest, attemptId,
                    new JSONObject().put("outcome", "unknown").put("operationId", id));
            }
            return outcome;
        }
        if (op instanceof CameraCapturePhotoOperation cam) {
            var acknowledgment = actionExecutor.capturePhoto(cam.lens(), state.servingEpoch());
            CameraCaptureResult shot = CameraCaptureResult.read(acknowledgment);
            if (shot == null) {
                var outcome = CameraCaptureResult.failure(acknowledgment);
                if (outcome == ExecutionOutcome.UNKNOWN) {
                    postReceiptBody(rpc, state, id, digest, attemptId,
                        new JSONObject().put("outcome", "unknown").put("operationId", id));
                } else {
                    postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                }
                return outcome;
            }
            JSONObject receipt = new JSONObject()
                .put("version", 1)
                .put("kind", "camera_capture_photo")
                .put("operationId", attemptId)
                .put("mediaId", shot.mediaId())
                .put("width", shot.width())
                .put("height", shot.height())
                .put("mime", "image/jpeg");
            postResultReceipt(rpc, state, id, digest, attemptId, "applied", receipt);
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof PhotosFilterOperation filter) {
            var reply = actionExecutor.filterPhotos(filter);
            if (reply == null || !reply.switched()) return settleUnapplied(rpc, state, id, digest, attemptId, reply);
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "photos_filter").put("shown", shownPhotos(reply.resultJson())).put("more", false));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof PhotosOpenOperation open) {
            var reply = actionExecutor.openPhoto(open);
            if (reply == null || !reply.switched()) return settleUnapplied(rpc, state, id, digest, attemptId, reply);
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "photos_open").put("opened", true));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof NotesFolderCreateOperation folder) {
            var reply = actionExecutor.createNotesFolder(folder);
            if (reply == null || !reply.switched()) return settleUnapplied(rpc, state, id, digest, attemptId, reply);
            postNoResultAppliedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof NotesMoveOperation move) {
            var reply = actionExecutor.moveNote(move);
            if (reply == null || !reply.switched()) return settleUnapplied(rpc, state, id, digest, attemptId, reply);
            postNoResultAppliedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof NotesRestoreOperation restore) {
            var reply = actionExecutor.restoreNote(restore);
            if (reply == null || !reply.switched()) return settleUnapplied(rpc, state, id, digest, attemptId, reply);
            postNoResultAppliedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof SystemVolumeOperation vol) {
            SystemVolumeResult res = actionExecutor.applySystemVolume(vol);
            if (res == null || !res.ok()) {
                postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject()
                    .put("kind", "system_volume")
                    .put("stream", res.stream())
                    .put("percent", res.percent())
                    .put("muted", res.muted()));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof SystemAppearanceOperation app) {
            SystemAppearanceResult res = actionExecutor.applySystemAppearance(app, state.servingEpoch(), current);
            if (res == null || !res.ok()) {
                postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "system_appearance").put("theme", res.theme()));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof SystemTextSizeOperation size) {
            SystemTextSizeResult res = actionExecutor.applySystemTextSize(size, state.servingEpoch(), current);
            if (res == null || !res.ok()) {
                postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                return ExecutionOutcome.UNAVAILABLE;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "system_text_size").put("percent", res.percent()));
            return ExecutionOutcome.APPLIED;
        }
        if (op instanceof ScreenPressOperation press) {
            return executeScreenControl(rpc, state, id, digest, attemptId, "screen_press", press.label(),
                actionExecutor.pressScreenControl(press.label()));
        }
        if (op instanceof ScreenFillOperation fill) {
            return executeScreenControl(rpc, state, id, digest, attemptId, "screen_fill", fill.label(),
                actionExecutor.fillScreenControl(fill.label(), fill.value()));
        }
        postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
        return ExecutionOutcome.UNAVAILABLE;
    }

    /** Settles an open its app did not confirm: refused before anything ran, or unknown when it may still have happened. */
    private ExecutionOutcome settleUnapplied(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        AlphaHeadlessViewOpenHandler.ActionOpenReceipt reply
    ) throws Exception {
        if (openRefused(reply)) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.UNAVAILABLE;
        }
        postReceiptBody(rpc, state, id, digest, attemptId,
            new JSONObject().put("outcome", "unknown").put("operationId", id));
        return ExecutionOutcome.UNKNOWN;
    }

    private static int shownPhotos(String resultJson) {
        try {
            return resultJson == null ? 0 : Math.max(0, new JSONObject(resultJson).optInt("count", 0));
        } catch (JSONException malformed) {
            return 0;
        }
    }

    private ExecutionOutcome executeScreenControl(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        String kind,
        String label,
        ScreenControlOutcome outcome
    ) throws Exception {
        ScreenControlOutcome resolved = outcome == null ? ScreenControlOutcome.UNAVAILABLE : outcome;
        if (resolved == ScreenControlOutcome.APPLIED) {
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", kind).put("status", "applied").put("label", label));
            return ExecutionOutcome.APPLIED;
        }
        String status = resolved.name().toLowerCase(Locale.ROOT);
        postResultReceipt(rpc, state, id, digest, attemptId, "failed",
            new JSONObject().put("kind", kind).put("status", status).put("label", label));
        return resolved == ScreenControlOutcome.NOT_FOUND ? ExecutionOutcome.NOT_FOUND : ExecutionOutcome.UNAVAILABLE;
    }

    private ExecutionOutcome executeSmsCompose(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        SmsComposeOperation op,
        ResolvedContact resolved
    ) throws Exception {
        if (resolved == null || resolved.phoneNumber() == null || resolved.phoneNumber().isBlank()) {
            if (resolved != null && resolved.ambiguous()) {
                if (op.opensConversation() && op.isContactTarget()) {
                    postSmsComposeReceipt(rpc, state, id, digest, attemptId, "failed", "ambiguous");
                } else {
                    postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
                }
                return ExecutionOutcome.AMBIGUOUS;
            }
            if (op.isContactTarget()) {
                postSmsComposeReceipt(rpc, state, id, digest, attemptId, "failed", "not-found");
            } else {
                postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            }
            return ExecutionOutcome.NOT_FOUND;
        }
        boolean opened = actionExecutor.openComposeDraft(
            resolved.phoneNumber(),
            resolved.displayName(),
            op.body() == null ? "" : op.body()
        );
        if (!opened) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.UNAVAILABLE;
        }
        String resultStatus = op.opensConversation() ? "opened" : "drafted";
        postSmsComposeReceipt(rpc, state, id, digest, attemptId, "applied", resultStatus);
        return ExecutionOutcome.APPLIED;
    }

    private ExecutionOutcome executePhoneDial(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        PhoneDialOperation dial,
        ResolvedContact resolved
    ) throws Exception {
        boolean isContact = dial.isContactTarget();
        String destination = resolved == null || resolved.ambiguous() ? null : normalizePhoneNumber(resolved.phoneNumber());
        if (destination == null) {
            if (resolved != null && resolved.ambiguous()) {
                postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                    new JSONObject()
                        .put("kind", "phone-dial")
                        .put("status", "failed")
                        .put("handler", JSONObject.NULL)
                        .put("contact", isContact));
                return ExecutionOutcome.AMBIGUOUS;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject()
                    .put("kind", "phone-dial")
                    .put("status", "failed")
                    .put("handler", JSONObject.NULL)
                    .put("contact", isContact));
            return ExecutionOutcome.NOT_FOUND;
        }
        PhoneOpen opened = actionExecutor.openPhone(destination, true, state.servingEpoch());
        if (opened.outcome() == ExecutionOutcome.UNKNOWN) {
            postReceiptBody(rpc, state, id, digest, attemptId,
                new JSONObject().put("outcome", "unknown").put("operationId", id));
            return ExecutionOutcome.UNKNOWN;
        }
        String handler = opened.outcome() == ExecutionOutcome.APPLIED ? sanitizeSafeText(opened.handler(), 256) : null;
        if (handler == null || handler.isEmpty()) {
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject()
                    .put("kind", "phone-dial")
                    .put("status", "unavailable")
                    .put("handler", JSONObject.NULL)
                    .put("contact", isContact));
            return ExecutionOutcome.UNAVAILABLE;
        }
        postResultReceipt(rpc, state, id, digest, attemptId, "applied",
            new JSONObject()
                .put("kind", "phone-dial")
                .put("status", "handed-off")
                .put("handler", handler)
                .put("contact", isContact));
        return ExecutionOutcome.APPLIED;
    }

    private ExecutionOutcome executeCallsReadRecent(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        CallsReadRecentOperation op
    ) throws Exception {
        CallsReadResult res = actionExecutor.readRecentCalls(op.missedOnly(), op.window());
        if (res == null || !"read".equals(res.status())) {
            String status = (res != null && "denied".equals(res.status())) ? "denied" : "unavailable";
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject().put("kind", "calls-recent").put("status", status));
            return ExecutionOutcome.UNAVAILABLE;
        }
        List<RecentCallItem> filtered = new ArrayList<>();
        for (RecentCallItem item : res.calls()) {
            if (item == null) continue;
            String dir = VALID_CALL_DIRECTIONS.contains(item.direction()) ? item.direction() : "other";
            if (op.missedOnly() && !UNANSWERED_CALL_DIRECTIONS.contains(dir)) {
                continue;
            }
            filtered.add(new RecentCallItem(
                dir,
                sanitizeSafeText(item.name(), 128),
                normalizePhoneNumber(item.number()),
                Math.max(0L, item.dateEpochMs()),
                item.atLocalMinute() == null
                    ? formatLocalMinute(Instant.ofEpochMilli(Math.max(0L, item.dateEpochMs())), actionExecutor.timeZone())
                    : item.atLocalMinute(),
                Math.max(0, item.durationSeconds())
            ));
        }
        filtered.sort(Comparator.comparingLong(RecentCallItem::dateEpochMs).reversed());
        boolean truncated = res.truncated() || filtered.size() > MAX_CALL_ROWS;
        int limit = Math.min(filtered.size(), MAX_CALL_ROWS);
        JSONArray callsJson = new JSONArray();
        for (int i = 0; i < limit; i++) {
            RecentCallItem call = filtered.get(i);
            callsJson.put(new JSONObject()
                .put("direction", call.direction())
                .put("name", call.name() == null || call.name().isEmpty() ? JSONObject.NULL : call.name())
                .put("number", call.number() == null ? JSONObject.NULL : call.number())
                .put("date", call.dateEpochMs())
                .put("at", call.atLocalMinute())
                .put("durationSeconds", call.durationSeconds()));
        }
        String readAt = res.readAt() != null
            ? res.readAt()
            : formatLocalMinute(actionExecutor.now(), actionExecutor.timeZone());
        postResultReceipt(rpc, state, id, digest, attemptId, "applied",
            new JSONObject()
                .put("kind", "calls-recent")
                .put("status", "read")
                .put("readAt", readAt)
                .put("calls", callsJson)
                .put("truncated", truncated));
        return ExecutionOutcome.APPLIED;
    }

    private ExecutionOutcome executeMessagesReadRecent(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        MessagesReadRecentOperation op
    ) throws Exception {
        MessagesReadResult res = actionExecutor.readRecentMessages(op.window(), op.unreadOnly(), op.person());
        if (res == null || "unavailable".equals(res.status())) {
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject().put("kind", "messages-recent").put("status", "unavailable"));
            return ExecutionOutcome.UNAVAILABLE;
        }
        if ("not-found".equals(res.status()) && op.person() != null) {
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "messages-recent").put("status", "not-found"));
            return ExecutionOutcome.APPLIED;
        }
        if ("ambiguous".equals(res.status()) && op.person() != null) {
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "messages-recent").put("status", "ambiguous"));
            return ExecutionOutcome.APPLIED;
        }
        if (!"read".equals(res.status())) {
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject().put("kind", "messages-recent").put("status", "unavailable"));
            return ExecutionOutcome.UNAVAILABLE;
        }
        JSONArray convsJson = new JSONArray();
        boolean moreConvs = res.more();
        for (RecentConversationItem conv : res.conversations()) {
            if (conv == null || conv.texts() == null || conv.texts().isEmpty()) continue;
            if (convsJson.length() >= MAX_MESSAGE_CONVERSATIONS) {
                moreConvs = true;
                break;
            }
            String participant = sanitizeSafeText(conv.participant(), 128);
            if (participant == null || participant.isEmpty()) participant = "Unknown";
            JSONArray textsJson = new JSONArray();
            boolean moreTexts = conv.more();
            for (RecentTextItem text : conv.texts()) {
                if (text == null) continue;
                if (textsJson.length() >= MAX_TEXTS_PER_CONVERSATION) {
                    moreTexts = true;
                    break;
                }
                String dir = "out".equals(text.direction()) ? "out" : "in";
                String at = text.atLocalMinute() != null
                    ? text.atLocalMinute()
                    : formatLocalMinute(actionExecutor.now(), actionExecutor.timeZone());
                textsJson.put(new JSONObject()
                    .put("direction", dir)
                    .put("at", at)
                    .put("unread", text.unread())
                    .put("body", sanitizeSafeBody(text.body(), 500)));
            }
            if (textsJson.length() == 0) continue;
            convsJson.put(new JSONObject()
                .put("participant", participant)
                .put("texts", textsJson)
                .put("more", moreTexts));
        }
        String nowStr = res.nowLocalMinute() != null
            ? res.nowLocalMinute()
            : formatLocalMinute(actionExecutor.now(), actionExecutor.timeZone());
        postResultReceipt(rpc, state, id, digest, attemptId, "applied",
            new JSONObject()
                .put("kind", "messages-recent")
                .put("status", "read")
                .put("now", nowStr)
                .put("since", res.sinceLocalMinute() == null ? JSONObject.NULL : res.sinceLocalMinute())
                .put("conversations", convsJson)
                .put("more", moreConvs));
        return ExecutionOutcome.APPLIED;
    }

    private ExecutionOutcome executeSmsLatestSender(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        SmsLatestSenderOperation op
    ) throws Exception {
        LatestSenderResult res = actionExecutor.readLatestSmsSender(op.includeAddress());
        if (res == null || "unavailable".equals(res.status())) {
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject().put("kind", "sms-latest-sender").put("status", "unavailable"));
            return ExecutionOutcome.UNAVAILABLE;
        }
        if ("empty".equals(res.status()) || "sender-unavailable".equals(res.status())) {
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "sms-latest-sender").put("status", res.status()));
            return ExecutionOutcome.APPLIED;
        }
        if ("found".equals(res.status())) {
            if (op.includeAddress()) {
                String normalized = normalizePhoneNumber(res.address());
                if (normalized == null) {
                    postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                        new JSONObject().put("kind", "sms-latest-sender").put("status", "sender-unavailable"));
                    return ExecutionOutcome.APPLIED;
                }
                JSONObject payload = new JSONObject()
                    .put("kind", "sms-latest-sender")
                    .put("status", "found")
                    .put("address", normalized);
                if (res.threadId() != null && THREAD_ID_PATTERN.matcher(res.threadId()).matches()) {
                    payload.put("threadId", res.threadId());
                }
                postResultReceipt(rpc, state, id, digest, attemptId, "applied", payload);
                return ExecutionOutcome.APPLIED;
            }
            String ending = res.numberEnding() == null ? extractLastFourDigits(res.address()) : res.numberEnding();
            if (ending == null || !FOUR_DIGITS_PATTERN.matcher(ending).matches()) {
                postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                    new JSONObject().put("kind", "sms-latest-sender").put("status", "sender-unavailable"));
                return ExecutionOutcome.APPLIED;
            }
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject()
                    .put("kind", "sms-latest-sender")
                    .put("status", "found")
                    .put("numberEnding", ending));
            return ExecutionOutcome.APPLIED;
        }
        postResultReceipt(rpc, state, id, digest, attemptId, "failed",
            new JSONObject().put("kind", "sms-latest-sender").put("status", "unavailable"));
        return ExecutionOutcome.UNAVAILABLE;
    }

    private ExecutionOutcome executeContactUpdate(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        ContactUpdateOperation update,
        ResolvedContact resolved
    ) throws Exception {
        if (resolved == null || resolved.saved() == null) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return resolved != null && resolved.ambiguous() ? ExecutionOutcome.AMBIGUOUS : ExecutionOutcome.NOT_FOUND;
        }
        ContactWriteStatus status = actionExecutor.updateContact(update, resolved.saved());
        if (status == ContactWriteStatus.SAVED) {
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "contact-write").put("status", "saved"));
            return ExecutionOutcome.APPLIED;
        }
        if (status == ContactWriteStatus.NOT_FOUND) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.NOT_FOUND;
        }
        if (status == ContactWriteStatus.UNCHANGED) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.ABORTED;
        }
        if (status == ContactWriteStatus.FAILED) {
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject().put("kind", "contact-write").put("status", "failed"));
            return ExecutionOutcome.UNAVAILABLE;
        }
        postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
        return ExecutionOutcome.UNAVAILABLE;
    }

    private ExecutionOutcome executeContactDelete(
        Rpc rpc,
        EnrollmentState state,
        String id,
        String digest,
        String attemptId,
        ResolvedContact resolved
    ) throws Exception {
        if (resolved == null || resolved.saved() == null) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return resolved != null && resolved.ambiguous() ? ExecutionOutcome.AMBIGUOUS : ExecutionOutcome.NOT_FOUND;
        }
        ContactWriteStatus status = actionExecutor.deleteContact(resolved.saved());
        if (status == ContactWriteStatus.DELETED) {
            postResultReceipt(rpc, state, id, digest, attemptId, "applied",
                new JSONObject().put("kind", "contact-write").put("status", "deleted"));
            return ExecutionOutcome.APPLIED;
        }
        if (status == ContactWriteStatus.NOT_FOUND) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.NOT_FOUND;
        }
        if (status == ContactWriteStatus.FAILED) {
            postResultReceipt(rpc, state, id, digest, attemptId, "failed",
                new JSONObject().put("kind", "contact-write").put("status", "failed"));
            return ExecutionOutcome.UNAVAILABLE;
        }
        postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
        return ExecutionOutcome.UNAVAILABLE;
    }

    private ExecutionOutcome executeCalendarEditLocal(
        Rpc rpc,
        EnrollmentState state,
        PendingDeviceProposal proposal,
        String attemptId,
        CalendarEditLocalOperation edit,
        CalendarDestination destination
    ) throws Exception {
        String id = proposal.id();
        String digest = proposal.digest();
        boolean bound = proposal.calendarOrigin() != null;
        var reply = actionExecutor.editLocalCalendarEvent(edit, state.servingEpoch());
        if (bound && !currentCalendarSettlement(rpc, state)) return ExecutionOutcome.UNKNOWN;
        if (openRefused(reply)) {
            postNotDispatchedReceipt(rpc, state, id, digest, attemptId);
            return ExecutionOutcome.UNAVAILABLE;
        }
        JSONObject result = calendarEditResult(reply);
        if (result == null) {
            postReceiptBody(rpc, state, id, digest, attemptId,
                new JSONObject().put("outcome", "unknown").put("operationId", id));
            return ExecutionOutcome.UNKNOWN;
        }
        return publishCalendarRead(rpc, state, proposal, attemptId, result, destination, () -> currentCalendarSettlement(rpc, state));
    }

    private ExecutionOutcome publishCalendarRead(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal,
        String attemptId, JSONObject result, CalendarDestination destination, BooleanSupplier current) {
        return publishCalendarRead(rpc, state, proposal, attemptId, result, destination, current, null);
    }

    private ExecutionOutcome publishCalendarRead(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal,
        String attemptId, JSONObject result, CalendarDestination destination, BooleanSupplier current, Runnable onCompleted) {
        String id = proposal.id();
        try {
            var response = postResultReceipt(rpc, state, id, proposal.digest(), attemptId, "applied", result);
            if (proposal.calendarOrigin() == null) return ExecutionOutcome.APPLIED;
            if (response == null || response.status() != 200 || response.body() == null) return ExecutionOutcome.UNKNOWN;
            var execution = calendarExecution(new JSONObject(new String(response.body(), StandardCharsets.UTF_8)), state, proposal, "done");
            var receipt = execution == null ? null : execution.optJSONObject("providerReceipt");
            if (receipt == null || !attemptId.equals(execution.opt("attemptId"))
                || !id.equals(receipt.opt("operationId")) || !"applied".equals(receipt.opt("outcome"))
                || receipt.length() != 3 || !matchesReceipt(result, receipt.opt("result"))
                || !current.getAsBoolean()) return ExecutionOutcome.UNKNOWN;
            if (destination != null && !"opened".equals(result.opt("status"))) {
                requestCalendarReply(rpc, state, proposal, attemptId, destination, execution, current, onCompleted);
            }
            return ExecutionOutcome.APPLIED;
        } catch (Exception unconfirmed) {
            if (unconfirmed instanceof InterruptedException) Thread.currentThread().interrupt();
            return ExecutionOutcome.UNKNOWN;
        }
    }

    // spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
    private boolean currentCalendarSettlement(Rpc rpc, EnrollmentState state) {
        return cachedEnrollment == state
            && state.enrollmentId().equals(readContextEnrollmentId(rpc, state.headers(), state.agentId(), state.identityId()))
            && cachedEnrollment == state;
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    private void requestCalendarReply(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal, String attemptId,
        CalendarDestination destination, JSONObject execution, BooleanSupplier current, Runnable onCompleted) {
        CalendarOrigin origin = proposal.calendarOrigin();
        boolean resident = destination.resident() != null;
        if (cachedEnrollment != state || origin == null || destination.session().epoch() != state.servingEpoch()
            || (resident ? !actionExecutor.currentCalendarSession(destination.session()) : calendarDelivery == null)) return;
        try {
            byte[] body = new JSONObject().put("version", 1).put("proposalId", proposal.id()).put("digest", proposal.digest())
                .put("attemptId", attemptId).put("requestId", origin.requestId()).put("conversationId", origin.conversationId())
                .put("inReplyTo", origin.inReplyTo()).toString().getBytes(StandardCharsets.UTF_8);
            String path = ROUTE_PROPOSALS + "/" + proposal.id() + "/read-completion";
            Consumer<AgentChannel.Response> accept = reply -> {
                if (reply != null && reply.status() == 200 && currentCalendarSettlement(rpc, state)) {
                    if (resident) deliverResidentCalendarReply(rpc, state, destination, origin, reply);
                    else calendarDelivery.deliver(destination, origin, reply);
                    if (onCompleted != null) onCompleted.run();
                }
            };
            rpc.request("POST", path, body, state.headers()).whenCompleteAsync((reply, failure) -> {
                if (failure == null) {
                    accept.accept(reply);
                } else if (failure instanceof AgentChannel.Unanswered lost && Outcome.failed(FailCode.BROKEN).equals(lost.outcome())
                    && canRecoverCalendarReply(rpc, state, proposal, destination, execution, current)) {
                    rpc.request("POST", path, body, state.headers()).thenAcceptAsync(accept, executor);
                }
            }, executor);
        } catch (JSONException | RuntimeException unavailable) {
            warnQuietly("Calendar reply was unavailable");
        }
    }

    private void deliverResidentCalendarReply(Rpc rpc, EnrollmentState state, CalendarDestination destination,
        CalendarOrigin origin, AgentChannel.Response reply) {
        BooleanSupplier live = () -> cachedEnrollment == state && actionExecutor.currentCalendarSession(destination.session());
        try {
            String text = AlphaCalendarCompletionMailbox.residentAnswer(origin.requestId(), origin.conversationId(),
                origin.inReplyTo(), destination.questionDigest(), reply, path -> live.getAsBoolean()
                    ? rpc.request("GET", path, null, Map.of()).get(5, TimeUnit.SECONDS) : null);
            if (text != null && live.getAsBoolean() && currentCalendarSettlement(rpc, state) && live.getAsBoolean()) {
                destination.resident().accept(text);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            warnQuietly("Calendar history was unavailable");
        }
    }

    private boolean canRecoverCalendarReply(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal,
        CalendarDestination destination, JSONObject execution, BooleanSupplier current) {
        try {
            Instant expiry = Instant.parse(proposal.expiresAt());
            if (!actionExecutor.currentCalendarSession(destination.session()) || !actionExecutor.now().isBefore(expiry)
                || !current.getAsBoolean()) return false;
            JSONArray rows = fetchProposals(rpc, state);
            if (rows == null) return false;
            JSONObject saved = null;
            for (int i = 0; i < rows.length(); i++) {
                var row = rows.getJSONObject(i);
                if (!proposal.id().equals(row.opt("id"))) continue;
                if (saved != null) return false;
                saved = row;
            }
            if (saved == null || saved.has("readReplyOrigin") || execution.has("reconciliation")) return false;
            var envelope = new JSONObject().put("proposal", saved).put("digest", saved.get("digest"));
            if (!matchesReceipt(execution, calendarExecution(envelope, state, proposal, "done")) || !current.getAsBoolean()) return false;
            Instant started = Instant.parse(execution.getString("dispatchStartedAt"));
            Instant offered = Instant.parse(saved.getString("createdAt"));
            Instant now = actionExecutor.now();
            return !started.isBefore(offered) && !now.isBefore(started) && now.isBefore(expiry)
                && now.isBefore(started.plusSeconds(600)) && now.isBefore(offered.plusSeconds(1800))
                && actionExecutor.currentCalendarSession(destination.session());
        } catch (JSONException | RuntimeException invalid) {
            return false;
        }
    }

    private static boolean matchesReceipt(Object sent, Object received) {
        if (sent instanceof JSONObject object) {
            if (!(received instanceof JSONObject echoed) || object.length() != echoed.length()) return false;
            for (var keys = object.keys(); keys.hasNext();) {
                String key = keys.next();
                if (!echoed.has(key) || !matchesReceipt(object.opt(key), echoed.opt(key))) return false;
            }
            return true;
        }
        if (sent instanceof JSONArray array) {
            if (!(received instanceof JSONArray echoed) || array.length() != echoed.length()) return false;
            for (int i = 0; i < array.length(); i++) if (!matchesReceipt(array.opt(i), echoed.opt(i))) return false;
            return true;
        }
        return sent != null && sent.equals(received);
    }

    private static JSONObject calendarEditResult(AlphaHeadlessViewOpenHandler.ActionOpenReceipt reply) {
        if (!reply.switched() || reply.errorCode() != null || reply.resultJson() == null) return null;
        try {
            JSONObject result = new JSONObject(reply.resultJson());
            if (!Integer.valueOf(1).equals(result.opt("version")) || !"calendar_edit_local".equals(result.opt("kind"))
                || !(result.opt("timeZone") instanceof String zone) || !ZoneId.getAvailableZoneIds().contains(zone)
                || !(result.opt("status") instanceof String status)) return null;
            JSONArray events = result.getJSONArray("events");
            int count = events.length();
            boolean opened = status.equals("opened");
            if (result.length() != (opened ? 6 : 5) || result.has("shown") != opened) return null;
            boolean valid = switch (status) {
                case "opened" -> count == 1 && validEditEvent(result.getJSONObject("shown"));
                case "read-only" -> count == 1;
                case "several" -> count >= 2 && count <= MAX_EDIT_CANDIDATES;
                case "no-match", "draft-open", "permission-required" -> count == 0;
                default -> false;
            };
            if (!valid) return null;
            for (int i = 0; i < count; i++) if (!validEditEvent(events.getJSONObject(i))) return null;
            return result;
        } catch (JSONException | java.time.DateTimeException | ArithmeticException invalid) {
            return null;
        }
    }

    private static boolean validEditEvent(JSONObject event) throws JSONException {
        if (event.length() != 4 || !(event.opt("title") instanceof String title) || title.length() > 1000
            || title.contains("\0") || !(event.opt("allDay") instanceof Boolean)
            || !(event.opt("start") instanceof String start) || !(event.opt("end") instanceof String end)) return false;
        event.put("title", sanitizeCalendarTitle(title));
        long from = Instant.parse(start).toEpochMilli();
        long until = Instant.parse(end).toEpochMilli();
        return until > from && formatIsoMillisUtc(from).equals(start) && formatIsoMillisUtc(until).equals(end);
    }

    private ExecutionOutcome executeCalendarRead(Rpc rpc, EnrollmentState state, PendingDeviceProposal proposal,
        String attemptId, FilesTurn turn, Runnable onCompleted) throws Exception {
        JSONObject answer;
        BooleanSupplier current;
        if (proposal.operation() instanceof CalendarAvailabilityOperation op) {
            var review = actionExecutor.reviewAvailability(op.window(), state.servingEpoch());
            current = () -> currentCalendarSettlement(rpc, state);
            if (!current.getAsBoolean()) return ExecutionOutcome.UNKNOWN;
            answer = review == null || !review.switched() || review.errorCode() != null
                ? null : op.window().checkedAnswer(review.resultJson());
        } else {
            current = () -> currentProposalTurn(rpc, proposal, state, turn);
            answer = proposal.operation() instanceof CalendarReadDayOperation day
                ? readCalendarDay(state, day) : readCalendarNext(state);
            if (!current.getAsBoolean()) answer = null;
        }
        if (answer == null) {
            postNotDispatchedReceipt(rpc, state, proposal.id(), proposal.digest(), attemptId);
            return ExecutionOutcome.UNAVAILABLE;
        }
        return publishCalendarRead(rpc, state, proposal, attemptId, answer, turn.calendarRequest().destination(), current, onCompleted);
    }

    private JSONObject readCalendarDay(EnrollmentState state, CalendarReadDayOperation op) throws Exception {
        CalendarDayReadResult res = actionExecutor.readCalendarDay(op.date(), op.days(), state.servingEpoch());
        if (res == null || res.status() == null) {
            return null;
        }
        String zone = res.timeZone() == null || res.timeZone().isBlank()
            ? actionExecutor.timeZone().getId()
            : res.timeZone();
        if ("permission-required".equals(res.status())) {
            return new JSONObject()
                .put("version", 1)
                .put("kind", "calendar_read_day")
                .put("status", "permission-required")
                .put("date", op.date())
                .put("days", op.days())
                .put("timeZone", zone)
                .put("complete", false)
                .put("events", new JSONArray());
        }
        if (!"read".equals(res.status())) {
            return null;
        }
        List<CalendarDayEvent> events = res.events() == null ? List.of() : res.events();
        boolean complete = res.complete() && events.size() <= MAX_DAY_EVENTS;
        int limit = Math.min(events.size(), MAX_DAY_EVENTS);
        JSONArray eventsJson = new JSONArray();
        for (int i = 0; i < limit; i++) {
            eventsJson.put(toDayEventJson(events.get(i)));
        }
        return new JSONObject()
            .put("version", 1)
            .put("kind", "calendar_read_day")
            .put("status", "read")
            .put("date", op.date())
            .put("days", op.days())
            .put("timeZone", zone)
            .put("complete", complete)
            .put("events", eventsJson);
    }

    private JSONObject readCalendarNext(EnrollmentState state) throws Exception {
        CalendarNextReadResult res = actionExecutor.readCalendarNext(state.servingEpoch());
        if (res == null || !res.available() || res.windowStartIso() == null
            || res.windowEndIso() == null || res.timeZone() == null) {
            return null;
        }
        JSONObject window = new JSONObject()
            .put("start", res.windowStartIso())
            .put("end", res.windowEndIso())
            .put("timeZone", res.timeZone());
        Object eventObj = JSONObject.NULL;
        if (res.event() != null) {
            CalendarNextEvent ev = res.event();
            eventObj = new JSONObject()
                .put("title", sanitizeCalendarTitle(ev.title()))
                .put("start", ev.startIso())
                .put("end", ev.endIso())
                .put("allDay", ev.allDay())
                .put("timing", ev.timing())
                .put("timeZone", ev.timeZone());
        }
        return new JSONObject()
            .put("version", 1)
            .put("kind", "calendar_read_next")
            .put("window", window)
            .put("event", eventObj);
    }

    private static JSONObject toDayEventJson(CalendarDayEvent ev) throws JSONException {
        return new JSONObject()
            .put("title", sanitizeCalendarTitle(ev.title()))
            .put("start", ev.startIso())
            .put("end", ev.endIso())
            .put("allDay", ev.allDay());
    }

    static String buildReviewDetail(SmsComposeOperation op, ResolvedContact resolved) {
        StringBuilder sb = new StringBuilder();
        sb.append("To: ");
        appendResolvedRecipient(sb, op.isContactTarget(), op.targetValue(), resolved);
        if (op.body() != null && !op.body().isBlank()) {
            sb.append("\n\n").append(op.body());
        }
        return sb.toString();
    }

    private static void appendResolvedRecipient(
        StringBuilder sb,
        boolean contactTarget,
        String targetValue,
        ResolvedContact resolved
    ) {
        if (resolved != null && !resolved.ambiguous()
            && resolved.phoneNumber() != null && !resolved.phoneNumber().isBlank()) {
            String name = resolved.displayName() == null ? "" : resolved.displayName().trim();
            String phone = resolved.phoneNumber().trim();
            if (!name.isEmpty() && !name.equals(phone)) {
                sb.append(name).append(" (").append(phone).append(')');
            } else {
                sb.append(phone);
            }
        } else {
            sb.append(targetValue);
            if (resolved != null && resolved.ambiguous()) {
                sb.append(" (multiple matching contacts)");
            } else if (contactTarget) {
                sb.append(" (no phone number found)");
            }
        }
    }

    private static String capitalizeViewLabel(String view) {
        if (view == null || view.isEmpty()) return "App";
        return Character.toUpperCase(view.charAt(0)) + view.substring(1);
    }

    private static Map<String, Object> headersForBrowserTabs(EnrollmentState state, boolean includeBrowserTabs) {
        if (state == null || !includeBrowserTabs || !state.capabilities().contains(CAP_BROWSER_TABS_V1)) {
            return state == null ? Map.of() : state.headers();
        }
        Map<String, Object> base = state.headers();
        if (!(base.get(HEADER_DEVICE_CAPABILITIES) instanceof String offered)) {
            return base;
        }
        if (!offered.isBlank() && Arrays.asList(offered.split(",")).contains(CAP_BROWSER_TABS_V1)) {
            return base;
        }
        var updated = new LinkedHashMap<>(base);
        updated.put(HEADER_DEVICE_CAPABILITIES, offered.isBlank() ? CAP_BROWSER_TABS_V1 : offered + "," + CAP_BROWSER_TABS_V1);
        return Collections.unmodifiableMap(updated);
    }

    private static boolean postDecision(
        Rpc rpc,
        Map<String, Object> headers,
        String proposalId,
        String digest,
        String decision
    ) throws Exception {
        JSONObject body = new JSONObject()
            .put("digest", digest)
            .put("decision", decision);
        AgentChannel.Response resp = rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/decision",
            body.toString().getBytes(StandardCharsets.UTF_8),
            headers
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        return resp != null && resp.status() == 200;
    }

    private static String postClaim(
        Rpc rpc,
        EnrollmentState state,
        Map<String, Object> headers,
        PendingDeviceProposal expected
    ) throws Exception {
        String proposalId = expected.id();
        JSONObject body = new JSONObject().put("digest", expected.digest());
        AgentChannel.Response resp = rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/claim",
            body.toString().getBytes(StandardCharsets.UTF_8),
            headers
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        if (resp == null || resp.status() != 200 || resp.body() == null) {
            return null;
        }
        JSONObject json = new JSONObject(new String(resp.body(), StandardCharsets.UTF_8));
        if (expected.calendarOrigin() != null) {
            var claim = calendarExecution(json, state, expected, "executing");
            return claim == null || claim.has("providerReceipt") ? null : claim.getString("attemptId");
        }
        JSONObject proposal = json.optJSONObject("proposal");
        JSONObject execution = proposal == null ? null : proposal.optJSONObject("execution");
        String attemptId = execution == null ? "" : execution.optString("attemptId", "").trim();
        if (attemptId.isEmpty()) {
            attemptId = json.optString("attemptId", "").trim();
        }
        return attemptId.isEmpty() ? null : attemptId;
    }

    private static JSONObject calendarExecution(
        JSONObject json, EnrollmentState state, PendingDeviceProposal expected, String phase
    ) throws JSONException {
        String proposalId = expected.id();
        JSONObject proposal = json.optJSONObject("proposal");
        JSONObject execution = proposal == null ? null : proposal.optJSONObject("execution");
        JSONObject payload = proposal == null ? null : proposal.optJSONObject("payload");
        if (execution == null || payload == null || !expected.digest().equals(json.opt("digest"))
            || !proposalId.equals(proposal.opt("id")) || !phase.equals(proposal.opt("state"))
            || !proposalId.equals(execution.opt("providerIdempotencyKey"))
            || !expected.expiresAt().equals(proposal.opt("expiresAt"))
            || !(expected.operation() instanceof CalendarEditLocalOperation edit
                ? matchesReceipt(new JSONObject(edit.edit().payload()), payload.opt("operation"))
                : expected.operation().equals(parseDeviceOperation(payload.optJSONObject("operation"))))
            || !state.identityId().equals(proposal.opt("subjectUserId")) || !state.agentId().equals(proposal.opt("agentId"))
            || !state.agentId().equals(proposal.opt("requestedBy")) || !"device_action".equals(proposal.opt("action"))
            || !"device_action".equals(payload.opt("action")) || !Integer.valueOf(1).equals(payload.opt("version"))
            || !state.agentId().equals(payload.opt("installationId")) || !state.enrollmentId().equals(payload.opt("enrollmentId"))
            || payload.has("workflow") || payload.has("calendarAgendaSource")
            || (expected.requestMessageId().isEmpty() ? payload.has("requestMessageId")
                : !expected.requestMessageId().equals(payload.opt("requestMessageId")))
            || !(execution.opt("attemptId") instanceof String attempt)
            || !PROPOSAL_ID_PATTERN.matcher(attempt).matches()) return null;
        return execution;
    }

    private static void postSmsComposeReceipt(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId,
        String outcome,
        String status
    ) throws Exception {
        JSONObject result = new JSONObject()
            .put("kind", "sms-compose")
            .put("status", status);
        postResultReceipt(rpc, state, proposalId, digest, attemptId, outcome, result);
    }

    private static AgentChannel.Response postResultReceipt(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId,
        String outcome,
        JSONObject result
    ) throws Exception {
        JSONObject receipt = new JSONObject()
            .put("outcome", outcome)
            .put("operationId", proposalId)
            .put("result", result);
        return postReceiptBody(rpc, state, proposalId, digest, attemptId, receipt);
    }

    private static void postNoResultAppliedReceipt(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId
    ) throws Exception {
        postNoResultAppliedReceipt(rpc, state.headers(), proposalId, digest, attemptId);
    }

    private static void postNoResultAppliedReceipt(
        Rpc rpc,
        Map<String, Object> headers,
        String proposalId,
        String digest,
        String attemptId
    ) throws Exception {
        JSONObject receipt = new JSONObject()
            .put("outcome", "applied")
            .put("operationId", proposalId);
        postReceiptBody(rpc, headers, proposalId, digest, attemptId, receipt);
    }

    private static void postNotDispatchedReceipt(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId
    ) throws Exception {
        postNotDispatchedReceipt(rpc, state.headers(), proposalId, digest, attemptId);
    }

    private static void postNotDispatchedReceipt(
        Rpc rpc,
        Map<String, Object> headers,
        String proposalId,
        String digest,
        String attemptId
    ) throws Exception {
        JSONObject receipt = new JSONObject()
            .put("outcome", "failed")
            .put("code", NOT_DISPATCHED_CODE);
        postReceiptBody(rpc, headers, proposalId, digest, attemptId, receipt);
    }

    private static AgentChannel.Response postReceiptBody(
        Rpc rpc,
        EnrollmentState state,
        String proposalId,
        String digest,
        String attemptId,
        JSONObject receipt
    ) throws Exception {
        return postReceiptBody(rpc, state.headers(), proposalId, digest, attemptId, receipt);
    }

    private static AgentChannel.Response postReceiptBody(
        Rpc rpc,
        Map<String, Object> headers,
        String proposalId,
        String digest,
        String attemptId,
        JSONObject receipt
    ) throws Exception {
        JSONObject body = new JSONObject()
            .put("digest", digest)
            .put("attemptId", attemptId)
            .put("receipt", receipt);
        return rpc.request(
            "POST",
            ROUTE_PROPOSALS + "/" + proposalId + "/receipt",
            body.toString().getBytes(StandardCharsets.UTF_8),
            headers
        ).get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }

    void invalidateEnrollmentForEpoch(long epoch) {
        synchronized (enrollmentLock) {
            if (cachedEnrollment != null && cachedEnrollment.servingEpoch() == epoch) {
                cachedEnrollment = null;
            }
        }
    }

    private void invalidateEnrollment(EnrollmentState failedState) {
        synchronized (enrollmentLock) {
            if (cachedEnrollment == failedState) {
                cachedEnrollment = null;
            }
        }
    }

    private static boolean isExpired(String expiresAtIso, Instant now) {
        try {
            return !Instant.parse(expiresAtIso).isAfter(now);
        } catch (Exception unparseable) {
            return false;
        }
    }

    Rpc rpcForChannel(AgentChannel channel, long epoch) {
        return (method, path, body, headers) -> {
            if (epoch <= 0 || !AlphaAgentService.verifyInference(epoch, method, path)) {
                return CompletableFuture.completedFuture(null);
            }
            var request = AlphaAgentService.requestChecked(channel, epoch, CallerKind.RENDERER, method, path, body,
                headers == null ? Map.of() : headers);
            return path.endsWith("/read-completion") ? request : request.exceptionally(unavailable -> null);
        };
    }

    /** Builds the {@code alpha://messages/compose} URI targeting native Messages with {@code userInitiatedSend = false}. */
    static String buildMessagesComposeUri(String phoneNumber, String recipientName, String body) {
        StringBuilder uri = new StringBuilder(AlphaIpcContract.SCHEME_ALPHA)
            .append("://messages/compose?to=")
            .append(urlEncode(phoneNumber == null ? "" : phoneNumber.trim()));
        if (recipientName != null && !recipientName.isBlank()) {
            uri.append("&name=").append(urlEncode(recipientName.trim()));
        }
        if (body != null && !body.isBlank()) {
            uri.append("&body=").append(urlEncode(body));
        }
        return uri.toString();
    }

    /** Builds the {@code alpha://phone/keypad} URI targeting native Phone. */
    static String buildPhoneKeypadUri(String number) {
        String base = AlphaIpcContract.SCHEME_ALPHA + "://phone/keypad";
        if (number == null || number.isBlank()) {
            return base;
        }
        return base + "?number=" + urlEncode(number.trim());
    }

    /** Builds the {@code alpha://phone/dial} URI targeting native Phone prefill (never places a call). */
    static String buildPhoneDialUri(String phoneNumber) {
        return AlphaIpcContract.SCHEME_ALPHA + "://phone/dial?number="
            + urlEncode(phoneNumber == null ? "" : phoneNumber.trim());
    }

    /** Builds the {@code alpha://contacts/view} URI targeting native Contacts. */
    static String buildContactShowUri(String query) {
        return AlphaIpcContract.SCHEME_ALPHA + "://contacts/view?q="
            + urlEncode(query == null ? "" : query.trim());
    }

    /** Builds the {@code alpha://contacts/new} draft URI targeting native Contacts: {@code phone}, {@code phone2}… and {@code email}, {@code email2}…. */
    static String buildContactCreateUri(String displayName, List<String> phoneNumbers, List<String> emailAddresses) {
        StringBuilder uri = new StringBuilder(AlphaIpcContract.SCHEME_ALPHA).append("://contacts/new");
        char sep = '?';
        if (displayName != null && !displayName.isBlank()) {
            uri.append(sep).append("name=").append(urlEncode(displayName.trim()));
            sep = '&';
        }
        for (int i = 0; i < phoneNumbers.size(); i++) {
            uri.append(sep).append(i == 0 ? "phone" : "phone" + (i + 1)).append('=').append(urlEncode(phoneNumbers.get(i).trim()));
            sep = '&';
        }
        for (int i = 0; i < emailAddresses.size(); i++) {
            uri.append(sep).append(i == 0 ? "email" : "email" + (i + 1)).append('=').append(urlEncode(emailAddresses.get(i).trim()));
            sep = '&';
        }
        return uri.toString();
    }

    static String calendarDraftUri(CalendarCreateLocalOperation op) {
        Instant start = parseInstantOrNull(op.start());
        Instant end = parseInstantOrNull(op.end());
        return buildCalendarCreateUri(op.title(), start == null ? null : start.toEpochMilli(),
            end == null ? null : end.toEpochMilli(), op.location(), op.description());
    }

    private static boolean openRefused(AlphaHeadlessViewOpenHandler.ActionOpenReceipt receipt) {
        if (receipt == null) return true;
        if (receipt.switched() || receipt.errorCode() == null || receipt.resultJson() != null) return false;
        return switch (receipt.errorCode()) {
            case "RouteRefused", "Unauthorized", "NotFound", "NotReady", "TooLarge" -> true;
            default -> false;
        };
    }

    private static ExecutionOutcome acknowledgedOpen(
        DeviceOperation op, AlphaHeadlessViewOpenHandler.ActionOpenReceipt receipt
    ) {
        if (openRefused(receipt)) return ExecutionOutcome.UNAVAILABLE;
        if (!receipt.switched() || receipt.errorCode() != null || receipt.resultJson() == null) return ExecutionOutcome.UNKNOWN;
        try {
            JSONObject result = new JSONObject(receipt.resultJson());
            if (op instanceof CalendarCreateLocalOperation draft) {
                return result.length() == 2 && "calendar".equals(result.opt("view"))
                    && calendarDraftUri(draft).equals(result.opt("route")) ? ExecutionOutcome.APPLIED : ExecutionOutcome.UNKNOWN;
            }
            if (!"browser".equals(result.opt("view"))) return ExecutionOutcome.UNKNOWN;
            // BrowserUrlEngine serializes the admitted URI using toASCIIString. Compare the
            // exact expected wire spelling without decoding or normalizing the reply.
            if (op instanceof BrowserNavigateOperation nav && result.length() == 2
                && new java.net.URI(nav.url()).toASCIIString().equals(result.opt("url"))) {
                return ExecutionOutcome.APPLIED;
            }
            if (op instanceof BrowserSearchOperation search && search.query().equals(result.opt("query"))
                && (search.site() == null ? result.length() == 2
                    : result.length() == 3 && search.site().equals(result.opt("site")))) return ExecutionOutcome.APPLIED;
            if (op instanceof BrowserTabsShowOperation && result.length() == 2
                && "tabs".equals(result.opt("sheet"))) return ExecutionOutcome.APPLIED;
            if (op instanceof BrowserFindOperation find && result.length() == 3
                && "find".equals(result.opt("action"))
                && find.text().equals(result.opt("text"))) return ExecutionOutcome.APPLIED;
            if (op instanceof BrowserHistoryOperation hist && result.length() == 3
                && hist.action().equals(result.opt("action"))
                && Boolean.TRUE.equals(result.opt("dispatched"))) return ExecutionOutcome.APPLIED;
        } catch (JSONException | java.net.URISyntaxException malformed) {
            return ExecutionOutcome.UNKNOWN;
        }
        return ExecutionOutcome.UNKNOWN;
    }

    /** Builds the {@code alpha://calendar/new} draft URI targeting native Calendar. */
    static String buildCalendarCreateUri(
        String title,
        Long startMs,
        Long endMs,
        String location,
        String description
    ) {
        StringBuilder uri = new StringBuilder(AlphaIpcContract.SCHEME_ALPHA).append("://calendar/new");
        char sep = '?';
        if (title != null && !title.isBlank()) {
            uri.append(sep).append("title=").append(urlEncode(title.trim()));
            sep = '&';
        }
        if (startMs != null) {
            uri.append(sep).append("startMs=").append(startMs);
            sep = '&';
        }
        if (endMs != null) {
            uri.append(sep).append("endMs=").append(endMs);
            sep = '&';
        }
        if (location != null && !location.isBlank()) {
            uri.append(sep).append("location=").append(urlEncode(location.trim()));
            sep = '&';
        }
        if (description != null && !description.isBlank()) {
            uri.append(sep).append("description=").append(urlEncode(description.trim()));
        }
        return uri.toString();
    }

    /** Builds the {@code alpha://browser/open} URI targeting native Browser after strict URL sanitization. */
    static String buildBrowserOpenUri(String rawUrl) {
        String safeUrl = AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl(rawUrl);
        if (safeUrl == null) return null;
        return AlphaIpcContract.SCHEME_ALPHA + "://browser/open?url=" + urlEncode(safeUrl);
    }

    /** Builds the {@code alpha://browser/search} URI targeting native Browser. */
    static String buildBrowserSearchUri(String query, String site) {
        if (query == null || query.isBlank()) return null;
        String uri = AlphaIpcContract.SCHEME_ALPHA + "://browser/search?q=" + urlEncode(query.trim());
        if (site == null || site.isBlank()) return uri;
        String safe = AlphaHeadlessViewOpenHandler.sanitizeBrowserOpenUrl(site);
        if (safe == null || !safe.regionMatches(true, 0, "https://", 0, 8)) return null;
        return uri + "&site=" + urlEncode(safe);
    }

    /** Builds the {@code alpha://browser/tabs} URI targeting native Browser. */
    static String buildBrowserTabsUri() {
        return AlphaIpcContract.SCHEME_ALPHA + "://browser/tabs";
    }

    /** Builds the {@code alpha://browser/find} URI targeting native Browser. */
    static String buildBrowserFindUri(String text) {
        if (text == null || text.isBlank() || text.length() > 256) return null;
        return AlphaIpcContract.SCHEME_ALPHA + "://browser/find?q=" + urlEncode(text.trim());
    }

    /** Builds the {@code alpha://browser/{back|forward|reload|stop}} URI targeting native Browser. */
    static String buildBrowserHistoryUri(String action) {
        if (action == null) return null;
        return switch (action) {
            case "back", "forward", "reload", "stop" -> AlphaIpcContract.SCHEME_ALPHA + "://browser/" + action;
            default -> null;
        };
    }

    /** Computes the exact Quint-valid 30-day civil window end instant for {@code calendar_read_next}. */
    static Instant computeCalendarNextWindowEnd(Instant start, ZoneId zone) {
        LocalDate startDate = start.atZone(zone).toLocalDate();
        return startDate.plusDays(30).atStartOfDay(zone).toInstant();
    }

    /** Formats an epoch millisecond timestamp as exact 3-decimal ISO-8601 UTC matching Quint {@code Instant}. */
    static String formatIsoMillisUtc(long epochMs) {
        return ISO_MILLIS_UTC_FORMAT.format(Instant.ofEpochMilli(epochMs));
    }

    /** Formats an instant as {@code YYYY-MM-DD HH:MM} in {@code zone} matching Quint {@code LocalTime}/{@code LocalMinute}. */
    static String formatLocalMinute(Instant instant, ZoneId zone) {
        return LOCAL_MINUTE_FORMAT.format(instant.atZone(zone));
    }

    /** Normalizes a raw Android phone number into Quint {@code PhoneNumber} ({@code ^\\+?[0-9]{2,20}$}) or null. */
    static String normalizePhoneNumber(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String candidate = AlphaDialHandoff.dialText(raw);
        return PHONE_NUMBER_PATTERN.matcher(candidate).matches() ? candidate : null;
    }

    static String extractLastFourDigits(String raw) {
        if (raw == null || raw.isBlank()) return null;
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= '0' && ch <= '9') {
                digits.append(ch);
            }
        }
        if (digits.length() < 4) return null;
        return digits.substring(digits.length() - 4);
    }

    static String sanitizeSafeText(String raw, int maxLen) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        int i = 0;
        while (i < raw.length() && sb.length() < maxLen) {
            char ch = raw.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1)) && sb.length() + 2 <= maxLen) {
                    sb.append(ch).append(raw.charAt(i + 1));
                }
                i += 2;
                continue;
            }
            if (Character.isLowSurrogate(ch)) {
                i++;
                continue;
            }
            if (!isDisallowedControlOrBidi(ch)) {
                sb.append(ch);
            }
            i++;
        }
        return sb.toString().trim();
    }

    static String sanitizeSafeBody(String raw, int maxLen) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        int i = 0;
        while (i < raw.length() && sb.length() < maxLen) {
            char ch = raw.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                if (i + 1 < raw.length() && Character.isLowSurrogate(raw.charAt(i + 1)) && sb.length() + 2 <= maxLen) {
                    sb.append(ch).append(raw.charAt(i + 1));
                }
                i += 2;
                continue;
            }
            if (Character.isLowSurrogate(ch)) {
                i++;
                continue;
            }
            if (ch == '\t' || ch == '\n' || ch == '\r' || !isDisallowedControlOrBidi(ch)) {
                sb.append(ch);
            }
            i++;
        }
        return sb.toString();
    }

    private static String sanitizeCalendarTitle(String raw) {
        String clean = sanitizeSafeText(raw == null ? "" : raw, 1000);
        return clean == null ? "" : clean;
    }

    private static boolean isDisallowedControlOrBidi(char ch) {
        if (Character.getType(ch) == Character.CONTROL) return true;
        return (ch >= 0x202A && ch <= 0x202E) || (ch >= 0x2066 && ch <= 0x2069);
    }

    private static String urlEncode(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String optTrimmedString(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return null;
        String val = obj.optString(key, "").trim();
        return val.isEmpty() ? null : val;
    }

    private static List<String> readStringList(JSONArray array) {
        if (array == null || array.length() == 0) return List.of();
        List<String> list = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            String val = array.optString(i, "").trim();
            if (!val.isEmpty()) list.add(val);
        }
        return List.copyOf(list);
    }

    private static Instant parseInstantOrNull(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try {
            return Instant.parse(iso.trim());
        } catch (Exception invalid) {
            return null;
        }
    }

    private static LocalDate parseLocalDateOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception invalid) {
            return null;
        }
    }

    private static ZoneId parseZoneOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return ZoneId.of(raw.trim());
        } catch (Exception invalid) {
            return null;
        }
    }

    private static DeviceActionExecutor createAndroidDeviceActionExecutor(Context appContext) {
        return new DeviceActionExecutor() {
            @Override public boolean isAppInstalled(String appKey) {
                return isSignedAlphaAppInstalled(appContext, appKey);
            }

            @Override public boolean supportsViewOpen() {
                return true;
            }

            @Override public boolean supportsTelephonyReads() {
                return true;
            }

            @Override public boolean supportsContactWrites() {
                return true;
            }

            @Override public boolean supportsCalendarReads() {
                return true;
            }

            @Override public boolean currentCalendarSession(AlphaAgentService.Session session) {
                return session.equals(AlphaAgentService.servingSession(appContext)) && AlphaIpcContract.isInteractiveAndUnlocked(appContext);
            }

            @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                if (phoneNumber == null || phoneNumber.isBlank()) return false;
                String deepUri = buildMessagesComposeUri(phoneNumber, recipientName, body);
                String payloadJson;
                try {
                    JSONObject payload = new JSONObject()
                        .put("view", "Messages")
                        .put("to", phoneNumber.trim());
                    if (recipientName != null && !recipientName.isBlank()) {
                        payload.put("name", recipientName.trim());
                    }
                    if (body != null && !body.isBlank()) {
                        payload.put("body", body);
                    }
                    payloadJson = payload.toString();
                } catch (JSONException ignored) {
                    payloadJson = "";
                }
                return launchSignedAlphaUri(appContext, "messages", deepUri, payloadJson) != null;
            }

            @Override public PhoneOpen openPhone(String number, boolean dial, long servingEpoch) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != servingEpoch) return PhoneOpen.UNAVAILABLE;
                BooleanSupplier current = () -> owner.equals(AlphaAgentService.servingSession(appContext))
                    && AlphaIpcContract.isInteractiveAndUnlocked(appContext);
                var rule = AlphaSuitePolicyLoader.load(appContext).ruleForId("native_phone");
                PackageManager pm = appContext.getPackageManager();
                if (rule == null || pm == null) return PhoneOpen.UNAVAILABLE;
                String pkg = rule.applicationId();
                boolean installed;
                try {
                    pm.getApplicationInfo(pkg, 0);
                    installed = true;
                } catch (PackageManager.NameNotFoundException absent) {
                    installed = false;
                } catch (RuntimeException unavailable) {
                    return PhoneOpen.UNAVAILABLE;
                }
                return PhoneOpen.dispatch(installed ? pkg : null, number, dial, current, () -> {
                    String uri = dial ? buildPhoneDialUri(number) : buildPhoneKeypadUri(number);
                    try {
                        JSONObject payload = new JSONObject().put("view", "Phone");
                        if (!dial) payload.put("tab", "keypad");
                        if (number != null) payload.put("number", number);
                        return launchSignedAlphaUriWithReceipt(appContext, pkg, uri, payload.toString(),
                            ACTION_RECEIPT_TIMEOUT_MS, owner);
                    } catch (JSONException invalid) {
                        return null;
                    }
                }, () -> {
                    Intent intent = new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        var target = pm.resolveActivity(intent, 0);
                        if (target == null || target.activityInfo == null || pkg.equals(target.activityInfo.packageName)
                            || !current.getAsBoolean()) return false;
                        appContext.startActivity(intent);
                    } catch (RuntimeException unavailable) {
                        return false;
                    }
                    if (current.getAsBoolean()) AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext).collapseOverlay();
                    return true;
                });
            }

            @Override public boolean openView(String viewName) {
                AlphaHeadlessViewOpenHandler.ViewTarget target = AlphaHeadlessViewOpenHandler.resolveViewRoute(viewName);
                if (target == null) return false;
                AlphaHeadlessViewOpenHandler.LaunchExecutor launcher =
                    AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext);
                if (target.home()) {
                    if (launcher.launchHome()) {
                        launcher.collapseOverlay();
                        return true;
                    }
                    return false;
                }
                if (target.settingsRoute() != null && !target.settingsRoute().isEmpty()) {
                    if (launcher.isSignedAlphaInstalled(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE)
                        && launcher.launchSettingsRoute(
                            AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE,
                            target.settingsRoute()
                        )) {
                        launcher.collapseOverlay();
                        return true;
                    }
                    if ("updates".equals(target.settingsRoute())) return false;
                }
                return launchSignedAlphaUri(appContext, target.appKey(), target.buildAlphaUri(), "") != null;
            }

            @Override public CallsReadResult readRecentCalls(boolean missedOnly, String window) {
                return readAndroidRecentCalls(appContext, missedOnly, window, now(), timeZone());
            }

            @Override public MessagesReadResult readRecentMessages(String window, boolean unreadOnly, String person) {
                return readAndroidRecentMessages(appContext, window, unreadOnly, person, now(), timeZone());
            }

            @Override public LatestSenderResult readLatestSmsSender(boolean includeAddress) {
                return readAndroidLatestSmsSender(appContext, includeAddress);
            }

            @Override public ContactShowStatus showContact(String query) {
                if (query == null || query.isBlank()) return ContactShowStatus.NOT_FOUND;
                if (appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                    ContactIdMatch match = findUniqueAndroidContact(appContext, query);
                    if (match.count() == 0) {
                        return ContactShowStatus.NOT_FOUND;
                    }
                }
                String launched = launchSignedAlphaUri(appContext, "contacts", buildContactShowUri(query), "");
                return launched != null ? ContactShowStatus.SHOWN : ContactShowStatus.UNAVAILABLE;
            }

            @Override public boolean openContactCreateDraft(
                String displayName,
                List<String> phoneNumbers,
                List<String> emailAddresses
            ) {
                return launchSignedAlphaUri(appContext, "contacts",
                    buildContactCreateUri(displayName, phoneNumbers, emailAddresses), "") != null;
            }

            @Override public ResolvedContact findContact(String query) {
                return findAndroidContact(appContext, query);
            }

            @Override public ContactWriteStatus updateContact(ContactUpdateOperation op, SavedContact contact) {
                return updateAndroidContact(appContext, op, contact);
            }

            @Override public ContactWriteStatus deleteContact(SavedContact contact) {
                return deleteAndroidContact(appContext, contact);
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt openCalendarCreateDraft(
                CalendarCreateLocalOperation op, long servingEpoch
            ) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != servingEpoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) {
                    return null;
                }
                return launchSignedAlphaUriWithReceipt(appContext, "calendar", calendarDraftUri(op), "",
                    ACTION_RECEIPT_TIMEOUT_MS, owner);
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt editLocalCalendarEvent(
                CalendarEditLocalOperation op, long servingEpoch
            ) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != servingEpoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) {
                    return null;
                }
                var calendar = AlphaSuitePolicyLoader.load(appContext).ruleForId("native_calendar");
                if (calendar == null) return null;
                var result = launchSignedAlphaUriWithReceipt(appContext, calendar.applicationId(), AlphaCalendarEdit.URI,
                    op.edit().payload(), CALENDAR_EDIT_RECEIPT_TIMEOUT_MS, owner, false);
                if (result != null && !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) {
                    return new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "Stale");
                }
                if (shouldForceCollapseAfterCalendarEdit(result)) {
                    AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext).collapseOverlayForBrowserPage();
                }
                return result;
            }

            @Override public CalendarDayReadResult readCalendarDay(String date, int days, long epoch) {
                return phoneCalendar(appContext, epoch).day(date, days, timeZone());
            }

            @Override public CalendarNextReadResult readCalendarNext(long epoch) {
                return phoneCalendar(appContext, epoch).next(now(), timeZone());
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt reviewAvailability(
                AlphaCalendarAvailability window, long epoch
            ) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != epoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) return null;
                var calendar = AlphaSuitePolicyLoader.load(appContext).ruleForId("native_calendar");
                if (calendar == null) return null;
                try {
                    var response = launchSignedAlphaUriWithReceipt(appContext, calendar.applicationId(), AlphaCalendarAvailability.URI,
                        window.payload(), 31_000L, owner, true);
                    return AlphaIpcContract.isInteractiveAndUnlocked(appContext) ? response : null;
                } catch (JSONException invalid) {
                    return null;
                }
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt deleteLocalCalendarEvent(
                AlphaCalendarDelete request, long epoch
            ) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != epoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) return null;
                var calendar = AlphaSuitePolicyLoader.load(appContext).ruleForId("native_calendar");
                if (calendar == null) return null;
                var response = launchSignedAlphaUriWithReceipt(appContext, calendar.applicationId(), AlphaCalendarDelete.URI,
                    request.payload(), 31_000L, owner, true);
                return response == null || AlphaIpcContract.isInteractiveAndUnlocked(appContext) ? response
                    : new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "Stale");
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt openBrowserUrl(String url, boolean newTab, long epoch) {
                String deepUri = buildBrowserOpenUri(url);
                if (deepUri == null) return null;
                boolean inFront = AlphaIpcContract.NATIVE_BROWSER_PACKAGE.equals(
                    AlphaContextRegistryService.currentForegroundRegisteredPackage());
                try {
                    return openBrowser(deepUri, new JSONObject().put("view", "Browser")
                        .put("url", url).put("newTab", newTab || !inFront), epoch);
                } catch (JSONException invalid) {
                    return null;
                }
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt searchBrowser(String query, String site, long epoch) {
                String deepUri = buildBrowserSearchUri(query, site);
                if (deepUri == null) return null;
                try {
                    return openBrowser(deepUri, new JSONObject().put("view", "Browser")
                        .put("query", query).put("site", site), epoch);
                } catch (JSONException invalid) {
                    return null;
                }
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt showBrowserTabs(long epoch) {
                try {
                    return openBrowser(buildBrowserTabsUri(), new JSONObject().put("view", "Browser")
                        .put("action", "tabs"), epoch);
                } catch (JSONException invalid) {
                    return null;
                }
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt findInBrowser(String text, long epoch) {
                String deepUri = buildBrowserFindUri(text);
                if (deepUri == null) return null;
                try {
                    return openBrowser(deepUri, new JSONObject().put("view", "Browser")
                        .put("action", "find").put("text", text), epoch);
                } catch (JSONException invalid) {
                    return null;
                }
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt browserHistory(String action, long epoch) {
                String deepUri = buildBrowserHistoryUri(action);
                if (deepUri == null) return null;
                try {
                    return openBrowser(deepUri, new JSONObject().put("view", "Browser")
                        .put("action", action), epoch);
                } catch (JSONException invalid) {
                    return null;
                }
            }

            private AlphaHeadlessViewOpenHandler.ActionOpenReceipt openBrowser(String uri, JSONObject payload, long epoch) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != epoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) return null;
                return launchSignedAlphaUriWithReceipt(appContext, "browser", uri, payload.toString(), ACTION_RECEIPT_TIMEOUT_MS, owner);
            }

            @Override public boolean supportsSystemControls() {
                return true;
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt capturePhoto(String lens, long servingEpoch) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != servingEpoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) {
                    return null;
                }
                return launchCameraCapturePhoto(
                    AlphaSuitePolicyLoader.load(appContext),
                    lens,
                    () -> owner.equals(AlphaAgentService.servingSession(appContext)),
                    AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext)
                );
            }

            @Override public FilesAction prepareFiles(DeviceOperation op, long epoch, boolean reviewed) {
                var owner = AlphaAgentService.servingSession(appContext);
                if (owner == null || owner.epoch() != epoch || !AlphaIpcContract.isInteractiveAndUnlocked(appContext)) return null;
                BooleanSupplier current = () -> owner.equals(AlphaAgentService.servingSession(appContext))
                    && AlphaIpcContract.isInteractiveAndUnlocked(appContext);
                if (requiresFilesListing(op, reviewed)) {
                    return AlphaFilesAction.prepareListing(owner, op, current);
                }
                String uri = op instanceof FilesFilterOperation filter ? buildFilesFilterUri(filter) :
                    op instanceof FilesOpenOperation open ? buildFilesOpenUri(open) : null;
                if (uri == null) return null;
                String action = op instanceof FilesFilterOperation ? "filter" : "open";
                return new FilesAction() {
                    @Override public boolean current() { return current.getAsBoolean(); }
                    @Override public ExecutionOutcome execute() {
                        var result = launchSignedAlphaUriWithReceipt(appContext, "files", uri,
                            "{\"filesAction\":\"" + action + "\"}", ACTION_RECEIPT_TIMEOUT_MS, owner);
                        return AlphaFilesAction.outcome(action, result);
                    }
                };
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt filterPhotos(PhotosFilterOperation op) {
                return launchSignedAlphaUriWithReceipt(appContext, "photos", buildPhotosFilterUri(op), "", ACTION_RECEIPT_TIMEOUT_MS);
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt openPhoto(PhotosOpenOperation op) {
                return launchSignedAlphaUriWithReceipt(appContext, "photos", buildPhotosOpenUri(op), "", ACTION_RECEIPT_TIMEOUT_MS);
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt createNotesFolder(NotesFolderCreateOperation op) {
                String uri = AlphaIpcContract.SCHEME_ALPHA + "://notes/folder-create?name=" + encodeUriComponent(op.name());
                return launchSignedAlphaUriWithReceipt(appContext, "notes", uri, "", ACTION_RECEIPT_TIMEOUT_MS);
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt moveNote(NotesMoveOperation op) {
                return launchSignedAlphaUriWithReceipt(appContext, "notes", buildNotesMoveUri(op), "", ACTION_RECEIPT_TIMEOUT_MS);
            }

            @Override public AlphaHeadlessViewOpenHandler.ActionOpenReceipt restoreNote(NotesRestoreOperation op) {
                return launchSignedAlphaUriWithReceipt(appContext, "notes", buildNotesRestoreUri(op), "", ACTION_RECEIPT_TIMEOUT_MS);
            }

            @Override public SystemVolumeResult applySystemVolume(SystemVolumeOperation op) {
                return applyAndroidSystemVolume(appContext, op);
            }

            @Override public SystemAppearanceResult applySystemAppearance(SystemAppearanceOperation op, long epoch, BooleanSupplier current) {
                return AlphaDisplayRequest.appearance(appContext, op.theme(), epoch, current);
            }

            @Override public SystemTextSizeResult applySystemTextSize(SystemTextSizeOperation op, long epoch, BooleanSupplier current) {
                return applyAndroidSystemTextSize(appContext, op, epoch, current);
            }

            @Override public ScreenControlOutcome pressScreenControl(String label) {
                AlphaAccessibilityService service = AlphaAccessibilityService.live();
                if (service == null) return ScreenControlOutcome.UNAVAILABLE;
                return mapScreenControlOutcome(service.pressControlByLabel(label));
            }

            @Override public ScreenControlOutcome fillScreenControl(String label, String value) {
                AlphaAccessibilityService service = AlphaAccessibilityService.live();
                if (service == null) return ScreenControlOutcome.UNAVAILABLE;
                return mapScreenControlOutcome(service.fillControlByLabel(label, value));
            }
        };
    }

    private static ScreenControlOutcome mapScreenControlOutcome(AlphaAccessibilityService.NamedControlOutcome outcome) {
        if (outcome == null) return ScreenControlOutcome.UNAVAILABLE;
        return switch (outcome) {
            case APPLIED -> ScreenControlOutcome.APPLIED;
            case NOT_FOUND -> ScreenControlOutcome.NOT_FOUND;
            case AMBIGUOUS -> ScreenControlOutcome.AMBIGUOUS;
            case DISABLED -> ScreenControlOutcome.DISABLED;
            case PROTECTED -> ScreenControlOutcome.PROTECTED;
            case UNCONFIRMED -> ScreenControlOutcome.UNCONFIRMED;
            case UNAVAILABLE -> ScreenControlOutcome.UNAVAILABLE;
        };
    }

    static String buildCameraCaptureUri(String lens) {
        String base = AlphaIpcContract.SCHEME_ALPHA + "://camera/capture";
        return (lens == null || lens.isBlank()) ? base : (base + "?lens=" + encodeUriComponent(lens));
    }

    static boolean requiresFilesListing(DeviceOperation op, boolean reviewed) {
        return op instanceof FilesFolderCreateOperation ||
            (op instanceof FilesOpenOperation open && (reviewed || open.shown() != null));
    }

    static String buildFilesFilterUri(FilesFilterOperation op) {
        String segment = "recent";
        List<String> query = new ArrayList<>();
        if (op.folder() != null) {
            if ("Downloads".equals(op.folder()) || "Download".equals(op.folder())) segment = "downloads";
            else {
                segment = "browse";
                if (!op.folder().isBlank()) query.add("folder=" + encodeUriComponent(op.folder()));
            }
        } else if (op.kind() != null) {
            segment = switch (op.kind()) {
                case "pdf", "document" -> "documents";
                case "image" -> "images";
                case "video" -> "videos";
                case "audio" -> "audio";
                case "folder" -> "browse";
                default -> null;
            };
            if (segment == null) return null;
        }
        if (op.text() != null && !op.text().isBlank()) query.add("q=" + encodeUriComponent(op.text()));
        if (op.kind() != null && !op.kind().isBlank()) query.add("kind=" + encodeUriComponent(op.kind()));
        String base = AlphaIpcContract.SCHEME_ALPHA + "://files/" + segment;
        return query.isEmpty() ? base : (base + "?" + String.join("&", query));
    }

    static String buildFilesOpenUri(FilesOpenOperation op) {
        if (op.path() != null && !op.path().isBlank()) {
            return AlphaIpcContract.SCHEME_ALPHA + "://files/open?path=" + encodeUriComponent(op.path());
        }
        if (op.shown() != null && op.shown() > 0) {
            return AlphaIpcContract.SCHEME_ALPHA + "://files/open?shown=" + op.shown();
        }
        return null;
    }

    static String buildPhotosFilterUri(PhotosFilterOperation op) {
        String segment = "video".equals(op.kind()) ? "videos" : "all";
        String base = AlphaIpcContract.SCHEME_ALPHA + "://photos/" + segment;
        if (op.text() != null && !op.text().isBlank()) {
            return base + "?q=" + encodeUriComponent(op.text());
        }
        return base;
    }

    static String buildPhotosOpenUri(PhotosOpenOperation op) {
        if (op.id() != null && !op.id().isBlank()) {
            return AlphaIpcContract.SCHEME_ALPHA + "://photos/item/" + encodeUriComponent(op.id());
        }
        String base = AlphaIpcContract.SCHEME_ALPHA + "://photos/newest";
        return op.kind() != null ? (base + "?kind=" + encodeUriComponent(op.kind())) : base;
    }

    static String buildNotesMoveUri(NotesMoveOperation op) {
        List<String> query = new ArrayList<>();
        if (op.noteId() != null) query.add("noteId=" + encodeUriComponent(op.noteId()));
        if (op.title() != null) query.add("title=" + encodeUriComponent(op.title()));
        if (op.folder() != null) query.add("folder=" + encodeUriComponent(op.folder()));
        return AlphaIpcContract.SCHEME_ALPHA + "://notes/move?" + String.join("&", query);
    }

    static String buildNotesRestoreUri(NotesRestoreOperation op) {
        List<String> query = new ArrayList<>();
        if (op.noteId() != null) query.add("noteId=" + encodeUriComponent(op.noteId()));
        if (op.title() != null) query.add("title=" + encodeUriComponent(op.title()));
        return AlphaIpcContract.SCHEME_ALPHA + "://notes/restore?" + String.join("&", query);
    }

    private static String encodeUriComponent(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static AlphaHeadlessViewOpenHandler.ActionOpenReceipt launchCameraCapturePhoto(
        AlphaSuitePolicy policy,
        String lens,
        BooleanSupplier ownerCurrent,
        AlphaHeadlessViewOpenHandler.LaunchExecutor launcher
    ) {
        String uri = buildCameraCaptureUri(lens);
        String payload = "";
        try {
            JSONObject obj = new JSONObject().put("view", "Camera").put("action", "capture");
            if (lens != null && !lens.isBlank()) obj.put("lens", lens);
            payload = obj.toString();
        } catch (JSONException ignored) {
        }
        return launchSignedAlphaUriWithReceipt(
            policy,
            "camera",
            uri,
            payload,
            CAMERA_CAPTURE_TIMEOUT_MS,
            ownerCurrent,
            true,
            launcher
        );
    }

    static boolean shouldForceCollapseAfterCalendarEdit(AlphaHeadlessViewOpenHandler.ActionOpenReceipt reply) {
        if (reply == null) return false;
        JSONObject parsed = calendarEditResult(reply);
        return parsed != null && "opened".equals(parsed.opt("status"));
    }

    private static AlphaHeadlessViewOpenHandler.ActionOpenReceipt launchSignedAlphaUriWithReceipt(
        Context appContext,
        String appKey,
        String deepUri,
        String payloadJson,
        long timeoutMs
    ) {
        return launchSignedAlphaUriWithReceipt(appContext, appKey, deepUri, payloadJson, timeoutMs, null, false);
    }

    private static AlphaHeadlessViewOpenHandler.ActionOpenReceipt launchSignedAlphaUriWithReceipt(
        Context appContext, String appKey, String deepUri, String payloadJson, long timeoutMs, AlphaAgentService.Session owner
    ) {
        return launchSignedAlphaUriWithReceipt(appContext, appKey, deepUri, payloadJson, timeoutMs, owner, false);
    }

    private static AlphaHeadlessViewOpenHandler.ActionOpenReceipt launchSignedAlphaUriWithReceipt(
        Context appContext,
        String appKey,
        String deepUri,
        String payloadJson,
        long timeoutMs,
        AlphaAgentService.Session owner,
        boolean forceCollapseOverlay
    ) {
        if (appContext == null) return null;
        return launchSignedAlphaUriWithReceipt(
            AlphaSuitePolicyLoader.load(appContext),
            appKey,
            deepUri,
            payloadJson,
            timeoutMs,
            owner == null ? null : () -> owner.equals(AlphaAgentService.servingSession(appContext)),
            forceCollapseOverlay,
            AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext)
        );
    }

    static AlphaHeadlessViewOpenHandler.ActionOpenReceipt launchSignedAlphaUriWithReceipt(
        AlphaSuitePolicy policy,
        String appKey,
        String deepUri,
        String payloadJson,
        long timeoutMs,
        BooleanSupplier ownerCurrent,
        boolean forceCollapseOverlay,
        AlphaHeadlessViewOpenHandler.LaunchExecutor launcher
    ) {
        if (policy == null || appKey == null || deepUri == null || deepUri.isBlank() || launcher == null) return null;
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, appKey);
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!launcher.isSignedAlphaInstalled(pkg)) continue;
            CompletableFuture<AlphaHeadlessViewOpenHandler.ActionOpenReceipt> future = new CompletableFuture<>();
            if (ownerCurrent != null && !ownerCurrent.getAsBoolean()) return null;
            if (launcher.launchAgentOpenWithReceipt(pkg, deepUri, UUID.randomUUID().toString(), payloadJson, future::complete)) {
                if (forceCollapseOverlay) {
                    launcher.collapseOverlayForBrowserPage();
                } else {
                    launcher.collapseOverlay();
                }
                try {
                    var receipt = future.get(timeoutMs, TimeUnit.MILLISECONDS);
                    return ownerCurrent == null || (launcher.isCurrent() && ownerCurrent.getAsBoolean())
                        ? receipt : new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "Stale");
                } catch (Exception timedOut) {
                    return new AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "Timeout");
                }
            }
        }
        return null;
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    static SystemVolumeResult applyAndroidSystemVolume(Context appContext, SystemVolumeOperation op) {
        if (appContext == null || op == null) return SystemVolumeResult.unavailable(op == null ? "media" : op.stream());
        AudioManager audio = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);
        if (audio == null) return SystemVolumeResult.unavailable(op.stream());
        int streamType = switch (op.stream()) {
            case "ring" -> AudioManager.STREAM_RING;
            case "alarm" -> AudioManager.STREAM_ALARM;
            default -> AudioManager.STREAM_MUSIC;
        };
        int max = audio.getStreamMaxVolume(streamType);
        if (max <= 0) return SystemVolumeResult.unavailable(op.stream());
        int before = audio.getStreamVolume(streamType);
        if (before < 0 || before > max) return SystemVolumeResult.unavailable(op.stream());
        SharedPreferences prefs = appContext.getSharedPreferences(SYSTEM_PREFS_NAME, Context.MODE_PRIVATE);
        String keptKey = "volume_before_mute_" + op.stream();
        boolean mute = op.percent() == null && "mute".equals(op.change());
        boolean rememberOnMute = mute && before > 0 && !audio.isStreamMute(streamType);
        int step = Math.max(1, max / 7);
        int target = before;
        if (op.percent() != null) {
            target = (int) ((op.percent() * (long) max + 50) / 100);
        } else if ("max".equals(op.change())) {
            target = max;
        } else if ("up".equals(op.change())) {
            target = before + Math.min(step, max - before);
        } else if ("down".equals(op.change())) {
            target = Math.max(0, before - step);
        } else if ("unmute".equals(op.change())) {
            if (before > 0 && !audio.isStreamMute(streamType)) {
                return SystemVolumeResult.observed(op.stream(), before, max, false);
            }
            int kept = prefs.getInt(keptKey, 0);
            target = kept > 0 ? Math.min(max, kept) : max - max / 2;
        }
        try {
            JSONObject options = new JSONObject().put("stream", "media".equals(op.stream()) ? "music" : op.stream());
            JSONObject result = mute
                ? SystemAudioControls.setStreamMuted(appContext, options.put("muted", true))
                : SystemAudioControls.setVolume(appContext, options.put("volume", target).put("showUi", true));
            int after = result.getInt("current");
            int observedMax = result.getInt("max");
            if (observedMax <= 0 || after < 0 || after > observedMax) return SystemVolumeResult.unavailable(op.stream());
            boolean muted = result.getBoolean("muted");
            if (result.optBoolean("policyAccessRequired")) {
                volumeNotice(appContext, "Allow Alpha in Android’s Do Not Disturb access settings, then ask again.");
            } else if (mute && !muted) {
                volumeNotice(appContext, "ring".equals(op.stream()) ? "Android didn’t put the phone on silent."
                    : "Android didn’t mute the " + op.stream() + " volume.");
            } else if (rememberOnMute && muted) {
                prefs.edit().putInt(keptKey, before).apply();
            }
            return SystemVolumeResult.observed(op.stream(), after, observedMax, muted);
        } catch (JSONException | IllegalArgumentException | IllegalStateException | SecurityException unavailable) {
            return SystemVolumeResult.unavailable(op.stream());
        }
    }

    private static void volumeNotice(Context context, String message) {
        context.getMainExecutor().execute(() -> Toast.makeText(context, message, Toast.LENGTH_LONG).show());
    }

    // spec/app/settings/preferences.md, "Text is 75, 100, 115, 130 or 150 percent, applied by the phone, one change or read at a time"
    static int nextTextSize(int current, SystemTextSizeOperation op) {
        if (op == null || (op.percent() == null) == (op.change() == null)) return 0;
        if (op.percent() != null) {
            if (op.percent() < 50 || op.percent() > 200) return 0;
            if (!AlphaDisplayRequest.supportedSize(current)) {
                return current == 85 && AlphaDisplayRequest.supportedSize(op.percent()) ? op.percent() : 0;
            }
            int nearest = TEXT_SIZE_STEPS[0];
            for (int candidate : TEXT_SIZE_STEPS) {
                if (Math.abs(op.percent() - candidate) < Math.abs(op.percent() - nearest)) nearest = candidate;
            }
            return nearest;
        }
        if (!AlphaDisplayRequest.supportedSize(current)) return 0;
        if ("larger".equals(op.change())) {
            for (int size : TEXT_SIZE_STEPS) if (size > current) return size;
        } else if ("smaller".equals(op.change())) {
            for (int i = TEXT_SIZE_STEPS.length - 1; i >= 0; i--) if (TEXT_SIZE_STEPS[i] < current) return TEXT_SIZE_STEPS[i];
        } else return 0;
        return current;
    }

    static synchronized SystemTextSizeResult applyAndroidSystemTextSize(
        Context context, SystemTextSizeOperation op, long epoch, BooleanSupplier current
    ) {
        return applyTextSize(op, AlphaDisplayRequest.owner(context, epoch, current),
            () -> AlphaDisplayRequest.storedTextSize(context),
            percent -> AlphaPreferencesProvider.writeForCore(context, AlphaIpcContract.KEY_TEXT_SCALE, Integer.toString(percent)));
    }

    static SystemTextSizeResult applyTextSize(SystemTextSizeOperation op, BooleanSupplier authorized,
            java.util.function.IntSupplier read, java.util.function.IntPredicate write) {
        if (!authorized.getAsBoolean()) return SystemTextSizeResult.unavailable();
        int before = read.getAsInt();
        int wanted = nextTextSize(before, op);
        if (wanted == 0 || !authorized.getAsBoolean()) return SystemTextSizeResult.unavailable();
        try {
            if (wanted != before && !write.test(wanted)) throw new AlphaDisplayRequest.Unconfirmed();
            int observed = read.getAsInt();
            if (observed != wanted || !authorized.getAsBoolean()) throw new AlphaDisplayRequest.Unconfirmed();
            return new SystemTextSizeResult(true, observed);
        } catch (RuntimeException failure) {
            throw new AlphaDisplayRequest.Unconfirmed();
        }
    }

    private static boolean isSignedAlphaAppInstalled(Context appContext, String appKey) {
        if (appContext == null || appKey == null || appKey.isBlank()) return false;
        AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, appKey);
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            if (AlphaIpcContract.hasCoreSignature(appContext, rule.applicationId())) {
                return true;
            }
        }
        return false;
    }

    private static String launchSignedAlphaUri(Context appContext, String appKey, String deepUri, String payloadJson) {
        if (appContext == null || appKey == null || deepUri == null || deepUri.isBlank()) return null;
        AlphaSuitePolicy policy = AlphaSuitePolicyLoader.load(appContext);
        List<AlphaSuitePolicy.AppRule> candidates = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, appKey);
        AlphaHeadlessViewOpenHandler.LaunchExecutor launcher =
            AlphaHeadlessViewOpenHandler.createAndroidExecutor(appContext);
        for (AlphaSuitePolicy.AppRule rule : candidates) {
            String pkg = rule.applicationId();
            if (!launcher.isSignedAlphaInstalled(pkg)) continue;
            if (launcher.launchAgentOpen(pkg, deepUri, null, payloadJson, null)) {
                launcher.collapseOverlay();
                return pkg;
            }
        }
        return null;
    }

    private static CallsReadResult readAndroidRecentCalls(
        Context appContext,
        boolean missedOnly,
        String window,
        Instant now,
        ZoneId zone
    ) {
        if (appContext.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return CallsReadResult.denied();
        }
        LocalDate today = now.atZone(zone).toLocalDate();
        Long startMs = null;
        Long endMs = null;
        if ("today".equals(window)) {
            startMs = today.atStartOfDay(zone).toInstant().toEpochMilli();
        } else if ("yesterday".equals(window)) {
            startMs = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
            endMs = today.atStartOfDay(zone).toInstant().toEpochMilli();
        } else if ("week".equals(window)) {
            startMs = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        String[] projection = new String[] {
            CallLog.Calls.TYPE,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.NUMBER,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION
        };
        List<RecentCallItem> rows = new ArrayList<>();
        boolean truncated = false;
        try (Cursor cursor = appContext.getContentResolver().query(
            CallLog.Calls.CONTENT_URI,
            projection,
            null,
            null,
            CallLog.Calls.DATE + " DESC"
        )) {
            if (cursor == null) return CallsReadResult.unavailable();
            int typeCol = cursor.getColumnIndex(CallLog.Calls.TYPE);
            int nameCol = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME);
            int numCol = cursor.getColumnIndex(CallLog.Calls.NUMBER);
            int dateCol = cursor.getColumnIndex(CallLog.Calls.DATE);
            int durCol = cursor.getColumnIndex(CallLog.Calls.DURATION);
            int scanned = 0;
            while (cursor.moveToNext()) {
                if (typeCol < 0 || dateCol < 0) break;
                long dateMs = Math.max(0L, cursor.getLong(dateCol));
                if (startMs != null && dateMs < startMs) break;
                if (++scanned > 1_000) {
                    truncated = true;
                    break;
                }
                if (endMs != null && dateMs >= endMs) continue;
                String direction = mapCallType(cursor.getInt(typeCol));
                if (missedOnly && !UNANSWERED_CALL_DIRECTIONS.contains(direction)) continue;
                if (rows.size() >= MAX_CALL_ROWS) {
                    truncated = true;
                    break;
                }
                String name = nameCol >= 0 ? sanitizeSafeText(cursor.getString(nameCol), 128) : null;
                if (name != null && name.isEmpty()) name = null;
                String number = numCol >= 0 ? normalizePhoneNumber(cursor.getString(numCol)) : null;
                int duration = durCol >= 0 ? Math.max(0, (int) Math.min(Integer.MAX_VALUE, cursor.getLong(durCol))) : 0;
                rows.add(new RecentCallItem(
                    direction,
                    name,
                    number,
                    dateMs,
                    formatLocalMinute(Instant.ofEpochMilli(dateMs), zone),
                    duration
                ));
            }
        } catch (SecurityException denied) {
            return CallsReadResult.denied();
        } catch (RuntimeException unavailable) {
            return CallsReadResult.unavailable();
        }
        return CallsReadResult.read(formatLocalMinute(now, zone), rows, truncated);
    }

    private static String mapCallType(int androidType) {
        return switch (androidType) {
            case CallLog.Calls.INCOMING_TYPE -> "incoming";
            case CallLog.Calls.OUTGOING_TYPE -> "outgoing";
            case CallLog.Calls.MISSED_TYPE -> "missed";
            case CallLog.Calls.REJECTED_TYPE -> "rejected";
            case CallLog.Calls.BLOCKED_TYPE -> "blocked";
            case CallLog.Calls.VOICEMAIL_TYPE -> "voicemail";
            default -> "other";
        };
    }

    static MessagesReadResult readAndroidRecentMessages(
        Context appContext,
        String window,
        boolean unreadOnly,
        String person,
        Instant now,
        ZoneId zone
    ) {
        if (appContext.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return MessagesReadResult.unavailable();
        }
        String filterDigits = null;
        String filterLabel = null;
        if (person != null && !person.isBlank()) {
            String directNum = normalizePhoneNumber(person);
            if (directNum != null) {
                filterDigits = digitsOnly(directNum);
                filterLabel = directNum;
            } else {
                ResolvedContact resolved = resolveAndroidContact(appContext, person, true);
                if (resolved == null || resolved.phoneNumber() == null || resolved.phoneNumber().isBlank()) {
                    if (resolved != null && resolved.ambiguous()) {
                        return MessagesReadResult.ambiguous();
                    }
                    return MessagesReadResult.notFound();
                }
                filterDigits = digitsOnly(resolved.phoneNumber());
                filterLabel = resolved.displayName();
            }
        }
        LocalDate today = now.atZone(zone).toLocalDate();
        Long sinceMs = null;
        if ("today".equals(window)) {
            sinceMs = today.atStartOfDay(zone).toInstant().toEpochMilli();
        } else if ("week".equals(window)) {
            sinceMs = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        String[] projection = new String[] {
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.READ,
            Telephony.Sms.TYPE
        };
        Map<String, List<RecentTextItem>> buckets = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        Map<String, Boolean> bucketMore = new LinkedHashMap<>();
        boolean moreConvs = false;
        try (Cursor cursor = appContext.getContentResolver().query(
            Telephony.Sms.CONTENT_URI,
            projection,
            null,
            null,
            Telephony.Sms.DATE + " DESC"
        )) {
            if (cursor == null) return MessagesReadResult.unavailable();
            int addrCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS);
            int bodyCol = cursor.getColumnIndex(Telephony.Sms.BODY);
            int dateCol = cursor.getColumnIndex(Telephony.Sms.DATE);
            int readCol = cursor.getColumnIndex(Telephony.Sms.READ);
            int typeCol = cursor.getColumnIndex(Telephony.Sms.TYPE);
            int scanned = 0;
            while (cursor.moveToNext()) {
                if (dateCol < 0) break;
                long dateMs = Math.max(0L, cursor.getLong(dateCol));
                if (sinceMs != null && dateMs < sinceMs) break;
                if (++scanned > 2_000) {
                    moreConvs = true;
                    break;
                }
                boolean unread = readCol >= 0 && cursor.getInt(readCol) == 0;
                if (unreadOnly && !unread) continue;
                String rawAddr = addrCol >= 0 ? cursor.getString(addrCol) : null;
                String addrDigits = digitsOnly(rawAddr);
                if (filterDigits != null && !phoneDigitsMatch(addrDigits, filterDigits)) continue;
                String bucketKey = addrDigits.isEmpty() ? (rawAddr == null ? "unknown" : rawAddr.trim()) : addrDigits;
                List<RecentTextItem> texts = buckets.get(bucketKey);
                if (texts == null) {
                    if (buckets.size() >= MAX_MESSAGE_CONVERSATIONS) {
                        moreConvs = true;
                        continue;
                    }
                    texts = new ArrayList<>();
                    buckets.put(bucketKey, texts);
                    String label = filterLabel != null ? filterLabel : sanitizeSafeText(senderName(appContext, rawAddr), 128);
                    labels.put(bucketKey, label == null || label.isEmpty() ? "Unknown" : label);
                    bucketMore.put(bucketKey, false);
                }
                if (texts.size() >= MAX_TEXTS_PER_CONVERSATION) {
                    bucketMore.put(bucketKey, true);
                    continue;
                }
                int msgType = typeCol >= 0 ? cursor.getInt(typeCol) : Telephony.Sms.MESSAGE_TYPE_INBOX;
                String direction = msgType == Telephony.Sms.MESSAGE_TYPE_INBOX ? "in" : "out";
                String body = bodyCol >= 0 ? sanitizeSafeBody(cursor.getString(bodyCol), 500) : "";
                texts.add(new RecentTextItem(direction, formatLocalMinute(Instant.ofEpochMilli(dateMs), zone), unread, body));
            }
        } catch (RuntimeException unavailable) {
            return MessagesReadResult.unavailable();
        }
        List<RecentConversationItem> convs = new ArrayList<>(buckets.size());
        for (Map.Entry<String, List<RecentTextItem>> entry : buckets.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            Collections.reverse(entry.getValue());
            convs.add(new RecentConversationItem(
                labels.getOrDefault(entry.getKey(), "Unknown"),
                entry.getValue(),
                Boolean.TRUE.equals(bucketMore.get(entry.getKey()))
            ));
        }
        String sinceLabel = sinceMs == null ? null : formatLocalMinute(Instant.ofEpochMilli(sinceMs), zone);
        return MessagesReadResult.read(formatLocalMinute(now, zone), sinceLabel, convs, moreConvs);
    }

    // spec/app/messages/index.md, "The agent reads only the recent texts the owner asked about, and changes nothing"
    private static String senderName(Context appContext, String address) {
        if (address == null || address.isBlank()) return "Unknown";
        if (normalizePhoneNumber(address) != null
            && appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            try (Cursor cursor = appContext.getContentResolver().query(
                Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(address)),
                new String[] { ContactsContract.PhoneLookup.DISPLAY_NAME }, null, null, null
            )) {
                if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null && !cursor.getString(0).isBlank()) {
                    return cursor.getString(0);
                }
            } catch (RuntimeException unavailable) {
                warnQuietly("Contact name lookup was unavailable");
            }
        }
        String readable = PhoneNumberUtils.formatNumber(address, Locale.getDefault().getCountry());
        return readable == null ? address : readable;
    }

    private static LatestSenderResult readAndroidLatestSmsSender(Context appContext, boolean includeAddress) {
        if (appContext.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            return LatestSenderResult.unavailable();
        }
        String[] projection = new String[] {
            Telephony.Sms.ADDRESS,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.DATE
        };
        try (Cursor cursor = appContext.getContentResolver().query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection,
            null,
            null,
            Telephony.Sms.DATE + " DESC"
        )) {
            if (cursor == null) return LatestSenderResult.unavailable();
            if (!cursor.moveToFirst()) return LatestSenderResult.empty();
            int addrCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS);
            int threadCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID);
            String rawAddr = addrCol >= 0 ? cursor.getString(addrCol) : null;
            if (includeAddress) {
                String normalized = normalizePhoneNumber(rawAddr);
                if (normalized == null) return LatestSenderResult.senderUnavailable();
                long threadNum = threadCol >= 0 ? cursor.getLong(threadCol) : 0L;
                String threadId = threadNum > 0 ? ("thread:" + threadNum) : null;
                return LatestSenderResult.foundAddress(normalized, threadId);
            }
            String ending = extractLastFourDigits(rawAddr);
            return ending == null ? LatestSenderResult.senderUnavailable() : LatestSenderResult.foundEnding(ending);
        } catch (RuntimeException unavailable) {
            return LatestSenderResult.unavailable();
        }
    }

    private record ContactIdMatch(int count, long contactId, String displayName) {}

    private static ContactIdMatch findUniqueAndroidContact(Context appContext, String rawQuery) {
        String queryFold = normalizeName(rawQuery);
        if (queryFold.isEmpty()) return new ContactIdMatch(0, -1L, "");
        String[] projection = new String[] {
            ContactsContract.Contacts._ID,
            ContactsContract.Contacts.DISPLAY_NAME
        };
        Map<Long, String> exact = new LinkedHashMap<>();
        Map<Long, String> partial = new LinkedHashMap<>();
        try (Cursor cursor = appContext.getContentResolver().query(
            ContactsContract.Contacts.CONTENT_URI,
            projection,
            null,
            null,
            null
        )) {
            if (cursor == null) return new ContactIdMatch(0, -1L, "");
            int idCol = cursor.getColumnIndex(ContactsContract.Contacts._ID);
            int nameCol = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME);
            while (cursor.moveToNext()) {
                if (idCol < 0 || nameCol < 0) break;
                long contactId = cursor.getLong(idCol);
                String name = cursor.getString(nameCol);
                if (name == null || name.isBlank()) continue;
                String nameFold = normalizeName(name);
                if (nameFold.equals(queryFold)) {
                    exact.put(contactId, name.trim());
                } else if (matchesNameQuery(nameFold, queryFold)) {
                    partial.put(contactId, name.trim());
                }
            }
        } catch (RuntimeException unavailable) {
            return new ContactIdMatch(0, -1L, "");
        }
        if (exact.size() == 1) {
            Map.Entry<Long, String> e = exact.entrySet().iterator().next();
            return new ContactIdMatch(1, e.getKey(), e.getValue());
        }
        if (exact.size() > 1) return new ContactIdMatch(exact.size(), -1L, "");
        if (partial.size() == 1) {
            Map.Entry<Long, String> e = partial.entrySet().iterator().next();
            return new ContactIdMatch(1, e.getKey(), e.getValue());
        }
        return new ContactIdMatch(partial.size(), -1L, "");
    }

    static ResolvedContact findAndroidContact(Context appContext, String query) {
        ContactIdMatch match = findUniqueAndroidContact(appContext, query);
        if (match.count() > 1) return new ResolvedContact("", "", true);
        SavedContact saved = match.count() == 0 ? null : readAndroidContact(appContext, match.contactId());
        return saved == null ? null : new ResolvedContact(saved.displayName(), null, false, saved);
    }

    private static SavedContact readAndroidContact(Context appContext, long contactId) {
        String[] byContact = { String.valueOf(contactId) };
        ContentResolver resolver = appContext.getContentResolver();
        try (Cursor contact = resolver.query(ContactsContract.Contacts.CONTENT_URI,
                new String[] { ContactsContract.Contacts.NAME_RAW_CONTACT_ID, ContactsContract.Contacts.DISPLAY_NAME },
                ContactsContract.Contacts._ID + "=?", byContact, null);
             Cursor rows = resolver.query(ContactsContract.Data.CONTENT_URI,
                new String[] { ContactsContract.Data._ID, ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1 },
                ContactsContract.Data.CONTACT_ID + "=?", byContact, ContactsContract.Data._ID)) {
            if (contact == null || rows == null || !contact.moveToFirst() || contact.isNull(0)) return null;
            List<ContactValue> phones = new ArrayList<>();
            List<ContactValue> emails = new ArrayList<>();
            while (rows.moveToNext()) {
                String value = rows.getString(2);
                if (value == null || value.isBlank()) continue;
                if (ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE.equals(rows.getString(1))) {
                    phones.add(new ContactValue(rows.getLong(0), value.trim()));
                } else if (ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE.equals(rows.getString(1))) {
                    emails.add(new ContactValue(rows.getLong(0), value.trim()));
                }
            }
            String name = contact.getString(1);
            return new SavedContact(contactId, contact.getLong(0), name == null ? "" : name.trim(), phones, emails);
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static void addValueChanges(
        List<ContentProviderOperation> ops, ContactValuesChange change, long rawContactId, String mimeType, int valueType
    ) {
        for (ContactValue row : change.removed()) {
            ops.add(ContentProviderOperation.newDelete(
                ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, row.rowId())).build());
        }
        for (String value : change.added()) {
            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                .withValue(ContactsContract.Data.MIMETYPE, mimeType)
                .withValue(ContactsContract.Data.DATA1, value)
                .withValue(ContactsContract.Data.DATA2, valueType)
                .build());
        }
    }

    static ContactWriteStatus updateAndroidContact(Context appContext, ContactUpdateOperation op, SavedContact contact) {
        if (appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
            || appContext.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED
            || !contact.equals(readAndroidContact(appContext, contact.contactId()))) {
            return ContactWriteStatus.UNAVAILABLE;
        }
        long rawContactId = contact.nameRawContactId();
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();
        if (renames(contact, op)) {
            ops.add(ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                .withSelection(
                    ContactsContract.Data.RAW_CONTACT_ID + "=? AND " + ContactsContract.Data.MIMETYPE + "=?",
                    new String[] { String.valueOf(rawContactId), ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE }
                ).build());
            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContactId)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, op.setDisplayName())
                .build());
        }
        addValueChanges(ops, ContactValuesChange.phones(contact, op), rawContactId,
            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE);
        addValueChanges(ops, ContactValuesChange.emails(contact, op), rawContactId,
            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE, ContactsContract.CommonDataKinds.Email.TYPE_OTHER);
        if (ops.isEmpty()) return ContactWriteStatus.UNCHANGED;
        try {
            appContext.getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
            return ContactWriteStatus.SAVED;
        } catch (Exception failed) {
            return ContactWriteStatus.FAILED;
        }
    }

    static ContactWriteStatus deleteAndroidContact(Context appContext, SavedContact contact) {
        if (appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED
            || appContext.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED
            || !contact.equals(readAndroidContact(appContext, contact.contactId()))) {
            return ContactWriteStatus.UNAVAILABLE;
        }
        try {
            int deleted = appContext.getContentResolver().delete(
                ContactsContract.RawContacts.CONTENT_URI,
                ContactsContract.RawContacts.CONTACT_ID + "=?",
                new String[] { String.valueOf(contact.contactId()) }
            );
            return deleted > 0 ? ContactWriteStatus.DELETED : ContactWriteStatus.NOT_FOUND;
        } catch (RuntimeException failed) {
            return ContactWriteStatus.FAILED;
        }
    }

    // spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
    enum CalendarAccess { AVAILABLE, NEEDS_PERMISSION, UNAVAILABLE }

    private static PhoneCalendar phoneCalendar(Context context, long epoch) {
        var owner = AlphaAgentService.servingSession(context);
        var calendar = AlphaSuitePolicyLoader.load(context).ruleForId("native_calendar");
        return new PhoneCalendar(context.getContentResolver(), () -> {
            if (owner == null || owner.epoch() != epoch || !owner.equals(AlphaAgentService.servingSession(context))
                || !AlphaIpcContract.isInteractiveAndUnlocked(context) || calendar == null
                || !AlphaIpcContract.hasCoreSignature(context, calendar.applicationId())) return CalendarAccess.UNAVAILABLE;
            if (context.getPackageManager().checkPermission(Manifest.permission.READ_CALENDAR, calendar.applicationId())
                != PackageManager.PERMISSION_GRANTED) return CalendarAccess.NEEDS_PERMISSION;
            return context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
                ? CalendarAccess.AVAILABLE : CalendarAccess.UNAVAILABLE;
        }, (method, path, body, headers) -> AlphaAgentService.requestChecked(
            AgentService.channel(), epoch, CallerKind.RENDERER, method, path, body, headers));
    }

    record PhoneCalendar(ContentResolver resolver, Supplier<CalendarAccess> access, Rpc feed) {
        private static final int MAX_INSTANCES = 2_000;
        private record Read(List<Entry> entries, boolean complete) {}
        private record Entry(String title, long from, long to, long start, long end, boolean allDay) {}

        CalendarDayReadResult day(String date, int days, ZoneId zone) {
            var first = parseLocalDateOrNull(date);
            if (first == null || days < 1 || days > 31) return null;
            var permission = access.get();
            if (permission == CalendarAccess.NEEDS_PERMISSION) {
                return new CalendarDayReadResult("permission-required", zone.getId(), false, List.of());
            }
            if (permission != CalendarAccess.AVAILABLE) return null;
            var rows = read(first, days, zone, false);
            if (rows == null || Thread.currentThread().isInterrupted() || access.get() != CalendarAccess.AVAILABLE) return null;
            var events = new ArrayList<CalendarDayEvent>();
            for (var row : rows.entries()) {
                if (events.size() == MAX_DAY_EVENTS) break;
                events.add(new CalendarDayEvent(row.title(), formatIsoMillisUtc(row.from()), formatIsoMillisUtc(row.to()), row.allDay()));
            }
            return new CalendarDayReadResult("read", zone.getId(), rows.complete() && rows.entries().size() <= MAX_DAY_EVENTS, events);
        }

        CalendarNextReadResult next(Instant now, ZoneId zone) {
            if (access.get() != CalendarAccess.AVAILABLE) return CalendarNextReadResult.unavailable();
            var rows = read(now.atZone(zone).toLocalDate(), 30, zone, true);
            if (rows == null || access.get() != CalendarAccess.AVAILABLE) return CalendarNextReadResult.unavailable();
            long start = now.toEpochMilli();
            CalendarNextEvent winner = null;
            for (var row : rows.entries()) {
                if (!row.allDay() && row.from() < start) continue;
                winner = new CalendarNextEvent(row.title(), formatIsoMillisUtc(row.start()), formatIsoMillisUtc(row.end()),
                    row.allDay(), row.from() < start ? "ongoing" : "upcoming", zone.getId());
                break;
            }
            return new CalendarNextReadResult(true, formatIsoMillisUtc(start),
                formatIsoMillisUtc(computeCalendarNextWindowEnd(now, zone).toEpochMilli()), zone.getId(), winner);
        }

        private Read read(LocalDate first, int days, ZoneId zone, boolean nextOnly) {
            boolean complete = true;
            LocalDate until = first.plusDays(days);
            long start = first.atStartOfDay(zone).toInstant().toEpochMilli();
            long end = until.atStartOfDay(zone).toInstant().toEpochMilli();
            Uri.Builder uri = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(uri, Math.min(start, first.toEpochDay() * DAY_MS));
            ContentUris.appendId(uri, Math.max(end, until.toEpochDay() * DAY_MS));
            String[] columns = {
                CalendarContract.Instances.VISIBLE, CalendarContract.Instances.CALENDAR_ACCESS_LEVEL,
                CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.TITLE
            };
            var rows = new ArrayList<Entry>();
            try (Cursor cursor = resolver.query(uri.build(), columns, CalendarContract.Instances.VISIBLE + "=1",
                null, CalendarContract.Instances.BEGIN + " ASC")) {
                if (cursor == null) return null;
                int visible = cursor.getColumnIndexOrThrow(columns[0]);
                int permission = cursor.getColumnIndexOrThrow(columns[1]);
                int begin = cursor.getColumnIndexOrThrow(columns[2]);
                int finish = cursor.getColumnIndexOrThrow(columns[3]);
                int fullDay = cursor.getColumnIndexOrThrow(columns[4]);
                int title = cursor.getColumnIndexOrThrow(columns[5]);
                int scanned = 0;
                while (cursor.moveToNext()) {
                    if (++scanned > MAX_INSTANCES) {
                        if (nextOnly) return null;
                        complete = false;
                        break;
                    }
                    if (cursor.isNull(visible) || cursor.isNull(permission)) return null;
                    int level = cursor.getInt(permission);
                    if (cursor.getInt(visible) != 1 || level < CalendarContract.Calendars.CAL_ACCESS_FREEBUSY) continue;
                    if (cursor.isNull(begin) || cursor.isNull(finish) || cursor.isNull(fullDay)) return null;
                    long rawStart = cursor.getLong(begin), rawEnd = cursor.getLong(finish);
                    boolean allDay = cursor.getInt(fullDay) != 0;
                    if (rawEnd < rawStart || allDay && (rawEnd == rawStart || rawStart % DAY_MS != 0 || rawEnd % DAY_MS != 0)) return null;
                    long from = allDay ? localMidnight(rawStart, zone) : rawStart;
                    long to = allDay ? localMidnight(rawEnd, zone) : rawEnd;
                    if (from >= end || (from == to ? from < start : to <= start)) continue;
                    String name = level >= CalendarContract.Calendars.CAL_ACCESS_READ
                        ? sanitizeCalendarTitle(cursor.getString(title)) : "Busy";
                    rows.add(new Entry(name, from, to, rawStart, rawEnd, allDay));
                }
            } catch (RuntimeException unavailable) {
                return null;
            }
            if (!nextOnly) {
                if (access.get() != CalendarAccess.AVAILABLE) return null;
                if (!appendFeed(rows, start, end, zone)) complete = false;
            }
            rows.sort(Comparator.comparingLong(Entry::from).thenComparingLong(Entry::to).thenComparing(Entry::title));
            return new Read(rows, complete);
        }

        // spec/app/calendar/sharing.md, "The days the owner asked about are read from the calendars Calendar shows, with titles and times alone"
        private boolean appendFeed(List<Entry> rows, long start, long end, ZoneId zone) {
            String from = formatIsoMillisUtc(start), until = formatIsoMillisUtc(end);
            String path = "/api/calendar/feed?timeMin=" + urlEncode(from) + "&timeMax=" + urlEncode(until)
                + "&timeZone=" + urlEncode(zone.getId());
            CompletableFuture<AgentChannel.Response> call = null;
            try {
                call = feed.request("GET", path, null, Map.of());
                var answer = call.get(RPC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (answer == null || answer.body() == null || (answer.status() != 200 && answer.status() != 409)) return false;
                var root = new JSONObject(new String(answer.body(), StandardCharsets.UTF_8));
                if (answer.status() == 409) return "CALENDAR_NO_ACCOUNT".equals(root.opt("code")) && !root.has("events");
                boolean complete = "complete".equals(root.opt("state"));
                if ((!complete && !"partial".equals(root.opt("state"))) || !root.isNull("error")
                    || !from.equals(root.opt("timeMin")) || !until.equals(root.opt("timeMax"))
                    || (root.has("calendarId") && !"all".equals(root.opt("calendarId")))) return false;
                var events = root.getJSONArray("events");
                var found = new ArrayList<Entry>();
                for (int i = 0; i < Math.min(events.length(), MAX_INSTANCES); i++) {
                    var event = events.getJSONObject(i);
                    if (!(event.opt("title") instanceof String title) || !(event.opt("isAllDay") instanceof Boolean allDay)
                        || !(event.opt("startAt") instanceof String first) || !(event.opt("endAt") instanceof String last)) return false;
                    long begin = feedTime(first, allDay, zone), finish = feedTime(last, allDay, zone);
                    if (finish < begin || (allDay && finish == begin)) return false;
                    if (begin >= end || (begin == finish ? begin < start : finish <= start)) continue;
                    found.add(new Entry(sanitizeCalendarTitle(title), begin, finish, begin, finish, allDay));
                }
                rows.addAll(found);
                return complete && events.length() <= MAX_INSTANCES && root.isNull("nextPageToken")
                    && (!root.has("truncated") || Boolean.FALSE.equals(root.opt("truncated")));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            } catch (Exception unavailable) {
                return false;
            } finally {
                if (call != null && !call.isDone()) call.cancel(false);
            }
        }

        private static long feedTime(String value, boolean allDay, ZoneId zone) {
            if (!allDay) return Instant.parse(value).toEpochMilli();
            var date = CIVIL_DATE_PATTERN.matcher(value).matches() ? LocalDate.parse(value)
                : java.time.OffsetDateTime.parse(value).toLocalDate();
            return date.atStartOfDay(zone).toInstant().toEpochMilli();
        }

        private static long localMidnight(long utcDate, ZoneId zone) {
            return LocalDate.ofEpochDay(utcDate / DAY_MS).atStartOfDay(zone).toInstant().toEpochMilli();
        }
    }

    /** The contact a name matches; with {@code onlyNumber}, one holding several numbers is ambiguous rather than its primary number. */
    private static ResolvedContact resolveAndroidContact(Context appContext, String rawQuery, boolean onlyNumber) {
        if (appContext == null || rawQuery == null || rawQuery.isBlank()) return null;
        if (appContext.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return null;
        }
        String queryFold = normalizeName(rawQuery);
        if (queryFold.isEmpty()) return null;
        String[] projection = new String[] {
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.IS_PRIMARY
        };
        Map<Long, ContactCandidate> exact = new LinkedHashMap<>();
        Map<Long, ContactCandidate> partial = new LinkedHashMap<>();
        try (Cursor cursor = appContext.getContentResolver().query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            projection,
            null,
            null,
            null
        )) {
            if (cursor == null) return null;
            int idCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID);
            int nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
            int numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
            int superCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY);
            int primCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.IS_PRIMARY);
            while (cursor.moveToNext()) {
                if (idCol < 0 || nameCol < 0 || numCol < 0) break;
                long contactId = cursor.getLong(idCol);
                String name = cursor.getString(nameCol);
                String number = cursor.getString(numCol);
                if (name == null || number == null || number.isBlank()) continue;
                String nameFold = normalizeName(name);
                if (nameFold.isEmpty()) continue;
                int rank = (superCol >= 0 && cursor.getInt(superCol) > 0) ? 2
                    : ((primCol >= 0 && cursor.getInt(primCol) > 0) ? 1 : 0);
                if (nameFold.equals(queryFold)) {
                    recordContactCandidate(exact, contactId, name.trim(), number.trim(), rank);
                } else if (matchesNameQuery(nameFold, queryFold)) {
                    recordContactCandidate(partial, contactId, name.trim(), number.trim(), rank);
                }
            }
        } catch (RuntimeException unavailable) {
            return null;
        }
        Map<Long, ContactCandidate> matches = exact.isEmpty() ? partial : exact;
        if (matches.isEmpty()) return null;
        ContactCandidate winner = matches.values().iterator().next();
        return matches.size() > 1 || (onlyNumber && winner.severalNumbers())
            ? new ResolvedContact("", "", true)
            : new ResolvedContact(winner.displayName(), winner.phoneNumber(), false);
    }

    private record ContactCandidate(String displayName, String phoneNumber, int rank, boolean severalNumbers) {}

    private static void recordContactCandidate(
        Map<Long, ContactCandidate> map,
        long contactId,
        String displayName,
        String phoneNumber,
        int rank
    ) {
        ContactCandidate existing = map.get(contactId);
        boolean severalNumbers = existing != null && (existing.severalNumbers()
            || !phoneDigitsMatch(digitsOnly(existing.phoneNumber()), digitsOnly(phoneNumber)));
        String number = existing == null || rank > existing.rank() ? phoneNumber : existing.phoneNumber();
        map.put(contactId, new ContactCandidate(displayName, number, existing == null ? rank : Math.max(rank, existing.rank()), severalNumbers));
    }

    private static String normalizeName(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim();
    }

    private static boolean matchesNameQuery(String nameFold, String queryFold) {
        if (nameFold.startsWith(queryFold + " ") || nameFold.endsWith(" " + queryFold)) {
            return true;
        }
        String[] tokens = nameFold.split(" ");
        for (String token : tokens) {
            if (token.equals(queryFold)) return true;
        }
        return false;
    }

    private static String digitsOnly(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
        }
        return sb.toString();
    }

    private static boolean phoneDigitsMatch(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return false;
        if (a.equals(b)) return true;
        String withoutTrunkA = a.replaceFirst("^0+", "");
        String withoutTrunkB = b.replaceFirst("^0+", "");
        if (withoutTrunkA.length() >= 7 && withoutTrunkB.length() >= 7) {
            return a.endsWith(withoutTrunkB) || b.endsWith(withoutTrunkA);
        }
        return false;
    }

    public void close() {
        waitingForFiles.set(null);
        executor.shutdownNow();
    }

    private static void warnQuietly(String message) {
        try {
            Log.w(TAG, message);
        } catch (RuntimeException ignored) {
        }
    }
}
