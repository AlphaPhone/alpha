package ai.alphacompute.ipc;

import android.content.ComponentName;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Owned suite screen offers and the Notes list observation shared by the Activity and elected Assistant. */
public final class SuiteScreenObservation {
    private static final Pattern CHECKLIST_ROW_FIELD = Pattern.compile("Item(?: \\((?:[2-9]|[1-9][0-9]{1,8})\\))?");
    private static final Pattern CHECKLIST_ROW_TICK = Pattern.compile("(?:Check|Uncheck) item [1-9][0-9]{0,8}");
    private static final String SEARCHABLE_PDF = "files-scan-searchable-review";
    private static final String SCAN_CORRECTION = "files-scan-correction";
    private static final String SCANNED_LINKS = "files-scan-links";
    private static final String FILES_AUDIO_PREVIEW = "files-preview-audio";
    private static final String FILES_VIDEO_PREVIEW = "files-preview-video";
    private static final String FILES_DESTINATION_FOLDER_DRAFT = "files-destination-folder-draft";
    private static final Pattern CORRECT_SCANNER_PAGE = Pattern.compile("Correct page (?:[1-9]|1[0-9]|20)");
    private static final Pattern READ_SCANNER_PAGE = Pattern.compile("Read text on page (?:[1-9]|1[0-9]|20)");
    private static final Pattern REVIEW_SCANNER_LINKS = Pattern.compile("Review links on page (?:[1-9]|1[0-9]|20)");
    private static final String SCAN_MOVE_PREFIX = "Move page ";
    private static final Pattern SCAN_MOVE_LABEL = Pattern.compile(SCAN_MOVE_PREFIX
        + "(?:(?:[2-9]|1[0-9]|20) earlier|(?:[1-9]|1[0-9]) later)");
    private static final Pattern ROTATE_SCANNER_PAGE = Pattern.compile("Rotate (?:0|90|180|270)°");
    private static final String PHOTO_SCAN_TEXT = "photos-scan-text";
    private static final String PHOTO_SCAN_RETURN = "photos-scan-return";
    private static final String PHOTO_SEARCHABLE_PDF = "photos-scan-searchable-review";
    private static final Set<String> PHOTO_BUILT_IN_ALBUMS = Set.of("Open Favorites album", "Open Videos album",
        "Open Camera album", "Open Screenshots album");
    private static final String PHOTO_ALBUM_GRID = "photos-album-grid";
    private static final String NOTE_POSITION = "Open note in position";
    private static final Pattern NOTE_POSITION_LABEL = Pattern.compile(NOTE_POSITION + " [1-9][0-9]{0,8}");
    private static final String PHOTO_MEDIA_POSITION = "Open media in position";
    private static final Pattern PHOTO_MEDIA_POSITION_LABEL = Pattern.compile(PHOTO_MEDIA_POSITION + " [1-9][0-9]{0,8}");
    public static final String WORKFLOWS_AUTOMATION_DRAFT = "workflows-automation-draft";
    private static final Map<String, Integer> AUTOMATION_TEXT_LIMITS = Map.of("Name", 80, "Instructions", 2_000);
    private static final String WORKFLOWS_CLOCK = "workflows-clock-alarms";
    private static final Set<String> WORKFLOWS_CLOCK_KINDS = Set.of("Set alarm", "Show alarms", "Snooze", "Dismiss");
    private static final Set<String> WORKFLOWS_REPEAT_DAYS = Set.of("Repeat on Mon", "Repeat on Tue",
        "Repeat on Wed", "Repeat on Thu", "Repeat on Fri", "Repeat on Sat", "Repeat on Sun");
    private static final Pattern CLOCK_DRAFT_TIME = Pattern.compile("(?:[01][0-9]|2[0-3]):[0-5][0-9]");
    private static final Pattern CLOCK_DRAFT_MINUTES = Pattern.compile("(?:[1-9]|[1-5][0-9]|60)");
    private static final Set<String> CLOCK_ALARM_TIME_STEPS = Set.of("Increase hour", "Decrease hour", "Increase minute",
        "Decrease minute", "Toggle AM or PM");
    private static final int MAX_CLOCK_TIMERS = 16;
    private static final Set<String> CLOCK_TIMER_PRESETS = Set.of("1m", "3m", "5m", "10m", "15m", "30m");
    private static final int MAX_CLOCK_ALARMS = 64;
    private static final Pattern CLOCK_ROW_LABEL = Pattern.compile("(Pause timer|Resume timer|Edit alarm) in row ([1-9][0-9]?)");
    private static final String CLOCK_OPTIONS_LABEL = "Clock options";
    private static final String CLOCK_SELECTION_TITLE = "Clock selection";
    private static final String CLOCK_CITY_RESULT_PREFIX = "Add city in result position";
    private static final Pattern CLOCK_CITY_RESULT_LABEL = Pattern.compile(CLOCK_CITY_RESULT_PREFIX + " [1-9][0-9]{0,2}");
    private static final String CLOCK_CITY_OPTIONS = "clock-city-options";
    private static final String CLOCK_CITY_OPTIONS_PREFIX = "City options in position";
    private static final Pattern CLOCK_CITY_OPTIONS_LABEL = Pattern.compile(CLOCK_CITY_OPTIONS_PREFIX + " (?:[1-9]|1[0-9]|2[0-4])");
    private static final Set<String> CLOCK_CITY_MOVES = Set.of("Move up", "Move down");
    private static final String REMOVE_CLOCK_CITY = "Remove";
    private static final String REMOVE_CLOCK_CITY_TITLE = "Remove World Clock city";
    private static final String CLOCK_ALARM_EDIT = "clock-alarm-edit";
    private static final Map<String, ClockAlarmPicker> CLOCK_ALARM_PICKERS = Map.of(
        "clock-alarm-sound", new ClockAlarmPicker("Alarm sound", Set.of("Radar", "Chime", "Pulse", "Gentle", "Classic")),
        "clock-alarm-snooze", new ClockAlarmPicker("Snooze duration", Set.of("1m", "5m", "9m", "10m", "15m", "20m", "30m", "45m", "60m")));
    private static final Map<String, ClockAlarmReview> CLOCK_ALARM_REVIEWS = Map.of(
        "Cancel", new ClockAlarmReview("destructive", "Discard alarm changes?",
            "Close this editor and discard its unsaved changes. The saved alarm stays unchanged."),
        "Save", new ClockAlarmReview("outward", "Save alarm changes?",
            "Save this alarm's edited time. It will stay off."));
    private static final String FILES_FOLDER_POSITION = "Open folder in position";
    private static final String FILES_VOLUME_POSITION = "Open volume in position";
    private static final String FILES_PDF_POSITION = "Open PDF in position";
    private static final String FILES_IMAGE_POSITION = "Open image in position";
    private static final String FILES_TEXT_POSITION = "Open text in position";
    private static final String FILES_AUDIO_POSITION = "Open audio in position";
    private static final String FILES_VIDEO_POSITION = "Open video in position";
    private static final String FILES_ANCESTOR_POSITION = "Go to folder in path position";
    private static final List<String> FILES_LIBRARY_POSITION_PREFIXES = List.of(
        FILES_VOLUME_POSITION, FILES_FOLDER_POSITION, FILES_PDF_POSITION, FILES_IMAGE_POSITION, FILES_AUDIO_POSITION,
        FILES_VIDEO_POSITION, FILES_TEXT_POSITION, FILES_ANCESTOR_POSITION);
    private static final Pattern FILES_LIBRARY_POSITION_LABEL = Pattern.compile(
        "(?:" + String.join("|", FILES_LIBRARY_POSITION_PREFIXES) + ") [1-9][0-9]{0,8}");
    private static final String WORKFLOWS_RUN_HISTORY = "workflows-run-history";
    private static final String WORKFLOWS_ACTIONS = "workflows-actions";
    private static final String WORKFLOWS_RENAME = "workflows-rename-draft";
    public static final String WORKFLOWS_RENAME_EDITED = "workflows-rename-edited";
    private static final String WORKFLOWS_ROUTINE_POSITION = "Open routine in position";
    private static final Pattern WORKFLOWS_ROUTINE_LABEL = Pattern.compile(WORKFLOWS_ROUTINE_POSITION + " [1-9][0-9]{0,8}");
    private static final String WORKFLOWS_RUN_POSITION = "Open finished run in position";
    private static final Pattern WORKFLOWS_RUN_POSITION_LABEL = Pattern.compile(WORKFLOWS_RUN_POSITION + " [1-9][0-9]{0,8}");
    private static final String CALENDAR_EVENT_POSITION = "Open event in position";
    private static final Pattern CALENDAR_EVENT_POSITION_LABEL = Pattern.compile(CALENDAR_EVENT_POSITION + " [1-9][0-9]{0,8}");
    private static final String CALENDAR_INVITATION_POSITION = "Open invitation in position";
    private static final Pattern CALENDAR_INVITATION_POSITION_LABEL = Pattern.compile(CALENDAR_INVITATION_POSITION + " ([1-9][0-9]{0,8})");
    private static final String RESUME_EVENT_DRAFT = "Resume event draft";
    private static final Pattern CLIP_SECONDS = Pattern.compile("[0-9]+(?:\\.[0-9])?");
    private static final String VIDEO_POSITION = "Video position";
    private static final String MUTE_AUDIO = "Mute audio";
    private static final String UNMUTE_AUDIO = "Unmute audio";
    private static final String MUTE_VIDEO = "Mute video";
    private static final String UNMUTE_VIDEO = "Unmute video";
    private static final Pattern SCAN_LINE_LABEL = Pattern.compile("Page (?:[1-9]|1[0-9]|20) line (?:[1-9][0-9]{0,2}|1[0-9]{3}|2000)");
    public static final String ACTION = "ai.alphacompute.suite-notes.observe.v1";
    public static final String APP_ACTION = "ai.alphacompute.suite-web.screen.v1";
    public static final String LABELS = "labels";
    public static final String OFFER = "offer";
    public static final String REVIEW_OFFER = "reviewOffer";
    public static final String PREPARE = "prepare";
    public static final String COMMIT = "commit";
    public static final String REVIEW_NONCE = "reviewNonce";
    public static final String REVIEW_TITLE = "reviewTitle";
    public static final String REVIEW_DETAIL = "reviewDetail";
    public static final String ID = "id";
    public static final String VALUE = "value";
    public static final String REVIEWED = "reviewed";
    public static final String STATUS = "status";
    public static final int MAX_OFFER_BYTES = 8_192;
    public static final long ACTION_TURN_LIMIT_MS = 180_000L;
    public static final long FOCUSED_ACTION_LIMIT_MS = 4_000L;
    public static final long MEDIA_START_READBACK_LIMIT_MS = 10_000L;
    public static final String VIEW = "notes";
    public static final String PROTOCOL = "ai.alphacompute.screen.v1";
    private static final String WALLET_SECTIONS = "wallet-sections";
    private static final String WALLET_ADD_PASS = "wallet-add-pass";
    private static final String WALLET_PASS_DETAIL = "wallet-pass-detail";
    private static final String WALLET_RECEIVE = "wallet-receive";
    private static final String WALLET_TRANSFER_DRAFT = "wallet-transfer-draft";
    private static final Map<String, Integer> WALLET_PASS_TEXT_LIMITS = Map.of("Pass title", 120, "Issuer", 100, "Subtitle", 140);
    private static final Set<String> WALLET_MANUAL_PASS_KINDS = Set.of("Boarding pass", "Event ticket", "Loyalty card", "Membership", "Transit pass");
    private static final List<String> WALLET_TABS = List.of("Crypto", "Passes & Cards");
    private static final Set<String> ROLES = Set.of("button", "field", "toggle", "tab", "link", "option");
    private static final Set<String> CONSEQUENCES = Set.of("outward", "destructive");
    private static final Set<String> BROWSER_FIND_STEPS = Set.of("Previous match", "Next match");
    private static final String BROWSER_TAB_POSITION = "Open tab in position";
    private static final Pattern BROWSER_TAB_POSITION_LABEL = Pattern.compile(BROWSER_TAB_POSITION + " [1-8]");
    private static final int MAX_BROWSER_OTHER_TABS = 7;
    private static final Set<String> CALENDAR_EVENT_ALERTS = Set.of("None", "At start", "10 min", "1 hour");
    private static final String CALENDAR_NEW_REMINDER = "calendar-new-reminder";
    private static final String CALENDAR_REMINDER_DRAFT_TITLE = "Calendar reminder draft";
    private static final Set<String> CALENDAR_REMINDER_FIELDS = Set.of("Title", "Calendar date", "Reminder time", "Notes");
    private static final String REMINDERS_SORT_FILTER = "reminders-sort-filter";
    private static final String REMINDERS_SEARCH = "reminders-search";
    private static final String SEARCH_REMINDERS = "Search reminders";
    private static final String SEARCH_NOTES = "Search notes";
    private static final String SEARCH_WORKFLOWS = "Search workflows";
    private static final Set<String> LIST_SEARCH_CLEARS = Set.of("Clear search", "Clear search (2)");
    private static final String REMINDER_POSITION = "Open reminder in position";
    private static final int REMINDER_SYNC_LIMIT = 200;
    private static final String REMINDER_LIST_POSITION = "Open list in position";
    private static final String REMINDERS_TASK_LIST = "reminders-task-list";
    private static final Set<String> REMINDER_PRESETS = Set.of("Today", "Tomorrow", "Next week",
        "Morning (9 AM)", "Afternoon (1 PM)", "Evening (6 PM)");
    private static final String SELECT_REMINDER_LIST = "Select list in position";
    private static final Pattern REMINDER_CHOICE = Pattern.compile(SELECT_REMINDER_LIST + " (?:[1-9]|[12][0-9]|3[0-2])");
    private static final Pattern REMINDER_LIST_LABEL = Pattern.compile(REMINDER_LIST_POSITION + " (?:[1-9]|[12][0-9]|3[0-2])");
    private static final Pattern REMINDER_POSITION_LABEL = Pattern.compile(REMINDER_POSITION + " [1-9][0-9]{0,8}");
    private static final Set<String> MAPS_ROUTE_CHOICES = Set.of("Recommended", "Alternative 1", "Alternative 2");
    private static final Set<String> MAPS_SEARCH_RESIZES = Set.of("Raise the search", "Lower the search", "Show half the search");
    private static final Set<String> MAPS_CATEGORIES = Set.of("Coffee", "Food", "Gas", "Pharmacy", "Groceries", "Gym");
    private static final String MAPS_RESULT_PREFIX = "Open result in position";
    private static final Pattern MAPS_RESULT = Pattern.compile(MAPS_RESULT_PREFIX + " ([1-9]|10)");
    private static final Set<String> CONTACTS_LIST_READS = Set.of("Retry", "More contacts");
    private static final String CONTACT_POSITION_PREFIX = "Open contact in position";
    private static final Pattern CONTACT_POSITION_LABEL = Pattern.compile(CONTACT_POSITION_PREFIX + " [1-9][0-9]{0,8}");
    private static final Set<String> SLACK_LIST_FILTERS = Set.of("All", "Unread", "Mentions", "Channels", "DMs");
    private static final String SLACK_NEW_DM = "slack-new-dm";
    private static final String SLACK_PERSON = "Find a person";
    private static final Map<String, String> SLACK_NEW_DM_ROLES = Map.of(SLACK_PERSON, "field", "Close new message", "button");
    private static final Set<String> TELEGRAM_LIST_FILTERS = Set.of("All", "Unread", "Personal", "Groups", "Channels");
    private static final Set<String> BROWSER_LIBRARY_TABS = Set.of("Bookmarks", "History");
    private static final Set<String> PHOTO_SECTION_TABS = Set.of("Library", "Albums");
    private static final Map<String, Set<String>> PUBLIC_TAB_SELECTIONS = Map.of(
        "browser-library", BROWSER_LIBRARY_TABS,
        "clock-world", Set.of("World"),
        "clock-alarms", Set.of("Alarms"),
        "clock-timers", Set.of("Timers"),
        "clock-stopwatch", Set.of("Stopwatch"),
        "phone-tabs", Set.of("Recents", "Keypad"),
        "phone-keypad", Set.of("Keypad"),
        "photos-sections", PHOTO_SECTION_TABS,
        "slack-sections", SLACK_LIST_FILTERS,
        "telegram-chat-filters", TELEGRAM_LIST_FILTERS);
    private static final Map<String, ListRecovery> LIST_RECOVERIES = Map.of(
        "slack-list-unreachable", new ListRecovery("slack", APP_ACTION, "Try again", "Slack unreachable"),
        "telegram-list-unreachable", new ListRecovery("telegram", APP_ACTION, "Try again", "Telegram unreachable"),
        "notes-list-unavailable", new ListRecovery(VIEW, ACTION, "Reconnect", "Notes unavailable"));
    private static final Pattern WORKFLOW_STEP_ORDINAL = Pattern.compile("Step (?:[1-9]|[12][0-9]|3[0-2])");
    private static final Set<String> WORKFLOW_STEP_OPERATIONS = Set.of("Supplied text", "Selected notes", "Reminders", "Calendar",
        "Check for text", "Compose text", "Draft with Alpha", "Save a note", "Notify me", "Read aloud");
    private static final Set<String> WORKFLOW_STEP_PRESSES = Set.of("Supplied text", "Compose text");
    private static final Set<String> WITHHELD = Set.of("wallet", "passwords", "approvals");
    private static final Set<String> STILL_FILTERS = Set.of("Original", "Vivid", "Warm", "Cool", "Mono", "Fade", "Noir");
    private static final Set<String> CROP_ASPECTS = Set.of("Free crop", "Square crop", "4:3 crop", "16:9 crop");
    private static final String CARRIER_SETUP = "Carrier & SIM setup";
    private static final Map<String, String> SETTINGS_GENERAL_CHILD_TITLES = Map.of(
        "settings-sound", "Sound", "settings-battery", "Battery", "settings-notifications", "Notifications",
        "settings-network", "Network", "settings-phone", "Phone", "settings-carrier", CARRIER_SETUP);
    private static final Map<String, String> SETTINGS_PRIVACY_CHILD_TITLES = Map.of(
        "settings-privacy-calendar", "Calendar", "settings-privacy-inbox", "Inbox",
        "settings-privacy-notifications", "Notifications");
    private static final Map<String, String> CONTACTS_TITLES = Map.of(
        "contacts-list", "Contacts", "contacts-access", "Contacts access", "contacts-detail", "Contact details",
        "contacts-new", "New contact", "contacts-edit", "Edit contact");

    public record Control(String id, String role, String label, String consequence, boolean disabled, String value) {
        Control(String id, String role, String label, String consequence, boolean disabled) {
            this(id, role, label, consequence, disabled, null);
        }
    }
    public record Offer(long revision, String layer, List<Control> controls, String publicTitle) {}
    public record PreparedReview(String nonce, String title, String detail) {}
    public record Profile(AlphaSuitePolicy.AppRule app, String carrier, boolean cameraCapture) {
        public Profile(AlphaSuitePolicy.AppRule app, String carrier) {
            this(app, carrier, false);
        }
    }

    private SuiteScreenObservation() {}

    public static Profile profileFor(ComponentName component) {
        return component == null ? null : profileFor(component.getPackageName(), component.getClassName());
    }

    static Profile profileFor(String packageName, String className) {
        var policy = AlphaSuitePolicy.defaults();
        boolean capture = AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(packageName)
            && AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_ACTIVITY.equals(className);
        var app = policy.ruleForSuiteActivity(packageName, capture ? AlphaSuitePolicy.SUITE_ACTIVITY : className);
        if (app == null) return null;
        return new Profile(app, VIEW.equals(app.id()) ? ACTION : APP_ACTION, capture);
    }

    public static List<String> labels(String value) {
        if (value == null || value.length() > 64) return null;
        try {
            JSONArray json = new JSONArray(value);
            if (json.length() < 1 || json.length() > 3 || !"Notes".equals(json.opt(0))) return null;
            List<String> labels = new ArrayList<>();
            labels.add("Notes");
            for (int index = 1; index < json.length(); index++) {
                if (!(json.opt(index) instanceof String label) || !("New note".equals(label) || "Notes options".equals(label))
                    || labels.contains(label)) return null;
                labels.add(label);
            }
            return List.copyOf(labels);
        } catch (JSONException invalid) {
            return null;
        }
    }

    private static String playbackLayer(String label) {
        if (label == null) return null;
        return switch (label) {
            case "Play video", "Pause video" -> "photos-clip-viewer";
            case "Preview trim", "Pause preview" -> "photos-clip-editor";
            default -> null;
        };
    }

    private static boolean videoPositionField(Profile profile, String layer, String role, String label) {
        return profile != null && !profile.cameraCapture() && "photos".equals(profile.app().id())
            && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId()) && APP_ACTION.equals(profile.carrier())
            && "photos-clip-viewer".equals(layer) && "field".equals(role) && VIDEO_POSITION.equals(label);
    }

    private static String clipEditRole(String label) {
        if (label == null) return null;
        return switch (label) {
            case "Crop video" -> "toggle";
            case "Rotate video" -> "button";
            case "Start seconds", "End seconds" -> "field";
            default -> null;
        };
    }

    public static boolean startsMediaPlayback(Profile profile, String layer, String role, String label) {
        if (filesMediaLayer(layer)) return filesPreviewPlayback(profile, layer, role, label)
            && ("Play audio".equals(label) || "Play video".equals(label));
        if (profile != null && (profile.cameraCapture() || cameraCaptureLayer(layer))) {
            return cameraCaptureVideo(profile, layer) && "button".equals(role) && "Play video".equals(label);
        }
        return profile != null && "photos".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "button".equals(role) && ("Play video".equals(label) || "Preview trim".equals(label))
            && playbackLayer(label).equals(layer);
    }

    private static boolean filesMediaLayer(String layer) {
        return FILES_AUDIO_PREVIEW.equals(layer) || FILES_VIDEO_PREVIEW.equals(layer);
    }

    private static boolean signedFilesApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && "files".equals(profile.app().id())
            && "ai.alphacompute.files".equals(profile.app().applicationId()) && APP_ACTION.equals(profile.carrier());
    }

    private static boolean filesPreviewPlayback(Profile profile, String layer, String role, String label) {
        if (!signedFilesApp(profile) || !"button".equals(role)) return false;
        if (FILES_AUDIO_PREVIEW.equals(layer)) return "Play audio".equals(label) || "Pause audio".equals(label);
        return FILES_VIDEO_PREVIEW.equals(layer) && ("Play video".equals(label) || "Pause video".equals(label));
    }

    private static boolean filesPreviewSound(String layer, String role, String label) {
        if (!"toggle".equals(role)) return false;
        if (FILES_AUDIO_PREVIEW.equals(layer)) return MUTE_AUDIO.equals(label) || UNMUTE_AUDIO.equals(label);
        return FILES_VIDEO_PREVIEW.equals(layer) && (MUTE_VIDEO.equals(label) || UNMUTE_VIDEO.equals(label));
    }

    private static boolean filesPlaybackLabel(String label) {
        return "Play audio".equalsIgnoreCase(label) || "Pause audio".equalsIgnoreCase(label)
            || "Play video".equalsIgnoreCase(label) || "Pause video".equalsIgnoreCase(label);
    }

    private static Offer filesMediaOffer(Profile profile, long revision, String layer, JSONArray controls) {
        if (!signedFilesApp(profile) || controls.length() > 4) return null;
        List<Control> allowed = new ArrayList<>(controls.length());
        Set<String> labels = new HashSet<>();
        Set<String> ids = new HashSet<>();
        boolean playbackSeen = false;
        boolean soundSeen = false;
        for (int index = 0; index < controls.length(); index++) {
            JSONObject control = controls.optJSONObject(index);
            if (control == null || control.length() != 3 || !(control.opt("role") instanceof String role)
                || !(control.opt("label") instanceof String label) || !(control.opt(ID) instanceof String id)
                || !validHandle(id) || !ids.add(id) || !labels.add(label)) return null;
            if (filesPreviewPlayback(profile, layer, role, label)) {
                if (playbackSeen) return null;
                playbackSeen = true;
            } else if (filesPreviewSound(layer, role, label)) {
                if (soundSeen) return null;
                soundSeen = true;
            } else if (!"button".equals(role) || (!"Close".equals(label) && !"File actions".equals(label))) return null;
            allowed.add(new Control(id, role, label, null, false));
        }
        return new Offer(revision, layer, List.copyOf(allowed), FILES_AUDIO_PREVIEW.equals(layer) ? "Audio preview" : "Video preview");
    }

    private static boolean cameraCaptureLayer(String layer) {
        return AlphaCameraCaptureHandoff.PHOTO_LAYER.equals(layer) || AlphaCameraCaptureHandoff.VIDEO_LAYER.equals(layer);
    }

    private static boolean cameraCaptureVideo(Profile profile, String layer) {
        return profile.cameraCapture() && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId())
            && APP_ACTION.equals(profile.carrier()) && AlphaCameraCaptureHandoff.VIDEO_LAYER.equals(layer);
    }

    public static boolean returnsToCamera(Profile profile, String layer, String role, String label) {
        return profile != null && profile.cameraCapture()
            && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId())
            && APP_ACTION.equals(profile.carrier()) && cameraCaptureLayer(layer)
            && "button".equals(role) && "Back to Camera".equals(label);
    }

    private static boolean cameraCapturePlayback(String role, String label) {
        return "button".equals(role) && ("Play video".equals(label) || "Pause video".equals(label));
    }

    private static Offer cameraCaptureOffer(Profile profile, long revision, String layer, JSONArray controls) {
        if (!profile.cameraCapture() || !AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId())
            || !APP_ACTION.equals(profile.carrier())) return null;
        if (!cameraCaptureLayer(layer)) return null;
        boolean video = AlphaCameraCaptureHandoff.VIDEO_LAYER.equals(layer);
        if (controls.length() > (video ? 3 : 1)) return null;
        List<Control> allowed = new ArrayList<>(controls.length());
        boolean playback = false;
        boolean sound = false;
        boolean returns = false;
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < controls.length(); index++) {
            JSONObject control = controls.optJSONObject(index);
            if (control == null || control.length() != 3 || !(control.opt("role") instanceof String role)
                || !(control.opt("label") instanceof String label) || !(control.opt(ID) instanceof String id)
                || !validHandle(id) || !ids.add(id)) return null;
            if (returnsToCamera(profile, layer, role, label)) {
                if (returns) return null;
                returns = true;
            } else if (video && cameraCapturePlayback(role, label)) {
                if (playback) return null;
                playback = true;
            } else if (video && "toggle".equals(role) && (MUTE_VIDEO.equals(label) || UNMUTE_VIDEO.equals(label))) {
                if (sound) return null;
                sound = true;
            } else return null;
            allowed.add(new Control(id, role, label, null, false));
        }
        return new Offer(revision, layer, List.copyOf(allowed), video ? "Camera video" : "Camera photo");
    }

    public static boolean opensLocalMessageDraft(Profile profile, String layer, String role, String label) {
        return profile != null && "messages".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "messages-list".equals(layer) && "button".equals(role) && "New message".equals(label);
    }

    public static boolean savesNewMessageBody(Profile profile, String layer, String role, String label) {
        return "messages-new".equals(layer) && messageDraftField(profile, layer, role, label);
    }

    public static boolean loadsMoreMessageContacts(Profile profile, String layer, String role, String label) {
        return profile != null && "messages".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "messages-new".equals(layer) && "button".equals(role) && "More contacts".equals(label);
    }

    public static boolean loadsOlderConversations(Profile profile, String layer, String role, String label) {
        return profile != null && "messages".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "messages-list".equals(layer) && "button".equals(role) && "Older conversations".equals(label);
    }

    public static boolean clearsMessagesSearch(Profile profile, String layer, String role, String label) {
        return profile != null && "messages".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "messages-search".equals(layer) && "button".equals(role) && "Clear search".equals(label);
    }

    private static boolean signedMessagesApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier())
            && "messages".equals(profile.app().id()) && "ai.alphacompute.messages".equals(profile.app().applicationId());
    }

    private static boolean messageFilterChip(String role, String label) {
        return "toggle".equals(role) && ("All".equals(label) || "Unread".equals(label));
    }

    public static boolean filtersMessagesThreads(Profile profile, String layer, String role, String label) {
        return signedMessagesApp(profile) && ("messages-list".equals(layer) || "messages-search".equals(layer))
            && messageFilterChip(role, label);
    }

    public static boolean retriesMessagesThreads(Profile profile, String layer, String role, String label) {
        return profile != null && "messages".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && ("messages-list".equals(layer) || "messages-search".equals(layer)) && "button".equals(role) && "Retry".equals(label);
    }

    private static final String INBOX_EMAIL_POSITION = "Open email in position";
    private static final Pattern INBOX_EMAIL_LABEL = Pattern.compile(INBOX_EMAIL_POSITION + " [1-9][0-9]{0,8}");

    private static boolean signedInboxApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier())
            && "inbox".equals(profile.app().id()) && "ai.alphacompute.inbox".equals(profile.app().applicationId());
    }

    private static final Map<String, String> INBOX_RESPONSE_TITLES = Map.of(
        "inbox-reply", "Reply", "inbox-reply-all", "Reply all", "inbox-forward", "Forward");
    private static final String INBOX_MESSAGE = "inbox-message";
    private static final String INBOX_MESSAGE_ACTIONS = "inbox-message-actions";
    private static final String INBOX_BACK = "Back to the list";

    public static String inboxResponseTitle(String layer) {
        return layer == null ? null : INBOX_RESPONSE_TITLES.get(layer);
    }

    private static String inboxReaderLayer(String label) {
        if (INBOX_BACK.equals(label) || "More actions".equals(label)) return INBOX_MESSAGE;
        return label != null && INBOX_RESPONSE_TITLES.containsValue(label) ? INBOX_MESSAGE_ACTIONS : null;
    }

    public static boolean opensInboxResponse(Profile profile, String layer, String role, String label) {
        return signedInboxApp(profile) && "button".equals(role) && !INBOX_BACK.equals(label)
            && layer != null && layer.equals(inboxReaderLayer(label));
    }

    private static boolean inboxDraftField(String role, String label) {
        return "field".equals(role) && ("Subject".equals(label) || "Message".equals(label));
    }

    public static boolean editsInboxResponse(Profile profile, String layer, String role, String label) {
        return inboxResponseTitle(layer) != null && signedInboxApp(profile) && inboxDraftField(role, label);
    }

    public static boolean isInboxEmailPosition(String layer, String role, String label) {
        return ("inbox-list".equals(layer) || "inbox-search".equals(layer)) && "button".equals(role)
            && label != null && INBOX_EMAIL_LABEL.matcher(label).matches();
    }

    public static boolean opensInboxEmail(Profile profile, String layer, String role, String label) {
        return signedInboxApp(profile) && isInboxEmailPosition(layer, role, label);
    }

    public static boolean loadsMoreInbox(Profile profile, String layer, String role, String label) {
        return signedInboxApp(profile) && "inbox-list".equals(layer) && "button".equals(role) && "Load more".equals(label);
    }

    private static boolean inboxPrimaryFolder(String label) {
        return "Inbox".equals(label) || "Sent".equals(label) || "Archive".equals(label);
    }

    private static final Set<String> INBOX_MORE_FOLDERS = Set.of("Starred", "All mail", "Drafts", "Spam", "Trash");
    private static final Set<String> INBOX_LIST_BUTTONS = Set.of("Search email", "Compose", "Mail options", "Load more",
        "More folders", "Starred, more folders", "All mail, more folders", "Drafts, more folders", "Spam, more folders", "Trash, more folders");

    public static boolean readsInboxFolder(Profile profile, String layer, String role, String label) {
        return signedInboxApp(profile)
            && ("inbox-list".equals(layer) && "toggle".equals(role) && inboxPrimaryFolder(label)
                || "inbox-folders".equals(layer) && "option".equals(role) && label != null && INBOX_MORE_FOLDERS.contains(label));
    }

    public static boolean refreshesInbox(Profile profile, String layer, String role, String label) {
        return signedInboxApp(profile) && "button".equals(role)
            && ("inbox-options".equals(layer) && "Refresh".equals(label)
                || "inbox-list-unreachable".equals(layer) && "Try again".equals(label)
                || "inbox-search".equals(layer) && ("Back to inbox".equals(label) || "Clear search".equals(label)));
    }

    public static boolean refreshesFiles(Profile profile, String layer, String role, String label) {
        return profile != null && "files".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier()) && "button".equals(role)
            && ("files-options".equals(layer) && "Refresh".equals(label) || "files-library".equals(layer) && "Retry".equals(label));
    }

    public static boolean readsFilesDestinationParent(Profile profile, String layer, String role, String label) {
        return profile != null && "files".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && ("files-copy-to".equals(layer) || "files-move-to".equals(layer))
            && "button".equals(role) && "Parent folder".equals(label);
    }

    public static boolean readsFilesLibraryPosition(Profile profile, String layer, String role, String label) {
        return signedFilesApp(profile) && "files-library".equals(layer) && "button".equals(role)
            && label != null && FILES_LIBRARY_POSITION_LABEL.matcher(label).matches();
    }

    private static boolean hasFilesLibraryPositionPrefix(String label) {
        String candidate = label.stripLeading();
        return FILES_LIBRARY_POSITION_PREFIXES.stream().anyMatch(prefix -> candidate.regionMatches(true, 0, prefix, 0, prefix.length()));
    }

    public static boolean handlesFilesScan(Profile profile, String layer, String role, String label) {
        return navigatesFilesScanner(profile, layer, role, label) || reviewsFilesScannerMove(profile, layer, role, label)
            || profile != null && "files".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && (scannerLine(profile, layer, role, label) || "button".equals(role) && (correctsScannerPage(layer, label)
                || readsScannerPage(layer, label)
                || reviewsScannerLinks(layer, label) || SCANNED_LINKS.equals(layer) && "Close links".equals(label)
                || SCAN_CORRECTION.equals(layer) && scannerCorrectionButton(label)
                || "Searchable PDF".equals(label)
                && ("files-scan-document".equals(layer) || "files-scan-text".equals(layer))
                || SEARCHABLE_PDF.equals(layer) && "Cancel searchable PDF".equals(label)));
    }

    private static boolean correctsScannerPage(String layer, String label) {
        return "files-scan-document".equals(layer) && label != null && CORRECT_SCANNER_PAGE.matcher(label).matches();
    }

    private static boolean reviewsScannerLinks(String layer, String label) {
        return "files-scan-document".equals(layer) && label != null && REVIEW_SCANNER_LINKS.matcher(label).matches();
    }

    private static boolean readsScannerPage(String layer, String label) {
        return "files-scan-document".equals(layer) && label != null && READ_SCANNER_PAGE.matcher(label).matches();
    }

    private static boolean signedClockApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && "clock".equals(profile.app().id())
            && "ai.alphacompute.clock".equals(profile.app().applicationId()) && APP_ACTION.equals(profile.carrier());
    }

    public static boolean opensClockCityPicker(Profile profile, String layer, String role, String label) {
        return signedClockApp(profile) && "clock-world".equals(layer)
            && "button".equals(role) && "Add city".equals(label);
    }

    public static boolean opensClockOptions(Profile profile, String layer, String role, String label) {
        return signedClockApp(profile) && "button".equals(role) && CLOCK_OPTIONS_LABEL.equals(label)
            && ("clock-world".equals(layer) || "clock-alarms".equals(layer) || "clock-timers".equals(layer));
    }

    public static boolean addsClockCity(String layer, String role, String label) {
        return "clock-add-city".equals(layer) && "button".equals(role)
            && label != null && CLOCK_CITY_RESULT_LABEL.matcher(label).matches();
    }

    public static boolean opensClockCityOptions(String layer, String role, String label) {
        return "clock-world".equals(layer) && "button".equals(role)
            && label != null && CLOCK_CITY_OPTIONS_LABEL.matcher(label).matches();
    }

    public static boolean movesFilesScannerPage(String layer, String role, String label) {
        return "files-scan-document".equals(layer) && "button".equals(role)
            && label != null && SCAN_MOVE_LABEL.matcher(label).matches();
    }

    private static boolean reviewsFilesScannerMove(Profile profile, String layer, String role, String label) {
        return signedFilesApp(profile) && movesFilesScannerPage(layer, role, label);
    }

    private static boolean rotatesScannerPage(String label) {
        return label != null && ROTATE_SCANNER_PAGE.matcher(label).matches();
    }

    private static boolean scannerCorrectionButton(String label) {
        return "Cancel correction".equals(label) || "Try again".equals(label) || rotatesScannerPage(label);
    }

    private static boolean scannerLine(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "field".equals(role) && label != null
            && SCAN_LINE_LABEL.matcher(label).matches() && (SEARCHABLE_PDF.equals(layer) && "files".equals(profile.app().id())
                || PHOTO_SEARCHABLE_PDF.equals(layer) && "photos".equals(profile.app().id()));
    }

    public static boolean navigatesFilesScanner(Profile profile, String layer, String role, String label) {
        return profile != null && "files".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier()) && "button".equals(role)
            && ("files-options".equals(layer) && "Scan document".equals(label) || "files-scan-document".equals(layer) && "Close document".equals(label));
    }

    public static boolean retriesCalendarDay(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "calendar".equals(profile.app().id())
            && "calendar-day".equals(layer) && "button".equals(role) && "Retry".equals(label);
    }

    private static boolean signedCalendarApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier())
            && "calendar".equals(profile.app().id()) && "ai.alphacompute.calendar".equals(profile.app().applicationId());
    }

    private static Offer calendarNewReminder(long revision, JSONArray controls) {
        if (controls.length() > CALENDAR_REMINDER_FIELDS.size()) return null;
        var fields = new ArrayList<Control>(controls.length());
        var remaining = new HashSet<>(CALENDAR_REMINDER_FIELDS);
        var ids = new HashSet<String>();
        for (int index = 0; index < controls.length(); index++) {
            var entry = controls.optJSONObject(index);
            if (entry == null || !(entry.opt("label") instanceof String label) || !remaining.remove(label)) return null;
            var field = exactControl(entry, "field", label);
            if (field == null || !ids.add(field.id())) return null;
            fields.add(field);
        }
        return new Offer(revision, CALENDAR_NEW_REMINDER, List.copyOf(fields), CALENDAR_REMINDER_DRAFT_TITLE);
    }

    private static boolean calendarReminderInput(String label, String value) {
        if (label == null || !CALENDAR_REMINDER_FIELDS.contains(label) || value == null || value.length() > 4_000) return false;
        if ("Reminder time".equals(label)) return CLOCK_DRAFT_TIME.matcher(value).matches();
        if ("Calendar date".equals(label)) {
            try {
                return value.length() == 10 && LocalDate.parse(value).getYear() >= 1000;
            } catch (DateTimeParseException invalid) {
                return false;
            }
        }
        boolean notes = "Notes".equals(label);
        return value.codePoints().noneMatch(code -> (Character.isISOControl(code) && !(notes && (code == '\n' || code == '\t')))
            || code == 0x2028 || code == 0x2029 || Character.getType(code) == Character.SURROGATE);
    }

    // spec/app/calendar/index.md, "Choosing a layout closes the menu, and the agenda goes back to today"
    // spec/app/calendar/index.md, "The owner reads again whenever a source can be read"
    public static boolean waitsForCalendarTool(Profile profile, String layer, String role, String label) {
        if (!signedCalendarApp(profile)) return false;
        if ("calendar-day".equals(layer)) return "button".equals(role) && ("Day view".equals(label) || "Schedule view".equals(label));
        if (!"calendar-date".equals(layer)) return false;
        return "button".equals(role) && ("Today".equals(label) || "Search events".equals(label) || "Refresh calendar".equals(label))
            || "toggle".equals(role) && ("Day".equals(label) || "Schedule".equals(label));
    }

    private static boolean calendarList(Profile profile, String layer) {
        return signedCalendarApp(profile) && ("calendar-day".equals(layer) || "calendar-search".equals(layer));
    }

    public static boolean resumesCalendarEventDraft(Profile profile, String layer, String role, String label) {
        return calendarList(profile, layer) && "button".equals(role) && RESUME_EVENT_DRAFT.equals(label);
    }

    public static boolean readsContactsList(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "contacts".equals(profile.app().id())
            && "contacts-list".equals(layer) && "button".equals(role) && label != null
            && (CONTACTS_LIST_READS.contains(label) || CONTACT_POSITION_LABEL.matcher(label).matches());
    }

    public static boolean fillsWalletPassField(Profile profile, String layer, String role, String label) {
        return "wallet".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier()) && WALLET_ADD_PASS.equals(layer)
            && "field".equals(role) && label != null && WALLET_PASS_TEXT_LIMITS.containsKey(label);
    }

    public static boolean retriesWorkflowRun(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "workflows".equals(profile.app().id())
            && "workflows-run-details".equals(layer) && "button".equals(role) && "Retry".equals(label);
    }

    private static boolean signedWorkflowsApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier())
            && "workflows".equals(profile.app().id()) && "ai.alphacompute.workflows".equals(profile.app().applicationId());
    }

    private static String listSearchField(Profile profile, String layer) {
        if (signedNotesList(profile, layer)) return SEARCH_NOTES;
        return "workflows-list".equals(layer) && signedWorkflowsApp(profile) ? SEARCH_WORKFLOWS : null;
    }

    private static boolean listSearchLabel(Profile profile, String layer, String label) {
        if (SEARCH_NOTES.equals(label) || SEARCH_WORKFLOWS.equals(label)) return true;
        if (profile == null || label == null) return false;
        if (!VIEW.equals(profile.app().id()) && !"workflows".equals(profile.app().id())
            && !"notes-list".equals(layer) && !"workflows-list".equals(layer)) return false;
        String name = label.stripLeading();
        return name.regionMatches(true, 0, "Search ", 0, 7) || name.regionMatches(true, 0, "Clear search", 0, 12);
    }

    private static boolean workflowRenameLayer(String layer) {
        return WORKFLOWS_RENAME.equals(layer) || WORKFLOWS_RENAME_EDITED.equals(layer);
    }

    private static boolean workflowRenameControl(String role, String label) {
        return "field".equals(role) && "Workflow name".equals(label) || "button".equals(role) && "Cancel".equals(label);
    }

    public static boolean isWorkflowRoutinePosition(String layer, String role, String label) {
        return "workflows-list".equals(layer) && "button".equals(role) && label != null && WORKFLOWS_ROUTINE_LABEL.matcher(label).matches();
    }

    public static boolean readsWorkflowRunPosition(Profile profile, String layer, String role, String label) {
        return signedWorkflowsApp(profile) && WORKFLOWS_RUN_HISTORY.equals(layer) && "button".equals(role)
            && label != null && WORKFLOWS_RUN_POSITION_LABEL.matcher(label).matches();
    }

    private static boolean signedRemindersApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier())
            && "reminders".equals(profile.app().id()) && "ai.alphacompute.reminders".equals(profile.app().applicationId());
    }

    public static boolean opensReminderPosition(Profile profile, String layer, String role, String label) {
        if (!signedRemindersApp(profile)) return false;
        if (REMINDERS_TASK_LIST.equals(layer)) return selectsReminderList(layer, role, label);
        if ("reminders-lists".equals(layer)) {
            if (isReminderPosition(role, label)) return Integer.parseInt(label.substring(REMINDER_POSITION.length() + 1)) <= REMINDER_SYNC_LIMIT;
            return "button".equals(role) && label != null && REMINDER_LIST_LABEL.matcher(label).matches();
        }
        return ("reminders-items".equals(layer) || REMINDERS_SEARCH.equals(layer)) && isReminderPosition(role, label);
    }

    public static boolean selectsReminderList(String layer, String role, String label) {
        return REMINDERS_TASK_LIST.equals(layer) && "button".equals(role) && label != null && REMINDER_CHOICE.matcher(label).matches();
    }

    public static boolean isCalendarEventPosition(String role, String label) {
        return "button".equals(role) && label != null && CALENDAR_EVENT_POSITION_LABEL.matcher(label).matches();
    }

    public static boolean isReminderPosition(String role, String label) {
        return "button".equals(role) && label != null && REMINDER_POSITION_LABEL.matcher(label).matches();
    }

    public static boolean returnsFromReminderEditor(Profile profile, String layer, String role, String label) {
        return signedRemindersApp(profile) && "reminders-task-draft".equals(layer) && "button".equals(role) && "Back".equals(label);
    }

    // spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"
    public static boolean waitsForReminderPreset(Profile profile, String layer, String role, String label) {
        return signedRemindersApp(profile) && "reminders-task-draft".equals(layer) && "toggle".equals(role)
            && label != null && REMINDER_PRESETS.contains(label);
    }

    private static boolean remindersSearchField(String role, String label) {
        return "field".equals(role) && SEARCH_REMINDERS.equals(label);
    }

    public static boolean waitsForDraftReadback(Profile profile, String layer, String role, String label) {
        if (FILES_DESTINATION_FOLDER_DRAFT.equals(layer)) return signedFilesApp(profile)
            && ("field".equals(role) && "Name".equals(label) || "button".equals(role) && "Cancel".equals(label));
        if (REMINDERS_SEARCH.equals(layer) || "reminders-lists".equals(layer)) {
            return signedRemindersApp(profile) && (remindersSearchField(role, label)
                || "button".equals(role) && "Clear".equals(label));
        }
        return signedNotesApp(profile) && (notesChecklistTitle(profile, layer, role, label)
            || editsNotesChecklistItem(profile, layer, role, label) || notesChecklistItem(profile, layer, role, label));
    }

    public static boolean clearsPhotoFilter(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "photos".equals(profile.app().id())
            && ("photos-sections".equals(layer) || "photos-library-grid".equals(layer))
            && "button".equals(role) && "Clear filter".equals(label);
    }

    public static boolean opensBuiltInPhotoAlbum(Profile profile, String layer, String role, String label) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier()) && "photos".equals(profile.app().id())
            && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId()) && "photos-sections".equals(layer)
            && "button".equals(role) && label != null && PHOTO_BUILT_IN_ALBUMS.contains(label);
    }

    public static boolean opensPhotoGridMedia(Profile profile, String layer, String role, String label) {
        return profile != null && !profile.cameraCapture() && APP_ACTION.equals(profile.carrier()) && "photos".equals(profile.app().id())
            && AlphaCameraCaptureHandoff.PHOTOS_PACKAGE.equals(profile.app().applicationId())
            && (PHOTO_ALBUM_GRID.equals(layer) || "photos-sections".equals(layer) || "photos-library-grid".equals(layer))
            && "button".equals(role) && label != null && PHOTO_MEDIA_POSITION_LABEL.matcher(label).matches();
    }

    public static boolean opensVoicemail(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "phone".equals(profile.app().id())
            && ("phone-tabs".equals(layer) || "phone-keypad".equals(layer)) && "tab".equals(role) && "Voicemail".equals(label);
    }

    public static boolean readsSlackSearch(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "slack".equals(profile.app().id())
            && "slack-sections".equals(layer) && ("field".equals(role) && "Search Slack".equals(label)
                || "button".equals(role) && "Clear search".equals(label));
    }

    public static boolean readsTelegramList(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "telegram".equals(profile.app().id())
            && "telegram-chat-filters".equals(layer) && ("field".equals(role) && "Search Telegram".equals(label)
                || "button".equals(role) && ("Clear search".equals(label) || "Load more".equals(label)));
    }

    private record ListRecovery(String app, String carrier, String button, String title) {
        boolean matches(Profile profile) {
            return profile != null && !profile.cameraCapture() && carrier.equals(profile.carrier())
                && app.equals(profile.app().id()) && ("ai.alphacompute." + app).equals(profile.app().applicationId());
        }
    }

    public static boolean retriesListRead(Profile profile, String layer, String role, String label) {
        var recovery = layer == null ? null : LIST_RECOVERIES.get(layer);
        return recovery != null && recovery.matches(profile) && "button".equals(role) && recovery.button().equals(label);
    }

    public static boolean stepsBrowserFind(Profile profile, String layer, String role, String label) {
        return profile != null && "browser".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "browser-find".equals(layer) && "button".equals(role) && label != null && BROWSER_FIND_STEPS.contains(label);
    }

    private static boolean browserButton(Profile profile, String role) {
        return profile != null && "browser".equals(profile.app().id()) && "ai.alphacompute.browser".equals(profile.app().applicationId())
            && APP_ACTION.equals(profile.carrier()) && "button".equals(role);
    }

    public static boolean changesBrowserFindBar(Profile profile, String layer, String role, String label) {
        return browserButton(profile, role) && ("browser-menu".equals(layer) && "Find in page".equals(label)
            || "browser-find".equals(layer) && "Close find in page".equals(label));
    }

    public static boolean changesPageAddressEditor(Profile profile, String layer, String role, String label) {
        if (!browserButton(profile, role)) return false;
        if ("browser-loaded-address".equals(layer)) return "Cancel editing".equals(label) || "Clear address".equals(label);
        return ("browser-page".equals(layer) || "browser-failed".equals(layer)) && "Edit address".equals(label);
    }

    public static boolean opensBrowserTabPosition(Profile profile, String layer, String role, String label) {
        return browserButton(profile, role) && "browser-switcher".equals(layer)
            && label != null && BROWSER_TAB_POSITION_LABEL.matcher(label).matches();
    }

    private static boolean photosAlbumNameLayer(String layer) {
        return "photos-new-album".equals(layer) || "photos-rename-album".equals(layer);
    }

    private enum RemindersMenuRow {
        SORT, PRIORITY, COMPLETED;

        static RemindersMenuRow of(String label) {
            return switch (label) {
                case "Sort by Due date", "Sort by Priority", "Sort by Title", "Sort by Created" -> SORT;
                case "All priorities", "High priority", "Medium priority", "Low priority" -> PRIORITY;
                case "Show completed", "Hide completed" -> COMPLETED;
                default -> null;
            };
        }

        boolean admits(String role, String id, EnumSet<RemindersMenuRow> singleRows) {
            if (this == COMPLETED) return "button".equals(role) && id != null && singleRows.add(this);
            return id == null ? "option".equals(role) && singleRows.add(this) : "option".equals(role) || "button".equals(role);
        }
    }

    public static Offer offer(Profile profile, String encoded) {
        if (profile == null || encoded == null || encoded.length() > MAX_OFFER_BYTES
            || encoded.getBytes(StandardCharsets.UTF_8).length > MAX_OFFER_BYTES) return null;
        boolean wallet = "wallet".equals(profile.app().id());
        if (!wallet && WITHHELD.contains(profile.app().id())) return null;
        try {
            JSONObject json = new JSONObject(encoded);
            if (json.length() != 5 || !PROTOCOL.equals(json.opt("protocol")) || !profile.app().id().equals(json.opt("view"))
                || !(json.opt("layer") instanceof String layer) || !layer.matches("[a-z][a-z0-9-]{0,79}")
                || !(json.opt("revision") instanceof Number revision)
                || revision.longValue() <= 0 || revision.longValue() > 9_007_199_254_740_991L
                || revision.doubleValue() != revision.longValue()) return null;
            JSONArray controls = json.optJSONArray("controls");
            if (controls == null || controls.length() > 60) return null;
            if (profile.cameraCapture() || cameraCaptureLayer(layer)) return cameraCaptureOffer(profile, revision.longValue(), layer, controls);
            var recovery = LIST_RECOVERIES.get(layer);
            if (recovery != null) {
                if (!recovery.matches(profile)) return null;
                if (VIEW.equals(recovery.app()) && controls.length() == 0) return new Offer(revision.longValue(), layer, List.of(), recovery.title());
                return singleButtonOffer(revision.longValue(), layer, controls, recovery.button(), recovery.title());
            }
            if (layer.endsWith("-image-unavailable")) {
                return APP_ACTION.equals(profile.carrier()) && profile.app().imageOnly()
                    && layer.equals(profile.app().id() + "-image-unavailable") && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), profile.app().view() + " unavailable on this device") : null;
            }
            String notice = switch (layer) {
                case "camera-access" -> "Camera off";
                case "files-access" -> "Allow all files access";
                case "photos-access" -> "Photos access needed";
                default -> null;
            };
            if (notice != null) {
                return APP_ACTION.equals(profile.carrier()) && layer.equals(profile.app().id() + "-access") && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), notice) : null;
            }
            if (filesMediaLayer(layer)) return filesMediaOffer(profile, revision.longValue(), layer, controls);
            String status = switch (layer) {
                case "calendar-reminder-draft" -> CALENDAR_REMINDER_DRAFT_TITLE;
                case "calendar-event-changed" -> "Event changed";
                case "browser-loading" -> "Loading page";
                case "camera-recording" -> "Recording video";
                case "camera-failed" -> "Can’t start camera";
                case "camera-mic-off" -> "Mic off";
                case "maps-guidance" -> "Navigation";
                case "maps-arrived" -> "Arrived";
                case "inbox-copy-saving" -> "Saving to Gmail";
                case "inbox-copy-saved" -> "Saved to Gmail";
                case "inbox-copy-deleting" -> "Deleting Gmail copy";
                case "inbox-copy-unknown" -> "Alpha cannot confirm what happened to Gmail's copy";
                default -> null;
            };
            if (status != null) {
                return layer.startsWith(profile.app().id() + "-") && APP_ACTION.equals(profile.carrier()) && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), status) : null;
            }
            if ("notes-draft-discard-review".equals(layer)) {
                return signedNotesApp(profile)
                    ? singleButtonOffer(revision.longValue(), layer, controls, "Keep draft", "Draft unreadable") : null;
            }
            if ("notes-draft-conflict".equals(layer) || "notes-draft-deleted".equals(layer)) {
                String title = "notes-draft-conflict".equals(layer) ? "Note changed" : "Note deleted";
                return signedNotesApp(profile) && controls.length() == 0 ? new Offer(revision.longValue(), layer, List.of(), title) : null;
            }
            String automationTitle = switch (layer) {
                case "workflows-automation-review" -> "Review automation";
                case "workflows-automation-detail" -> "Agent automation";
                case "workflows-automation-actions" -> "More automation actions";
                case "workflows-automation-edit" -> "Edit prompt";
                default -> null;
            };
            if (automationTitle != null) {
                return signedWorkflowsApp(profile) && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), automationTitle) : null;
            }
            if (CALENDAR_NEW_REMINDER.equals(layer)) {
                return signedCalendarApp(profile) ? calendarNewReminder(revision.longValue(), controls) : null;
            }
            if ("calendar-event-actions".equals(layer)) {
                return signedCalendarApp(profile)
                    ? singleButtonOffer(revision.longValue(), layer, controls, "Edit event", "Event actions") : null;
            }
            if ("calendar-calendars".equals(layer) || "calendar-reminder-discard".equals(layer)) {
                boolean discard = "calendar-reminder-discard".equals(layer);
                String label = discard ? "Cancel" : "Close calendars";
                String title = discard ? "Discard calendar draft?" : "Calendars";
                if (!"calendar".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier())) return null;
                return singleButtonOffer(revision.longValue(), layer, controls, label, title);
            }
            if (wallet || WALLET_SECTIONS.equals(layer) || WALLET_ADD_PASS.equals(layer)
                    || WALLET_PASS_DETAIL.equals(layer) || WALLET_RECEIVE.equals(layer) || WALLET_TRANSFER_DRAFT.equals(layer)) {
                if (!wallet || !APP_ACTION.equals(profile.carrier())) return null;
                return switch (layer) {
                    case WALLET_SECTIONS -> walletSections(revision.longValue(), controls);
                    case WALLET_ADD_PASS -> walletAddPass(revision.longValue(), controls);
                    case WALLET_PASS_DETAIL -> singleButtonOffer(revision.longValue(), layer, controls, "Close pass", "Pass details");
                    case WALLET_RECEIVE -> singleButtonOffer(revision.longValue(), layer, controls, "Close receive", "Receive");
                    case WALLET_TRANSFER_DRAFT -> singleButtonOffer(revision.longValue(), layer, controls, "Close transfer draft", "Send");
                    default -> null;
                };
            }
            boolean notesOptions = "notes-options".equals(layer);
            boolean notesEditorActions = "notes-editor-actions".equals(layer);
            boolean notesActionsMenu = notesEditorActions || "notes-detail-actions".equals(layer);
            boolean notesFolderRename = "notes-folder-rename".equals(layer);
            boolean notesChecklist = "notes-checklist-draft".equals(layer);
            boolean notesShare = "notes-share".equals(layer);
            boolean notesVoicePlayback = "notes-voice-playback".equals(layer);
            boolean notesTranscribing = "notes-voice-transcribing".equals(layer);
            boolean notesPreviousFailed = "notes-previous-failed".equals(layer);
            boolean notesActiveRecorder = "notes-recording-active".equals(layer);
            boolean notesRecorderReview = "notes-recording-discard-review".equals(layer);
            boolean notesCancelReview = "notes-voice-transcript-review".equals(layer) || "notes-trash-empty-review".equals(layer)
                || "notes-link-remove-review".equals(layer);
            boolean notesSelection = "notes-selection-empty".equals(layer) || "notes-selection".equals(layer);
            boolean notesVoice = "notes-voice-note".equals(layer);
            boolean notesDetail = "notes-linked-note".equals(layer) || notesVoice;
            String notesBack = switch (layer) {
                case "notes-previous-list" -> "Return to Notes";
                case "notes-previous-note" -> "Back to previous notes";
                case "notes-trash", "notes-linked-note", "notes-voice-note" -> "Back to notes";
                default -> null;
            };
            if ((notesOptions || notesFolderRename || notesBack != null || notesSelection || notesShare || notesVoicePlayback || notesTranscribing || notesPreviousFailed || notesCancelReview || notesActiveRecorder || notesRecorderReview)
                && (!VIEW.equals(profile.app().id()) || !ACTION.equals(profile.carrier())
                    || controls.length() > (notesOptions ? 5 : notesVoice ? 4 : notesFolderRename || notesDetail || notesVoicePlayback || notesPreviousFailed ? 2 : 1))) return null;
            if (notesChecklist && !notesChecklistView(profile, layer)) return null;
            if (((notesSelection || notesShare || notesTranscribing || notesCancelReview || notesRecorderReview) && controls.length() != 1)
                || ((notesDetail || notesVoicePlayback) && controls.length() == 0)) return null;
            if (notesActionsMenu && (!VIEW.equals(profile.app().id()) || !ACTION.equals(profile.carrier())
                || controls.length() > (notesEditorActions ? 1 : 0))) return null;
            boolean files = "files".equals(profile.app().id());
            boolean fileActions = files && "files-preview-options".equals(layer);
            boolean fileDetails = files && "files-preview-details".equals(layer);
            boolean fileOptions = "files-options".equals(layer);
            boolean fileFilter = "files-filter".equals(layer);
            boolean fileTrash = "files-trash".equals(layer);
            boolean fileTrashItem = "files-trash-item".equals(layer);
            String trashReviewTitle = switch (layer) {
                case "files-trash-empty-review" -> "Empty Trash";
                case "files-trash-delete-review" -> "Delete permanently";
                default -> null;
            };
            boolean fileTrashCancel = fileTrashItem || trashReviewTitle != null;
            boolean singleFileSelection = "files-selection-single".equals(layer);
            boolean fileSelection = singleFileSelection || "files-selection".equals(layer) || "files-selection-empty".equals(layer);
            int filesControlLimit = singleFileSelection ? 4 : fileSelection ? 2 : 1;
            boolean fileSelectedDetails = "files-selection-details".equals(layer);
            boolean fileShare = "files-share".equals(layer);
            boolean fileDestinationFolderDraft = FILES_DESTINATION_FOLDER_DRAFT.equals(layer);
            String fileDestinationTitle = switch (layer) {
                case "files-copy-to" -> "Copy to";
                case "files-move-to" -> "Move to";
                default -> null;
            };
            boolean scanDocument = "files-scan-document".equals(layer);
            String scannerTitle = switch (layer) {
                case "files-scan-document" -> "Scan document";
                case "files-scan-text" -> "Scan text";
                default -> null;
            };
            boolean fileSearchableReview = SEARCHABLE_PDF.equals(layer);
            boolean fileScanCorrection = SCAN_CORRECTION.equals(layer);
            boolean fileScannedLinks = SCANNED_LINKS.equals(layer);
            boolean browser = "browser".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier());
            boolean browserFailed = "browser-failed".equals(layer);
            boolean browserAddress = "browser-address".equals(layer) || "browser-loaded-address".equals(layer);
            boolean browserSwitcher = "browser-switcher".equals(layer);
            boolean browserMenu = "browser-menu".equals(layer);
            boolean browserFind = "browser-find".equals(layer);
            boolean browserLibrary = "browser-library".equals(layer);
            boolean calendarNewEvent = "calendar-new-event".equals(layer);
            boolean remindersOverview = "reminders-lists".equals(layer);
            boolean pickingList = REMINDERS_TASK_LIST.equals(layer);
            if (pickingList && !signedRemindersApp(profile)) return null;
            boolean remindersSortFilter = REMINDERS_SORT_FILTER.equals(layer);
            boolean remindersSearch = REMINDERS_SEARCH.equals(layer);
            boolean voicemailPlayback = "phone-voicemail-playback".equals(layer);
            boolean photosApp = "photos".equals(profile.app().id());
            boolean photos = photosApp && APP_ACTION.equals(profile.carrier());
            if (layer.startsWith("photos-viewer-")) {
                String title = switch (layer) {
                    case "photos-viewer-loading" -> "Loading preview";
                    case "photos-viewer-failed" -> "Preview unavailable";
                    case "photos-viewer-hidden" -> "Viewer controls hidden";
                    case "photos-viewer-actions" -> "Photo actions";
                    default -> null;
                };
                return photos && title != null && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), title) : null;
            }
            boolean photoClip = "photos-clip-editor".equals(layer) || "photos-clip-viewer".equals(layer);
            boolean photoAlbum = PHOTO_ALBUM_GRID.equals(layer);
            boolean photoAlbumTools = "photos-albums-tools".equals(layer);
            boolean photoName = photosAlbumNameLayer(layer);
            boolean photoRenameTools = "photos-album-tools".equals(layer);
            boolean photoSections = "photos-sections".equals(layer);
            boolean photoLibrary = "photos-library-grid".equals(layer);
            boolean photoSelectionTools = "photos-selection-tools".equals(layer);
            boolean photoSelection = "photos-selection".equals(layer);
            boolean photoSelectedItems = "photos-selected-items".equals(layer);
            boolean photoAlbumChooser = "photos-add-to-album".equals(layer);
            boolean photoCrop = "photos-crop".equals(layer);
            boolean photoScanText = PHOTO_SCAN_TEXT.equals(layer);
            boolean photoScanReturn = PHOTO_SCAN_RETURN.equals(layer);
            boolean photoSearchableReview = PHOTO_SEARCHABLE_PDF.equals(layer);
            boolean inbox = signedInboxApp(profile);
            String inboxResponse = inboxResponseTitle(layer);
            boolean inboxDraft = inboxResponse != null || "inbox-compose".equals(layer);
            if ((inboxDraft && !inbox) || (inboxResponse != null && controls.length() > 2)) return null;
            if ("inbox-signed-out".equals(layer)) {
                return inbox && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), "Sign in to Alpha") : null;
            }
            boolean inboxList = "inbox-list".equals(layer);
            boolean inboxFolders = "inbox-folders".equals(layer);
            if (inboxFolders && (!inbox || controls.length() > INBOX_MORE_FOLDERS.size())) return null;
            boolean inboxFailedList = "inbox-list-unreachable".equals(layer);
            boolean inboxMessage = INBOX_MESSAGE.equals(layer);
            boolean inboxMessageActions = INBOX_MESSAGE_ACTIONS.equals(layer);
            boolean inboxSearch = "inbox-search".equals(layer);
            boolean inboxAttachment = "inbox-attachment".equals(layer);
            boolean inboxOptions = "inbox-options".equals(layer);
            boolean messagesApp = "messages".equals(profile.app().id());
            boolean messages = messagesApp && APP_ACTION.equals(profile.carrier());
            boolean messagesList = "messages-list".equals(layer);
            boolean messagesSearch = "messages-search".equals(layer);
            boolean messagesThreads = messagesList || messagesSearch;
            if (messagesThreads && (!signedMessagesApp(profile) || controls.length() > 5)) return null;
            boolean newMessage = "messages-new".equals(layer);
            if (newMessage && (!messages || controls.length() > 4)) return null;
            boolean messageConversation = "messages-conversation".equals(layer);
            boolean messageAttachments = "messages-attachments".equals(layer);
            if (messageConversation && (!messages || controls.length() > 3)) return null;
            if (messageAttachments && (!messages || controls.length() != 1)) return null;
            boolean telegramApp = "telegram".equals(profile.app().id());
            boolean telegram = telegramApp && APP_ACTION.equals(profile.carrier());
            boolean telegramChat = "telegram-chat".equals(layer);
            boolean telegramMenu = "telegram-chat-options".equals(layer);
            boolean telegramSearch = "telegram-chat-search".equals(layer);
            boolean telegramList = "telegram-chat-filters".equals(layer);
            boolean telegramNewChat = "telegram-new-chat".equals(layer);
            boolean telegramProfile = "telegram-profile".equals(layer);
            boolean telegramFile = "telegram-file".equals(layer);
            if ("telegram-options".equals(layer)) {
                return telegram && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), "Telegram options") : null;
            }
            boolean slackApp = "slack".equals(profile.app().id());
            boolean slack = slackApp && APP_ACTION.equals(profile.carrier());
            if ("slack-options".equals(layer) || "slack-conversation-options".equals(layer)) {
                String title = "slack-options".equals(layer) ? "Slack options" : "Conversation options";
                return slack && controls.length() == 0
                    ? new Offer(revision.longValue(), layer, List.of(), title) : null;
            }
            boolean slackSections = "slack-sections".equals(layer);
            boolean slackNewDm = SLACK_NEW_DM.equals(layer);
            boolean slackThread = "slack-thread".equals(layer);
            boolean slackInfo = "slack-info".equals(layer);
            boolean chatAttachments = "slack-attachments".equals(layer) || "telegram-attachments".equals(layer);
            boolean mapsSearch = "maps-search".equals(layer);
            boolean mapsCredits = "maps-credits".equals(layer);
            boolean mapsPlace = "maps-place".equals(layer);
            boolean mapsShare = "maps-share".equals(layer);
            boolean directions = "maps-directions".equals(layer);
            String composerBack = switch (layer) {
                case "telegram-composer" -> "Back to chats";
                case "slack-composer" -> "Back to conversations";
                default -> null;
            };
            boolean savedAlarm = CLOCK_ALARM_EDIT.equals(layer);
            boolean alarmDraft = "clock-alarm-draft".equals(layer);
            var alarmPicker = CLOCK_ALARM_PICKERS.get(layer);
            boolean clock = "clock".equals(profile.app().id());
            boolean signedClock = signedClockApp(profile);
            String clockSelectionAction = switch (layer) {
                case "clock-options" -> "Select";
                case "clock-selection-empty" -> "Done";
                default -> null;
            };
            if ("clock-selection".equals(layer)) {
                return signedClock && controls.length() == 0 ? new Offer(revision.longValue(), layer, List.of(), CLOCK_SELECTION_TITLE) : null;
            }
            if (clockSelectionAction != null && (!signedClock || controls.length() != 1)) return null;
            boolean cityPicker = "clock-add-city".equals(layer);
            boolean cityOptionsMenu = CLOCK_CITY_OPTIONS.equals(layer);
            boolean clockTimers = "clock-timers".equals(layer);
            boolean timerDraft = "clock-timer-draft".equals(layer);
            boolean clockAlarms = "clock-alarms".equals(layer);
            boolean activity = "settings-activity".equals(layer);
            boolean appPermissions = "settings-app-permissions".equals(layer);
            boolean display = "settings-display".equals(layer);
            String privacyChildTitle = SETTINGS_PRIVACY_CHILD_TITLES.get(layer);
            boolean privacy = "settings-privacy".equals(layer);
            String settingsTitle = appPermissions ? "App permissions" : privacy ? "Privacy" : privacyChildTitle != null ? privacyChildTitle
                : activity ? "Agent activity" : SETTINGS_GENERAL_CHILD_TITLES.get(layer);
            String settingsBack = appPermissions || privacyChildTitle != null ? "Back to Privacy" : privacy ? "Back to Settings" : activity ? "Back to About" : "Back to General";
            Set<String> settingsForward = appPermissions ? Set.of("Notifications") : privacy ? Set.of("Permissions", "Inbox", "Calendar") : Set.of();
            int maxSettingsControls = 1 + settingsForward.size();
            String contactsTitle = CONTACTS_TITLES.get(layer);
            boolean workflows = signedWorkflowsApp(profile);
            boolean automationDraft = WORKFLOWS_AUTOMATION_DRAFT.equals(layer);
            boolean workflowsClock = WORKFLOWS_CLOCK.equals(layer);
            boolean workflowsInput = "workflows-step-input-options".equals(layer);
            boolean workflowsOperation = "workflows-step-operation-options".equals(layer);
            boolean workflowsReview = "workflows-save-review".equals(layer);
            boolean workflowsGenerated = "workflows-generated-draft".equals(layer);
            boolean workflowsDrafting = "workflows-drafting".equals(layer);
            boolean runHistory = WORKFLOWS_RUN_HISTORY.equals(layer);
            boolean routineDetail = "workflows-detail".equals(layer);
            boolean workflowActions = WORKFLOWS_ACTIONS.equals(layer);
            boolean workflowRename = workflowRenameLayer(layer);
            boolean runDetails = "workflows-run-details".equals(layer);
            boolean digestList = "workflows-digests".equals(layer);
            boolean digestDraft = "workflows-digest-draft".equals(layer);
            if (fileFilter && !files) return null;
            if (fileOptions && (!files || !APP_ACTION.equals(profile.carrier()))) return null;
            if ((fileTrash || fileSelection || fileSelectedDetails) && (!files || !APP_ACTION.equals(profile.carrier())
                || controls.length() < 1 || controls.length() > filesControlLimit)) return null;
            if (fileDestinationTitle != null && (!files || !APP_ACTION.equals(profile.carrier())
                || controls.length() < 1 || controls.length() > 2)) return null;
            if ((fileTrashCancel || fileShare) && (!files || !APP_ACTION.equals(profile.carrier()) || controls.length() != 1)) return null;
            if (fileDestinationFolderDraft && (!files || !APP_ACTION.equals(profile.carrier()) || controls.length() != 2)) return null;
            if ((scannerTitle != null || fileSearchableReview || fileScanCorrection) && (!files || !APP_ACTION.equals(profile.carrier())
                || (fileSearchableReview ? controls.length() < 1 : fileScanCorrection ? controls.length() < 1 || controls.length() > 3
                    : !scanDocument && controls.length() > 1))) return null;
            if (fileScannedLinks && (!files || !APP_ACTION.equals(profile.carrier()) || controls.length() != 1)) return null;
            if (browserFailed && (!browser || controls.length() != 1)) return null;
            if (browserAddress && (!browser || controls.length() > 3)) return null;
            if (browserSwitcher && (!browser || controls.length() > MAX_BROWSER_OTHER_TABS + 2)) return null;
            if ((browserMenu || browserFind || browserLibrary) && (!browser || controls.length() > 4)) return null;
            if (calendarNewEvent && (!"calendar".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier()))) return null;
            if (mapsSearch && (!maps(profile) || controls.length() > 15)) return null;
            if ((mapsCredits || mapsShare) && (!maps(profile) || controls.length() != 1)) return null;
            if (remindersSearch && !signedRemindersApp(profile)) return null;
            if ((remindersOverview || remindersSortFilter)
                && (!"reminders".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier()))) return null;
            if (voicemailPlayback && (!phoneVoicemailPlayback(profile, layer) || controls.length() != 1)) return null;
            if ((photoAlbum || photoSections || photoLibrary) && !photos) return null;
            if (photoLibrary && controls.length() == 0) return new Offer(revision.longValue(), layer, List.of(), "Photos");
            if ((photoAlbumTools || photoSelectionTools || photoSelection || photoAlbumChooser) && (!photos || controls.length() != 1)) return null;
            if (photoSelectedItems && (!photos || controls.length() > 2)) return null;
            if ((photoName || photoRenameTools) && (!photos || controls.length() > 2)) return null;
            if (photoCrop && (!photos || controls.length() > CROP_ASPECTS.size() + 2)) return null;
            if (photoScanText && (!photos || controls.length() > 3)) return null;
            if (photoScanReturn && (!photos || controls.length() != 0)) return null;
            if (photoSearchableReview && (!photos || controls.length() < 1)) return null;
            if (inboxList && !inbox) return null;
            if (inboxFailedList && (!inbox || controls.length() > 3)) return null;
            if ((inboxAttachment || inboxOptions) && (!inbox || controls.length() != 1)) return null;
            if ((inboxMessage || inboxMessageActions) && (!inbox || controls.length() > (inboxMessage ? 2 : INBOX_RESPONSE_TITLES.size()))) return null;
            if (inboxSearch && (!inbox || controls.length() < 2)) return null;
            if (slackSections && (!slack || controls.length() > SLACK_LIST_FILTERS.size() + 3)) return null;
            if (slackNewDm && (!slack || controls.length() != SLACK_NEW_DM_ROLES.size())) return null;
            if ((slackThread || slackInfo) && (!slack || controls.length() != 1)) return null;
            if (directions && (!maps(profile) || controls.length() > 6)) return null;
            if (composerBack != null && (!messageComposer(profile, layer) || controls.length() > (slack ? 5 : 4))) return null;
            if (chatAttachments && (!(slack || telegram) || !layer.equals(profile.app().id() + "-attachments")
                || controls.length() != 1)) return null;
            if ((telegramChat || telegramMenu || telegramProfile || telegramFile) && (!telegram || controls.length() != 1)) return null;
            if (automationDraft && (!workflows || controls.length() > 4)) return null;
            if (workflowsClock && (!workflows || controls.length() < 1
                || controls.length() > 3 + WORKFLOWS_CLOCK_KINDS.size() - 1 + WORKFLOWS_REPEAT_DAYS.size())) return null;
            if ((workflowsInput || workflowsOperation) && !workflows) return null;
            if (workflowsReview && (!workflows || controls.length() < 1 || controls.length() > 2)) return null;
            if (workflowsGenerated && (!workflows || controls.length() > 2)) return null;
            if (workflowsDrafting && (!workflows || controls.length() != 1)) return null;
            if (telegramSearch && (!telegram || controls.length() < 2 || controls.length() > 3)) return null;
            if (telegramList && (!telegram || controls.length() > TELEGRAM_LIST_FILTERS.size() + 4)) return null;
            if (telegramNewChat && (!telegram || controls.length() != 2)) return null;
            if ((alarmDraft || savedAlarm || alarmPicker != null || cityPicker || cityOptionsMenu || clockTimers || timerDraft || clockAlarms) && !signedClock) return null;
            if (savedAlarm && controls.length() > CLOCK_ALARM_TIME_STEPS.size() + 3) return null;
            if (cityOptionsMenu && controls.length() > CLOCK_CITY_MOVES.size() + 1) return null;
            if (clockTimers && controls.length() > ClockRows.TIMER_CONTROL_LIMIT + 1) return null;
            if (settingsTitle != null && (!"settings".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier())
                || controls.length() > maxSettingsControls || (!appPermissions && controls.length() == 0))) return null;
            if (display && (!"settings".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier()))) return null;
            if (contactsTitle != null && (!"contacts".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier()))) return null;
            if ("contacts-access".equals(layer) || ("contacts-list".equals(layer) && controls.length() == 0)) {
                return controls.length() == 0 ? new Offer(revision.longValue(), layer, List.of(), contactsTitle) : null;
            }
            if (runHistory && !workflows) return null;
            if ((routineDetail || workflowActions || workflowRename) && (!workflows || controls.length() > (routineDetail ? 3 : 2))) return null;
            if (runDetails && (!workflows || controls.length() > 1)) return null;
            if ((digestList || digestDraft) && (!workflows || controls.length() > (digestList ? 2 : 3))) return null;
            if (controls.length() == 0 && !fileActions && scannerTitle == null && !photoAlbum && !photoScanReturn && !inboxList && !messageConversation && !directions && !runHistory && !runDetails && !routineDetail
                && !digestList && !digestDraft && !appPermissions && !notesChecklist && !notesFolderRename && !notesActionsMenu && !notesActiveRecorder
                && !cityOptionsMenu && notesBack == null) return null;
            String mediaInfoTitle = switch (layer) {
                case "photos-photo-info" -> "Photo info";
                case "photos-video-info" -> "Video info";
                default -> null;
            };
            if (mediaInfoTitle != null && (!photos || controls.length() != 1)) return null;
            String closeMediaInfo = mediaInfoTitle == null ? null : "Close " + mediaInfoTitle.toLowerCase(Locale.ROOT);
            String publicTitle = inboxResponse != null ? inboxResponse : contactsTitle != null ? contactsTitle
                : alarmPicker != null ? alarmPicker.title() : switch (layer) {
                case "notes-options" -> "Notes options";
                case "notes-editor-actions", "notes-detail-actions" -> "Note actions";
                case "notes-selection-empty", "notes-selection" -> "Select notes";
                case "notes-folder-rename" -> "Rename folder";
                case "notes-checklist-draft" -> "Checklist";
                case "notes-share" -> "Share";
                case "notes-voice-note", "notes-voice-playback" -> "Voice note";
                case "notes-recording-active" -> "Voice recording";
                case "notes-recording-discard-review" -> "Discard this recording?";
                case "notes-voice-transcribing" -> "Voice transcription";
                case "notes-voice-transcript-review" -> "Review transcript";
                case "notes-link-remove-review" -> "Remove web source?";
                case "notes-previous-failed" -> "Couldn't load previous notes";
                case "notes-previous-list" -> "Previous notes";
                case "notes-previous-note" -> "Previous note";
                case "notes-trash" -> "Recently deleted";
                case "notes-trash-empty-review" -> "Delete all?";
                case "files-preview-options" -> fileActions ? "File actions" : null;
                case "files-preview-details" -> fileDetails ? "File details" : null;
                case "files-selection-details" -> "File details";
                case FILES_DESTINATION_FOLDER_DRAFT -> "New folder";
                case "files-filter" -> "Filter files";
                case "files-trash" -> "Trash";
                case "files-trash-item" -> "Trash item";
                case "files-trash-empty-review", "files-trash-delete-review" -> trashReviewTitle;
                case "files-selection", "files-selection-empty", "files-selection-single" -> "File selection";
                case "files-copy-to", "files-move-to" -> fileDestinationTitle;
                case "files-share" -> "Share";
                case "files-scan-document", "files-scan-text" -> scannerTitle;
                case SCAN_CORRECTION -> "Correct page edges";
                case SCANNED_LINKS -> "Scanned links";
                case SEARCHABLE_PDF, PHOTO_SEARCHABLE_PDF -> "Review text";
                case PHOTO_SCAN_TEXT -> "Scan text";
                case PHOTO_SCAN_RETURN -> "Photos";
                case "browser-failed" -> "Page unavailable";
                case "browser-address", "browser-loaded-address" -> "Edit address";
                case "browser-switcher" -> "Tabs";
                case "browser-menu" -> "Browser menu";
                case "browser-find" -> "Find in page";
                case "browser-library" -> "Browser library";
                case "calendar-new-event" -> "New event";
                case CLOCK_ALARM_EDIT -> "Edit alarm";
                case "clock-alarm-draft" -> "New alarm";
                case "clock-add-city" -> "Add city";
                case CLOCK_CITY_OPTIONS -> "City options";
                case "clock-options" -> CLOCK_OPTIONS_LABEL;
                case "clock-selection-empty" -> CLOCK_SELECTION_TITLE;
                case "clock-alarms" -> "Alarms";
                case "clock-timers" -> "Timers";
                case "clock-timer-draft" -> "New timer";
                case "phone-voicemail-playback" -> "Voicemail playback";
                case "maps-search" -> "Map search";
                case "maps-credits" -> "Map credits";
                case "maps-place" -> "Place details";
                case "maps-share" -> "Share";
                case "maps-place-name" -> "Rename place";
                case "maps-directions" -> "Directions";
                case "photos-album-grid" -> "Photo album";
                case "photos-albums-tools", "photos-album-tools", "photos-selection-tools" -> "Photos tools";
                case "photos-selection", "photos-selected-items" -> "Select items";
                case "photos-add-to-album" -> "Add to album";
                case "photos-new-album" -> "New album";
                case "photos-rename-album" -> "Rename album";
                case "photos-crop" -> "Crop photo";
                case "photos-clip-viewer" -> photos ? "Video" : null;
                case "photos-clip-editor" -> photos ? "Edit video" : null;
                case "inbox-list" -> controls.length() == 0 ? "Message list" : null;
                case "inbox-list-unreachable" -> "Gmail connection error";
                case INBOX_MESSAGE -> "Message details";
                case INBOX_MESSAGE_ACTIONS -> "Message actions";
                case "inbox-attachment" -> "Attachment";
                case "inbox-folders" -> "Mail folders";
                case "inbox-options" -> "Mail options";
                case "inbox-search" -> "Search mail";
                case "messages-list" -> "Messages";
                case "messages-search" -> "Search conversations";
                case "messages-new", SLACK_NEW_DM -> "New message";
                case "messages-conversation" -> "Conversation";
                case "messages-attachments" -> "Add to message";
                case "slack-thread" -> "Thread";
                case "slack-attachments", "telegram-attachments" -> "Attachments";
                case "slack-info" -> "Conversation info";
                case "telegram-chat" -> "Chat";
                case "telegram-chat-options" -> "Chat options";
                case "telegram-chat-search" -> "Search in chat";
                case "telegram-new-chat" -> "New chat";
                case "telegram-profile" -> "Profile";
                case "telegram-file" -> "File";
                case WORKFLOWS_RUN_HISTORY -> "Run history";
                case "workflows-detail" -> "Workflow details";
                case WORKFLOWS_ACTIONS -> "Workflow actions";
                case WORKFLOWS_RENAME, WORKFLOWS_RENAME_EDITED -> "Rename workflow";
                case "workflows-step-draft" -> workflows ? "Workflow steps" : null;
                case "workflows-add", "workflows-add-more" -> workflows ? "Add to Workflows" : null;
                case WORKFLOWS_AUTOMATION_DRAFT -> "New automation";
                case WORKFLOWS_CLOCK -> "Clock alarms";
                case "workflows-filters" -> "Filter workflows";
                case REMINDERS_SORT_FILTER -> "Sort and filter";
                case REMINDERS_TASK_LIST -> "List";
                case REMINDERS_SEARCH -> SEARCH_REMINDERS;
                case "workflows-step-input-options" -> "Input from";
                case "workflows-step-operation-options" -> "Step";
                case "workflows-save-review" -> "Review workflow";
                case "workflows-generated-draft" -> "Generated workflow draft";
                case "workflows-drafting" -> "Drafting workflow";
                case "workflows-run-details" -> "Run details";
                case "workflows-digests" -> "Scheduled digests";
                case "workflows-digest-draft" -> "Schedule digest";
                case "settings-display" -> "Display";
                default -> settingsTitle == null ? mediaInfoTitle : settingsTitle;
            };
            Set<String> ids = new HashSet<>();
            Set<String> labels = new HashSet<>();
            List<Control> allowed = new ArrayList<>();
            String searchField = listSearchField(profile, layer);
            boolean hasCameraCapture = false;
            boolean hasSelfTimer = false;
            boolean hasSelectedTab = false;
            var singleRemindersRows = EnumSet.noneOf(RemindersMenuRow.class);
            var clockRows = clockTimers || clockAlarms ? new ClockRows() : null;
            boolean videoSoundSeen = false;
            int scannerControls = 0;
            int browserTabPositions = 0;
            int photoMediaPositions = 0;
            int lastEmail = 0;
            int lastMapResult = 0;
            int lastEvent = 0;
            int lastInvitation = 0;
            int lastListChoice = 0;
            for (int index = 0; index < controls.length(); index++) {
                JSONObject control = controls.optJSONObject(index);
                if (control == null || !(control.opt("role") instanceof String role) || !ROLES.contains(role)
                    || !(control.opt("label") instanceof String label) || label.isBlank() || label.length() > 120
                    || !labels.add(("field".equals(role) ? "field " : "press ") + label)) return null;
                String id = control.opt(ID) instanceof String value ? value : null;
                boolean selectedTab = "tab".equals(role) && control.has(VALUE);
                if (selectedTab) {
                    if (hasSelectedTab || control.length() != 3 || !"selected".equals(control.opt(VALUE))
                        || !APP_ACTION.equals(profile.carrier()) || !layer.startsWith(profile.app().id() + "-")
                        || !PUBLIC_TAB_SELECTIONS.getOrDefault(layer, Set.of()).contains(label)) return null;
                    hasSelectedTab = true;
                }
                boolean namedButton = id != null && control.length() == 3 && "button".equals(role);
                if (listSearchLabel(profile, layer, label) && (searchField == null || id == null || control.length() != 3
                    || !(searchField.equals(label) && "field".equals(role) || namedButton && LIST_SEARCH_CLEARS.contains(label)))) return null;
                if ((slackApp || telegramApp) && "Try again".equalsIgnoreCase(label.strip())
                    || (slackApp || telegramApp || VIEW.equals(profile.app().id())) && "Reconnect".equalsIgnoreCase(label.strip())) return null;
                if (CARRIER_SETUP.equals(label) && !(namedButton && "settings-general".equals(layer)
                    && "settings".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier()))) return null;
                if (label.stripLeading().regionMatches(true, 0, MAPS_RESULT_PREFIX, 0, MAPS_RESULT_PREFIX.length())) {
                    var row = MAPS_RESULT.matcher(label);
                    if (!mapsSearch || !namedButton || !row.matches()) return null;
                    int position = Integer.parseInt(row.group(1));
                    if (position <= lastMapResult) return null;
                    lastMapResult = position;
                }
                if ("Voicemail".equals(label) && (!opensVoicemail(profile, layer, role, label) || id == null || control.length() != 3)) return null;
                if ("Photo actions".equals(label) && !(photos && namedButton
                    && ("photos-still-viewer".equals(layer) || "photos-clip-viewer".equals(layer)))) return null;
                boolean slackHeader = "Slack options".equals(label) || slackApp && "New message".equals(label);
                if (slackHeader && !(slackSections && namedButton)) return null;
                if (slackNewDm) {
                    if (id == null || control.length() != 3 || !role.equals(SLACK_NEW_DM_ROLES.get(label))) return null;
                } else if (slackApp && SLACK_NEW_DM_ROLES.containsKey(label)) return null;
                if ("Telegram options".equals(label) && !(telegramList && namedButton)) return null;
                boolean slackTool = "Conversation options".equals(label) || "Conversation info".equals(label);
                if (slackTool && !(slack && "slack-composer".equals(layer) && namedButton)) return null;
                if (slackInfo != "Close channel info".equals(label) || (slackInfo && !namedButton)) return null;
                if ("Attach media".equals(label) && !(composerBack != null && namedButton)) return null;
                if (chatAttachments != "Close attachments".equals(label) || (chatAttachments && !namedButton)) return null;
                if ("Message attachments".equals(label) && !(messageConversation && namedButton)) return null;
                if (messageAttachments != "Close message attachments".equals(label) || (messageAttachments && !namedButton)) return null;
                if (fileDetails && !("button".equals(role) && "Close details".equals(label))) return null;
                if ("Close add city".equals(label) && !cityPicker) return null;
                if (fileFilter && !("field".equals(role) && "Filter".equals(label))
                    && !("button".equals(role) && ("Close filter controls".equals(label) || "Apply filter".equals(label)))) return null;
                if (browserAddress && !("field".equals(role) && "Address".equals(label))
                    && !("button".equals(role) && ("Clear address".equals(label) || "Cancel editing".equals(label)))) return null;
                if (label.stripLeading().regionMatches(true, 0, NOTE_POSITION, 0, NOTE_POSITION.length())
                    && (!opensNotePosition(profile, layer, role, label) || id == null || control.length() != 3)) return null;
                boolean browserPositionLabel = label.stripLeading().regionMatches(true, 0, BROWSER_TAB_POSITION, 0, BROWSER_TAB_POSITION.length());
                if (browserSwitcher && !browserPositionLabel && !("button".equals(role) && ("Back to page".equals(label) || "New tab".equals(label)))) return null;
                if (browserMenu && !("button".equals(role) && ("Close menu".equals(label) || "New tab".equals(label) || "Find in page".equals(label)
                    || "Library, bookmarks and history".equals(label)))) return null;
                boolean browserFindStep = browser && BROWSER_FIND_STEPS.contains(label);
                if (browserFind && !("field".equals(role) && "Find in page".equals(label))
                    && !("button".equals(role) && "Close find in page".equals(label)) && !browserFindStep) return null;
                if (browserLibrary && !("tab".equals(role) && BROWSER_LIBRARY_TABS.contains(label))
                    && !("button".equals(role) && ("Back to page".equals(label) || "Retry".equals(label)))) return null;
                if (calendarNewEvent && switch (label) {
                    case "Once", "Daily", "Weekdays", "Weekly", "This phone's calendar" -> !"toggle".equals(role);
                    default -> false;
                }) return null;
                if (remindersOverview && ((SEARCH_REMINDERS.equals(label) && !"field".equals(role))
                    || ("Clear".equals(label) && !"button".equals(role)))) return null;
                if (!voicemailPlayback && "phone".equals(profile.app().id()) && ("Play".equals(label) || "Pause".equals(label))) return null;
                if (closeMediaInfo != null && !("button".equals(role) && closeMediaInfo.equals(label))) return null;
                boolean runPosition = readsWorkflowRunPosition(profile, layer, role, label);
                if (label.stripLeading().regionMatches(true, 0, WORKFLOWS_ROUTINE_POSITION, 0, WORKFLOWS_ROUTINE_POSITION.length())
                    && (!workflows || !isWorkflowRoutinePosition(layer, role, label) || control.length() != 3 || id == null)) return null;
                boolean editSteps = "Edit steps".equals(label);
                if (editSteps && (!(runHistory || routineDetail) || !"button".equals(role) || control.length() != 3 || id == null)) return null;
                boolean detailNavigation = "Workflow actions".equals(label) || "Back to workflows".equals(label);
                if (detailNavigation && (!routineDetail || !"button".equals(role) || control.length() != 3 || id == null)) return null;
                if (routineDetail && !editSteps && !detailNavigation) return null;
                if (runHistory && !editSteps && !runPosition && !("button".equals(role) && "More history".equals(label))) return null;
                if (label.regionMatches(true, 0, WORKFLOWS_RUN_POSITION, 0, WORKFLOWS_RUN_POSITION.length())
                    && (!runPosition || control.length() != 3)) return null;
                if (runDetails && !("button".equals(role) && "Done".equals(label))
                    && !retriesWorkflowRun(profile, layer, role, label)) return null;
                boolean disabled = Boolean.TRUE.equals(control.opt("disabled"));
                String consequence = control.opt("consequence") instanceof String value ? value : null;
                boolean filterChip = messagesApp && messageFilterChip(role, label);
                boolean messageFilter = messagesThreads && filterChip;
                if (filterChip && (!messagesThreads || disabled || consequence != null || control.has(VALUE))) return null;
                if (messagesApp && "Close search".equals(label) && !messagesSearch) return null;
                boolean emailPosition = opensInboxEmail(profile, layer, role, label);
                if (emailPosition) {
                    if (control.length() != 4 || id == null || !"destructive".equals(consequence)) return null;
                    int position = Integer.parseInt(label.substring(INBOX_EMAIL_POSITION.length() + 1));
                    if (position <= lastEmail) return null;
                    lastEmail = position;
                } else if (label.stripLeading().regionMatches(true, 0, INBOX_EMAIL_POSITION, 0, INBOX_EMAIL_POSITION.length())) return null;
                if (inboxList && !emailPosition && !(namedButton && INBOX_LIST_BUTTONS.contains(label))
                    && !readsInboxFolder(profile, layer, role, label)) return null;
                if ("inbox".equals(profile.app().id())) {
                    String readerLayer = inboxReaderLayer(label);
                    if ((inboxMessage || inboxMessageActions || readerLayer != null) && (!namedButton || !layer.equals(readerLayer))) return null;
                }
                if (workflowActions && (!"button".equals(role) || control.length() != 3 || switch (label) {
                    case "Change" -> id == null;
                    case "Remove workflow" -> id != null || !"destructive".equals(consequence);
                    default -> true;
                })) return null;
                if (workflowRename && (control.length() != (WORKFLOWS_RENAME_EDITED.equals(layer) ? 4 : 3)
                    || id == null || !workflowRenameControl(role, label))) return null;
                if (workflows && ((!workflowActions && ("Change".equals(label) || "Remove workflow".equals(label)))
                    || (!workflowRename && "Workflow name".equals(label)))) return null;
                if (browserFailed && (!"button".equals(role) || !"Edit address".equals(label) || id == null || control.length() != 3)) return null;
                if (browserPositionLabel && (!opensBrowserTabPosition(profile, layer, role, label)
                    || control.length() != 3 || id == null || ++browserTabPositions > MAX_BROWSER_OTHER_TABS)) return null;
                if (label.stripLeading().regionMatches(true, 0, CALENDAR_EVENT_POSITION, 0, CALENDAR_EVENT_POSITION.length())) {
                    if (!calendarList(profile, layer) || !namedButton || !isCalendarEventPosition(role, label)) return null;
                    int position = Integer.parseInt(label.substring(CALENDAR_EVENT_POSITION.length() + 1));
                    if (position <= lastEvent) return null;
                    lastEvent = position;
                }
                if (label.stripLeading().regionMatches(true, 0, CALENDAR_INVITATION_POSITION, 0, CALENDAR_INVITATION_POSITION.length())) {
                    var row = CALENDAR_INVITATION_POSITION_LABEL.matcher(label);
                    if (!signedCalendarApp(profile) || !"calendar-day".equals(layer) || !namedButton || !row.matches()) return null;
                    int position = Integer.parseInt(row.group(1));
                    if (position <= lastInvitation) return null;
                    lastInvitation = position;
                }
                if (label.stripLeading().regionMatches(true, 0, RESUME_EVENT_DRAFT, 0, RESUME_EVENT_DRAFT.length())
                    && (!resumesCalendarEventDraft(profile, layer, role, label) || control.length() != 3 || id == null)) return null;
                boolean reminderPosition = opensReminderPosition(profile, layer, role, label);
                if (pickingList) {
                    if (reminderPosition) {
                        if (control.length() != 4 || id == null || !"destructive".equals(consequence)) return null;
                        int position = Integer.parseInt(label.substring(SELECT_REMINDER_LIST.length() + 1));
                        if (position <= lastListChoice) return null;
                        lastListChoice = position;
                    } else if (!namedButton || !"Back".equals(label)) return null;
                } else if (label.stripLeading().regionMatches(true, 0, SELECT_REMINDER_LIST, 0, SELECT_REMINDER_LIST.length())) return null;
                if ((label.stripLeading().regionMatches(true, 0, REMINDER_POSITION, 0, REMINDER_POSITION.length())
                    || label.stripLeading().regionMatches(true, 0, REMINDER_LIST_POSITION, 0, REMINDER_LIST_POSITION.length()))
                    && (!reminderPosition || control.length() != 3 || id == null)) return null;
                if (remindersSearch && (control.length() != 3 || id == null || disabled || consequence != null
                    || !(reminderPosition || remindersSearchField(role, label)
                        || "button".equals(role) && ("Clear".equals(label) || "New reminder".equals(label))))) return null;
                boolean openPhotoAlbum = opensBuiltInPhotoAlbum(profile, layer, role, label);
                if (PHOTO_BUILT_IN_ALBUMS.stream().anyMatch(label::equalsIgnoreCase)
                    && (!openPhotoAlbum || control.length() != 3 || id == null || disabled || consequence != null)) return null;
                boolean photoPosition = label.stripLeading().regionMatches(true, 0, PHOTO_MEDIA_POSITION, 0, PHOTO_MEDIA_POSITION.length());
                if (photoPosition) {
                    if (!namedButton || !opensPhotoGridMedia(profile, layer, role, label)) return null;
                    photoMediaPositions++;
                }
                if ((VIDEO_POSITION.equalsIgnoreCase(label.strip()) || "photos-clip-viewer".equals(layer) && "field".equals(role))
                    && (!videoPositionField(profile, layer, role, label) || control.length() != 3 || id == null)) return null;
                if (MUTE_VIDEO.equalsIgnoreCase(label) || UNMUTE_VIDEO.equalsIgnoreCase(label)) {
                    if (videoSoundSeen || !photos || !"photos-clip-viewer".equals(layer) || !"toggle".equals(role)
                        || !(MUTE_VIDEO.equals(label) || UNMUTE_VIDEO.equals(label)) || control.length() != 3 || id == null) return null;
                    videoSoundSeen = true;
                }
                if (alarmPicker != null) {
                    if (control.length() != 3 || id == null || !alarmPicker.accepts(role, label)) return null;
                } else if (label.stripLeading().regionMatches(true, 0, "Close ", 0, 6)
                    && CLOCK_ALARM_PICKERS.values().stream().anyMatch(picker -> picker.closeLabel().equalsIgnoreCase(label.strip()))) return null;
                if (CLOCK_OPTIONS_LABEL.equalsIgnoreCase(label.strip()) && (!namedButton || !opensClockOptions(profile, layer, role, label))) return null;
                if (clockSelectionAction != null) {
                    if (!namedButton || !clockSelectionAction.equals(label)) return null;
                } else if (clock && ("Select".equalsIgnoreCase(label.strip()) || "Done".equalsIgnoreCase(label.strip())
                    || "Delete selected".equalsIgnoreCase(label.strip()))) return null;
                boolean cityResult = label.regionMatches(true, 0, CLOCK_CITY_RESULT_PREFIX, 0, CLOCK_CITY_RESULT_PREFIX.length());
                if (cityResult && (!addsClockCity(layer, role, label) || control.length() != 3 || id == null
                    || disabled || consequence != null)) return null;
                boolean cityOptions = label.regionMatches(true, 0, CLOCK_CITY_OPTIONS_PREFIX, 0, CLOCK_CITY_OPTIONS_PREFIX.length());
                if (cityOptions && (!signedClock || !opensClockCityOptions(layer, role, label) || control.length() != 3 || id == null)) return null;
                if (cityOptionsMenu) {
                    if (!"button".equals(role) || control.length() != 3 || disabled) return null;
                    if (REMOVE_CLOCK_CITY.equals(label) ? id != null || !"destructive".equals(consequence)
                        : id == null || !CLOCK_CITY_MOVES.contains(label)) return null;
                } else if (clock && ("Move up".equalsIgnoreCase(label) || "Move down".equalsIgnoreCase(label)
                    || REMOVE_CLOCK_CITY.equalsIgnoreCase(label))) return null;
                if (clock && !clockTimers && alarmPicker == null && CLOCK_TIMER_PRESETS.contains(label)) return null;
                if (clockRows != null && !validClockTabControl(control, role, label, id, clockTimers, clockRows)) return null;
                if (clockRows == null && CLOCK_ROW_LABEL.matcher(label).matches()) return null;
                if ("Edit alarm".equals(label) && !clockAlarms) return null;
                if ("clock".equals(profile.app().id()) && ("Pause".equals(label) || "Resume".equals(label)) && !clockTimers
                    && !"clock-stopwatch".equals(layer)) return null;
                if (remindersSortFilter) {
                    var row = RemindersMenuRow.of(label);
                    if (row == null || disabled || consequence != null || !row.admits(role, id, singleRemindersRows)) return null;
                }
                if ("Input from".equals(label) && (!workflows || !"workflows-step-draft".equals(layer)
                    || !"field".equals(role) || disabled || consequence != null || id == null)) return null;
                if ("Review workflow".equals(label) && (!workflows || !"workflows-step-draft".equals(layer)
                    || !"button".equals(role) || disabled || consequence != null || id == null)) return null;
                if (workflowsReview && (!"button".equals(role) || disabled || switch (label) {
                    case "Cancel" -> consequence != null || id == null;
                    case "Save workflow" -> !"outward".equals(consequence) || id != null;
                    default -> true;
                })) return null;
                if ("Save workflow".equals(label) && !workflowsReview) return null;
                if (workflowsGenerated && (!"button".equals(role) || switch (label) {
                    case "Discard" -> consequence != null || (id != null && disabled);
                    case "Use draft" -> !"destructive".equals(consequence) || id != null || disabled;
                    default -> true;
                })) return null;
                if ("Use draft".equals(label) && !workflowsGenerated) return null;
                if (workflowsDrafting && (!"button".equals(role) || !"Cancel".equals(label) || consequence != null
                    || id == null || disabled)) return null;
                String workflowListActionLayer = switch (label) {
                    case "Refresh list", "Close filters" -> "workflows-filters";
                    case "Retry workflows" -> "workflows-list";
                    default -> null;
                };
                if (workflowListActionLayer != null && (!workflows || !workflowListActionLayer.equals(layer) || !"button".equals(role)
                    || disabled || consequence != null || id == null)) return null;
                if (workflows) {
                    boolean stepOrdinal = WORKFLOW_STEP_ORDINAL.matcher(label).matches();
                    if (workflowsInput ? !stepOrdinal || !"option".equals(role) || disabled || consequence != null || id == null : stepOrdinal) return null;
                    boolean stepOperation = "option".equals(role) && WORKFLOW_STEP_OPERATIONS.contains(label);
                    if (workflowsOperation) {
                        if (!stepOperation || consequence != null || (id != null && (disabled || !WORKFLOW_STEP_PRESSES.contains(label)))) return null;
                    } else if ("workflows-filters".equals(layer) && "Reminders".equals(label)) {
                        if (!"option".equals(role) || disabled || consequence != null) return null;
                    } else if (stepOperation) return null;
                }
                if ("Close list editor".equals(label) && (!"reminders".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier())
                    || !"reminders-list-draft".equals(layer) || !"button".equals(role) || disabled || consequence != null || id == null)) return null;
                if ("Focus at center".equalsIgnoreCase(label.strip()) && !"Focus at center".equals(label)) return null;
                boolean selfTimer = label.stripLeading().regionMatches(true, 0, "Self-timer", 0, "Self-timer".length());
                if (selfTimer) {
                    if (hasSelfTimer || !("Self-timer off".equals(label) || "Self-timer 3s".equals(label)
                        || "Self-timer 10s".equals(label))) return null;
                    hasSelfTimer = true;
                }
                if ((selfTimer || "Dismiss camera message".equals(label) || "Focus at center".equals(label))
                    && (!"camera".equals(profile.app().id()) || !APP_ACTION.equals(profile.carrier())
                        || !AlphaCameraCaptureHandoff.CAMERA_PACKAGE.equals(profile.app().applicationId())
                        || !"camera-mode".equals(layer) || !namedButton)) return null;
                if ("Open last photo".equalsIgnoreCase(label) || "Open last video".equalsIgnoreCase(label)) {
                    if (hasCameraCapture || AlphaCameraCaptureHandoff.kindFor(profile, layer, role, label) == null
                        || control.length() != 3 || id == null || disabled || consequence != null) return null;
                    hasCameraCapture = true;
                }
                boolean scannerMove = reviewsFilesScannerMove(profile, layer, role, label);
                if (label.regionMatches(true, 0, SCAN_MOVE_PREFIX, 0, SCAN_MOVE_PREFIX.length()) && !scannerMove) return null;
                if (scanDocument && !scannerMove && ++scannerControls > 41) return null;
                String requiredReview = ownerReviewConsequence(profile, layer, role, label);
                if (inboxResponse != null && (id == null || requiredReview == null)) return null;
                if ("inbox".equals(profile.app().id()) && !inboxDraft && inboxDraftField(role, label)) return null;
                boolean alarmReview = savedAlarm && control.length() == 3 && clockAlarmReviewControl(role, label, id, consequence, disabled);
                boolean photoTools = id != null && "button".equals(role) && "Photos tools".equals(label);
                boolean photoTab = "tab".equals(role) && PHOTO_SECTION_TABS.contains(label) && consequence == null;
                boolean clearPhotoFilter = id != null && !disabled && consequence == null && clearsPhotoFilter(profile, layer, role, label);
                boolean slackSearch = id != null && !disabled && consequence == null && readsSlackSearch(profile, layer, role, label);
                boolean slackSection = "tab".equals(role) && !disabled && consequence == null && SLACK_LIST_FILTERS.contains(label);
                boolean telegramListRead = id != null && !disabled && consequence == null && readsTelegramList(profile, layer, role, label);
                boolean telegramListFilter = "tab".equals(role) && !disabled && consequence == null && TELEGRAM_LIST_FILTERS.contains(label);
                boolean opensTelegramChat = telegram && telegramList && id != null && !disabled && consequence == null
                    && "button".equals(role) && "New chat".equals(label);
                boolean telegramChatDraft = telegram && telegramNewChat && id != null && !disabled && consequence == null
                    && ("field".equals(role) && "Username or phone number".equals(label) || "button".equals(role) && "Close new chat".equals(label));
                boolean closesTelegramProfile = telegram && telegramProfile && id != null && !disabled && consequence == null
                    && "button".equals(role) && "Close profile".equals(label);
                boolean closesTelegramFile = telegram && telegramFile && id != null && !disabled && consequence == null
                    && "button".equals(role) && "Close file".equals(label);
                boolean closesWorkflowClock = workflows && workflowsClock && id != null && !disabled && consequence == null
                    && "button".equals(role) && "Close Clock".equals(label) && !control.has("value");
                boolean fillsWorkflowClock = id != null && !disabled && consequence == null && !control.has("value")
                    && workflowClockField(profile, layer, role, label);
                boolean picksWorkflowClockKind = workflows && workflowsClock && "toggle".equals(role)
                    && WORKFLOWS_CLOCK_KINDS.contains(label) && id != null && !disabled && consequence == null && !control.has("value");
                String repeatValue = workflows && workflowsClock && control.opt("value") instanceof String choice
                    && ("on".equals(choice) || "off".equals(choice)) ? choice : null;
                boolean repeatsWorkflowDay = workflows && workflowsClock && "toggle".equals(role)
                    && WORKFLOWS_REPEAT_DAYS.contains(label) && id != null && !disabled && consequence == null
                    && (!control.has("value") || repeatValue != null);
                String wireValue = selectedTab ? "selected" : repeatsWorkflowDay ? repeatValue : null;
                boolean chatBack = composerBack != null && id != null && "button".equals(role) && composerBack.equals(label);
                boolean chatTools = (telegram && id != null && "button".equals(role) && telegramChatTools(layer, label))
                    || slackTool || "Attach media".equals(label);
                boolean notesMore = (notesEditor(profile, layer) || notesDetail || notesChecklist) && "More".equals(label) && "button".equals(role)
                    && id != null && !disabled && consequence == null;
                boolean notesDone = finishesNotesEditor(profile, layer, role, label);
                boolean notesAdd = addsNotesChecklistItem(profile, layer, role, label);
                boolean notesTitle = notesChecklistTitle(profile, layer, role, label);
                boolean notesItemField = editsNotesChecklistItem(profile, layer, role, label);
                boolean notesItemTick = ticksNotesChecklistItem(profile, layer, role, label);
                boolean checklistBack = leavesNotesChecklist(profile, layer, role, label);
                boolean checklistFormat = convertsNotesChecklist(profile, layer, role, label);
                boolean textFormat = convertsNotesText(profile, layer, role, label);
                boolean notesPlay = startsNotesRecording(profile, layer, role, label) && id != null && !disabled && consequence == null;
                boolean notesOpenTranscript = (notesVoice || notesVoicePlayback) && "button".equals(role) && "Review transcript".equals(label)
                    && id != null && !disabled && consequence == null;
                boolean recognitionButton = "Generate transcript".equals(label) || "Try again".equals(label);
                boolean notesStartTranscript = notesVoice && recognitionButton && "button".equals(role)
                    && id != null && !disabled && consequence == null;
                boolean notesRetryEarlier = notesPreviousFailed && "Try again".equals(label) && "button".equals(role)
                    && id != null && !disabled && consequence == null;
                String clipControlLayer = "Close video editor".equals(label) ? "photos-clip-editor" : playbackLayer(label);
                String clipEditRole = clipEditRole(label);
                if (control.length() != 2 + (disabled ? 1 : 0) + (consequence == null ? 0 : 1) + (id == null ? 0 : 1)
                    + (wireValue == null ? 0 : 1)
                    || (notesOptions && (id == null || disabled || consequence != null || !("button".equals(role)
                        && ("New folder".equals(label) || "Rename folder".equals(label) || "Recently deleted".equals(label)
                            || "Previous notes".equals(label) || "Select".equals(label)))))
                    || (VIEW.equals(profile.app().id()) && "Previous notes".equals(label) && !notesOptions)
                    || (notesEditorActions && (id == null || disabled || consequence != null || !"button".equals(role) || !"Share note".equals(label)))
                    || (notesSelection && (id == null || disabled || consequence != null || !"button".equals(role) || !"Done".equals(label)))
                    || ((notesShare || (VIEW.equals(profile.app().id()) && "Close share".equals(label)))
                        && (!notesShare || id == null || disabled || consequence != null || !"button".equals(role) || !"Close share".equals(label)))
                    || (((notesVoicePlayback && !notesOpenTranscript) || (VIEW.equals(profile.app().id()) && "Stop recording playback".equals(label)))
                        && (id == null || disabled || consequence != null || !stopsNotesRecording(profile, layer, role, label)))
                    || ((notesTranscribing || VIEW.equals(profile.app().id()) && "Cancel transcription".equals(label))
                        && (!notesTranscribing || id == null || disabled || consequence != null || !"button".equals(role) || !"Cancel transcription".equals(label)))
                    || (notesCancelReview && (id == null || disabled || consequence != null || !"button".equals(role) || !"Cancel".equals(label)))
                    || (notesActiveRecorder && (id == null || disabled || consequence != null || !"button".equals(role)
                        || !("Pause".equals(label) || "Resume".equals(label))))
                    || (notesRecorderReview && (id == null || disabled || consequence != null || !"button".equals(role) || !"Keep".equals(label)))
                    || (((notesChecklist && !notesMore && !notesDone && !notesAdd && !notesTitle && !notesItemField && !notesItemTick && !checklistBack && !checklistFormat)
                        || (VIEW.equals(profile.app().id()) && "New item".equals(label)))
                        && (id == null || disabled || consequence != null || !notesChecklistItem(profile, layer, role, label)))
                    || ((checklistBack || checklistFormat || notesItemTick) && (id == null || disabled || !"destructive".equals(consequence)))
                    || ((notesTitle || notesItemField) && (id == null || disabled || !"outward".equals(consequence)))
                    || ((notesAdd || (VIEW.equals(profile.app().id()) && "Add item".equals(label)))
                        && (!notesAdd || id != null || disabled || !"outward".equals(consequence)))
                    || ((textFormat || (VIEW.equals(profile.app().id()) && "Turn into checklist".equals(label)))
                        && (!textFormat || id != null || disabled || !"outward".equals(consequence)))
                    || ((notesEditor(profile, layer) || notesChecklist) && "Done".equals(label)
                        && (!notesDone || id == null || disabled || !"destructive".equals(consequence)))
                    || (notesFolderRename && (id == null || !("field".equals(role) && "Folder name".equals(label)
                        || "button".equals(role) && "Cancel".equals(label))))
                    || (VIEW.equals(profile.app().id()) && "Play recording".equals(label) && !notesPlay)
                    || (VIEW.equals(profile.app().id()) && "Review transcript".equals(label) && !notesOpenTranscript)
                    || (VIEW.equals(profile.app().id()) && recognitionButton && !notesStartTranscript && !notesRetryEarlier)
                    || (notesPreviousFailed && !notesRetryEarlier && (id == null || disabled || consequence != null
                        || !"button".equals(role) || !"Return to Notes".equals(label)))
                    || (notesBack != null && !notesMore && !notesPlay && !notesOpenTranscript && !notesStartTranscript && (id == null || !"button".equals(role) || !notesBack.equals(label)
                        || (notesDetail && (disabled || consequence != null))))
                    || (VIEW.equals(profile.app().id()) && "More".equals(label) && !notesMore)
                    || (VIEW.equals(profile.app().id()) && "Clear filter".equals(label)
                        && (!ACTION.equals(profile.carrier()) || !"notes-list".equals(layer) || !"button".equals(role)
                            || id == null || disabled || consequence != null))
                    || (fileTrash && (id == null || !"button".equals(role) || !"Files".equals(label)))
                    || (fileTrashCancel && (id == null || disabled || consequence != null || !"button".equals(role) || !"Cancel".equals(label)))
                    || (fileSelection && (id == null || disabled || consequence != null || !"button".equals(role)
                        || !("Cancel selection".equals(label) || "Select all".equals(label) || (singleFileSelection && ("Rename".equals(label) || "Details".equals(label))))))
                    || (fileSelectedDetails && (id == null || disabled || consequence != null || !"button".equals(role) || !"Close details".equals(label)))
                    || ((fileShare || files && "Close share".equals(label))
                        && (!fileShare || control.length() != 3 || id == null || disabled || consequence != null
                            || !"button".equals(role) || !"Close share".equals(label)))
                    || (scannerTitle != null && (id == null || disabled || !"button".equals(role)
                        || (scannerMove ? control.length() != 4 || !"destructive".equals(consequence)
                            : consequence != null || !("Searchable PDF".equals(label) || correctsScannerPage(layer, label)
                                || reviewsScannerLinks(layer, label) || readsScannerPage(layer, label)
                                || controls.length() == 1 && navigatesFilesScanner(profile, layer, role, label)))))
                    || (fileScanCorrection && (id == null || disabled || consequence != null
                        || !"button".equals(role) || !scannerCorrectionButton(label)))
                    || (fileScannedLinks && (id == null || disabled || consequence != null || !"button".equals(role) || !"Close links".equals(label)))
                    || ((fileSearchableReview || photoSearchableReview) && (id == null || disabled || consequence != null
                        || !(index == 0 ? "button".equals(role) && "Cancel searchable PDF".equals(label) : scannerLine(profile, layer, role, label))))
                    || (fileDestinationFolderDraft && (id == null || disabled || consequence != null
                        || !(index == 0 && "field".equals(role) && "Name".equals(label) || index == 1 && "button".equals(role) && "Cancel".equals(label))))
                    || (files && ("Cancel selection".equals(label) || "Select all".equals(label)) && !fileSelection)
                    || (browserFindStep && (controls.length() != 4 || id == null || disabled || consequence != null
                        || !stepsBrowserFind(profile, layer, role, label)))
                    || (files && ("Refresh".equals(label) || "Retry".equals(label))
                        && (id == null || disabled || consequence != null || !refreshesFiles(profile, layer, role, label)))
                    || (files && ("Scan document".equals(label) || "Close document".equals(label))
                        && (id == null || disabled || consequence != null || !navigatesFilesScanner(profile, layer, role, label)))
                    || (files && label != null && CORRECT_SCANNER_PAGE.matcher(label).matches() && !correctsScannerPage(layer, label))
                    || (files && label != null && READ_SCANNER_PAGE.matcher(label).matches() && !readsScannerPage(layer, label))
                    || (files && label != null && REVIEW_SCANNER_LINKS.matcher(label).matches() && !reviewsScannerLinks(layer, label))
                    || (files && "Close links".equals(label) && !fileScannedLinks)
                    || (files && (filesPlaybackLabel(label) || MUTE_AUDIO.equalsIgnoreCase(label) || UNMUTE_AUDIO.equalsIgnoreCase(label)))
                    || (files && scannerCorrectionButton(label) && !fileScanCorrection)
                    || ("Retry map".equals(label) && (!maps(profile) || !"maps-browse".equals(layer)
                        || !"button".equals(role) || id == null || disabled || consequence != null))
                    || ("Recenter".equalsIgnoreCase(label.strip())
                        && (!"Recenter".equals(label) || !mapsSurface(profile, layer) || !namedButton))
                    || ((mapsShare || mapsPlace && ("Back".equals(label) || "Share".equals(label))) && !namedButton)
                    || ("Map credits".equals(label) && (!maps(profile) || !("maps-browse".equals(layer) || mapsSearch || mapsPlace || mapsCredits)
                        || ((mapsSearch || mapsPlace) && control.length() != 3)
                        || !"button".equals(role) || id == null || disabled || consequence != null))
                    || (files && "Browse storage".equals(label) && (!fileOptions || id == null || disabled || consequence != null || !"button".equals(role)))
                    || (hasFilesLibraryPositionPrefix(label)
                        && (control.length() != 3 || id == null || disabled || consequence != null || !readsFilesLibraryPosition(profile, layer, role, label)))
                    || (files && "Select".equals(label) && (!fileOptions || id == null || disabled || consequence != null || !"button".equals(role)))
                    || ((fileDestinationTitle != null || files && "Parent folder".equals(label))
                        && (fileDestinationTitle == null || id == null || disabled || consequence != null
                            || !"button".equals(role) || !("Cancel".equals(label) || readsFilesDestinationParent(profile, layer, role, label))))
                    || (photoAlbum && !photoTools && !photoPosition && (id == null || !"button".equals(role) || !"Back to albums".equals(label)))
                    || (photoSections && !(photoTools || photoTab || clearPhotoFilter || openPhotoAlbum || photoPosition))
                    || (photoLibrary && !(photoTools || clearPhotoFilter || photoPosition))
                    || (photosApp && "Clear filter".equals(label) && !clearPhotoFilter)
                    || (photoSelectionTools && (id == null || !"button".equals(role) || !"Select".equals(label)))
                    || ((photoSelection || photoSelectedItems || photoAlbumChooser) && (id == null || !"button".equals(role) || !photoSelectionControl(layer, label)))
                    || (photoAlbumTools && (id == null || !"button".equals(role) || !"New album".equals(label)))
                    || (photoRenameTools && (id == null || !"button".equals(role) || !("Select".equals(label) || "Rename album".equals(label))))
                    || (photoName && (id == null || !("field".equals(role) && "Album name".equals(label))
                        && !("button".equals(role) && "Cancel".equals(label))))
                    || (photoCrop && (id == null || !cropControl(role, label)))
                    || (clipEditRole != null && (!photos || !"photos-clip-editor".equals(layer)
                        || !clipEditRole.equals(role) || consequence != null || wireValue != null
                        || (disabled ? !"field".equals(role) || id != null : id == null)))
                    || (photoScanText && (id == null || disabled || consequence != null || !photoScanTextControl(role, label)))
                    || (photos && photoScanTextControl(role, label) && !photoScanText)
                    || (photos && "Cancel searchable PDF".equals(label) && !photoSearchableReview)
                    || ((photosApp || photoClip) && clipControlLayer != null
                        && (!photos || !clipControlLayer.equals(layer) || id == null || !"button".equals(role)))
                    || (inboxAttachment && (id == null || disabled || consequence != null || !"button".equals(role) || !"Close".equals(label)))
                    || (inboxSearch && !emailPosition && (id == null || disabled || consequence != null
                        || !("button".equals(role) && ("Back to inbox".equals(label) || "Clear search".equals(label))
                        || "field".equals(role) && "Search mail".equals(label))))
                    || ("inbox".equals(profile.app().id()) && "Clear search".equals(label) && !inboxSearch)
                    || ("inbox".equals(profile.app().id()) && "Load more".equals(label)
                        && (id == null || disabled || consequence != null || !loadsMoreInbox(profile, layer, role, label)))
                    || ("inbox".equals(profile.app().id()) && inboxPrimaryFolder(label)
                        && (id == null || disabled || consequence != null || !readsInboxFolder(profile, layer, role, label)))
                    || (inboxFolders && (!readsInboxFolder(profile, layer, role, label) || consequence != null || (!disabled && id == null)))
                    || (inboxOptions && (id == null || disabled || consequence != null || !refreshesInbox(profile, layer, role, label)))
                    || (inboxFailedList && (id == null || disabled || consequence != null || !"button".equals(role)
                        || !(refreshesInbox(profile, layer, role, label) || "Compose".equals(label) || "More folders".equals(label)
                            || "Starred, more folders".equals(label) || "All mail, more folders".equals(label)
                            || "Spam, more folders".equals(label) || "Trash, more folders".equals(label))))
                    || ("inbox".equals(profile.app().id()) && "Refresh".equals(label) && !inboxOptions)
                    || ("inbox".equals(profile.app().id()) && "Try again".equals(label) && !inboxFailedList)
                    || ("inbox".equals(profile.app().id()) && "Mail options".equals(label)
                        && (!inbox || !inboxList || id == null || disabled || consequence != null || !"button".equals(role)))
                    || (newMessage && (id == null || !("button".equals(role) && "Back".equals(label)
                        || "field".equals(role) && "To".equals(label) || messageDraftField(profile, layer, role, label)
                        || (!disabled && consequence == null && loadsMoreMessageContacts(profile, layer, role, label)))))
                    || (messagesList && !messageFilter && (disabled || consequence != null || id == null || !"button".equals(role)
                        || !("New message".equals(label) || "Search messages".equals(label) || "Older conversations".equals(label) || "Retry".equals(label))))
                    || (messagesSearch && !messageFilter && (disabled || consequence != null || id == null
                        || !("button".equals(role) && ("Back to messages".equals(label) || "Clear search".equals(label)
                            || "Close search".equals(label) || "Retry".equals(label))
                            || "field".equals(role) && "Search conversations".equals(label))))
                    || ("Older conversations".equals(label) && !loadsOlderConversations(profile, layer, role, label))
                    || ("New message".equals(label) && messages && (!"messages-list".equals(layer) || !"button".equals(role) || id == null))
                    || (messageConversation && (id == null || !("button".equals(role) && "Back".equals(label)
                        || "Message attachments".equals(label)
                        || messageDraftField(profile, layer, role, label))))
                    || (telegramChat && !chatTools)
                    || (telegramMenu && (id == null || !"button".equals(role) || !"Search in chat".equals(label)))
                    || (telegramSearch && (id == null || !("button".equals(role) && ("Close chat search".equals(label) || "Clear chat search".equals(label))
                        || "field".equals(role) && "Search in chat".equals(label))))
                    || (telegramList && !(telegramListFilter || telegramListRead || opensTelegramChat || "Telegram options".equals(label)))
                    || (telegramNewChat && !telegramChatDraft)
                    || (telegramProfile && !closesTelegramProfile)
                    || (telegramApp && "Close profile".equals(label) && !closesTelegramProfile)
                    || (telegramFile && !closesTelegramFile)
                    || (telegramApp && "Close file".equals(label) && !closesTelegramFile)
                    || (workflowsClock && !(picksWorkflowClockKind || repeatsWorkflowDay || fillsWorkflowClock || (index == 0 && closesWorkflowClock)))
                    || (automationDraft && (id == null || requiredReview == null))
                    || (("Clock alarms".equals(label) || "Automation".equals(label))
                        && (!workflows || !("workflows-add".equals(layer) || "workflows-add-more".equals(layer))
                        || !"button".equals(role) || id == null || disabled || consequence != null || control.has("value")))
                    || ("workflows".equals(profile.app().id()) && "Close Clock".equals(label) && !closesWorkflowClock)
                    || ("workflows".equals(profile.app().id()) && workflowClockLabel(label) && !fillsWorkflowClock)
                    || ("workflows".equals(profile.app().id()) && WORKFLOWS_CLOCK_KINDS.contains(label)
                        && (!"Dismiss".equals(label) || "toggle".equals(role)) && !picksWorkflowClockKind)
                    || ("workflows".equals(profile.app().id()) && WORKFLOWS_REPEAT_DAYS.contains(label) && !repeatsWorkflowDay)
                    || (telegramApp && (("New chat".equals(label) && !opensTelegramChat)
                        || (("Username or phone number".equals(label) || "Close new chat".equals(label)) && !telegramChatDraft)))
                    || (telegramApp && ("Search Telegram".equals(label) || "Clear search".equals(label) || "Load more".equals(label)) && !telegramListRead)
                    || (telegramApp && (("Chat options".equals(label) && !chatTools)
                        || (("Close chat search".equals(label) || "Clear chat search".equals(label)) && !telegramSearch)
                        || ("Search in chat".equals(label) && !telegramMenu && !telegramSearch)))
                    || (slackThread && (id == null || !"button".equals(role) || !"Back to channel".equals(label)))
                    || (slackSections && !(slackSection || slackSearch || slackHeader))
                    || (slackApp && ("Search Slack".equals(label) || "Clear search".equals(label)) && !slackSearch)
                    || (cityPicker && (id == null || !("field".equals(role) && "Search cities".equals(label))
                        && !("button".equals(role) && (cityResult || "Clear".equals(label) || "Close add city".equals(label)))))
                    || (browserLibrary && "Retry".equals(label) && id == null)
                    || ("calendar".equals(profile.app().id()) && "Retry".equals(label)
                        && (id == null || disabled || consequence != null || !retriesCalendarDay(profile, layer, role, label)))
                    || ((label.stripLeading().regionMatches(true, 0, CONTACT_POSITION_PREFIX, 0, CONTACT_POSITION_PREFIX.length())
                        || "contacts".equals(profile.app().id()) && CONTACTS_LIST_READS.contains(label))
                        && (control.length() != 3 || id == null || disabled || consequence != null || !readsContactsList(profile, layer, role, label)))
                    || ("Search Maps".equals(label) && (!mapSearchField(profile, layer, role) || id == null || control.length() != 3))
                    || ("maps-browse".equals(layer) && "Search".equals(label) && !namedButton)
                    || (mapsSearch && "Clear search".equals(label) && id == null)
                    || (maps(profile) && MAPS_CATEGORIES.contains(label) && (!mapsSearch || !namedButton))
                    || (MAPS_SEARCH_RESIZES.contains(label) && (!mapsSearch || id == null || control.length() != 3))
                    || ("This phone's calendar".equals(label) && (!calendarNewEvent || id == null))
                    || ("calendar".equals(profile.app().id()) && CALENDAR_EVENT_ALERTS.contains(label)
                        && (!calendarNewEvent || id == null || disabled || consequence != null || !"toggle".equals(role)))
                    || (voicemailPlayback && (id == null || !"button".equals(role) || !("Play".equals(label) || "Pause".equals(label))))
                    || (directions && (id == null || (MAPS_ROUTE_CHOICES.contains(label) && (disabled || consequence != null))))
                    || (savedAlarm && !alarmReview && (id == null || !("button".equals(role)
                        && ("Cancel".equals(label) || CLOCK_ALARM_TIME_STEPS.contains(label)) || "toggle".equals(role) && "Vibrate".equals(label)
                        || savedAlarmLabel(profile, layer, role, label))))
                    || ("clock".equals(profile.app().id()) && "Vibrate".equals(label)
                        && ((!alarmDraft && !savedAlarm) || id == null || disabled || consequence != null || !"toggle".equals(role)))
                    || (settingsTitle != null && (id == null || !"button".equals(role)
                        || ((privacy || "settings-phone".equals(layer) || "settings-carrier".equals(layer)) && control.length() != 3)
                        || !(settingsBack.equals(label) || settingsForward.contains(label))))
                    || ((runHistory || runDetails) && (id == null || disabled || consequence != null))
                    || (digestList && (id == null || !("button".equals(role) && ("Back".equals(label) || "Schedule digest".equals(label)))))
                    || (digestDraft && (id == null || !("field".equals(role) && "Time".equals(label)
                        || "button".equals(role) && "Cancel".equals(label)
                        || "toggle".equals(role) && ("Morning".equals(label) || "Evening".equals(label)))))
                    || ((notesEditor(profile, layer) || composerBack != null) && requiredReview == null && !notesMore && !textFormat && !chatBack && !chatTools)
                    || !mapsControl(profile, layer, role, label)
                    || (consequence != null && !CONSEQUENCES.contains(consequence))
                    || (id != null && (disabled || !Objects.equals(consequence, requiredReview) || id.length() != 36
                        || !UUID.fromString(id).toString().equals(id) || !ids.add(id)))) return null;
                String visibleValue = messageFilter ? (id == null ? "on" : "off")
                    : remindersSortFilter && id == null ? "selected" : wireValue;
                var parsed = new Control(id, role, label, consequence, disabled, visibleValue);
                if (timerDraft && !validTimerDraftControl(parsed)) return null;
                allowed.add(parsed);
            }
            if (lastEvent > 0 && "calendar-search".equals(layer) && !labels.contains("field Search events")) return null;
            if (searchField != null && !labels.contains("field " + searchField)
                && LIST_SEARCH_CLEARS.stream().anyMatch(label -> labels.contains("press " + label))) return null;
            if (labels.contains("field " + VIDEO_POSITION) && labels.contains("press Pause video")) return null;
            if (pickingList && !labels.contains("press Back")) return null;
            if (photoSections && !validPhotoSections(allowed, photoMediaPositions)) return null;
            if (photoLibrary && allowed.size() - photoMediaPositions > 2) return null;
            if (fileDestinationTitle != null && !labels.contains("press Cancel")) return null;
            if (fileSelection && (allowed.stream().noneMatch(control -> "Cancel selection".equals(control.label()))
                || allowed.stream().map(Control::label).distinct().count() != allowed.size())) return null;
            if (fileScanCorrection && (allowed.stream().noneMatch(control -> "Cancel correction".equals(control.label()))
                || allowed.stream().map(Control::label).distinct().count() != allowed.size()
                || allowed.stream().filter(control -> rotatesScannerPage(control.label())).count() > 1)) return null;
            boolean voicePlayOnly = notesVoice && allowed.stream().anyMatch(control -> "Play recording".equals(control.label()))
                && allowed.stream().allMatch(control -> "Play recording".equals(control.label()) || "Review transcript".equals(control.label())
                    || "Generate transcript".equals(control.label()) || "Try again".equals(control.label()));
            if (notesVoice && allowed.stream().filter(control -> "Generate transcript".equals(control.label()) || "Try again".equals(control.label())).count() > 1) return null;
            if (notesDetail && ((!voicePlayOnly && allowed.stream().noneMatch(control -> "Back to notes".equals(control.label())))
                || allowed.stream().map(Control::label).distinct().count() != allowed.size())) return null;
            if (notesVoicePlayback && (allowed.stream().noneMatch(control -> "Stop recording playback".equals(control.label()))
                || allowed.stream().map(Control::label).distinct().count() != allowed.size())) return null;
            if ((notesChecklist || notesPreviousFailed || notesEditor(profile, layer))
                && allowed.stream().map(Control::label).distinct().count() != allowed.size()) return null;
            if (inboxMessage && !labels.contains("press " + INBOX_BACK)) return null;
            if (inboxSearch && (allowed.stream().map(Control::label).distinct().count() != allowed.size()
                || allowed.stream().noneMatch(control -> "Search mail".equals(control.label()))
                || allowed.stream().noneMatch(control -> "Back to inbox".equals(control.label())))) return null;
            if (inboxFailedList && allowed.stream().map(Control::label).distinct().count() != allowed.size()) return null;
            if (telegramSearch && (allowed.stream().map(Control::label).distinct().count() != allowed.size()
                || allowed.stream().noneMatch(control -> "Search in chat".equals(control.label()))
                || allowed.stream().noneMatch(control -> "Close chat search".equals(control.label())))) return null;
            if (telegramList && (allowed.stream().map(Control::label).distinct().count() != allowed.size()
                || labels.contains("press Clear search") && labels.contains("press Telegram options"))) return null;
            if ("maps-browse".equals(layer) && labels.contains("field Search Maps") && !labels.contains("press Search")) return null;
            if (mapsSearch && allowed.stream().filter(control -> MAPS_SEARCH_RESIZES.contains(control.label())).count() > 1) return null;
            if (mapsSearch && (lastMapResult > 0 || labels.contains("press Clear search"))
                && (labels.contains("press Recenter") || allowed.stream().anyMatch(control -> MAPS_CATEGORIES.contains(control.label())))) return null;
            // spec/app/camera/index.md, "Focus is written to the lens one tap at a time, and only for the newest tap"
            if ((hasSelfTimer || labels.contains("press Focus at center")) && labels.contains("press Dismiss camera message")) return null;
            // spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
            if (labels.contains("press Recenter") && (labels.contains("press Retry map")
                || labels.contains("press Raise the search") || labels.contains("press Lower the search"))) return null;
            if (mapsPlace && (labels.contains("press Map credits") || labels.contains("press Back") || labels.contains("press Share"))
                && allowed.stream().noneMatch(control -> "Close place".equals(control.label()) && control.id() != null)) return null;
            if (directions && allowed.stream().filter(control -> MAPS_ROUTE_CHOICES.contains(control.label())).count() > 2) return null;
            if (workflowsClock && !workflowClockDraft(allowed)) return null;
            if (composerBack != null && allowed.stream().noneMatch(control -> "field".equals(control.role()))) return null;
            if (messagesThreads && !validMessagesFilters(allowed, labels)) return null;
            if (messagesSearch && labels.contains("press Close search") && (!labels.contains("field Search conversations")
                || labels.contains("press Clear search") || labels.contains("press Retry"))) return null;
            if (messageConversation && labels.contains("press Message attachments") && !labels.contains("field Message")) return null;
            if (slackSections && labels.contains("press Clear search") && (labels.contains("press Slack options")
                || labels.contains("press New message") || labels.contains("press Unread") || labels.contains("press Mentions"))) return null;
            if (photoCrop && allowed.stream().noneMatch(control -> "Cancel crop".equals(control.label()))) return null;
            if (workflowsReview && allowed.stream().noneMatch(control -> "Cancel".equals(control.label()))) return null;
            return new Offer(revision.longValue(), layer, List.copyOf(allowed), publicTitle);
        } catch (JSONException | IllegalArgumentException invalid) {
            return null;
        }
    }

    // spec/app/messages/index.md, "The filter chip starts a new list at once, the search once typing pauses, and Retry reads it again"
    private static boolean validMessagesFilters(List<Control> controls, Set<String> labels) {
        boolean all = labels.contains("press All");
        boolean unread = labels.contains("press Unread");
        if (!all && !unread) return controls.size() <= 3;
        if (!all || !unread || labels.contains("press Retry")) return false;
        if (controls.stream().filter(control -> control.id() == null).count() != 1) return false;
        return !labels.contains("press Older conversations")
            || controls.stream().anyMatch(control -> "All".equals(control.label()) && control.id() == null);
    }

    private static boolean validPhotoSections(List<Control> controls, int mediaPositions) {
        boolean opensAlbum = controls.stream().anyMatch(control -> PHOTO_BUILT_IN_ALBUMS.contains(control.label()));
        if (mediaPositions > 0) {
            return !opensAlbum && controls.size() - mediaPositions <= 4
                && controls.stream().anyMatch(control -> "Library".equals(control.label()) && control.id() == null && !control.disabled())
                && controls.stream().anyMatch(control -> "Albums".equals(control.label()) && control.id() != null);
        }
        if (!opensAlbum) return controls.size() <= 4;
        return controls.size() <= 7
            && controls.stream().anyMatch(control -> "Albums".equals(control.label()) && control.id() == null && !control.disabled())
            && controls.stream().noneMatch(control -> "Library".equals(control.label()) && control.id() == null);
    }

    public static String ownerReviewConsequence(Profile profile, String layer, String role, String label) {
        if (opensInboxEmail(profile, layer, role, label)) return "destructive";
        if (editsInboxResponse(profile, layer, role, label)) return "destructive";
        if (selectsReminderList(layer, role, label) && signedRemindersApp(profile)) return "destructive";
        if (savedAlarmLabel(profile, layer, role, label)) return "destructive";
        if (WORKFLOWS_RENAME_EDITED.equals(layer)) {
            return signedWorkflowsApp(profile) && workflowRenameControl(role, label) ? "destructive" : null;
        }
        if (WORKFLOWS_AUTOMATION_DRAFT.equals(layer)) {
            boolean field = "field".equals(role) && label != null && ("Time".equals(label) || AUTOMATION_TEXT_LIMITS.containsKey(label));
            return signedWorkflowsApp(profile) && (field || ("button".equals(role) && "Cancel".equals(label))) ? "destructive" : null;
        }
        if (profile != null && APP_ACTION.equals(profile.carrier()) && "contacts".equals(profile.app().id())
            && ("contacts-new".equals(layer) || "contacts-edit".equals(layer))
            && "button".equals(role) && "Cancel".equals(label)) return "destructive";
        if (messageDraftField(profile, layer, role, label)) return "destructive";
        if (reviewsFilesScannerMove(profile, layer, role, label)) return "destructive";
        if (maps(profile) && "maps-place-name".equals(layer) && "field".equals(role) && "Place name".equals(label)) {
            return "destructive";
        }
        if (messageComposer(profile, layer)) {
            return "field".equals(role) && "Message".equals(label) ? "destructive" : null;
        }
        if (finishesNotesEditor(profile, layer, role, label) || leavesNotesChecklist(profile, layer, role, label)
            || convertsNotesChecklist(profile, layer, role, label) || ticksNotesChecklistItem(profile, layer, role, label)) return "destructive";
        if (notesChecklistTitle(profile, layer, role, label) || editsNotesChecklistItem(profile, layer, role, label)) return "outward";
        if (!notesEditor(profile, layer)) return null;
        if ("field".equals(role) && ("Title".equals(label) || "Note".equals(label))) return "outward";
        return "button".equals(role) && "Back to notes".equals(label) ? "destructive" : null;
    }

    private static boolean notesEditor(Profile profile, String layer) {
        return profile != null && VIEW.equals(profile.app().id()) && ACTION.equals(profile.carrier()) && "notes-editor".equals(layer);
    }

    private static boolean signedNotesApp(Profile profile) {
        return profile != null && !profile.cameraCapture() && VIEW.equals(profile.app().id())
            && "ai.alphacompute.notes".equals(profile.app().applicationId()) && ACTION.equals(profile.carrier());
    }

    private static boolean signedNotesList(Profile profile, String layer) {
        return signedNotesApp(profile) && "notes-list".equals(layer);
    }

    public static boolean opensNotePosition(Profile profile, String layer, String role, String label) {
        return signedNotesList(profile, layer) && "button".equals(role) && label != null && NOTE_POSITION_LABEL.matcher(label).matches();
    }

    public static boolean finishesNotesEditor(Profile profile, String layer, String role, String label) {
        return profile != null && VIEW.equals(profile.app().id()) && ACTION.equals(profile.carrier())
            && ("notes-editor".equals(layer) || "notes-checklist-draft".equals(layer)) && "button".equals(role) && "Done".equals(label);
    }

    public static boolean startsNotesRecording(Profile profile, String layer, String role, String label) {
        return profile != null && VIEW.equals(profile.app().id()) && ACTION.equals(profile.carrier())
            && "notes-voice-note".equals(layer) && "button".equals(role) && "Play recording".equals(label);
    }

    public static boolean stopsNotesRecording(Profile profile, String layer, String role, String label) {
        return profile != null && VIEW.equals(profile.app().id()) && ACTION.equals(profile.carrier())
            && "notes-voice-playback".equals(layer) && "button".equals(role) && "Stop recording playback".equals(label);
    }

    private static boolean notesChecklistView(Profile profile, String layer) {
        return profile != null && VIEW.equals(profile.app().id()) && ACTION.equals(profile.carrier()) && "notes-checklist-draft".equals(layer);
    }

    private static boolean notesChecklistItem(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "field".equals(role) && "New item".equals(label);
    }

    private static boolean addsNotesChecklistItem(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "button".equals(role) && "Add item".equals(label);
    }

    private static boolean notesChecklistTitle(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "field".equals(role) && "Title".equals(label);
    }

    private static boolean editsNotesChecklistItem(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "field".equals(role) && CHECKLIST_ROW_FIELD.matcher(label).matches();
    }

    public static boolean ticksNotesChecklistItem(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "toggle".equals(role) && CHECKLIST_ROW_TICK.matcher(label).matches();
    }

    private static boolean leavesNotesChecklist(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "button".equals(role) && "Back to notes".equals(label);
    }

    private static boolean convertsNotesChecklist(Profile profile, String layer, String role, String label) {
        return notesChecklistView(profile, layer) && "button".equals(role) && "Turn into text".equals(label);
    }

    private static boolean convertsNotesText(Profile profile, String layer, String role, String label) {
        return notesEditor(profile, layer) && "button".equals(role) && "Turn into checklist".equals(label);
    }

    private static boolean messageComposer(Profile profile, String layer) {
        if (profile == null || !APP_ACTION.equals(profile.carrier())) return false;
        String view = profile.app().id();
        return ("slack".equals(view) && "slack-composer".equals(layer))
            || ("telegram".equals(view) && "telegram-composer".equals(layer));
    }

    private static boolean messageDraftField(Profile profile, String layer, String role, String label) {
        return profile != null && APP_ACTION.equals(profile.carrier()) && "messages".equals(profile.app().id())
            && ("messages-conversation".equals(layer) || "messages-new".equals(layer)) && "field".equals(role) && "Message".equals(label);
    }

    private static boolean maps(Profile profile) {
        return profile != null && "maps".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier());
    }

    private static boolean mapsSurface(Profile profile, String layer) {
        return maps(profile) && !profile.cameraCapture() && "ai.alphacompute.maps".equals(profile.app().applicationId())
            && ("maps-browse".equals(layer) || "maps-search".equals(layer));
    }

    private static boolean mapSearchField(Profile profile, String layer, String role) {
        return mapsSurface(profile, layer) && "field".equals(role);
    }

    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    public static boolean waitsForMapsSheet(Profile profile, String layer, String role, String label) {
        if ("maps-browse".equals(layer) && "Search Maps".equals(label)) return mapSearchField(profile, layer, role);
        return maps(profile) && "button".equals(role) && (("Recenter".equals(label) && mapsSurface(profile, layer))
            || ("maps-browse".equals(layer) && "Search".equals(label))
            || ("maps-place".equals(layer) && "Resize place sheet".equals(label))
            || ("maps-search".equals(layer) && (MAPS_SEARCH_RESIZES.contains(label) || MAPS_CATEGORIES.contains(label)
                || MAPS_RESULT.matcher(label).matches()))
            || ("maps-directions".equals(layer) && ("Resize directions sheet".equals(label) || "Back to place".equals(label))));
    }

    private static boolean mapsControl(Profile profile, String layer, String role, String label) {
        return switch (layer) {
            case "maps-browse" -> maps(profile) && (("field".equals(role) && "Search Maps".equals(label))
                || ("button".equals(role) && ("Search".equals(label) || "Recenter".equals(label) || "Retry map".equals(label) || "Map credits".equals(label))));
            case "maps-credits" -> maps(profile) && "button".equals(role) && "Map credits".equals(label);
            case "maps-share" -> maps(profile) && "button".equals(role) && "Close share".equals(label);
            case "maps-search" -> maps(profile) && (("field".equals(role) && "Search Maps".equals(label))
                || ("button".equals(role) && ("Back".equals(label) || "Recenter".equals(label) || "Clear search".equals(label)
                    || "Map credits".equals(label) || MAPS_SEARCH_RESIZES.contains(label) || MAPS_CATEGORIES.contains(label)
                    || MAPS_RESULT.matcher(label).matches())));
            case "maps-place" -> maps(profile) && "button".equals(role)
                && ("Rename place".equals(label) || "Close place".equals(label) || "Directions".equals(label)
                    || "Resize place sheet".equals(label) || "Map credits".equals(label) || "Back".equals(label) || "Share".equals(label));
            case "maps-place-name" -> maps(profile) && (("field".equals(role) && "Place name".equals(label))
                || ("button".equals(role) && "Cancel".equals(label)));
            case "maps-directions" -> maps(profile) && (("field".equals(role) && "Starting point".equals(label))
                || ("button".equals(role) && ("Steps".equals(label) || "Back to place".equals(label) || "Resize directions sheet".equals(label)))
                || ("toggle".equals(role) && MAPS_ROUTE_CHOICES.contains(label)));
            default -> !maps(profile) || !("Place name".equals(label) || "Rename place".equals(label) || "Close place".equals(label)
                || "Share".equals(label) || "Close share".equals(label) || "Back".equals(label)
                || "Starting point".equals(label) || "Steps".equals(label) || "Directions".equals(label) || "Back to place".equals(label)
                || "Clear search".equals(label) || "Resize directions sheet".equals(label) || "Resize place sheet".equals(label) || MAPS_ROUTE_CHOICES.contains(label));
        };
    }

    public static boolean isClipSeconds(String value) {
        return value != null && value.length() <= 4_000 && CLIP_SECONDS.matcher(value).matches();
    }

    public static boolean acceptsInput(Profile profile, String layer, String role, String label, String value) {
        if ("Search Maps".equals(label)) {
            return mapSearchField(profile, layer, role) && value != null && value.length() <= 300
                && value.codePoints().noneMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029
                    || Character.getType(code) == Character.SURROGATE);
        }
        if (listSearchLabel(profile, layer, label)) {
            return "field".equals(role) && label.equals(listSearchField(profile, layer)) && value != null && value.length() <= 4_000
                && value.codePoints().noneMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029
                    || Character.getType(code) == Character.SURROGATE);
        }
        if (CALENDAR_NEW_REMINDER.equals(layer)) {
            return signedCalendarApp(profile) && "field".equals(role) && calendarReminderInput(label, value);
        }
        if ("inbox-compose".equals(layer) || inboxResponseTitle(layer) != null) {
            return signedInboxApp(profile) && inboxDraftField(role, label) && value != null && value.length() <= 4_000
                && value.codePoints().noneMatch(code -> (Character.isISOControl(code) && !("Message".equals(label) && (code == '\n' || code == '\t')))
                    || code == 0x2028 || code == 0x2029 || Character.getType(code) == Character.SURROGATE);
        }
        if (profile != null && "inbox".equals(profile.app().id()) && inboxDraftField(role, label)) return false;
        if (SLACK_NEW_DM.equals(layer) || SLACK_PERSON.equals(label)) {
            return profile != null && APP_ACTION.equals(profile.carrier()) && "slack".equals(profile.app().id())
                && SLACK_NEW_DM.equals(layer) && "field".equals(role) && SLACK_PERSON.equals(label)
                && value.length() <= 4_000 && value.codePoints().noneMatch(code -> Character.isISOControl(code)
                    || code == 0x2028 || code == 0x2029 || Character.getType(code) == Character.SURROGATE);
        }
        if (workflowRenameLayer(layer) || ("Workflow name".equals(label) && signedWorkflowsApp(profile))) {
            return signedWorkflowsApp(profile) && workflowRenameLayer(layer) && "field".equals(role)
                && "Workflow name".equals(label) && !value.isBlank() && value.length() <= 80 && value.codePoints().noneMatch(code ->
                    Character.isISOControl(code) || code == 0x2028 || code == 0x2029 || Character.getType(code) == Character.SURROGATE);
        }
        if (CLOCK_ALARM_EDIT.equals(layer)) {
            return savedAlarmLabel(profile, layer, role, label) && value.length() <= 200 && value.codePoints().noneMatch(code ->
                Character.isISOControl(code) || code == 0x2028 || code == 0x2029 || Character.getType(code) == Character.SURROGATE);
        }
        if ("photos-clip-viewer".equals(layer) || VIDEO_POSITION.equalsIgnoreCase(label)) {
            return videoPositionField(profile, layer, role, label) && isClipSeconds(value);
        }
        if ("field".equals(clipEditRole(label))) {
            return "photos".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
                && "photos-clip-editor".equals(layer) && "field".equals(role) && isClipSeconds(value);
        }
        if (WORKFLOWS_CLOCK.equals(layer)) {
            return workflowClockField(profile, layer, role, label) && switch (label) {
                case "Alarm time" -> CLOCK_DRAFT_TIME.matcher(value).matches();
                case "Snooze minutes" -> CLOCK_DRAFT_MINUTES.matcher(value).matches();
                default -> value.length() <= 200 && value.codePoints().noneMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029);
            };
        }
        if (REMINDERS_SEARCH.equals(layer)) {
            return signedRemindersApp(profile) && remindersSearchField(role, label) && value.length() <= 4_000
                && value.codePoints().noneMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029);
        }
        boolean walletPassField = fillsWalletPassField(profile, layer, role, label);
        boolean note = VIEW.equals(profile.app().id());
        boolean checklistItem = notesChecklistItem(profile, layer, role, label);
        boolean checklistRow = editsNotesChecklistItem(profile, layer, role, label);
        if (("notes-checklist-draft".equals(layer) || (note && "New item".equals(label))) && !checklistItem
            && !checklistRow && !notesChecklistTitle(profile, layer, role, label)) return false;
        boolean editor = ownerReviewConsequence(profile, layer, role, label) != null;
        boolean automation = WORKFLOWS_AUTOMATION_DRAFT.equals(layer);
        if (automation && (!editor || !"field".equals(role))) return false;
        if (automation && "Time".equals(label)) return CLOCK_DRAFT_TIME.matcher(value).matches();
        boolean albumName = "photos".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier()) && photosAlbumNameLayer(layer)
            && "field".equals(role) && "Album name".equals(label);
        boolean startingPoint = maps(profile) && "maps-directions".equals(layer) && "field".equals(role) && "Starting point".equals(label);
        boolean recipientQuery = "messages".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && "messages-new".equals(layer) && "field".equals(role) && "To".equals(label);
        boolean scanLine = scannerLine(profile, layer, role, label);
        if ((SEARCHABLE_PDF.equals(layer) || PHOTO_SEARCHABLE_PDF.equals(layer)) && !scanLine) return false;
        boolean lines = "field".equals(role) && !walletPassField && !scanLine && !albumName && !startingPoint && !recipientQuery && !checklistItem && !"inbox-search".equals(layer) && !"telegram-chat-search".equals(layer)
            && !readsTelegramList(profile, layer, role, label) && !"telegram-new-chat".equals(layer) && !"notes-folder-rename".equals(layer) && (!editor
            || (automation && "Instructions".equals(label))
            || (notesEditor(profile, layer) && "Note".equals(label))
            || (messageComposer(profile, layer) && "Message".equals(label)));
        int limit = automation ? AUTOMATION_TEXT_LIMITS.get(label) : walletPassField ? WALLET_PASS_TEXT_LIMITS.get(label)
            : checklistItem || checklistRow ? 500 : albumName ? 80 : startingPoint || (editor && "Place name".equals(label)) ? 300
            : recipientQuery ? 230 : editor && "Title".equals(label) ? 240 : note && !editor ? 40 : 4_000;
        return value.length() <= limit && (!recipientQuery || (value.indexOf(',') < 0 && value.indexOf(';') < 0))
            && (!(walletPassField || messageDraftField(profile, layer, role, label)) || !value.isBlank())
            && value.codePoints().noneMatch(code -> (Character.isISOControl(code) && !(lines && (code == '\t' || code == '\n')) && !(scanLine && code == '\t'))
                || code == 0x2028 || code == 0x2029);
    }

    private static boolean workflowClockDraft(List<Control> controls) {
        Set<String> seen = new HashSet<>();
        for (Control control : controls) seen.add(control.label());
        boolean alarmFields = seen.contains("Alarm time") || seen.contains("Alarm label")
            || WORKFLOWS_REPEAT_DAYS.stream().anyMatch(seen::contains);
        boolean snoozeField = seen.contains("Snooze minutes");
        return !seen.containsAll(WORKFLOWS_CLOCK_KINDS) && !(alarmFields && snoozeField)
            && (!alarmFields || !seen.contains("Set alarm")) && (!snoozeField || !seen.contains("Snooze"));
    }

    private static boolean workflowClockLabel(String label) {
        return "Alarm label".equals(label) || "Alarm time".equals(label) || "Snooze minutes".equals(label);
    }

    private static boolean workflowClockField(Profile profile, String layer, String role, String label) {
        return profile != null && "workflows".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && WORKFLOWS_CLOCK.equals(layer) && "field".equals(role) && workflowClockLabel(label);
    }

    private static boolean cropControl(String role, String label) {
        return ("button".equals(role) && ("Cancel crop".equals(label) || "Reset crop".equals(label)))
            || ("toggle".equals(role) && label != null && CROP_ASPECTS.contains(label));
    }

    private static boolean photoScanTextControl(String role, String label) {
        return "button".equals(role) && ("Read text".equals(label) || "Cancel scan".equals(label) || "Searchable PDF".equals(label));
    }

    private static boolean telegramChatTools(String layer, String label) {
        return "Chat options".equals(label) && ("telegram-chat".equals(layer) || "telegram-composer".equals(layer));
    }

    private static boolean photoSelectionControl(String layer, String label) {
        return ("photos-selection".equals(layer) && "Cancel selection".equals(label))
            || ("photos-selected-items".equals(layer) && ("Add to album".equals(label) || "Cancel selection".equals(label)))
            || ("photos-add-to-album".equals(layer) && "Cancel".equals(label));
    }

    public static boolean needsActionFocus(Profile profile, String layer, String role, String label) {
        if (profile == null) return false;
        if (filesMediaLayer(layer)) return filesPreviewPlayback(profile, layer, role, label);
        if (profile.cameraCapture() || cameraCaptureLayer(layer)) {
            return cameraCaptureVideo(profile, layer) && cameraCapturePlayback(role, label);
        }
        if ("messages-conversation".equals(layer) && messageDraftField(profile, layer, role, label)) return true;
        if (startsNotesRecording(profile, layer, role, label)) return true;
        if (phoneVoicemailPlayback(profile, layer)) return "button".equals(role) && "Play".equals(label);
        if ("telegram".equals(profile.app().id())) {
            return APP_ACTION.equals(profile.carrier()) && "button".equals(role) && (telegramChatTools(layer, label)
                || ("telegram-chat-options".equals(layer) && "Search in chat".equals(label)));
        }
        if (!"photos".equals(profile.app().id())) return false;
        if ("photos-crop".equals(layer)) return APP_ACTION.equals(profile.carrier()) && cropControl(role, label);
        if (PHOTO_SCAN_TEXT.equals(layer)) return APP_ACTION.equals(profile.carrier()) && photoScanTextControl(role, label);
        if (PHOTO_SEARCHABLE_PDF.equals(layer)) return APP_ACTION.equals(profile.carrier())
            && "button".equals(role) && "Cancel searchable PDF".equals(label);
        if (APP_ACTION.equals(profile.carrier()) && "button".equals(role) && (
            (("photos-sections".equals(layer) || "photos-album-grid".equals(layer) || "photos-library-grid".equals(layer)) && "Photos tools".equals(label))
                || ("photos-selection-tools".equals(layer) && "Select".equals(label))
                || photoSelectionControl(layer, label)
                || (layer != null && layer.equals(playbackLayer(label)))
                || ("photos-albums-tools".equals(layer) && "New album".equals(label))
                || ("photos-album-tools".equals(layer) && ("Select".equals(label) || "Rename album".equals(label)))
                || (photosAlbumNameLayer(layer) && "Cancel".equals(label)))) return true;
        return ("button".equals(role) && (
                ("photos-clip-viewer".equals(layer) && "Edit video".equals(label))
                    || ("photos-still-viewer".equals(layer) && "Edit photo".equals(label))
                    || ("photos-still-editor".equals(layer) && "Rotate".equals(label))))
            || ("photos-still-editor".equals(layer) && "toggle".equals(role) && label != null && ("Crop".equals(label) || STILL_FILTERS.contains(label)));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    public static final class ClockRows {
        public static final int TIMER_CONTROL_LIMIT = 5 + MAX_CLOCK_TIMERS + CLOCK_TIMER_PRESETS.size();
        private final Map<String, Boolean> numberedFamilies = new HashMap<>();
        private final Set<Integer> positions = new HashSet<>();
        private int timerCount;
        private Boolean presetsDisabled;

        public boolean addAlarm(String label) {
            return "Edit alarm".equals(label) ? add(label, 0) : addNumbered(label, false);
        }

        public boolean addTimer(String label) {
            if (timerCount >= MAX_CLOCK_TIMERS) return false;
            boolean accepted = "Pause".equals(label) || "Resume".equals(label) ? add(label + " timer", 0) : addNumbered(label, true);
            if (accepted) timerCount++;
            return accepted;
        }

        public boolean addTimerPreset(String label, boolean disabled) {
            if (!CLOCK_TIMER_PRESETS.contains(label) || presetsDisabled != null && presetsDisabled != disabled) return false;
            presetsDisabled = disabled;
            return true;
        }

        private boolean addNumbered(String label, boolean timers) {
            var row = CLOCK_ROW_LABEL.matcher(label);
            if (!row.matches()) return false;
            String family = row.group(1);
            int position = Integer.parseInt(row.group(2));
            return (timers ? !"Edit alarm".equals(family) && position <= MAX_CLOCK_TIMERS
                : "Edit alarm".equals(family) && position <= MAX_CLOCK_ALARMS) && add(family, position);
        }

        private boolean add(String family, int position) {
            boolean numbered = position > 0;
            Boolean prior = numberedFamilies.putIfAbsent(family, numbered);
            if (!numbered) return prior == null;
            return !Boolean.FALSE.equals(prior) && positions.add(position);
        }
    }

    private static boolean validTimerDraftControl(Control control) {
        if ("Start".equals(control.label())) {
            return "button".equals(control.role()) && "outward".equals(control.consequence()) && control.id() == null;
        }
        if (control.consequence() != null || (control.id() == null && !control.disabled())) return false;
        return switch (control.label()) {
            case "Hours", "Minutes", "Seconds", "Timer label" -> "field".equals(control.role());
            case "Back to timers", "Increase hours", "Decrease hours", "Increase minutes", "Decrease minutes",
                "Increase seconds", "Decrease seconds" -> "button".equals(control.role());
            default -> false;
        };
    }

    private static boolean validClockTabControl(JSONObject control, String role, String label, String id, boolean timers, ClockRows rows) {
        if ("option".equals(role)) {
            boolean disabled = Boolean.TRUE.equals(control.opt("disabled"));
            return timers && control.length() == (disabled ? 3 : 2) && rows.addTimerPreset(label, disabled);
        }
        if (control.has("consequence") || (control.has(VALUE) && !"tab".equals(role))) return false;
        boolean button = "button".equals(role);
        boolean action = button && control.length() == 3 && id != null;
        if (switch (label) {
            case "World", "Alarms", "Timers", "Stopwatch" -> "tab".equals(role);
            case CLOCK_OPTIONS_LABEL -> action;
            case "New timer" -> timers && button;
            case "Add alarm" -> !timers && button;
            default -> false;
        }) return true;
        return action && (timers ? rows.addTimer(label) : rows.addAlarm(label));
    }

    private static boolean phoneVoicemailPlayback(Profile profile, String layer) {
        return "phone".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier()) && "phone-voicemail-playback".equals(layer);
    }

    private static Offer walletSections(long revision, JSONArray controls) {
        if (controls.length() < WALLET_TABS.size() || controls.length() > WALLET_TABS.size() + 1) return null;
        List<Control> tabs = new ArrayList<>(controls.length());
        int selectedCount = 0;
        for (int index = 0; index < WALLET_TABS.size(); index++) {
            var tab = controls.optJSONObject(index);
            var label = WALLET_TABS.get(index);
            if (tab == null || tab.length() != 3 || !"tab".equals(tab.opt("role")) || !label.equals(tab.opt("label"))) return null;
            if ("selected".equals(tab.opt("value"))) {
                tabs.add(new Control(null, "tab", label, null, false, "selected"));
                selectedCount++;
            } else if (tab.opt(ID) instanceof String id && validHandle(id)) {
                tabs.add(new Control(id, "tab", label, null, false));
            } else return null;
        }
        if (selectedCount != 1) return null;
        if (controls.length() > WALLET_TABS.size()) {
            boolean passesSelected = "selected".equals(tabs.get(1).value());
            var open = exactControl(controls.optJSONObject(WALLET_TABS.size()), "button", passesSelected ? "Add pass" : "Receive");
            if (open == null || open.id().equals(tabs.get(passesSelected ? 0 : 1).id())) return null;
            tabs.add(open);
        }
        return new Offer(revision, WALLET_SECTIONS, List.copyOf(tabs), "Wallet sections");
    }

    private static Offer singleButtonOffer(long revision, String layer, JSONArray controls, String label, String title) {
        var button = controls.length() == 1 ? exactControl(controls.optJSONObject(0), "button", label) : null;
        return button == null ? null : new Offer(revision, layer, List.of(button), title);
    }

    private static Offer walletAddPass(long revision, JSONArray controls) {
        if (controls.length() > WALLET_PASS_TEXT_LIMITS.size() + WALLET_MANUAL_PASS_KINDS.size()) return null;
        List<Control> allowed = new ArrayList<>(controls.length());
        int kinds = 0;
        for (int index = 0; index < controls.length(); index++) {
            var entry = controls.optJSONObject(index);
            if (entry == null || !(entry.opt("label") instanceof String label)) return null;
            boolean kind = WALLET_MANUAL_PASS_KINDS.contains(label);
            var control = kind ? exactControl(entry, "toggle", label) : WALLET_PASS_TEXT_LIMITS.containsKey(label)
                ? exactControl(entry, "field", label) : exactControl(entry, "button", "Close add pass");
            if (control == null || allowed.stream().anyMatch(prior -> prior.label().equals(control.label()) || prior.id().equals(control.id()))) return null;
            if (kind && ++kinds >= WALLET_MANUAL_PASS_KINDS.size()) return null;
            allowed.add(control);
        }
        if (allowed.stream().anyMatch(control -> "Close add pass".equals(control.label()))
            && allowed.stream().anyMatch(control -> "Loyalty card".equals(control.label()))) return null;
        return new Offer(revision, WALLET_ADD_PASS, List.copyOf(allowed), "Add to Passes");
    }

    private static Control exactControl(JSONObject input, String role, String label) {
        return input != null && input.length() == 3 && role.equals(input.opt("role")) && label.equals(input.opt("label"))
            && input.opt(ID) instanceof String id && validHandle(id) ? new Control(id, role, label, null, false) : null;
    }

    public static Map<String, String> reviewOffer(Profile profile, Offer offer, String encoded) {
        if (profile == null || offer == null || encoded == null || encoded.length() > 512
            || encoded.getBytes(StandardCharsets.UTF_8).length > 512) return Map.of();
        boolean removesClockCity = reviewsClockCityRemoval(profile, offer);
        boolean alarmEditor = clockAlarmEditor(profile, offer.layer());
        String label = switch (profile.app().id()) {
            case "files" -> "files-new-folder".equals(offer.layer()) ? "Create" : null;
            case "contacts" -> "contacts-new".equals(offer.layer()) ? "Save" : null;
            case "clock" -> removesClockCity ? REMOVE_CLOCK_CITY : null;
            case "workflows" -> APP_ACTION.equals(profile.carrier()) ? switch (offer.layer()) {
                case "workflows-save-review" -> "Save workflow";
                case "workflows-generated-draft" -> "Use draft";
                default -> null;
            } : null;
            case "notes" -> notesChecklistView(profile, offer.layer()) ? "Add item"
                : notesEditor(profile, offer.layer()) ? "Turn into checklist" : null;
            case "reminders" -> {
                if (!APP_ACTION.equals(profile.carrier()) || !"reminders-list-draft".equals(offer.layer())) yield null;
                var actions = offer.controls().stream().map(Control::label)
                    .filter(name -> "Save list".equals(name) || "Create list".equals(name))
                    .collect(java.util.stream.Collectors.toList());
                yield actions.size() == 1 ? actions.get(0) : null;
            }
            default -> null;
        };
        if (label == null && !alarmEditor) return Map.of();
        try {
            var payload = new JSONObject(encoded);
            var controls = payload.optJSONArray("controls");
            if (payload.length() != 3 || !offer.layer().equals(payload.opt("layer"))
                || !(payload.opt("revision") instanceof Number revision) || revision.doubleValue() != offer.revision()
                || controls == null || controls.length() == 0 || controls.length() > (alarmEditor ? CLOCK_ALARM_REVIEWS.size() : 1)) return Map.of();
            if (alarmEditor) return clockAlarmReviewHandles(offer, controls);
            var control = controls.optJSONObject(0);
            if (control == null || control.length() != 2 || !label.equals(control.opt("label"))
                || !(control.opt(ID) instanceof String id) || !validHandle(id)) return Map.of();
            String consequence = "Use draft".equals(label) || removesClockCity ? "destructive" : "outward";
            boolean matches = offer.controls().stream().anyMatch(target -> label.equals(target.label())
                && "button".equals(target.role()) && consequence.equals(target.consequence()) && !target.disabled());
            if (removesClockCity && offer.controls().stream().anyMatch(target -> id.equals(target.id()))) return Map.of();
            return matches ? Map.of(label, id) : Map.of();
        } catch (JSONException invalid) {
            return Map.of();
        }
    }

    public static PreparedReview preparedReview(Profile profile, Offer offer, String encoded) {
        boolean checklistAdd = offer != null && notesChecklistView(profile, offer.layer()) && offer.controls().stream()
            .anyMatch(target -> addsNotesChecklistItem(profile, offer.layer(), target.role(), target.label())
                && target.id() == null && "outward".equals(target.consequence()) && !target.disabled());
        boolean textFormat = offer != null && notesEditor(profile, offer.layer()) && offer.controls().stream()
            .anyMatch(target -> convertsNotesText(profile, offer.layer(), target.role(), target.label())
                && target.id() == null && "outward".equals(target.consequence()) && !target.disabled());
        boolean generatedWorkflow = profile != null && "workflows".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && offer != null && "workflows-generated-draft".equals(offer.layer()) && offer.controls().stream().anyMatch(target ->
                "Use draft".equals(target.label()) && "button".equals(target.role()) && target.id() == null
                    && "destructive".equals(target.consequence()) && !target.disabled());
        if (offer != null && "workflows-generated-draft".equals(offer.layer()) && !generatedWorkflow) return null;
        boolean removesClockCity = reviewsClockCityRemoval(profile, offer);
        if (offer != null && CLOCK_CITY_OPTIONS.equals(offer.layer()) && !removesClockCity) return null;
        boolean alarmEditor = offer != null && clockAlarmEditor(profile, offer.layer());
        if (offer != null && CLOCK_ALARM_EDIT.equals(offer.layer()) && !alarmEditor) return null;
        boolean detailed = checklistAdd || textFormat;
        if (encoded == null || encoded.length() > (detailed ? 8_600 : 2_400)) return null;
        try {
            var payload = new JSONObject(encoded);
            if (payload.length() != 4 || !"prepared".equals(payload.opt(STATUS))
                || !(payload.opt(REVIEW_NONCE) instanceof String nonce) || !validHandle(nonce)
                || !(payload.opt(REVIEW_TITLE) instanceof String title) || !plain(title, 80)
                || (textFormat && !"Turn note into checklist".equals(title))
                || (generatedWorkflow && !"Use generated draft".equals(title))
                || (removesClockCity ? !REMOVE_CLOCK_CITY_TITLE.equals(title) : REMOVE_CLOCK_CITY_TITLE.equalsIgnoreCase(title))
                || (!alarmEditor && CLOCK_ALARM_REVIEWS.values().stream().anyMatch(review -> review.title().equalsIgnoreCase(title)))
                || !(payload.opt(REVIEW_DETAIL) instanceof String detail)
                || !plain(textFormat || generatedWorkflow ? detail.replace('\n', ' ') : detail, removesClockCity ? 100 : detailed ? 4_200 : 512)
                || (removesClockCity && !clockCityRemovalDetail(detail))
                || (alarmEditor && offer.controls().stream().noneMatch(target -> isClockAlarmReview(target)
                    && acceptsPreparedReviewCopy(profile, offer.layer(), target.label(), title, detail)))) return null;
            return new PreparedReview(nonce, title, detail);
        } catch (JSONException invalid) {
            return null;
        }
    }

    private static boolean reviewsClockCityRemoval(Profile profile, Offer offer) {
        return profile != null && "clock".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier())
            && offer != null && CLOCK_CITY_OPTIONS.equals(offer.layer()) && offer.controls().stream().anyMatch(target ->
                REMOVE_CLOCK_CITY.equals(target.label()) && "button".equals(target.role()) && target.id() == null
                    && "destructive".equals(target.consequence()) && !target.disabled());
    }

    private record ClockAlarmPicker(String title, Set<String> options) {
        String closeLabel() { return "Close " + title; }

        boolean accepts(String role, String label) {
            return "option".equals(role) && options.contains(label) || "button".equals(role) && closeLabel().equals(label);
        }
    }

    private record ClockAlarmReview(String consequence, String title, String detail) {}

    private static Map<String, String> clockAlarmReviewHandles(Offer offer, JSONArray controls) {
        Map<String, String> handles = new HashMap<>();
        Set<String> ids = new HashSet<>();
        for (int index = 0; index < controls.length(); index++) {
            var control = controls.optJSONObject(index);
            if (control == null || control.length() != 2 || !(control.opt("label") instanceof String label)
                || !(control.opt(ID) instanceof String id) || !validHandle(id) || !ids.add(id)
                || handles.putIfAbsent(label, id) != null
                || offer.controls().stream().anyMatch(target -> id.equals(target.id()))
                || offer.controls().stream().noneMatch(target -> label.equals(target.label()) && isClockAlarmReview(target))) return Map.of();
        }
        return Map.copyOf(handles);
    }

    public static boolean acceptsPreparedReviewCopy(Profile profile, String layer, String label, String title, String detail) {
        if (!CLOCK_ALARM_EDIT.equals(layer)) return true;
        if (!clockAlarmEditor(profile, layer) || label == null) return false;
        var review = CLOCK_ALARM_REVIEWS.get(label);
        return review != null && review.title().equals(title) && review.detail().equals(detail);
    }

    private static boolean clockAlarmEditor(Profile profile, String layer) {
        return CLOCK_ALARM_EDIT.equals(layer) && profile != null && "clock".equals(profile.app().id()) && APP_ACTION.equals(profile.carrier());
    }

    private static boolean savedAlarmLabel(Profile profile, String layer, String role, String label) {
        return clockAlarmEditor(profile, layer) && "field".equals(role) && "Alarm label".equals(label);
    }

    private static boolean isClockAlarmReview(Control control) {
        return control.value() == null && clockAlarmReviewControl(control.role(), control.label(), control.id(), control.consequence(), control.disabled());
    }

    private static boolean clockAlarmReviewControl(String role, String label, String id, String consequence, boolean disabled) {
        var review = label == null ? null : CLOCK_ALARM_REVIEWS.get(label);
        return review != null && "button".equals(role) && id == null && review.consequence().equals(consequence) && !disabled;
    }

    private static boolean clockCityRemovalDetail(String detail) {
        String prefix = "Remove ";
        String suffix = " from World Clock.";
        if (!detail.startsWith(prefix) || !detail.endsWith(suffix) || detail.length() <= prefix.length() + suffix.length()) return false;
        String city = detail.substring(prefix.length(), detail.length() - suffix.length());
        return !city.isBlank() && city.equals(city.strip());
    }

    private static boolean validHandle(String value) {
        try {
            return value.length() == 36 && UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean plain(String value, int limit) {
        return !value.isBlank() && value.length() <= limit
            && value.codePoints().noneMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029);
    }
}
