package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaIpcContract.ScreenRead;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaCameraCaptureSource;
import ai.alphacompute.ipc.NativeSelection;
import ai.alphacompute.ipc.NativeSettingsScreen;
import ai.alphacompute.ipc.SuiteScreenObservation;
import ai.eliza.plugins.passwords.PasswordSurfaces;
import android.app.DirectAction;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.SystemClock;
import android.service.voice.VisibleActivityInfo;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSession.ActivityId;
import android.util.Base64;
import android.util.Log;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One-use DirectAction offers from the live foreground Alpha activity. */
final class AlphaNativeScreen {
    private static final String PROTOCOL = "ai.alphacompute.screen.v1";
    private static final long CALL_TIMEOUT_MS = 5_000;
    private static final long WEBVIEW_READ_TIMEOUT_MS = 9_000;
    private static final long CAMERA_DESTINATION_TIMEOUT_MS = 12_000;
    private static final long MEDIA_START_CALL_TIMEOUT_MS = SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS
        + SuiteScreenObservation.MEDIA_START_READBACK_LIMIT_MS + 2_000;
    private static final long MAX_JSON_INTEGER = 9_007_199_254_740_991L;
    private static final int MAX_FIELD_LENGTH = 4_000;
    private static final ComponentName AOSP_LAUNCHER = new ComponentName("com.android.launcher3",
        "com.android.launcher3.uioverrides.QuickstepLauncher");
    private static final String AOSP_LAUNCHER_APK = "/system_ext/priv-app/Launcher3QuickStep/Launcher3QuickStep.apk";
    private static final String AOSP_LAUNCHER_CERTIFICATE_SHA256 = "ZgRqByn+jRS5u1MFGyIls5b3vLB7KnV+rG/HmbGu4R4=";
    private static final ComponentName NATIVE_ASSISTANT = new ComponentName("ai.alphacompute.native.assistant",
        "ai.alphacompute.nativeapp.assistant.AssistantActivity");
    private static final ComponentName PHONE_USE_HUD = new ComponentName("ai.alphacompute.os.overlay",
        "ai.alphacompute.os.overlay.AlphaPhoneUseHudActivity");
    private static final String HUD_VIEW = "phone-use-hud";
    private static final String HUD_COLLAPSED = "phone-use-hud-collapsed";
    private static final String HUD_PHONE = "phone-use-hud-phone";
    private static final String HUD_DIGEST = "phone-use-hud-digest";
    private static final String NATIVE_NOTES = "ai.alphacompute.native.notes";
    private static final Set<String> NOTE_TINTS = Set.of("Default tint", "Sage tint", "Sand tint", "Mist tint", "Terracotta tint");
    private static final String NATIVE_NOTES_OPTIONS = "notes-list-options";
    private static final String NATIVE_NOTES_SELECTION = "notes-selection";
    private static final String NATIVE_NOTES_FOLDER = "notes-folder-draft";
    private static final String FILES_FOLDER_DRAFT = "files-folder-draft";
    private static final String FILES_RENAME_DRAFT = "files-rename-draft";
    private static final Set<String> FILES_NAME_DRAFTS = Set.of(FILES_FOLDER_DRAFT, FILES_RENAME_DRAFT);
    private static final Set<Control> FOLDER_DRAFT = Set.of(new Control("field", "Folder name"), new Control("button", "Cancel"));
    private static final String NATIVE_NOTES_TRASH = "notes-trash";
    private static final String NATIVE_NOTES_MOVE = "notes-move";
    private static final String MOVE_TO_FOLDER = "Move to folder";
    private static final Pattern NOTES_FOLDER_POSITION = Pattern.compile("Open folder in position (?:[1-9][0-9]?|100)");
    private static final int NOTES_FOLDER_INPUT_LIMIT = 48;
    private static final Control NOTES_GRID = new Control("button", "Grid view");
    private static final Control NOTES_LIST = new Control("button", "List view");
    private static final String NATIVE_NOTE_OPTIONS = "notes-editor-options";
    private static final Set<Control> NOTE_PIN_ACTIONS = withButtons(Set.of(), "Pin note", "Unpin note");
    private static final Set<Control> NOTE_EDITOR_EXITS = withButtons(Set.of(), "Back", "Done");
    private static final String NATIVE_NOTE_ANALYSIS = "notes-editor-analysis";
    private static final String NATIVE_NOTE_RECORDING = "notes-recording-active";
    private static final String NATIVE_NOTE_KEEP = "notes-recording-discard-review";
    private static final int SAVED_ROWS_CONTROL_LIMIT = 60;
    private static final String NATIVE_PHONE = "ai.alphacompute.native.phone";
    private static final String NATIVE_PHONE_KEYPAD = "phone-keypad";
    private static final String NATIVE_PHONE_VOICEMAIL = "phone-voicemail";
    private static final String NATIVE_PHONE_RECENTS = "phone-recents";
    private static final String NATIVE_PHONE_CONTACTS = "phone-contacts";
    private static final String ROW_ORDINAL = "[1-9][0-9]{0,8}";
    private static final Pattern NATIVE_RECENT_POSITION = Pattern.compile("(Expand|Collapse) recent call in position (" + ROW_ORDINAL + ")");
    private static final Pattern NATIVE_CONTACT_POSITION = Pattern.compile("Open (?:favorite )?contact in position " + ROW_ORDINAL);
    private static final String NATIVE_MESSAGES = "ai.alphacompute.native.messages";
    private static final String NATIVE_MESSAGES_LIST = "messages-list";
    private static final String NATIVE_MESSAGES_THREAD = "messages-thread";
    private static final Control MESSAGES_BACK = new Control("button", "Back");
    private static final Control MESSAGES_EARLIER = new Control("button", "Load earlier messages");
    private static final String NATIVE_NEW_CONVERSATION = "messages-new-conversation";
    private static final ComponentName NATIVE_SIGNAL = new ComponentName("ai.alphacompute.native.signal",
        "ai.alphacompute.nativeapp.signal.SignalActivity");
    private static final String SIGNAL_CHATS = "signal-chats";
    private static final String SIGNAL_CONVERSATION = "signal-conversation";
    private static final Control SIGNAL_BACK = new Control("button", "Back to chats");
    private static final Control SIGNAL_MESSAGE = new Control("field", "Signal message");
    private static final Control SIGNAL_CAPTION = new Control("field", "Add a caption to send");
    private static final Set<Control> BROWSER_CHROME = Set.of(new Control("button", "Edit address"),
        new Control("button", "Menu"), new Control("button", "Tabs"));
    private static final Set<Control> BROWSER_LIBRARY = Set.of(new Control("button", "Back to page"),
        new Control("button", "Bookmarks"), new Control("button", "History"));
    private static final String BROWSER_FIND = "browser-find";
    private static final Set<Control> FIND_CONTROLS = Set.of(new Control("field", "Find in page"), new Control("button", "Close find in page"));
    private static final Set<Control> FIND_WITH_STEPS = withButtons(FIND_CONTROLS, "Previous match", "Next match");
    private static final String CALENDAR_PACKAGE = "ai.alphacompute.native.calendar";
    private static final ComponentName NATIVE_CALENDAR = new ComponentName(CALENDAR_PACKAGE,
        "ai.alphacompute.nativeapp.calendar.CalendarActivity");
    private static final String CALENDAR_NEW_EVENT = "calendar-new-event";
    private static final String CALENDAR_EDIT_EVENT = "calendar-edit-event";
    private static final String CALENDAR_DATE = "Choose date ";
    private static final Pattern CALENDAR_HOUR = Pattern.compile("New event at (?:[01][0-9]|2[0-3]):00");
    private static final Pattern CALENDAR_DESTINATION = Pattern.compile("Select calendar in position " + ROW_ORDINAL);
    private static final Control CALENDAR_MONTH_PICKER = new Control("button", "Open month picker");
    private static final Control CALENDAR_TODAY = new Control("button", "Today");
    private static final Control CALENDAR_ADD = new Control("button", "New event");
    private static final Control CALENDAR_CANCEL = new Control("button", "Cancel");
    private static final Control CALENDAR_DISMISS = new Control("button", "Dismiss");
    private static final Set<Control> CALENDAR_OVERVIEW = Set.of(CALENDAR_MONTH_PICKER, CALENDAR_TODAY, CALENDAR_ADD, CALENDAR_DISMISS);
    private static final Set<Control> CALENDAR_MONTH = calendarMonth();
    private static final Set<Control> CALENDAR_DRAFT = withButtons(Set.of(CALENDAR_CANCEL, new Control("field", "Title"),
        new Control("field", "Location"), new Control("field", "Notes")),
        "Earlier start", "Later start", "Shorter duration", "Longer duration", "All day");
    private static final ComponentName NATIVE_CLOCK = new ComponentName("ai.alphacompute.native.clock",
        "ai.alphacompute.nativeapp.clock.ClockActivity");
    private static final String CLOCK_NEW_ALARM = "clock-new-alarm";
    private static final String CLOCK_EDIT_ALARM = "clock-edit-alarm";
    private static final String CLOCK_ALARM_OPTIONS = "clock-alarm-options";
    private static final String ALARM_OPTIONS = "Alarm options";
    private static final String CLOCK_SNOOZE = "clock-snooze";
    private static final Set<String> SNOOZE_MINUTES = Set.of("5m", "10m", "15m", "20m", "30m");
    private static final Control CLOSE_SNOOZE = new Control("button", "Close snooze duration");
    private static final Control CLOCK_CANCEL = new Control("button", "Cancel");
    private static final Control SEARCH_CITIES = new Control("field", "Search cities");
    private static final Set<Control> CLOCK_TABS = Set.of(new Control("button", "Alarms"), new Control("button", "Timers"),
        new Control("button", "Stopwatch"), new Control("button", "World"));
    private static final Set<Control> CLOCK_ALARM_DRAFT = withButtons(Set.of(CLOCK_CANCEL, new Control("field", "Alarm label")),
        "Increase hour", "Decrease hour", "Increase minute", "Decrease minute", "AM", "PM", "Vibrate", "Snooze duration", "Mute alarm sound",
        "Weekdays", "Weekends", "Every day", "One-time",
        "Repeat on Sunday", "Repeat on Monday", "Repeat on Tuesday", "Repeat on Wednesday",
        "Repeat on Thursday", "Repeat on Friday", "Repeat on Saturday");
    private static final ComponentName NATIVE_CONTACTS = new ComponentName("ai.alphacompute.native.contacts",
        "ai.alphacompute.nativeapp.contacts.ContactsActivity");
    private static final Control CLEAR_SEARCH = new Control("button", "Clear search");
    private static final String CONTACTS_LIST = "contacts-list";
    private static final String CONTACTS_FAVORITES = "contacts-favorites";
    private static final String CONTACTS_NEW = "contacts-new";
    private static final String CONTACTS_EDIT = "contacts-edit";
    private static final Set<String> CONTACT_PHONE_KINDS = Set.of("Phone Mobile", "Phone Home", "Phone Work", "Phone Other");
    private static final Set<String> PHONE_FILTERS = Set.of("All calls", "Missed");
    private static final Set<String> CONTACT_EMAIL_KINDS = Set.of("Email Personal", "Email Work", "Email Other");
    private static final Set<String> CONTACT_FILTERS = Set.of("All", "Favorites");
    private static final Set<Control> CONTACTS_DIRECTORY = Set.of(CLEAR_SEARCH, new Control("field", "Search contacts"),
        new Control("button", "New contact"));
    private static final Control CONTACTS_CANCEL = new Control("button", "Cancel");
    private static final Set<Control> CONTACTS_DRAFT = Set.of(CONTACTS_CANCEL, new Control("field", "Name"),
        new Control("field", "Phone"), new Control("field", "Second phone (optional)"), new Control("field", "Email"),
        new Control("field", "Company"), new Control("field", "Job title"), new Control("field", "Address"), new Control("field", "Notes"));
    private static final Pattern CONTACTS_DIRECTORY_POSITION = Pattern.compile("Open contact in position " + ROW_ORDINAL);
    private static final String REMINDERS_PACKAGE = "ai.alphacompute.native.reminders";
    private static final ComponentName NATIVE_REMINDERS = new ComponentName(REMINDERS_PACKAGE,
        "ai.alphacompute.nativeapp.reminders.RemindersActivity");
    private static final String REMINDERS_OVERVIEW = "reminders-overview";
    private static final Pattern REMINDER_OPEN_LIST = Pattern.compile("Open list in position " + ROW_ORDINAL);
    private static final Control REMINDERS_CLEAR = new Control("button", "Clear");
    private static final String REMINDERS_SEARCH = "reminders-search";
    private static final Control SEARCH_REMINDERS = new Control("field", "Search reminders");
    private static final String REMINDERS_LIST = "reminders-list";
    private static final Set<String> REMINDER_QUICK_DAYS = Set.of("Today", "Tomorrow");
    private static final String REMINDERS_FILTERS = "reminders-filters";
    private static final Set<String> REMINDER_SORTS = Set.of("Due date", "Priority", "Title", "Created");
    private static final Set<String> REMINDER_PRIORITIES = Set.of("All priorities", "High priority", "Medium priority", "Low priority");
    private static final Set<Control> REMINDER_COMPLETION = withButtons(Set.of(), "Show completed", "Hide completed");
    private static final String REMINDERS_NEW_LIST = "reminders-new-list";
    private static final Set<Control> REMINDER_LIST_EXITS = withButtons(Set.of(), "Close list editor", "Cancel");
    private static final Set<Control> REMINDER_DIRECTIONS = withButtons(Set.of(), "Sort ascending", "Sort descending");
    private static final Map<String, List<Set<String>>> REMINDER_CHOICES = Map.of(
        REMINDERS_FILTERS, List.of(REMINDER_SORTS, REMINDER_PRIORITIES),
        REMINDERS_NEW_LIST, List.of(
            Set.of("Accent", "Blue", "Green", "Amber", "Rose", "Violet"),
            Set.of("List", "Home", "Work", "Shopping", "Personal", "Star", "Bookmark", "Quick")));
    private static final String REMINDERS_EDITOR = "reminders-editor";
    private static final String REMINDERS_PICK_LIST = "reminders-editor-list";
    private static final Pattern REMINDER_DESTINATION = Pattern.compile("Select list in position " + ROW_ORDINAL);
    private static final String REMINDERS_EDIT_EDITOR = "reminders-edit-editor";
    private static final Control REMINDERS_BACK = new Control("button", "Back");
    private static final Control REMINDERS_NEW = new Control("button", "New reminder");
    private static final Set<Control> REMINDERS_EDITOR_CONTROLS = withButtons(Set.of(REMINDERS_BACK, new Control("field", "Title"),
        new Control("field", "Notes")), "List", "Priority", "Repeat", "Alert", "Date", "Time",
        "Today", "Tomorrow", "Next week", "9:00 AM", "12:00 PM", "3:00 PM", "6:00 PM");
    private static final Set<Control> REMINDERS_EDITOR_PAGE = Set.of(REMINDERS_BACK);
    private static final ComponentName NATIVE_TELEGRAM = new ComponentName("ai.alphacompute.native.telegram",
        "ai.alphacompute.nativeapp.telegram.TelegramActivity");
    private static final String TELEGRAM_CONVERSATION = "telegram-conversation";
    private static final Control TELEGRAM_SEARCH = new Control("field", "Search Telegram");
    private static final Control TELEGRAM_CHAT_SEARCH = new Control("field", "Search messages in chat");
    private static final Control TELEGRAM_BACK = new Control("button", "Back to chats");
    private static final Control TELEGRAM_MESSAGE = new Control("field", "Message");
    private static final ComponentName NATIVE_MAPS = new ComponentName("ai.alphacompute.native.maps",
        "ai.alphacompute.nativeapp.maps.MapsActivity");
    private static final String MAPS_RESULTS = "maps-results";
    private static final String MAPS_SAVED = "maps-saved";
    private static final Control MAPS_CLOSE_SAVED = new Control("button", "Close saved places");
    private static final String MAPS_PLACE_NAME = "maps-place-name";
    private static final Set<Control> MAPS_NAME_DRAFT = Set.of(new Control("field", "Place name"), new Control("button", "Cancel"));
    private static final Control MAPS_FIELD = new Control("field", "Search");
    private static final Set<Control> MAPS_SEARCH = withButtons(Set.of(MAPS_FIELD, CLEAR_SEARCH), "Dismiss");
    private static final String MAPS_PANE = "maps-search";
    private static final String MAPS_CREDITS = "maps-credits";
    private static final Control MAPS_OPEN = new Control("button", "Search Maps");
    private static final Control MAPS_INFO = new Control("button", "Map credits");
    private static final Control MAPS_RECENTER = new Control("button", "Recenter");
    private static final Control MAPS_HALF = new Control("button", "Show half the search");
    private static final Set<Control> MAPS_RESIZE = withButtons(Set.of(MAPS_HALF), "Raise the search", "Lower the search");
    private static final Set<Control> MAPS_CATEGORIES = withButtons(Set.of(), "Coffee", "Food", "Gas", "Pharmacy", "Groceries", "Gym");
    private static final Pattern MAPS_RESULT_POSITION = Pattern.compile("Open result in position " + ROW_ORDINAL);
    private static final Pattern MAPS_SAVED_POSITION = Pattern.compile("Open saved place in position (?:[1-9][0-9]?|1[0-9]{2}|200)");
    private static final ComponentName NATIVE_CAMERA = new ComponentName("ai.alphacompute.native.camera",
        "ai.alphacompute.nativeapp.camera.CameraActivity");
    private static final Set<String> CAMERA_PHOTO_FLASH = Set.of("Flash off", "Flash auto", "Flash on");
    private static final Set<String> CAMERA_VIDEO_LIGHTS = Set.of("Light off", "Light on");
    private static final Set<String> CAMERA_ZOOM = Set.of("0.5x", "1x", "2x");
    private static final Set<Control> CAMERA_PREVIEW = withButtons(Set.of(), "Switch to front camera",
        "Switch to back camera", "Timer: Off", "Timer: 3s", "Timer: 10s");
    private static final ComponentName NATIVE_FILES = new ComponentName("ai.alphacompute.native.files",
        "ai.alphacompute.nativeapp.files.FilesActivity");
    private static final Map<Control, String> FILES_HANDOFF_REVIEWS = Map.of(
        new Control("button", "Scan document"), "This opens the document scanner. You choose what to capture.",
        new Control("button", "Open a file"), "This opens the file picker. You choose the file. Files can keep read access to it.");
    private static final Set<Control> FILES_CATEGORIES = withButtons(Set.of(), "Files tools", "All files",
        "Downloads", "Images", "Videos", "Audio", "Documents", "Trash");
    private static final Set<Control> FILES_LIBRARY = withButtons(Set.of(), "Files options", "Parent folder", "Refresh", "Internal storage");
    private static final Pattern FILES_ENTRY_POSITION = Pattern.compile("Open (?:folder|PDF|image|text) in position (" + ROW_ORDINAL + ")");
    private static final Pattern FILES_SELECTION_POSITION = Pattern.compile("Toggle item in position " + ROW_ORDINAL);
    private static final Pattern FILES_BREADCRUMB_POSITION = Pattern.compile("Open breadcrumb in position (?!1$)" + ROW_ORDINAL);
    private static final ComponentName NATIVE_WALLET = new ComponentName("ai.alphacompute.native.wallet",
        "ai.alphacompute.nativeapp.wallet.WalletActivity");
    private static final String WALLET_SECTIONS = "wallet-sections";
    private static final Control WALLET_CRYPTO = new Control("button", "Crypto");
    private static final Control WALLET_PASSES = new Control("button", "Passes & Cards");
    private static final Control WALLET_ADD = new Control("button", "Add pass");
    private static final Control WALLET_RECEIVE = new Control("button", "Receive");
    private static final ComponentName NATIVE_PHOTOS = new ComponentName("ai.alphacompute.native.photos",
        "ai.alphacompute.nativeapp.photos.PhotosActivity");
    private static final Set<Control> PHOTOS_SEARCH = Set.of(new Control("field", "Search photos and albums"), CLEAR_SEARCH,
        new Control("button", "Photos tools"));
    private static final Set<Control> PHOTOS_TABS = withButtons(PHOTOS_SEARCH, "Library", "Albums", "Videos");
    private static final String PHOTOS_VIDEO_VIEWER = "photos-video-viewer";
    private static final String PHOTOS_VIDEO_INFO = "photos-video-info";
    private static final Control VIDEO_POSITION = new Control("field", "Video position");
    private static final Pattern PHOTOS_ALBUM_POSITION = Pattern.compile("Open album in position " + ROW_ORDINAL);
    private static final Pattern PHOTOS_ITEM_POSITION = Pattern.compile("Open item in position " + ROW_ORDINAL);
    private static final ComponentName NATIVE_SLACK = new ComponentName("ai.alphacompute.native.slack",
        "ai.alphacompute.nativeapp.slack.SlackActivity");
    private static final Control SLACK_MESSAGE = new Control("field", "Message");
    private static final ComponentName NATIVE_INBOX = new ComponentName("ai.alphacompute.native.inbox",
        "ai.alphacompute.nativeapp.inbox.InboxActivity");
    private static final Set<Control> INBOX_LIST = withButtons(Set.of(), "New email", "More mail options", "Inbox",
        "Starred", "Sent", "Archive", "All Mail", "Drafts", "Trash", "Undo", "Clear unread filter", "Load older messages");
    private static final String INBOX_COMPOSE = "inbox-compose";
    private static final Control INBOX_CLOSE = new Control("button", "Close compose");
    private static final ComponentName NATIVE_WORKFLOWS = new ComponentName("ai.alphacompute.native.workflows",
        "ai.alphacompute.nativeapp.workflows.WorkflowsActivity");
    private static final String WORKFLOWS_LIST = "workflows-list";
    private static final String WORKFLOWS_FILTERS = "workflows-filters";
    private static final Set<String> WORKFLOW_TYPES = Set.of("All workflows", "Workflows", "Automations", "Schedules");
    private static final Set<String> WORKFLOW_TABS = Set.of("Approvals", "Run history");
    private static final Set<String> WORKFLOW_STATUS = Set.of("All", "Active", "Paused");
    private static final String WORKFLOWS_EDITOR = "workflows-editor";
    private static final Control WORKFLOW_DATE = new Control("field", "Date (YYYY-MM-DD)");
    private static final Control WORKFLOW_ONCE = new Control("option", "One-time");
    private static final Set<String> WORKFLOW_PRESETS = Set.of("Daily", "Weekdays", "Weekends", "Mondays", WORKFLOW_ONCE.label());
    private static final Pattern NATIVE_CONVERSATION_POSITION = Pattern.compile("Open conversation in position " + ROW_ORDINAL);
    private static final Pattern CHECKLIST_FIELD = Pattern.compile("Checklist item [1-9][0-9]{0,8}");
    private static final Pattern CHECKLIST_TOGGLE = Pattern.compile("(?:Check|Uncheck) item [1-9][0-9]{0,8}");
    private static final Pattern SAVED_NOTE_OPEN = Pattern.compile("Open note in position " + ROW_ORDINAL);

    private record App(ComponentName activity, String name, Map<String, Set<Control>> layers) {
        String view() { return PHONE_USE_HUD.equals(activity) ? HUD_VIEW : name.toLowerCase(Locale.ROOT); }
        boolean localAssistant() { return NATIVE_ASSISTANT.equals(activity); }
        boolean localControlsOnly() { return localAssistant() || BROWSER_ACTIVITY.equals(activity); }

        int controlLimit(String layer) {
            if (NATIVE_CLOCK.equals(activity)) {
                if (clockAlarmDraft(layer)) return CLOCK_ALARM_DRAFT.size() - 1;
                return switch (layer) {
                    case "clock-alarms", "clock-world", "clock-add-city" -> AlphaIpcContract.MAX_SCREEN_CONTROLS;
                    case "clock-timer" -> SuiteScreenObservation.ClockRows.TIMER_CONTROL_LIMIT;
                    default -> 16;
                };
            }
            if (layers.containsKey(layer)) {
                switch (layer) {
                    case "photos-all", "photos-videos", "photos-albums", "photos-album", "inbox-list", "inbox-search",
                        "calendar-day", "calendar-agenda", "calendar-search", WORKFLOWS_LIST,
                        NATIVE_PHONE_CONTACTS, NATIVE_PHONE_RECENTS, NATIVE_MESSAGES_LIST,
                        "maps-main", MAPS_PANE, MAPS_SAVED -> { return AlphaIpcContract.MAX_SCREEN_CONTROLS; }
                }
            }
            return switch (activity.getPackageName()) {
                case NATIVE_NOTES, REMINDERS_PACKAGE, CALENDAR_PACKAGE -> SAVED_ROWS_CONTROL_LIMIT;
                case NATIVE_PHONE -> layers.get(NATIVE_PHONE_KEYPAD).size();
                default -> 16;
            };
        }
    }

    private static final String ASSISTANT_CHAT = "assistant-chat";
    private static final String ASSISTANT_ATTACH = "assistant-attach";
    private static final String ASSISTANT_SEARCH = "assistant-search";
    private static final String ASSISTANT_SCOPE = " in the Assistant app";
    private static final String ASSISTANT_THREADS = "assistant-threads";
    private static final String ASSISTANT_RUNTIME = "assistant-runtime";
    private static final String ASSISTANT_VOICE_FALLBACK = "assistant-voice-fallback";
    static final String ASSISTANT_UNSEEN = "I couldn’t see the Assistant app’s current controls.";
    static final String TAB_UNAVAILABLE = "I can’t tell which tab is selected here.";
    static final String MENU_UNAVAILABLE = "I can’t tell which menu is open here.";

    private enum AssistantDraftField {
        COMPOSER(ASSISTANT_CHAT, "Message Alpha"),
        SEARCH(ASSISTANT_SEARCH, "Search messages"),
        VOICE_PROMPT(ASSISTANT_VOICE_FALLBACK, "Voice prompt");

        final String layer;
        final Control control;
        final String target;

        AssistantDraftField(String layer, String label) {
            this.layer = layer;
            control = new Control("field", label);
            target = label + ASSISTANT_SCOPE;
        }
    }

    sealed interface AssistantCommand {
        Set<String> layers();
        Control control();

        default boolean readsControls() {
            return this == AssistantNavigation.READ;
        }

        default boolean appOnly() {
            return this instanceof AssistantFill || this == AssistantNavigation.ATTACH ||
                this == AssistantNavigation.SEARCH || layers().contains(ASSISTANT_SEARCH);
        }

        static AssistantCommand parse(String request) {
            for (AssistantDraftField field : AssistantDraftField.values()) {
                String literal = AlphaIpcContract.localDraft(request, field.target);
                if (literal != null) return new AssistantFill(field, literal);
            }
            String command = request.trim();
            if (AlphaIpcContract.isExplicitScreenRead(command)
                || "What controls are on the Assistant app?".equalsIgnoreCase(command)) return AssistantNavigation.READ;
            var named = AlphaIpcContract.namedScreenRequest(command);
            String target = named == null ? null : named.group(1);
            if (target == null) return null;
            for (AssistantNavigation navigation : AssistantNavigation.values()) {
                if (navigation.control == null) continue;
                String scope = navigation.appOnly() ? ASSISTANT_SCOPE : "";
                if ((navigation.control.label() + scope).equalsIgnoreCase(target)) return navigation;
            }
            return null;
        }
    }

    record AssistantFill(AssistantDraftField field, String value) implements AssistantCommand {
        @Override public Set<String> layers() { return Set.of(field.layer); }
        @Override public Control control() { return field.control; }

        boolean valid() { return !value.isBlank() && value.length() <= MAX_FIELD_LENGTH; }
    }

    private enum AssistantNavigation implements AssistantCommand {
        READ(null),
        ATTACH("Attach", ASSISTANT_CHAT),
        SEARCH("Search chat", ASSISTANT_ATTACH),
        PREVIOUS_MATCH("Previous match", ASSISTANT_SEARCH),
        NEXT_MATCH("Next match", ASSISTANT_SEARCH),
        CLOSE_SEARCH("Close search", ASSISTANT_SEARCH),
        THREADS("Threads", ASSISTANT_CHAT),
        CLOSE_THREADS("Close threads", ASSISTANT_THREADS),
        NEW_THREAD("New", ASSISTANT_THREADS),
        RUNTIME("Runtime status", ASSISTANT_CHAT, ASSISTANT_THREADS),
        CLOSE_RUNTIME("Close runtime status", ASSISTANT_RUNTIME),
        CLOSE_VOICE_INPUT("Close voice input", ASSISTANT_VOICE_FALLBACK);

        private final Set<String> layers;
        private final Control control;

        AssistantNavigation(String label, String... layers) {
            this.layers = Set.of(layers);
            this.control = label == null ? null : new Control("button", label);
        }

        @Override public Set<String> layers() { return layers; }
        @Override public Control control() { return control; }
    }

    private static final Control NEW_MESSAGE_DRAFT = new Control("field", "Message (optional)");
    private static final Set<Control> PHONE_TABS = withButtons(Set.of(), "Recents", "Contacts", "Keypad", "Voicemail");
    private static final Set<Control> PHONE_LIST = withField(withButtons(PHONE_TABS, CLEAR_SEARCH.label()), "Search contacts & places");
    private static final Control HUD_COLLAPSE = new Control("button", "Collapse HUD sheet");
    static final ComponentName BROWSER_ACTIVITY = new ComponentName(AlphaIpcContract.NATIVE_BROWSER_PACKAGE,
        "ai.alphacompute.nativeapp.browser.BrowserActivity");

    private static final Control LIBRARY_RETRY = new Control("button", "Retry");

    // Page context always comes from the signed page source. These controls are local, named operations only.
    private static final App BROWSER = new App(BROWSER_ACTIVITY, "Browser", Map.of(
        "browser-home", withButtons(withField(BROWSER_CHROME, "Search Google or type a URL"), "Clear search"),
        "browser-page", BROWSER_CHROME,
        "browser-failed", Set.of(new Control("button", "Edit address")),
        "browser-address", Set.of(new Control("field", "Address"), new Control("button", "Clear address"),
            new Control("button", "Cancel editing")),
        "browser-menu", Set.of(new Control("button", "Close menu"), new Control("button", "Library"),
            new Control("button", "New tab"), new Control("button", "Find in page")),
        "browser-tabs", browserTabs(),
        "browser-bookmarks", BROWSER_LIBRARY,
        "browser-history", BROWSER_LIBRARY,
        "browser-library", withButtons(BROWSER_LIBRARY, "Retry"),
        BROWSER_FIND, FIND_WITH_STEPS));

    private static final Set<Control> OTHER_BROWSER_PAGE_CONTROLS = Set.of(
        new Control("field", "Search or enter URL"), new Control("button", "Back"), new Control("button", "Forward"),
        new Control("button", "Reload"), new Control("button", "Remove bookmark"), new Control("button", "Bookmark page"),
        new Control("button", "Ask Alpha"), new Control("button", "New tab"));

    record BrowserCommand(Control control, String value) {
        private static final List<String> FIELD_PREFIXES = List.of("", "the ", "my ", "this ");
        private static final List<String> FIELD_SUFFIXES = List.of(" field", "");
        private static final Pattern BUTTON = Pattern.compile("(?i)(?:the )?(.+?) button");
        private static final Pattern SPACING = Pattern.compile("[\\p{Z}\\p{Cc}]+");
        private static final Pattern TYPING = Pattern.compile("(?i)(?:type|enter) ");
        private static final Pattern DESTINATION = Pattern.compile("(?i) in(?:to)? ((?:" + String.join("|", FIELD_PREFIXES)
            + ")(?:" + String.join("|", BROWSER.layers().values().stream().flatMap(Set::stream)
                .filter(control -> "field".equals(control.role())).map(control -> Pattern.quote(control.label())).toList())
            + "))(?!\\p{L})(?: field[.!?]*)?");
        private static final Pattern UNSAFE_LITERAL = Pattern.compile(
            "(?i)^\\p{Z}|\\p{Z}$|[\\p{Cc}\\p{Zl}\\p{Zp}\"“”]| in(?:to)? "
                + "|\\b(?:then|instead|unless|without|and (?:press|tap|click|fill|open|type|enter|search|submit|send))\\b");

        static AlphaOverlayChatClient.NamedPhoneUse localRequest(String request) {
            String command = AlphaIpcContract.localFieldCommand(request);
            var typing = TYPING.matcher(command);
            if (!typing.lookingAt()) return AlphaOverlayChatClient.namedPhoneUse(command);
            var destination = DESTINATION.matcher(command);
            if (!destination.find() || destination.end() != command.length() || destination.start() <= typing.end()
                || destination.start() - typing.end() > MAX_FIELD_LENGTH) return null;
            String value = command.substring(typing.end(), destination.start());
            if (UNSAFE_LITERAL.matcher(value).find()) return null;
            return new AlphaOverlayChatClient.NamedPhoneUse("fill", destination.group(1), value);
        }

        static boolean targetsDraft(String request) {
            String unquoted = request.replaceAll("[\"'“”‘’]", "");
            String normalized = SPACING.matcher(unquoted).replaceAll(" ").stripLeading();
            String command = AlphaIpcContract.localFieldCommand(normalized);
            if (TYPING.matcher(command).lookingAt()) return DESTINATION.matcher(command).find();
            for (var controls : BROWSER.layers().values()) {
                for (Control control : controls) {
                    if (!"field".equals(control.role())) continue;
                    for (String prefix : FIELD_PREFIXES) {
                        for (String suffix : FIELD_SUFFIXES) {
                            if (AlphaIpcContract.localDraft(normalized, prefix + control.label() + suffix) != null) return true;
                        }
                    }
                }
            }
            return false;
        }

        static boolean readsControls(String request, boolean sharedPage) {
            return sharedPage ? AlphaIpcContract.asksForScreenControls(request) : AlphaIpcContract.isExplicitScreenRead(request);
        }

        boolean availableOn(String layer) {
            return BROWSER.layers().getOrDefault(layer, Set.of()).contains(control);
        }

        static BrowserCommand parse(AlphaOverlayChatClient.NamedPhoneUse named) {
            if (named == null) return null;
            boolean fill = "fill".equals(named.kind());
            if (fill ? named.text() == null || named.text().isBlank() || named.text().length() > MAX_FIELD_LENGTH
                : !"press".equals(named.kind()) || named.text() != null) return null;
            String label = named.label();
            if (label == null) return null;
            if (fill) {
                for (String suffix : FIELD_SUFFIXES) {
                    int end = label.length() - suffix.length();
                    if (!label.regionMatches(true, end, suffix, 0, suffix.length())) continue;
                    for (String prefix : FIELD_PREFIXES) {
                        if (end <= prefix.length() || !label.regionMatches(true, 0, prefix, 0, prefix.length())) continue;
                        Control field = find(label.substring(prefix.length(), end), true);
                        if (field != null) return new BrowserCommand(field, named.text());
                    }
                }
                return null;
            }
            Control target = find(label, false);
            if (target == null) {
                String plain = label.replaceFirst("[.!?]+$", "");
                if (!plain.equals(label)) target = find(plain, false);
                var button = BUTTON.matcher(plain);
                if (target == null && button.matches()) target = find(button.group(1), false);
            }
            return target == null ? null : new BrowserCommand(target, null);
        }

        private static Control find(String label, boolean fill) {
            for (var controls : BROWSER.layers().values()) {
                for (Control control : controls) {
                    if (fill == "field".equals(control.role()) && control.label().equalsIgnoreCase(label)) return control;
                }
            }
            return null;
        }

        String summary() {
            return (value == null ? "Press " : "Fill ") + control.label();
        }
    }

    private static final ComponentName SETTINGS_HUB = new ComponentName("ai.alphacompute.os.settings", "ai.alphacompute.os.settings.AlphaSettingsHubActivity");

    /** These signed activities can offer their own controls, never a generic screen observation. */
    static boolean requiresAppControls(ComponentName target) {
        return NATIVE_ASSISTANT.equals(target) || NATIVE_CALENDAR.equals(target) || NATIVE_WORKFLOWS.equals(target)
            || NATIVE_WALLET.equals(target) || SETTINGS_HUB.equals(target)
            || (target != null && AlphaSuitePolicy.defaults().ruleForSuiteActivity(target.getPackageName(), target.getClassName()) != null
                && AlphaControlPolicy.isBlockedTarget(target.getPackageName(), target.getClassName()));
    }

    private static final List<App> APPS = List.of(
        new App(AOSP_LAUNCHER, "Launcher", Map.of(
            "launcher-home-menu", Set.of(new Control("button", "Apps list")),
            "launcher-apps", Set.of(new Control("field", "Search apps")))),
        new App(NATIVE_ASSISTANT, "Assistant", assistantLayers()),
        new App(PHONE_USE_HUD, "Phone Use HUD", Map.of(
            HUD_COLLAPSED, Set.of(new Control("button", "Expand HUD sheet")),
            HUD_PHONE, Set.of(new Control("button", "Digest"), HUD_COLLAPSE),
            HUD_DIGEST, Set.of(new Control("button", "Phone Use"), HUD_COLLAPSE))),
        new App(new ComponentName(NATIVE_NOTES, "ai.alphacompute.nativeapp.notes.NotesActivity"),
            "Notes", Map.ofEntries(
                Map.entry("notes-list", withButtons(Set.of(new Control("field", "Search your notes"), CLEAR_SEARCH),
                    "New note", "Search notes", "Close search", "Notes options", "Clear folder filter", "Show all notes")),
                Map.entry(NATIVE_NOTES_OPTIONS, withButtons(Set.of(NOTES_LIST, NOTES_GRID), "Select", "New folder", "Recently deleted")),
                Map.entry(NATIVE_NOTES_SELECTION, Set.of(new Control("button", "Done"))),
                Map.entry(NATIVE_NOTES_TRASH, Set.of(new Control("heading", "Recently deleted"), new Control("button", "Close recently deleted"))),
                Map.entry(NATIVE_NOTES_MOVE, Set.of(new Control("button", "Close move to folder"))),
                Map.entry(NATIVE_NOTES_FOLDER, FOLDER_DRAFT),
                Map.entry(NATIVE_NOTE_OPTIONS, withButtons(NOTE_PIN_ACTIONS, "Close note options", MOVE_TO_FOLDER)),
                Map.entry(NATIVE_NOTE_ANALYSIS, Set.of(new Control("button", "Close note analysis"))),
                Map.entry(NATIVE_NOTE_RECORDING, withButtons(Set.of(), "Pause", "Resume")),
                Map.entry(NATIVE_NOTE_KEEP, Set.of(new Control("button", "Keep"))),
                Map.entry("notes-editor", withButtons(withField(withField(NOTE_EDITOR_EXITS, "Title"), "Note"),
                    "More options", MOVE_TO_FOLDER, "Add checklist", "List item")))),
        new App(new ComponentName(NATIVE_PHONE, "ai.alphacompute.nativeapp.phone.PhoneActivity"),
            "Phone", Map.of(
                NATIVE_PHONE_RECENTS, withButtons(PHONE_LIST, "Contact", "Save"),
                NATIVE_PHONE_CONTACTS, withButtons(PHONE_LIST, "New contact"),
                NATIVE_PHONE_VOICEMAIL, PHONE_LIST,
                NATIVE_PHONE_KEYPAD, withButtons(PHONE_TABS, "Backspace", "Add to contacts",
                    "0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "#"),
                "phone-new-contact", Set.of(new Control("field", "Name"), new Control("field", "Phone"),
                    new Control("field", "Label (optional)"), new Control("button", "Cancel")),
                "phone-contact-details", Set.of(new Control("button", "Close contact details")))),
        new App(new ComponentName(NATIVE_MESSAGES, "ai.alphacompute.nativeapp.messages.MessagesActivity"),
            "Messages", Map.of(
                NATIVE_MESSAGES_LIST, withButtons(Set.of(new Control("field", "Search messages"), CLEAR_SEARCH),
                    "Start chat", "Load earlier conversations"),
                NATIVE_NEW_CONVERSATION, Set.of(new Control("field", "Recipient"), new Control("field", "Phone number"),
                    NEW_MESSAGE_DRAFT, new Control("button", "Cancel")),
                NATIVE_MESSAGES_THREAD, Set.of(MESSAGES_BACK, MESSAGES_EARLIER, new Control("button", "Attach"),
                    new Control("field", "Text message"), new Control("field", "RCS message")),
                "messages-attachments", Set.of(new Control("button", "Close attachments")))),
        new App(NATIVE_SIGNAL, "Signal", Map.of(
            SIGNAL_CHATS, withTabs(Set.of(new Control("field", "Search Signal"), CLEAR_SEARCH),
                "All", "Unread", "Groups", "Requests"),
            SIGNAL_CONVERSATION, Set.of(SIGNAL_BACK, SIGNAL_MESSAGE, SIGNAL_CAPTION, CLEAR_SEARCH,
                new Control("button", "Search in chat"), new Control("field", "Search messages in chat")))),
        BROWSER,
        new App(NATIVE_CALENDAR, "Calendar", Map.of(
            "calendar-day", withButtons(CALENDAR_OVERVIEW, "Retry", "Previous week", "Next week"),
            "calendar-agenda", withButtons(CALENDAR_OVERVIEW, "Day"),
            "calendar-month", CALENDAR_MONTH,
            "calendar-search", Set.of(CALENDAR_MONTH_PICKER, CALENDAR_ADD, CALENDAR_TODAY, CALENDAR_DISMISS,
                new Control("button", "Close search"), new Control("field", "Search events")),
            CALENDAR_NEW_EVENT, CALENDAR_DRAFT,
            CALENDAR_EDIT_EVENT, CALENDAR_DRAFT,
            "calendar-reminder", Set.of(CALENDAR_DISMISS, new Control("button", "Back to calendar")),
            "calendar-event-detail", withButtons(Set.of(CALENDAR_DISMISS), "Close event", "Edit event"))),
        new App(NATIVE_CLOCK, "Clock", Map.ofEntries(
            Map.entry("clock-alarms", withButtons(CLOCK_TABS, "New alarm")),
            Map.entry(CLOCK_ALARM_OPTIONS, Set.of(new Control("button", "Edit"))),
            Map.entry("clock-timer", withButtons(CLOCK_TABS, "New timer")),
            Map.entry("clock-stopwatch", withButtons(CLOCK_TABS, "Start", "Pause", "Resume", "Lap")),
            Map.entry("clock-world", withButtons(CLOCK_TABS, "Add city")),
            Map.entry("clock-city-options", Set.of(new Control("heading", "City options"))),
            Map.entry(CLOCK_NEW_ALARM, CLOCK_ALARM_DRAFT),
            Map.entry(CLOCK_EDIT_ALARM, CLOCK_ALARM_DRAFT),
            Map.entry(CLOCK_SNOOZE, Set.of(CLOSE_SNOOZE)),
            Map.entry("clock-new-timer", Set.of(new Control("field", "Timer label"), new Control("button", "Back to timers"),
                new Control("button", "Increase Hours"), new Control("button", "Decrease Hours"),
                new Control("button", "Increase Minutes"), new Control("button", "Decrease Minutes"),
                new Control("button", "Increase Seconds"), new Control("button", "Decrease Seconds"))),
            Map.entry("clock-add-city", Set.of(SEARCH_CITIES, CLEAR_SEARCH, new Control("button", "Close add city"))))),
        new App(NATIVE_CONTACTS, "Contacts", Map.of(
            "contacts-permission", Set.of(new Control("heading", "Contacts off")),
            CONTACTS_LIST, CONTACTS_DIRECTORY,
            CONTACTS_FAVORITES, CONTACTS_DIRECTORY,
            "contacts-detail", Set.of(new Control("button", "Back to contacts"), new Control("button", "Edit contact")),
            CONTACTS_NEW, CONTACTS_DRAFT,
            CONTACTS_EDIT, CONTACTS_DRAFT)),
        new App(NATIVE_REMINDERS, "Reminders", Map.ofEntries(
            Map.entry(REMINDERS_OVERVIEW, Set.of(REMINDERS_NEW, SEARCH_REMINDERS, REMINDERS_CLEAR,
                new Control("button", "Reminders"),
                new Control("button", "Today"), new Control("button", "Scheduled"), new Control("button", "All"),
                new Control("button", "Overdue"), new Control("button", "Completed"), new Control("button", "New list"))),
            Map.entry(REMINDERS_NEW_LIST, withField(REMINDER_LIST_EXITS, "List name")),
            Map.entry(REMINDERS_SEARCH, Set.of(REMINDERS_NEW, SEARCH_REMINDERS, REMINDERS_CLEAR)),
            Map.entry(REMINDERS_LIST, Set.of(REMINDERS_NEW, REMINDERS_BACK, new Control("button", "Sort and filter"), new Control("field", "New reminder..."))),
            Map.entry(REMINDERS_FILTERS, reminderFilters()),
            Map.entry(REMINDERS_EDITOR, REMINDERS_EDITOR_CONTROLS),
            Map.entry(REMINDERS_EDIT_EDITOR, REMINDERS_EDITOR_CONTROLS),
            Map.entry(REMINDERS_PICK_LIST, REMINDERS_EDITOR_PAGE),
            Map.entry("reminders-editor-priority", withButtons(REMINDERS_EDITOR_PAGE, "None", "Low", "Medium", "High")),
            Map.entry("reminders-editor-repeat", withButtons(REMINDERS_EDITOR_PAGE, "Never", "Daily", "Weekdays", "Weekends",
                "Weekly", "Biweekly", "Monthly", "Every 3 months", "Every 6 months", "Yearly")),
            Map.entry("reminders-editor-alert", withButtons(REMINDERS_EDITOR_PAGE, "No alert", "At due time", "5 minutes before",
                "15 minutes before", "30 minutes before", "1 hour before")))),
        new App(NATIVE_TELEGRAM, "Telegram", Map.of(
            "telegram-chats", withTabs(withButtons(Set.of(TELEGRAM_SEARCH, CLEAR_SEARCH),
                "New chat", "Saved Messages", "More Telegram options"), "All", "Unread", "Archived"),
            "telegram-menu", Set.of(new Control("button", "Refresh")),
            "telegram-new-chat", Set.of(new Control("field", "Username (e.g. @alex)"), new Control("button", "Cancel")),
            TELEGRAM_CONVERSATION, Set.of(TELEGRAM_BACK, TELEGRAM_MESSAGE, TELEGRAM_CHAT_SEARCH, CLEAR_SEARCH,
                new Control("button", "Search in chat")))),
        new App(NATIVE_MAPS, "Maps", Map.of(
            "maps-main", withButtons(MAPS_SEARCH, MAPS_OPEN.label(), MAPS_INFO.label(), MAPS_RECENTER.label()),
            MAPS_PANE, mapsSearchControls(),
            MAPS_CREDITS, Set.of(new Control("button", "Close map credits")),
            MAPS_RESULTS, withButtons(MAPS_SEARCH, "Close results"),
            "maps-place-detail", withButtons(MAPS_SEARCH, "Close place detail", "Rename"),
            MAPS_PLACE_NAME, MAPS_NAME_DRAFT,
            "maps-directions", withButtons(MAPS_SEARCH, "Close directions"),
            MAPS_SAVED, withButtons(MAPS_SEARCH, MAPS_CLOSE_SAVED.label()))),
        new App(NATIVE_CAMERA, "Camera", Map.of(
            "camera-permission", Set.of(new Control("heading", "Allow camera access")),
            "camera-photo", withButtons(CAMERA_PREVIEW, "Video"),
            "camera-video", withButtons(CAMERA_PREVIEW, "Photo"))),
        new App(NATIVE_FILES, "Files", Map.of(
            "files-home", withButtons(FILES_CATEGORIES, "Search files"),
            "files-library", FILES_LIBRARY,
            "files-filter", filterControls(),
            FILES_FOLDER_DRAFT, FOLDER_DRAFT,
            FILES_RENAME_DRAFT, withButtons(Set.of(new Control("field", "Name")), "Cancel"),
            "files-tools", withButtons(FILES_HANDOFF_REVIEWS.keySet(), "Filter files", "Grid view", "List view", "Date", "Name", "Size",
                "New folder", "Browse storage", "Select"),
            "files-selection", withButtons(Set.of(), "Cancel selection", "Select all", "Details"),
            "files-preview", withButtons(Set.of(), "Close preview", "File actions", "Previous page", "Next page"),
            "files-preview-actions", withButtons(Set.of(), "Details", "Rename", "Delete"),
            "files-info", withButtons(Set.of(), "Close", "Preview", "Rename", "Delete"))),
        new App(NATIVE_WALLET, "Wallet", Map.of(
            WALLET_SECTIONS, Set.of(WALLET_CRYPTO, WALLET_PASSES, WALLET_RECEIVE, WALLET_ADD),
            "wallet-add-pass", withButtons(Set.of(new Control("field", "Pass title"), new Control("field", "Issuer"),
                new Control("field", "Subtitle")), "Close add pass", "Boarding pass", "Event ticket", "Loyalty card",
                "Membership card", "Transit pass"),
            "wallet-pass-detail", Set.of(new Control("button", "Close pass")),
            "wallet-receive", Set.of(new Control("button", "Close receive")),
            "wallet-transfer-draft", Set.of(new Control("button", "Close transfer draft")))),
        new App(NATIVE_PHOTOS, "Photos", Map.of(
            "photos-all", PHOTOS_TABS, "photos-videos", PHOTOS_TABS, "photos-albums", PHOTOS_TABS,
            "photos-album", withButtons(PHOTOS_SEARCH, "Back to albums"),
            "photos-tools", withButtons(Set.of(), "Search", "Hide search"),
            "photos-viewer", withButtons(Set.of(VIDEO_POSITION), "Close photo", "Previous photo", "Next photo", "Previous item", "Next item", "Photo info", "Info",
                "Play", "Pause", "Mute", "Unmute"),
            "photos-info", withButtons(Set.of(), "Close info", "Close photo info"),
            PHOTOS_VIDEO_VIEWER, withButtons(Set.of(VIDEO_POSITION), "Close video", "Previous item", "Next item", "Video info", "Info",
                "Play", "Pause", "Mute", "Unmute"),
            PHOTOS_VIDEO_INFO, Set.of(new Control("button", "Close video info")))),
        new App(NATIVE_SLACK, "Slack", Map.of(
            "slack-channels", withTabs(withButtons(Set.of(new Control("field", "Search Slack"), CLEAR_SEARCH),
                "New message", "More Slack options"), "All", "Unread", "Mentions", "Channels", "Direct"),
            "slack-menu", Set.of(new Control("button", "Refresh")),
            "slack-new-dm", Set.of(new Control("field", "Find a person"), new Control("button", "Close")),
            "slack-conversation", withButtons(Set.of(SLACK_MESSAGE), "Back to channels", "Open thread"),
            "slack-thread", Set.of(SLACK_MESSAGE, new Control("button", "Back to channel")))),
        new App(NATIVE_INBOX, "Inbox", Map.of(
            "inbox-signed-out", Set.of(new Control("heading", "Sign in to Alpha")),
            "inbox-list", withButtons(INBOX_LIST, "Search mail"),
            "inbox-search", withButtons(withField(INBOX_LIST, "Search mail"), "Clear search", "Close search", "Search"),
            "inbox-menu", withButtons(Set.of(), "Refresh mail", "Unread only", "Show all mail"),
            "inbox-message", withButtons(Set.of(), "Back", "Reply", "Reply all", "Forward", "Restore to Inbox"),
            INBOX_COMPOSE, Set.of(INBOX_CLOSE, new Control("field", "To"), new Control("field", "Cc"),
                new Control("field", "Subject"), new Control("field", "Message")))),
        new App(NATIVE_WORKFLOWS, "Workflows", Map.of(
            WORKFLOWS_LIST, withButtons(Set.of(), "Filter workflows", "Add to Workflows"),
            WORKFLOWS_FILTERS, withButtons(Set.of(CLEAR_SEARCH, new Control("field", "Search routines")), "Close filters", "Refresh workflows", "Done"),
            "workflows-add", withButtons(Set.of(), "Back", "Automation", "Scheduled digest", "More options", "Fewer options"),
            "workflows-detail", Set.of(new Control("button", "Back")),
            WORKFLOWS_EDITOR, withButtons(Set.of(new Control("field", "Name"), new Control("field", "Instructions"),
                WORKFLOW_DATE, new Control("field", "Time (e.g. 09:00 or 8:30 AM)")), "Close editor", "Cancel", "Review workflow"))),
        new App(SETTINGS_HUB, "Settings", settingsLayers()));

    private static Map<String, Set<Control>> assistantLayers() {
        var layers = new LinkedHashMap<String, Set<Control>>();
        for (var field : AssistantDraftField.values()) {
            layers.computeIfAbsent(field.layer, ignored -> new HashSet<>()).add(field.control);
        }
        for (var command : AssistantNavigation.values()) {
            for (String layer : command.layers()) {
                layers.computeIfAbsent(layer, ignored -> new HashSet<>()).add(command.control());
            }
        }
        layers.replaceAll((layer, controls) -> Set.copyOf(controls));
        return Map.copyOf(layers);
    }

    private static Map<String, Set<Control>> settingsLayers() {
        Set<Control> back = Set.of(new Control("button", "Back"));
        var layers = new LinkedHashMap<String, Set<Control>>();
        var links = new HashSet<>(NativeSettingsScreen.OWNER_PAGES.values());
        links.addAll(List.of(NativeSettingsScreen.RESIDENT_AGENT, NativeSettingsScreen.LOCAL_AI_TITLE,
            NativeSettingsScreen.Panel.PHONE_USE.title, NativeSettingsScreen.NOTIFICATION_SUMMARIES,
            NativeSettingsScreen.PLAY_BUTTON, NativeSettingsScreen.Panel.THEMES.title,
            NativeSettingsScreen.LINUX_TERMINAL_BUTTON));
        layers.put(NativeSettingsScreen.HUB_LAYER, withButtons(Set.of(), links.toArray(String[]::new)));
        layers.put(NativeSettingsScreen.LOCAL_AI_LAYER, withButtons(back, NativeSettingsScreen.REFRESH_LOCAL_AI_STATUS));
        layers.put(NativeSettingsScreen.LINUX_TERMINAL_LAYER, withButtons(back, NativeSettingsScreen.REFRESH_LINUX_TERMINAL_STATUS));
        layers.put(NativeSettingsScreen.LOCAL_AI_METERED_LAYER, Set.of(new Control("button", NativeSettingsScreen.LOCAL_AI_METERED_CANCEL)));
        for (var page : NativeSettingsScreen.OWNER_PAGES.keySet()) layers.put(page, back);
        layers.put(NativeSettingsScreen.UPDATES_LAYER, withButtons(back, NativeSettingsScreen.REFRESH_UPDATE_STATUS));
        for (var panel : NativeSettingsScreen.Panel.values()) layers.put(panel.layer, back);
        for (var preview : NativeSettingsScreen.ProfilePreview.values()) {
            layers.put(preview.layer, Set.of(new Control("button", NativeSettingsScreen.CANCEL_PREVIEW)));
        }
        return Map.copyOf(layers);
    }

    private enum Roots { SINGLE, HUD_WITH_UNDERLAY }

    private static Set<Control> browserTabs() {
        var tabs = new HashSet<Control>();
        for (int position = 1; position <= 8; position++) {
            tabs.add(new Control("button", "Open tab in position " + position));
        }
        return withButtons(tabs, "Back to page", "New tab");
    }

    private static Set<Control> calendarMonth() {
        var days = new HashSet<Control>();
        for (int day = 1; day <= 31; day++) days.add(new Control("button", "Choose day " + day));
        days.add(CALENDAR_DISMISS);
        return withButtons(days, "Close month picker", CALENDAR_TODAY.label(), "Day", "Schedule", "Previous", "Next", "Search events", "Refresh");
    }

    private static Set<Control> reminderFilters() {
        var controls = new HashSet<>(REMINDER_COMPLETION);
        controls.addAll(REMINDER_DIRECTIONS);
        return Set.copyOf(controls);
    }

    private static Set<Control> mapsSearchControls() {
        var controls = new HashSet<>(MAPS_SEARCH);
        controls.add(MAPS_INFO);
        controls.add(MAPS_RECENTER);
        controls.addAll(MAPS_RESIZE);
        controls.addAll(MAPS_CATEGORIES);
        return Set.copyOf(controls);
    }

    private static Set<Control> withButtons(Set<Control> controls, String... labels) {
        var extended = new HashSet<>(controls);
        for (String label : labels) extended.add(new Control("button", label));
        return Set.copyOf(extended);
    }

    private static Set<Control> withTabs(Set<Control> controls, String... labels) {
        var extended = new HashSet<>(controls);
        for (String label : labels) extended.add(new Control("tab", label));
        return Set.copyOf(extended);
    }

    private static Set<Control> withField(Set<Control> controls, String label) {
        var extended = new HashSet<>(controls);
        extended.add(new Control("field", label));
        return Set.copyOf(extended);
    }

    private static Set<Control> filterControls() {
        var controls = new HashSet<>(FILES_CATEGORIES);
        controls.addAll(FILES_LIBRARY);
        controls.add(new Control("field", "Search files"));
        return withButtons(controls, "Clear filter", "Close filter");
    }

    private record Target(ActivityId activity, App app, Roots roots) {}

    private record Control(String role, String label) {
        static Control parse(Object role, Object label) {
            if (!(role instanceof String kind) || !(label instanceof String name)) return null;
            return ("field".equals(kind) || "button".equals(kind)) && !name.isBlank() && name.length() <= 120
                ? new Control(kind, name) : null;
        }
    }

    private record RecentPosition(int position, boolean expanded) {
        static RecentPosition parse(App app, String layer, Control control) {
            if (!NATIVE_PHONE.equals(app.activity().getPackageName()) || !NATIVE_PHONE_RECENTS.equals(layer)
                || control == null || !"button".equals(control.role())) return null;
            var label = NATIVE_RECENT_POSITION.matcher(control.label());
            return label.matches() ? new RecentPosition(Integer.parseInt(label.group(2)), "Collapse".equals(label.group(1))) : null;
        }
    }

    private static boolean opensNativeContactPosition(App app, String layer, Control control) {
        if (control == null || !"button".equals(control.role())) return false;
        if (NATIVE_CONTACTS.equals(app.activity())) {
            return (CONTACTS_LIST.equals(layer) || CONTACTS_FAVORITES.equals(layer))
                && CONTACTS_DIRECTORY_POSITION.matcher(control.label()).matches();
        }
        return NATIVE_PHONE.equals(app.activity().getPackageName()) && NATIVE_PHONE_CONTACTS.equals(layer)
            && NATIVE_CONTACT_POSITION.matcher(control.label()).matches();
    }

    private static boolean targetsNativeRow(App app, String layer, Control control) {
        if (control == null || !"button".equals(control.role())) return false;
        if (NATIVE_FILES.equals(app.activity())) {
            return "files-selection".equals(layer) && FILES_SELECTION_POSITION.matcher(control.label()).matches();
        }
        if (NATIVE_REMINDERS.equals(app.activity())) {
            if (REMINDERS_OVERVIEW.equals(layer)) return REMINDER_OPEN_LIST.matcher(control.label()).matches();
            if (REMINDERS_PICK_LIST.equals(layer)) return REMINDER_DESTINATION.matcher(control.label()).matches();
            return (REMINDERS_SEARCH.equals(layer) || REMINDERS_LIST.equals(layer))
                && SuiteScreenObservation.isReminderPosition(control.role(), control.label());
        }
        if (NATIVE_CALENDAR.equals(app.activity())) {
            if (CALENDAR_NEW_EVENT.equals(layer)) return CALENDAR_DESTINATION.matcher(control.label()).matches();
            if ("calendar-day".equals(layer) && CALENDAR_HOUR.matcher(control.label()).matches()) return true;
            return ("calendar-day".equals(layer) || "calendar-agenda".equals(layer) || "calendar-search".equals(layer))
                && SuiteScreenObservation.isCalendarEventPosition(control.role(), control.label());
        }
        if (NATIVE_WORKFLOWS.equals(app.activity())) {
            return SuiteScreenObservation.isWorkflowRoutinePosition(layer, control.role(), control.label());
        }
        if (NATIVE_CLOCK.equals(app.activity())) {
            return SuiteScreenObservation.addsClockCity(layer, control.role(), control.label());
        }
        if (NATIVE_PHOTOS.equals(app.activity())) {
            return switch (layer) {
                case "photos-albums" -> PHOTOS_ALBUM_POSITION.matcher(control.label()).matches();
                case "photos-all", "photos-album", "photos-videos" -> PHOTOS_ITEM_POSITION.matcher(control.label()).matches();
                default -> false;
            };
        }
        if (NATIVE_MAPS.equals(app.activity())) {
            return switch (layer) {
                case MAPS_RESULTS -> MAPS_RESULT_POSITION.matcher(control.label()).matches();
                case "maps-main", MAPS_PANE, MAPS_SAVED -> MAPS_SAVED_POSITION.matcher(control.label()).matches();
                default -> false;
            };
        }
        return NATIVE_MESSAGES.equals(app.activity().getPackageName()) && NATIVE_MESSAGES_LIST.equals(layer)
            && NATIVE_CONVERSATION_POSITION.matcher(control.label()).matches();
    }

    // spec/app/inbox/message.md, "Opening a row reads the exact message chosen while its account may be read"
    private static boolean opensNativeEmail(App app, String layer, Control control) {
        return NATIVE_INBOX.equals(app.activity()) && SuiteScreenObservation.isInboxEmailPosition(layer, control.role(), control.label());
    }

    private static boolean requiresNativeReview(App app, String layer, Control control) {
        if (NATIVE_NOTES.equals(app.activity().getPackageName())) {
            return NATIVE_NOTES_FOLDER.equals(layer) || (NATIVE_NOTE_OPTIONS.equals(layer) && NOTE_PIN_ACTIONS.contains(control))
                || ("notes-editor".equals(layer) && NOTE_EDITOR_EXITS.contains(control));
        }
        if (NATIVE_MAPS.equals(app.activity())) return MAPS_PLACE_NAME.equals(layer) || MAPS_RECENTER.equals(control);
        if (NATIVE_CAMERA.equals(app.activity())) {
            return ("camera-photo".equals(layer) && "Video".equals(control.label()))
                || ("camera-video".equals(layer)
                    && Set.of("Light on", "Switch to front camera", "Switch to back camera").contains(control.label()));
        }
        if (NATIVE_FILES.equals(app.activity())) {
            return FILES_NAME_DRAFTS.contains(layer) || FILES_HANDOFF_REVIEWS.containsKey(control)
                || Set.of("New folder", "Rename", "Delete").contains(control.label());
        }
        if (NATIVE_PHOTOS.equals(app.activity())) {
            return PHOTOS_ITEM_POSITION.matcher(control.label()).matches()
                || Set.of("Previous photo", "Next photo", "Previous item", "Next item", "Play", "Unmute").contains(control.label());
        }
        if (NATIVE_SLACK.equals(app.activity())) return SLACK_MESSAGE.equals(control);
        if (NATIVE_INBOX.equals(app.activity())) {
            return INBOX_COMPOSE.equals(layer) || opensNativeEmail(app, layer, control)
                || "Restore to Inbox".equals(control.label()) || "Undo".equals(control.label());
        }
        if (NATIVE_WORKFLOWS.equals(app.activity())) {
            return WORKFLOWS_EDITOR.equals(layer) && !"Review workflow".equals(control.label());
        }
        if (NATIVE_TELEGRAM.equals(app.activity())) {
            return TELEGRAM_CONVERSATION.equals(layer) && (TELEGRAM_BACK.equals(control) || TELEGRAM_MESSAGE.equals(control));
        }
        if (NATIVE_CONTACTS.equals(app.activity())) {
            return contactsDraft(layer) && (CONTACTS_CANCEL.equals(control) || "field".equals(control.role()));
        }
        if (NATIVE_REMINDERS.equals(app.activity())) {
            if (REMINDERS_PICK_LIST.equals(layer)) return REMINDER_DESTINATION.matcher(control.label()).matches();
            if (REMINDERS_NEW_LIST.equals(layer)) return REMINDER_LIST_EXITS.contains(control) || "field".equals(control.role());
            if (REMINDERS_LIST.equals(layer) && REMINDER_QUICK_DAYS.contains(control.label())) return true;
            return (remindersDraft(layer) || REMINDERS_LIST.equals(layer))
                && (REMINDERS_BACK.equals(control) || "field".equals(control.role())
                    || "Date".equals(control.label()) || "Time".equals(control.label()));
        }
        if (NATIVE_CLOCK.equals(app.activity())) {
            return clockAlarmDraft(layer) && (CLOCK_CANCEL.equals(control) || "field".equals(control.role()))
                || "clock-new-timer".equals(layer) && "field".equals(control.role());
        }
        if (NATIVE_CALENDAR.equals(app.activity())) {
            if (CALENDAR_NEW_EVENT.equals(layer) && CALENDAR_DESTINATION.matcher(control.label()).matches()) return true;
            return (CALENDAR_NEW_EVENT.equals(layer) || CALENDAR_EDIT_EVENT.equals(layer))
                && (CALENDAR_CANCEL.equals(control) || "field".equals(control.role()));
        }
        if (NATIVE_WALLET.equals(app.activity())) {
            return "wallet-add-pass".equals(layer) && "field".equals(control.role());
        }
        if (NATIVE_SIGNAL.equals(app.activity())) {
            return SIGNAL_CONVERSATION.equals(layer)
                && (SIGNAL_BACK.equals(control) || SIGNAL_MESSAGE.equals(control) || SIGNAL_CAPTION.equals(control));
        }
        if (!NATIVE_MESSAGES.equals(app.activity().getPackageName())) return false;
        if (NATIVE_NEW_CONVERSATION.equals(layer)) return NEW_MESSAGE_DRAFT.equals(control);
        return NATIVE_MESSAGES_THREAD.equals(layer) && ("field".equals(control.role()) || MESSAGES_BACK.equals(control));
    }

    private static boolean clockAlarmDraft(String layer) {
        return CLOCK_NEW_ALARM.equals(layer) || CLOCK_EDIT_ALARM.equals(layer);
    }

    private static boolean contactsDraft(String layer) {
        return CONTACTS_NEW.equals(layer) || CONTACTS_EDIT.equals(layer);
    }

    private static boolean remindersDraft(String layer) {
        return REMINDERS_EDITOR.equals(layer) || REMINDERS_EDIT_EDITOR.equals(layer);
    }

    private record OfferedAction(DirectAction action, String controlId, String reviewId, String consequence, boolean disabled, String value) {
        Bundle arguments(String value, boolean reviewed) {
            Bundle result = new Bundle();
            if (controlId != null) result.putString(SuiteScreenObservation.ID, controlId);
            if (value != null) result.putString(SuiteScreenObservation.VALUE, value);
            if (reviewed) result.putBoolean(SuiteScreenObservation.REVIEWED, true);
            return result;
        }
    }

    record Offer(String view, String layer, long revision, Map<Control, OfferedAction> actions, String title, String labels, String selectionVisit) {
        private static final Pattern VISIT_ID = Pattern.compile("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");
        private static final Map<String, String> SECTION_TITLES = Map.ofEntries(
            Map.entry("browser-bookmarks", "Bookmarks"), Map.entry("browser-history", "History"),
            Map.entry("clock-world", "World Clock"), Map.entry("clock-alarms", "Alarms"),
            Map.entry("clock-timer", "Timers"), Map.entry("clock-timers", "Timers"), Map.entry("clock-stopwatch", "Stopwatch"),
            Map.entry(NATIVE_PHONE_RECENTS, "Recent calls"), Map.entry(NATIVE_PHONE_CONTACTS, "Phone contacts"),
            Map.entry(NATIVE_PHONE_KEYPAD, "Keypad"), Map.entry(NATIVE_PHONE_VOICEMAIL, "Voicemail"),
            Map.entry("photos-all", "Photo library"), Map.entry("photos-videos", "Videos"), Map.entry("photos-albums", "Albums"));
        private static final Set<String> MENU_LAYERS = Set.of(
            "launcher-home-menu", "browser-menu", "calendar-event-actions", "clock-options", "clock-city-options", CLOCK_ALARM_OPTIONS,
            "files-tools", "files-preview-actions", "files-preview-options",
            "inbox-menu", "inbox-options", "inbox-message-actions", "inbox-folders",
            NATIVE_NOTES_OPTIONS, NATIVE_NOTE_OPTIONS, "notes-options", "notes-editor-actions", "notes-detail-actions",
            "photos-tools", "photos-albums-tools", "photos-album-tools", "photos-selection-tools", "photos-viewer-actions",
            REMINDERS_FILTERS, "reminders-sort-filter", "slack-menu", "slack-options", "slack-conversation-options",
            "telegram-menu", "telegram-options", "telegram-chat-options", "workflows-actions", "workflows-automation-actions");

        String text() {
            return title == null ? labels : title;
        }

        String localAssistantSummary(ScreenRead read) {
            if (read == ScreenRead.SELECTED_TAB) return TAB_UNAVAILABLE;
            if (read == ScreenRead.OPEN_MENU) return MENU_UNAVAILABLE;
            String panel = switch (layer) {
                case ASSISTANT_CHAT -> "Chat";
                case ASSISTANT_ATTACH -> "Actions";
                case ASSISTANT_SEARCH -> "Search chat";
                case ASSISTANT_THREADS -> "Threads";
                case ASSISTANT_RUNTIME -> "Runtime status";
                case ASSISTANT_VOICE_FALLBACK -> "Voice input";
                default -> null;
            };
            if (panel == null || !"assistant".equals(view) || actions.isEmpty() || !text().isBlank()) return ASSISTANT_UNSEEN;
            return "The Assistant app is showing " + panel + ". " + controlNames(read);
        }

        String summary() {
            return summary(ScreenRead.CURRENT, view);
        }

        String summary(ScreenRead read, String app) {
            if (read == ScreenRead.SELECTED_TAB) return tabSummary(app);
            if (read == ScreenRead.OPEN_MENU) {
                return layer.startsWith(view + "-") && MENU_LAYERS.contains(layer) && title != null && !title.isBlank()
                    ? title + " is open." : MENU_UNAVAILABLE;
            }
            if (read == ScreenRead.TIMER_PRESETS && "clock".equals(view)) {
                var durations = new ArrayList<String>();
                if ("clock-timer".equals(layer) || "clock-timers".equals(layer)) {
                    actions.forEach((control, action) -> {
                        if ("option".equals(control.role()) && !action.disabled() && action.action() == null) {
                            durations.add(control.label());
                        }
                    });
                }
                return durations.isEmpty() ? "I don’t see any available preset durations here."
                    : "Available timer presets include " + String.join(", ", durations) + ".";
            }
            String visibleText = read.controlsOnly() ? Objects.toString(title, "").strip() : text().strip();
            if (actions.isEmpty() && (!read.controlsOnly() || !visibleText.isEmpty())) return visibleText;
            if (actions.isEmpty() && text().isBlank()) return "";
            if (read.controlsOnly() && visibleText.isEmpty() && !labels.isBlank()) visibleText = app;
            String names = controlNames(read);
            if (read.role() != null) {
                String heading = visibleText.isEmpty() || visibleText.equals(app)
                    ? "The current view is " + app : visibleText + " is open in " + app;
                return heading + ". " + names;
            }
            return visibleText.isEmpty() ? names : visibleText + "\n\n" + names;
        }

        private String tabSummary(String app) {
            if (!layer.startsWith(view + "-")) return TAB_UNAVAILABLE;
            String selected = null;
            for (var entry : actions.entrySet()) {
                var action = entry.getValue();
                if (!"tab".equals(entry.getKey().role()) || !"selected".equals(action.value())) continue;
                if (selected != null || action.disabled() || action.action() != null || action.consequence() != null) return TAB_UNAVAILABLE;
                selected = entry.getKey().label();
            }
            if (selected != null) return app + " has the “" + selected + "” tab selected.";
            if (title != null && title.equals(SECTION_TITLES.get(layer))) return title + " is open in " + app + ".";
            return TAB_UNAVAILABLE;
        }

        private String controlNames(ScreenRead read) {
            Set<String> controls = new LinkedHashSet<>();
            for (var entry : actions.entrySet()) {
                var control = entry.getKey();
                var action = entry.getValue();
                if (read.enabledOnly() && action.disabled()) continue;
                if (read.role() != null && !read.role().equals(control.role())) {
                    if (!"button".equals(read.role()) || action.action() == null
                        || !("option".equals(control.role()) || "toggle".equals(control.role()) || "tab".equals(control.role()))) continue;
                }
                String value = "field".equals(control.role()) ? "" : Objects.toString(action.value(), "");
                String state = switch (value) {
                    case "on", "off", "selected" -> action.value();
                    default -> "";
                };
                if (action.disabled()) state = state.isEmpty() ? "disabled" : state + ", disabled";
                String label = read.role() == null ? control.label()
                    : ("field".equals(read.role()) ? "Field" : "Button") + " “" + control.label() + "”";
                controls.add(state.isEmpty() ? label : label + " (" + state + ")");
            }
            if (controls.isEmpty()) return "I don’t see any matching controls on this screen.";
            if (read.role() != null) return String.join(". ", controls) + ".";
            return "Visible controls include " + String.join(", ", controls) + ".";
        }

        Map.Entry<Control, OfferedAction> measured(Operation operation) {
            String value = operation.value();
            if (VIDEO_POSITION.equals(operation.control()) && ("photos-viewer".equals(layer) || PHOTOS_VIDEO_VIEWER.equals(layer))
                && !SuiteScreenObservation.isClipSeconds(value)) return null;
            if (value != null && (NATIVE_NOTES_FOLDER.equals(layer) || FILES_NAME_DRAFTS.contains(layer))) {
                if (value.length() > (NATIVE_NOTES_FOLDER.equals(layer) ? NOTES_FOLDER_INPUT_LIMIT : 255)
                    || value.codePoints().anyMatch(Character::isISOControl)) return null;
                if (FILES_NAME_DRAFTS.contains(layer) && ((!value.isEmpty() && value.isBlank()) || value.contains("/") || value.contains("\\")
                    || ".".equals(value.strip()) || "..".equals(value.strip()))) return null;
            }
            var matching = actions.entrySet().stream().filter(entry -> operation.names(entry.getKey())).limit(2).toList();
            if (matching.size() != 1) return null;
            var selected = matching.getFirst();
            if (selected.getValue().action() == null) return null;
            if (value != null && MAPS_PLACE_NAME.equals(layer) && selected.getValue().controlId() == null
                && (value.length() > 300 || value.codePoints().allMatch(Character::isSpaceChar)
                    || value.codePoints().anyMatch(Character::isISOControl))) return null;
            return selected;
        }

        @SuppressWarnings("deprecation")
        static Offer parse(ComponentName activity, List<DirectAction> actions, long generation) {
            App app = appAt(activity);
            if (app == null || actions == null || actions.isEmpty() || actions.size() > AlphaIpcContract.MAX_SCREEN_CONTROLS) return null;
            SuiteScreenObservation.Profile suiteProfile = SuiteScreenObservation.profileFor(app.activity());
            if (suiteProfile != null) return suiteWeb(app, suiteProfile, actions, generation);
            Map<Control, OfferedAction> byControl = new LinkedHashMap<>();
            Set<String> ids = new HashSet<>();
            Set<Integer> rowPositions = new HashSet<>();
            String workflowType = null;
            boolean workflowStatusSelected = false;
            boolean workflowStatusVisible = false;
            Set<Set<String>> selectedGroups = new HashSet<>();
            boolean hasSelectedTab = false;
            Set<Control> seen = new HashSet<>();
            boolean expandedRecent = false;
            var clockRows = NATIVE_CLOCK.equals(activity) ? new SuiteScreenObservation.ClockRows() : null;
            boolean cityResult = false;
            boolean reminderRow = false;
            boolean savedPlace = false;
            LocalDate earliestDate = null;
            LocalDate latestDate = null;
            boolean cameraTimer = false;
            long revision = -1;
            String layer = null;
            String selectionVisit = null;
            List<NativeSettingsScreen.Choice> choices = null;
            for (DirectAction action : actions) {
                if (action == null || !usableId(action.getId()) || !ids.add(action.getId())) return null;
                Bundle extras = action.getExtras();
                if (extras == null || !PROTOCOL.equals(extras.get("protocol"))
                    || !app.view().equals(extras.get("view")) || !(extras.get("layer") instanceof String place)
                    || (layer == null && actions.size() > app.controlLimit(place))
                    || (layer != null && !layer.equals(place))
                    || !(extras.get("revision") instanceof Long version)
                    || version < 0 || version > MAX_JSON_INTEGER || (revision >= 0 && version != revision)) return null;
                var panel = NativeSettingsScreen.Panel.at(place);
                boolean hasChoices = panel != null && extras.containsKey(NativeSettingsScreen.CHOICES);
                String visit = null;
                if (extras.containsKey("selectionVisit")) {
                    boolean eligible = switch (place) {
                        case "notes-editor" -> NATIVE_NOTES.equals(activity.getPackageName());
                        case "calendar-event-detail" -> NATIVE_CALENDAR.equals(activity);
                        case "maps-place-detail", "maps-directions" -> NATIVE_MAPS.equals(activity);
                        default -> false;
                    };
                    if (!eligible || !(extras.get("selectionVisit") instanceof String token) || !VISIT_ID.matcher(token).matches()) return null;
                    visit = token;
                }
                if (layer != null && !Objects.equals(visit, selectionVisit)) return null;
                selectionVisit = visit;
                int fields = extras.size() - (visit == null ? 0 : 1);
                if (fields != (hasChoices ? 7 : 6)) return null;
                revision = version;
                layer = place;
                if ("heading".equals(extras.get("role"))) {
                    if (actions.size() != 1 || extras.size() != 6 || !(extras.get("label") instanceof String heading)
                        || !app.layers().getOrDefault(place, Set.of()).contains(new Control("heading", heading))) return null;
                    return new Offer(app.view(), place, version, Map.of(), heading, "", null);
                }
                if ((NATIVE_NOTES_OPTIONS.equals(place) || NATIVE_NOTES_SELECTION.equals(place) || NATIVE_NOTES_FOLDER.equals(place)
                    || FILES_NAME_DRAFTS.contains(place) || BROWSER_FIND.equals(place))
                    && extras.size() != 6) return null;
                if (!(extras.get("label") instanceof String label)) return null;
                boolean disabledPreset = "option-disabled".equals(extras.get("role"));
                if (clockRows != null && "clock-timer".equals(place) && (disabledPreset || "option".equals(extras.get("role")))) {
                    if (extras.size() != 6 || !clockRows.addTimerPreset(label, disabledPreset)) return null;
                    var preset = new Control("option", label);
                    if (byControl.put(preset, new OfferedAction(null, null, null, null, disabledPreset, null)) != null) return null;
                    continue;
                }
                Set<String> group = null;
                if (NATIVE_REMINDERS.equals(activity)) {
                    for (var options : REMINDER_CHOICES.getOrDefault(place, List.of())) {
                        if (options.contains(label)) group = options;
                    }
                } else if (NATIVE_CLOCK.equals(activity) && CLOCK_SNOOZE.equals(place) && SNOOZE_MINUTES.contains(label)) {
                    group = SNOOZE_MINUTES;
                } else if (NATIVE_CONTACTS.equals(activity) && CONTACTS_NEW.equals(place)) {
                    if (CONTACT_PHONE_KINDS.contains(label)) group = CONTACT_PHONE_KINDS;
                    if (CONTACT_EMAIL_KINDS.contains(label)) group = CONTACT_EMAIL_KINDS;
                } else if (NATIVE_CONTACTS.equals(activity) && (CONTACTS_LIST.equals(place) || CONTACTS_FAVORITES.equals(place))
                        && CONTACT_FILTERS.contains(label)) {
                    group = CONTACT_FILTERS;
                } else if (NATIVE_NOTES.equals(activity.getPackageName()) && "notes-editor".equals(place) && NOTE_TINTS.contains(label)) {
                    group = NOTE_TINTS;
                } else if (NATIVE_WORKFLOWS.equals(activity) && WORKFLOWS_EDITOR.equals(place) && WORKFLOW_PRESETS.contains(label)) {
                    group = WORKFLOW_PRESETS;
                } else if (NATIVE_PHONE.equals(activity.getPackageName()) && NATIVE_PHONE_RECENTS.equals(place)
                        && PHONE_FILTERS.contains(label)) {
                    group = PHONE_FILTERS;
                } else if (NATIVE_CAMERA.equals(activity) && ("camera-photo".equals(place) || "camera-video".equals(place))
                        && CAMERA_ZOOM.contains(label)) {
                    group = CAMERA_ZOOM;
                } else if (NATIVE_CAMERA.equals(activity) && "camera-photo".equals(place) && CAMERA_PHOTO_FLASH.contains(label)) {
                    group = CAMERA_PHOTO_FLASH;
                } else if (NATIVE_CAMERA.equals(activity) && "camera-video".equals(place) && CAMERA_VIDEO_LIGHTS.contains(label)) {
                    group = CAMERA_VIDEO_LIGHTS;
                }
                boolean workflowChoice = NATIVE_WORKFLOWS.equals(activity) && WORKFLOWS_FILTERS.equals(place)
                    && (WORKFLOW_TYPES.contains(label) || WORKFLOW_TABS.contains(label) || WORKFLOW_STATUS.contains(label));
                var tab = new Control("tab", label);
                boolean isTab = app.layers().getOrDefault(place, Set.of()).contains(tab);
                if (group != null || workflowChoice || isTab) {
                    boolean selected = "selected".equals(extras.get("role"));
                    if (fields != 6 || (!selected && !"button".equals(extras.get("role")))) return null;
                    if (isTab) {
                        if (selected && hasSelectedTab) return null;
                        hasSelectedTab |= selected;
                    } else if (group != null) {
                        if (selected && !selectedGroups.add(group)) return null;
                    } else if (WORKFLOW_STATUS.contains(label)) {
                        if (selected && workflowStatusSelected) return null;
                        workflowStatusSelected |= selected;
                        workflowStatusVisible = true;
                    } else if (selected) {
                        if (workflowType != null) return null;
                        workflowType = label;
                    }
                    var option = isTab ? tab : new Control("option", label);
                    var offered = selected ? new OfferedAction(null, null, null, null, false, "selected")
                        : new OfferedAction(action, null, null, consequence(app, place, option), false, null);
                    if (byControl.put(option, offered) != null) return null;
                    continue;
                }
                Object role = extras.get("role");
                boolean quickDay = NATIVE_REMINDERS.equals(activity) && REMINDERS_LIST.equals(place) && REMINDER_QUICK_DAYS.contains(label);
                boolean alarmToggle = NATIVE_CLOCK.equals(activity) && clockAlarmDraft(place)
                    && (label.startsWith("Repeat on ") || "Vibrate".equals(label));
                boolean toggle = alarmToggle || quickDay;
                String state = toggle && "toggle-on".equals(role) ? "on"
                    : toggle && "toggle-off".equals(role) ? "off" : null;
                if (quickDay && (state == null || ("on".equals(state) && !selectedGroups.add(REMINDER_QUICK_DAYS)))) return null;
                boolean reviewedRow = AlphaIpcContract.REVIEWED_ROW_ROLE.equals(role);
                Control control = Control.parse(state != null || reviewedRow ? "button" : role, label);
                if (control == null || reviewedRow != opensNativeEmail(app, place, control) || !seen.add(control)) return null;
                if (app == BROWSER && "browser-page".equals(place) &&
                    OTHER_BROWSER_PAGE_CONTROLS.contains(control)) {
                    continue;
                }
                if (NATIVE_CAMERA.equals(activity) && label.startsWith("Timer: ")) {
                    if (cameraTimer) return null;
                    cameraTimer = true;
                }
                boolean calendarDate = NATIVE_CALENDAR.equals(activity) && label.startsWith(CALENDAR_DATE);
                if (calendarDate) {
                    boolean draft = CALENDAR_NEW_EVENT.equals(place) || CALENDAR_EDIT_EVENT.equals(place);
                    if ((!draft && !"calendar-day".equals(place)) || !"button".equals(control.role())) return null;
                    try {
                        LocalDate day = LocalDate.parse(label.substring(CALENDAR_DATE.length()));
                        if (day.getYear() < 1 || day.getYear() > 9999 || !label.equals(CALENDAR_DATE + day)) return null;
                        if (earliestDate == null || day.isBefore(earliestDate)) earliestDate = day;
                        if (latestDate == null || day.isAfter(latestDate)) latestDate = day;
                        if (draft ? latestDate.isAfter(earliestDate.plusDays(13))
                            : !earliestDate.with(DayOfWeek.MONDAY).equals(latestDate.with(DayOfWeek.MONDAY))) return null;
                    } catch (DateTimeParseException invalid) {
                        return null;
                    }
                }
                var recent = RecentPosition.parse(app, place, control);
                boolean position = reviewedRow || calendarDate || recent != null || opensNativeContactPosition(app, place, control)
                    || targetsNativeRow(app, place, control);
                if (NATIVE_FILES.equals(activity) && ("files-library".equals(place) || "files-filter".equals(place))
                    && "button".equals(control.role())) {
                    var entry = FILES_ENTRY_POSITION.matcher(label);
                    if (entry.matches()) {
                        if (!rowPositions.add(Integer.parseInt(entry.group(1)))) return null;
                        position = true;
                    } else {
                        position = FILES_BREADCRUMB_POSITION.matcher(label).matches();
                    }
                }
                boolean clockRow = clockRows != null && "button".equals(control.role()) && switch (place) {
                    case "clock-alarms" -> clockRows.addAlarm(label) || label.startsWith(ALARM_OPTIONS);
                    case "clock-timer" -> clockRows.addTimer(label);
                    case "clock-world" -> SuiteScreenObservation.opensClockCityOptions(place, control.role(), label);
                    default -> false;
                };
                if ((position || clockRow || quickDay ? fields != 6 : !admitted(app, place, control)) || byControl.containsKey(control)) return null;
                if (position && NATIVE_CLOCK.equals(activity)) cityResult = true;
                if (position && NATIVE_REMINDERS.equals(activity)) reminderRow = true;
                if (position && NATIVE_MAPS.equals(activity) && !MAPS_RESULTS.equals(place)) savedPlace = true;
                if (recent != null) {
                    if (!rowPositions.add(recent.position()) || (expandedRecent && recent.expanded())) return null;
                    expandedRecent |= recent.expanded();
                }
                if (hasChoices) {
                    var decoded = NativeSettingsScreen.decode(panel, extras.get(NativeSettingsScreen.CHOICES));
                    if (decoded == null || (choices != null && !choices.equals(decoded))) return null;
                    choices = decoded;
                }
                var described = state == null ? control : new Control("toggle", label);
                byControl.put(described, new OfferedAction(action, null, null, consequence(app, place, control), false, state));
            }
            if (CONTACTS_LIST.equals(layer) || CONTACTS_FAVORITES.equals(layer)) {
                var all = byControl.get(new Control("option", "All"));
                var favorites = byControl.get(new Control("option", "Favorites"));
                if ((all == null) != (favorites == null)) return null;
                if (all != null && !"selected".equals((CONTACTS_LIST.equals(layer) ? all : favorites).value())) return null;
            }
            if (NATIVE_PHONE_RECENTS.equals(layer)) {
                boolean all = byControl.containsKey(new Control("option", "All calls"));
                boolean missed = byControl.containsKey(new Control("option", "Missed"));
                if (all != missed || all != selectedGroups.contains(PHONE_FILTERS)) return null;
            }
            if (NATIVE_CAMERA.equals(activity)) {
                if (byControl.containsKey(new Control("button", "Switch to front camera"))
                    && byControl.containsKey(new Control("button", "Switch to back camera"))) return null;
                Set<String> flashGroup = "camera-photo".equals(layer) ? CAMERA_PHOTO_FLASH
                    : "camera-video".equals(layer) ? CAMERA_VIDEO_LIGHTS : null;
                if (flashGroup != null) {
                    long flashCount = flashGroup.stream().filter(label -> byControl.containsKey(new Control("option", label))).count();
                    if (flashCount > 0 && (flashCount != flashGroup.size() || !selectedGroups.contains(flashGroup))) return null;
                }
            }
            if (NATIVE_CLOCK.equals(activity)) {
                if ("clock-alarms".equals(layer)) {
                    for (var control : byControl.keySet()) {
                        String label = control.label();
                        if (!label.startsWith(ALARM_OPTIONS)) continue;
                        String row = label.substring(ALARM_OPTIONS.length());
                        if (!byControl.containsKey(new Control("button", "Edit alarm" + row))) return null;
                    }
                }
                if (byControl.containsKey(new Control("button", "AM")) && byControl.containsKey(new Control("button", "PM"))) return null;
                if (CLOCK_SNOOZE.equals(layer) && !byControl.containsKey(CLOSE_SNOOZE)) return null;
                if (cityResult && !byControl.containsKey(SEARCH_CITIES)) return null;
            }
            if ("files-selection".equals(layer) && !byControl.containsKey(new Control("button", "Cancel selection"))) return null;
            if (NATIVE_PHOTOS.equals(activity) && byControl.containsKey(VIDEO_POSITION)
                && (!byControl.containsKey(new Control("button", "Play")) || byControl.containsKey(new Control("button", "Pause")))) return null;
            if (MAPS_PLACE_NAME.equals(layer) && !byControl.keySet().equals(MAPS_NAME_DRAFT)) return null;
            if (NATIVE_MAPS.equals(activity)) {
                if (savedPlace && !byControl.containsKey(MAPS_SAVED.equals(layer) ? MAPS_CLOSE_SAVED : MAPS_FIELD)) return null;
                if ((MAPS_PANE.equals(layer) || byControl.containsKey(MAPS_OPEN)
                    || ("maps-main".equals(layer) && byControl.containsKey(MAPS_INFO))) && !byControl.containsKey(MAPS_FIELD)) return null;
                if (byControl.containsKey(MAPS_OPEN) && byControl.containsKey(CLEAR_SEARCH)) return null;
                if (byControl.containsKey(MAPS_RECENTER) && (!byControl.containsKey(MAPS_INFO)
                    || !byControl.containsKey(MAPS_PANE.equals(layer) ? MAPS_HALF : MAPS_OPEN)
                    || byControl.containsKey(CLEAR_SEARCH))) return null;
                if (MAPS_PANE.equals(layer)) {
                    long resize = MAPS_RESIZE.stream().filter(byControl::containsKey).count();
                    if (resize > 1 || (MAPS_CATEGORIES.stream().anyMatch(byControl::containsKey)
                        && (resize != 1 || byControl.containsKey(CLEAR_SEARCH) || byControl.containsKey(MAPS_HALF)))) return null;
                }
            }
            if (ASSISTANT_SEARCH.equals(layer)
                && (byControl.containsKey(AssistantNavigation.PREVIOUS_MATCH.control()) || byControl.containsKey(AssistantNavigation.NEXT_MATCH.control()))
                && !byControl.keySet().equals(app.layers().get(layer))) return null;
            if (NATIVE_MESSAGES_THREAD.equals(layer) && byControl.containsKey(MESSAGES_EARLIER) && !byControl.containsKey(MESSAGES_BACK)) return null;
            if (reminderRow) {
                if (REMINDERS_OVERVIEW.equals(layer) && byControl.containsKey(REMINDERS_CLEAR)) return null;
                if (!byControl.containsKey(REMINDERS_SEARCH.equals(layer) || REMINDERS_OVERVIEW.equals(layer) ? SEARCH_REMINDERS : REMINDERS_BACK)) return null;
            }
            if (REMINDERS_FILTERS.equals(layer)) {
                if (byControl.keySet().containsAll(REMINDER_COMPLETION) || byControl.keySet().containsAll(REMINDER_DIRECTIONS)) return null;
                if (!selectedGroups.contains(REMINDER_SORTS) && REMINDER_DIRECTIONS.stream().anyMatch(byControl::containsKey)) return null;
            }
            if (BROWSER_FIND.equals(layer) && !byControl.keySet().equals(FIND_CONTROLS) && !byControl.keySet().equals(FIND_WITH_STEPS)) return null;
            if ((NATIVE_NOTE_RECORDING.equals(layer) || NATIVE_NOTE_KEEP.equals(layer)) && byControl.size() != 1) return null;
            if (NATIVE_NOTE_OPTIONS.equals(layer) && byControl.keySet().containsAll(NOTE_PIN_ACTIONS)) return null;
            if (NATIVE_NOTES_OPTIONS.equals(layer) && byControl.containsKey(NOTES_GRID) && byControl.containsKey(NOTES_LIST)) return null;
            if (NATIVE_TELEGRAM.equals(app.activity()) && byControl.containsKey(CLEAR_SEARCH)
                && !byControl.containsKey(TELEGRAM_CONVERSATION.equals(layer) ? TELEGRAM_CHAT_SEARCH : TELEGRAM_SEARCH)) return null;
            if (workflowStatusVisible && workflowType != null && WORKFLOW_TABS.contains(workflowType)) return null;
            if (WORKFLOWS_EDITOR.equals(layer) && byControl.containsKey(WORKFLOW_DATE)) {
                var once = byControl.get(WORKFLOW_ONCE);
                if (once == null ? selectedGroups.contains(WORKFLOW_PRESETS) : once.action() != null) return null;
            }
            if (NATIVE_WALLET.equals(app.activity()) && WALLET_SECTIONS.equals(layer)) {
                var crypto = byControl.remove(WALLET_CRYPTO);
                var passes = byControl.remove(WALLET_PASSES);
                var receive = byControl.remove(WALLET_RECEIVE);
                if ((crypto == null) == (passes == null) || (crypto != null && receive != null)
                    || (passes != null && byControl.containsKey(WALLET_ADD))) return null;
                var selected = new OfferedAction(null, null, null, null, false, "selected");
                byControl.put(new Control("tab", WALLET_CRYPTO.label()), crypto == null ? selected : crypto);
                byControl.put(new Control("tab", WALLET_PASSES.label()), passes == null ? selected : passes);
                if (receive != null) byControl.put(WALLET_RECEIVE, receive);
            }
            if (app == BROWSER && byControl.isEmpty()) return null;
            // Retry is also a page-error label. Only the complete signed Library surface can offer it.
            if (app == BROWSER && byControl.containsKey(LIBRARY_RETRY)
                && !byControl.keySet().equals(BROWSER.layers().get("browser-library"))) return null;
            var panel = NativeSettingsScreen.Panel.at(layer);
            if (panel != null) {
                Map<Control, OfferedAction> visible = new LinkedHashMap<>();
                for (var choice : choices == null ? List.<NativeSettingsScreen.Choice>of() : choices) {
                    var button = byControl.remove(new Control("button", choice.label()));
                    String role = panel.role(choice.label());
                    String value = "toggle".equals(role) ? (choice.selected() ? "on" : "off") : choice.selected() ? "selected" : null;
                    boolean unavailable = button == null && (!"selected".equals(value) || panel == NativeSettingsScreen.Panel.PHONE_USE);
                    visible.put(new Control(role, choice.label()), new OfferedAction(button == null ? null : button.action(),
                        null, null, null, unavailable, value));
                }
                if (!byControl.keySet().equals(Set.of(new Control("button", "Back")))) return null;
                byControl.putAll(visible);
            }
            var preview = NativeSettingsScreen.ProfilePreview.at(layer);
            String title = panel != null ? panel.title : preview != null ? preview.title : switch (layer) {
                case NativeSettingsScreen.HUB_LAYER -> NativeSettingsScreen.HUB_TITLE;
                case NativeSettingsScreen.LOCAL_AI_LAYER -> NativeSettingsScreen.LOCAL_AI_TITLE;
                case NativeSettingsScreen.LOCAL_AI_METERED_LAYER -> NativeSettingsScreen.LOCAL_AI_METERED_TITLE;
                case NativeSettingsScreen.LINUX_TERMINAL_LAYER -> NativeSettingsScreen.LINUX_TERMINAL_TITLE;
                case "notes-list" -> "Notes";
                case "notes-editor" -> "Note editor";
                case NATIVE_NOTES_OPTIONS -> "Notes options";
                case NATIVE_NOTES_SELECTION -> "Select notes";
                case NATIVE_NOTES_TRASH -> "Recently deleted";
                case NATIVE_NOTES_MOVE -> MOVE_TO_FOLDER;
                case NATIVE_NOTES_FOLDER, FILES_FOLDER_DRAFT -> "New folder";
                case FILES_RENAME_DRAFT -> "Rename";
                case NATIVE_NOTE_OPTIONS -> "Note options";
                case NATIVE_NOTE_ANALYSIS -> "Note analysis";
                case NATIVE_NOTE_RECORDING -> "Voice recording";
                case NATIVE_NOTE_KEEP -> "Discard this recording?";
                case NATIVE_MESSAGES_LIST -> "Messages";
                case NATIVE_MESSAGES_THREAD -> "Conversation";
                case "messages-attachments" -> "Attachments";
                case NATIVE_NEW_CONVERSATION -> "New conversation";
                case SIGNAL_CHATS -> "Signal chats";
                case SIGNAL_CONVERSATION -> "Signal conversation";
                case "telegram-chats" -> "Telegram chats";
                case "telegram-menu" -> "Telegram options";
                case "telegram-new-chat" -> "New Telegram chat";
                case TELEGRAM_CONVERSATION -> "Telegram conversation";
                case "launcher-home-menu" -> "Home menu";
                case "launcher-apps" -> "Apps list";
                case CLOCK_SNOOZE -> "Snooze duration";
                case CLOCK_NEW_ALARM -> "New alarm";
                case CLOCK_EDIT_ALARM -> "Edit alarm";
                case CLOCK_ALARM_OPTIONS -> ALARM_OPTIONS;
                case "clock-new-timer" -> "New timer";
                case "clock-add-city" -> "Add city";
                case "calendar-day" -> "Calendar day";
                case "calendar-agenda" -> "Calendar schedule";
                case "calendar-month" -> "Month picker";
                case "calendar-search" -> "Search events";
                case CALENDAR_NEW_EVENT -> "New event";
                case CALENDAR_EDIT_EVENT -> "Edit event";
                case "calendar-reminder" -> "Reminder";
                case "calendar-event-detail" -> "Event details";
                case "browser-home" -> "Browser home";
                case "browser-page" -> "Browser page";
                case "browser-failed" -> "Page unavailable";
                case "browser-address" -> "Edit address";
                case "browser-menu" -> "Browser menu";
                case "browser-tabs" -> "Browser tabs";
                case "browser-library" -> "Browser library";
                case BROWSER_FIND -> "Find in page";
                case "maps-main" -> "Maps";
                case MAPS_PANE -> "Search Maps";
                case MAPS_CREDITS -> "Map credits";
                case MAPS_RESULTS -> "Map search results";
                case "maps-place-detail" -> "Place details";
                case MAPS_PLACE_NAME -> "Rename place";
                case "maps-directions" -> "Directions";
                case MAPS_SAVED -> "Saved places";
                case "camera-photo" -> "Camera photo mode";
                case "camera-video" -> "Camera video mode";
                case "files-home", "files-library" -> "Files";
                case "files-filter" -> "Filter files";
                case "files-tools" -> "Files tools";
                case "files-selection" -> "File selection";
                case "files-preview" -> "File preview";
                case "files-preview-actions" -> "File actions";
                case "files-info" -> "File details";
                case WALLET_SECTIONS -> "Wallet sections";
                case "wallet-add-pass" -> "Add to Passes";
                case "wallet-pass-detail" -> "Pass details";
                case "wallet-receive" -> "Receive";
                case "wallet-transfer-draft" -> "Send";
                case "photos-album" -> "Album";
                case "photos-tools" -> "Photos tools";
                case "photos-viewer" -> "Photo viewer";
                case "photos-info" -> "Photo info";
                case PHOTOS_VIDEO_VIEWER -> "Video viewer";
                case PHOTOS_VIDEO_INFO -> "Video info";
                case "slack-channels" -> "Slack conversations";
                case "slack-menu" -> "Slack options";
                case "slack-new-dm" -> "New direct message";
                case "slack-conversation" -> "Slack conversation";
                case "slack-thread" -> "Slack thread";
                case "inbox-list" -> "Inbox";
                case "inbox-search" -> "Search mail";
                case "inbox-menu" -> "Mail options";
                case "inbox-message" -> "Email";
                case INBOX_COMPOSE -> "Compose email";
                case "workflows-list" -> "Workflows";
                case WORKFLOWS_FILTERS -> "Workflow filters";
                case "workflows-add" -> "Add to Workflows";
                case "workflows-detail" -> "Workflow details";
                case WORKFLOWS_EDITOR -> "New workflow";
                case CONTACTS_LIST, CONTACTS_FAVORITES -> "Contacts";
                case "contacts-detail" -> "Contact details";
                case CONTACTS_NEW -> "New contact";
                case CONTACTS_EDIT -> "Edit contact";
                case REMINDERS_OVERVIEW, REMINDERS_LIST -> "Reminders";
                case REMINDERS_NEW_LIST -> "New list";
                case REMINDERS_SEARCH -> "Search reminders";
                case REMINDERS_FILTERS -> "Sort and filter";
                case REMINDERS_EDITOR -> "New reminder";
                case REMINDERS_EDIT_EDITOR -> "Edit reminder";
                case REMINDERS_PICK_LIST -> "List";
                case "reminders-editor-priority" -> "Priority";
                case "reminders-editor-repeat" -> "Repeat";
                case "reminders-editor-alert" -> "Alert";
                case "phone-new-contact" -> "New contact";
                case "phone-contact-details" -> "Contact details";
                case HUD_COLLAPSED -> "Phone Use HUD";
                case HUD_PHONE -> "Phone Use";
                case HUD_DIGEST -> "Digest";
                default -> SECTION_TITLES.getOrDefault(layer, NativeSettingsScreen.OWNER_PAGES.getOrDefault(layer, ""));
            };
            return new Offer(app.view(), layer, revision, byControl, title, "", selectionVisit);
        }

        private static Offer suiteWeb(App app, SuiteScreenObservation.Profile profile, List<DirectAction> actions, long generation) {
            DirectAction action = actions.get(0);
            if (actions.size() != 1 || action == null || !profile.carrier().equals(action.getId())) return null;
            Bundle extras = action.getExtras();
            if (extras == null) return null;
            List<String> labels = SuiteScreenObservation.ACTION.equals(profile.carrier())
                ? SuiteScreenObservation.labels(extras.getString(SuiteScreenObservation.LABELS)) : null;
            String text = labels == null ? "" : String.join("\n", labels);
            if (!extras.containsKey(SuiteScreenObservation.OFFER)) {
                return labels == null ? null : new Offer(app.view(), "notes-list", generation, Map.of(), null, text, null);
            }
            SuiteScreenObservation.Offer offer = SuiteScreenObservation.offer(profile, extras.getString(SuiteScreenObservation.OFFER));
            if (offer == null) return null;
            Map<String, String> review = SuiteScreenObservation.reviewOffer(profile, offer, extras.getString(SuiteScreenObservation.REVIEW_OFFER));
            Map<Control, OfferedAction> byControl = new LinkedHashMap<>();
            for (SuiteScreenObservation.Control control : offer.controls()) {
                String reviewId = "button".equals(control.role()) ? review.get(control.label()) : null;
                byControl.put(new Control(control.role(), control.label()), new OfferedAction(
                    control.id() == null && reviewId == null ? null : action,
                    control.id(), reviewId, control.consequence(), control.disabled(), control.value()));
            }
            return new Offer(app.view(), offer.layer(), offer.revision(), byControl, offer.publicTitle(), text, null);
        }

        private static boolean admitted(App app, String layer, Control control) {
            var panel = NativeSettingsScreen.Panel.at(layer);
            return control != null && (app.layers().getOrDefault(layer, Set.of()).contains(control)
                || (panel != null && app.layers().containsKey(layer)
                    && "button".equals(control.role()) && panel.admitsPress(control.label()))
                || (NATIVE_NOTES.equals(app.activity().getPackageName()) && "notes-list".equals(layer)
                    && "button".equals(control.role()) && (SAVED_NOTE_OPEN.matcher(control.label()).matches()
                        || NOTES_FOLDER_POSITION.matcher(control.label()).matches()))
                || (NATIVE_NOTES.equals(app.activity().getPackageName()) && "notes-editor".equals(layer)
                    && (("field".equals(control.role()) && CHECKLIST_FIELD.matcher(control.label()).matches())
                        || ("button".equals(control.role()) && CHECKLIST_TOGGLE.matcher(control.label()).matches()))));
        }

        private static String consequence(App app, String layer, Control control) {
            String owner = app.activity().getPackageName();
            if (requiresNativeReview(app, layer, control)) {
                return NATIVE_CAMERA.equals(app.activity()) || NATIVE_PHOTOS.equals(app.activity())
                    || (NATIVE_NOTES.equals(owner) && NOTE_PIN_ACTIONS.contains(control))
                    || (NATIVE_MAPS.equals(app.activity()) && MAPS_RECENTER.equals(control))
                    || (NATIVE_INBOX.equals(app.activity()) && !INBOX_COMPOSE.equals(layer) && !opensNativeEmail(app, layer, control))
                    || (NATIVE_FILES.equals(app.activity()) && FILES_HANDOFF_REVIEWS.containsKey(control))
                    ? "outward" : "destructive";
            }
            if (!NATIVE_NOTES.equals(owner)) return null;
            if ("notes-editor".equals(layer)) {
                if ("Add checklist".equals(control.label())) return "destructive";
                if (!"More options".equals(control.label()) && !MOVE_TO_FOLDER.equals(control.label())) return "outward";
            }
            return "notes-list".equals(layer) && "New note".equals(control.label()) ? "outward" : null;
        }

        private static boolean usableId(String id) {
            return id != null && !id.isBlank() && id.length() <= 128;
        }
    }

    private record Lease(Target target, String id, long expires, Offer offer, JSONObject selection) {
        JSONObject reply() {
            try {
                JSONArray actionable = new JSONArray();
                JSONArray reviewable = new JSONArray();
                JSONArray requiresOwnerReview = new JSONArray();
                App app = target.app();
                var profile = SuiteScreenObservation.profileFor(app.activity());
                int index = 0;
                for (var entry : offer.actions().entrySet()) {
                    var target = entry.getKey();
                    var control = entry.getValue();
                    if (control.reviewId() != null) reviewable.put(index);
                    else if (control.action() != null) {
                        actionable.put(index);
                        if (requiresNativeReview(app, offer.layer(), target)
                            || SuiteScreenObservation.ownerReviewConsequence(profile, offer.layer(), target.role(), target.label()) != null) {
                            requiresOwnerReview.put(index);
                        }
                    }
                    index++;
                }
                JSONObject screen = described(offer).put("lease", id).put("selectedObject", selection)
                    .put("actionable", actionable).put("reviewable", reviewable).put("text", offer.text());
                if (requiresOwnerReview.length() != 0) screen.put("requiresOwnerReview", requiresOwnerReview);
                return new JSONObject().put("screen", screen);
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    record ReviewPreview(String nonce, String title, String detail) {
        static ReviewPreview parse(Bundle result, ComponentName activity, String layer, String label) {
            if (result == null || !"prepared".equals(result.getString(SuiteScreenObservation.STATUS))) return null;
            String nonce = result.getString(SuiteScreenObservation.REVIEW_NONCE);
            String title = result.getString(SuiteScreenObservation.REVIEW_TITLE);
            String detail = result.getString(SuiteScreenObservation.REVIEW_DETAIL);
            if (nonce == null || nonce.length() != 36 || !UUID.fromString(nonce).toString().equals(nonce)
                || title == null || title.isBlank() || title.length() > 160
                || detail == null || detail.isBlank() || detail.length() > 4_200
                || !SuiteScreenObservation.acceptsPreparedReviewCopy(SuiteScreenObservation.profileFor(activity), layer, label, title, detail)) return null;
            return new ReviewPreview(nonce, title, detail);
        }

        JSONObject reply() throws JSONException {
            return new JSONObject().put("nonce", nonce).put("title", title).put("detail", detail);
        }
    }

    private record Prefetched(Lease lease, Description description) {}
    private record Prepared(Lease lease, DirectAction action, String nonce) {}

    /** The pinned SDK's screen observation with no Android action handles or credentials. */
    record Description(JSONObject metadata, String summary, BooleanSupplier current) {}

    record DescriptionRequest(ScreenRead read, BooleanSupplier current, Consumer<Description> reply) {}

    private static JSONObject described(Offer offer) throws JSONException {
        JSONArray controls = new JSONArray();
        String tab = null;
        for (Map.Entry<Control, OfferedAction> entry : offer.actions().entrySet()) {
            Control control = entry.getKey();
            OfferedAction action = entry.getValue();
            if ("tab".equals(control.role()) && "selected".equals(action.value())) tab = control.label();
            JSONObject description = new JSONObject().put("role", control.role()).put("label", control.label())
                .put("consequence", action.consequence()).put("value", action.value());
            if (action.disabled()) description.put("disabled", true);
            controls.put(description);
        }
        return new JSONObject().put("view", offer.view()).put("layer", offer.layer())
            .put("revision", offer.revision()).put("tab", tab).put("controls", controls);
    }

    private static JSONObject metadata(Offer offer) throws JSONException {
        return metadata(offer, null, null, 0L);
    }

    static JSONObject metadata(Offer offer, String expectedPackage, String activeContextJson, long nowMs) throws JSONException {
        JSONObject observation = new JSONObject().put("view", offer.view()).put("revision", offer.revision()).put("sensitive", false);
        JSONObject selectedObject = selectedObjectFromActiveContext(expectedPackage, offer, activeContextJson, nowMs);
        if (selectedObject != null) {
            observation.put("selectedObject", selectedObject);
        }
        return new JSONObject().put("observation", observation)
            .put("screen", described(offer).put("text", offer.text()).put("truncated",
                offer.actions().isEmpty() && "notes".equals(offer.view()) && !NATIVE_NOTES_TRASH.equals(offer.layer())));
    }

    private static long contextTime(Object value) {
        return value instanceof Long || value instanceof Integer ? ((Number) value).longValue() : -1L;
    }

    private static JSONObject selectedObjectFromActiveContext(
        String expectedPackage, Offer offer, String activeContextJson, long nowMs
    ) {
        if (offer.selectionVisit() == null || expectedPackage == null || activeContextJson == null || activeContextJson.isBlank()) return null;
        try {
            JSONObject ctx = new JSONObject(activeContextJson);
            if (!Boolean.FALSE.equals(ctx.opt("sensitive")) || !expectedPackage.equals(ctx.opt("packageName"))
                || !offer.view().equals(ctx.opt("view"))) return null;
            long updatedAt = contextTime(ctx.opt("updatedAt"));
            long expiresAt = contextTime(ctx.opt("expiresAt"));
            if (updatedAt <= 0L || expiresAt <= updatedAt || nowMs < updatedAt || nowMs >= expiresAt
                || expiresAt - updatedAt > AlphaIpcContract.MAX_CONTEXT_LEASE_MS) return null;
            JSONObject snapshot = ctx.optJSONObject("snapshot");
            if (snapshot == null || !"native".equals(snapshot.opt("source"))
                || !(snapshot.opt("screen") instanceof String screen)) return null;
            JSONObject meta = snapshot.optJSONObject("meta");
            if (meta == null || !offer.selectionVisit().equals(meta.opt("selectionVisit"))) return null;
            JSONObject candidate = snapshot.optJSONObject("selectedObject");
            if (candidate == null || !(candidate.opt("kind") instanceof String kind)
                || !(candidate.opt("id") instanceof String id)) return null;
            // The registry lease can outlive the layer that published it.
            boolean matches = switch (offer.layer()) {
                case "notes-editor" -> NATIVE_NOTES.equals(expectedPackage) && "editor".equals(screen)
                    && ("/notes/" + id).equals(ctx.opt("route")) && id.equals(snapshot.opt("focusedEntityId"));
                case "calendar-event-detail" -> CALENDAR_PACKAGE.equals(expectedPackage) && "event_detail".equals(screen)
                    && "alpha://calendar/event".equals(ctx.opt("route"));
                case "maps-place-detail", "maps-directions" -> NATIVE_MAPS.getPackageName().equals(expectedPackage)
                    && offer.layer().equals("maps-" + screen) && ("/maps/" + screen).equals(ctx.opt("route"));
                default -> false;
            };
            if (!matches) return null;
            JSONObject clean = new JSONObject().put("kind", kind).put("id", id);
            for (String optionalKey : List.of("revision", "accountId", "sourceRevision", "occurrenceId")) {
                if (!candidate.has(optionalKey)) continue;
                if (!(candidate.opt(optionalKey) instanceof String value)) return null;
                clean.put(optionalKey, value);
            }
            return NativeSelection.accepts(offer.view(), screen, kind, id, (String) clean.opt("revision"),
                (String) clean.opt("accountId"), (String) clean.opt("sourceRevision"), (String) clean.opt("occurrenceId"))
                ? clean : null;
        } catch (JSONException invalid) {
            return null;
        }
    }

    record Operation(String lease, Control control, String value) {
        boolean names(Control candidate) {
            return control.label().equals(candidate.label())
                && ("field".equals(control.role()) == "field".equals(candidate.role()));
        }

        static Operation parse(JSONObject input) {
            if (input == null) return null;
            Control control = Control.parse(input.opt("role"), input.opt("label"));
            if (control == null || !(input.opt("lease") instanceof String id) || id.length() != 36) return null;
            if ("button".equals(control.role())) {
                return input.has("value") ? null : new Operation(id, control, null);
            }
            if (!(input.opt("value") instanceof String value) || value.length() > MAX_FIELD_LENGTH
                || value.codePoints().anyMatch(code -> (Character.isISOControl(code) && code != '\t' && code != '\n')
                    || code == 0x2028 || code == 0x2029)) return null;
            return new Operation(id, control, value);
        }

        String draftReviewTitle() {
            return (value == null ? "Press" : "Fill") + " “" + control.label() + "”";
        }

        String draftReviewDetail(String app, String layer) {
            if ("workflows".equals(app) && SuiteScreenObservation.WORKFLOWS_RENAME_EDITED.equals(layer)) {
                if (value == null) return "Cancel".equals(control.label())
                    ? "Workflows\n\nCancel discards the name you typed." : null;
                return "Workflow name".equals(control.label())
                    ? "Replace the name you typed with “" + value + "”.\n\nWorkflows\n\nOnly you can save the rename." : null;
            }
            if ("files".equals(app) && FILES_RENAME_DRAFT.equals(layer)) {
                if (value == null) return "Files\n\nCancel closes Rename and discards the unsaved name.";
                String change = value.isEmpty() ? "Clear the name." : "Set the name to “" + value + "”.";
                return change + "\n\nFiles\n\nThis edits the draft only. Only you can confirm the rename.";
            }
            if (("notes".equals(app) && NATIVE_NOTES_FOLDER.equals(layer)) || ("files".equals(app) && FILES_FOLDER_DRAFT.equals(layer))) {
                String owner = NATIVE_NOTES_FOLDER.equals(layer) ? "Notes" : "Files";
                if (value == null) return owner + "\n\nCancel closes New folder and discards the unsaved name.";
                String change = value.isEmpty() ? "Clear the folder name." : "Set the folder name to “" + value + "”.";
                return change + "\n\n" + owner + "\n\nThis edits the draft only. It won’t create a folder.";
            }
            if (value == null) {
                if ("notes".equals(app) && "notes-editor".equals(layer) && NOTE_EDITOR_EXITS.contains(control)) {
                    return "Notes\n\nClosing the editor can save changes or remove a blank note.";
                }
                if ("notes".equals(app) && NATIVE_NOTE_OPTIONS.equals(layer) && NOTE_PIN_ACTIONS.contains(control)) {
                    return "Pin note".equals(control.label())
                        ? "Notes\n\nThis pins the open note and saves the change. An empty note gets a default title."
                        : "Notes\n\nThis unpins the open note and saves the change.";
                }
                if ("maps".equals(app) && MAPS_RECENTER.equals(control)) {
                    return "Maps\n\nCenter the map on the next location from Android. Map providers may receive requests for this area. Ask Alpha receives no coordinates.";
                }
                if ("maps".equals(app) && MAPS_PLACE_NAME.equals(layer)) {
                    return "Maps\n\nCancel closes Rename place and discards the unsaved name.";
                }
                if ("camera".equals(app) && ("camera-photo".equals(layer) || "camera-video".equals(layer))) {
                    return "Camera\n\nThis can turn on the camera light. It won’t take a photo or start recording.";
                }
                if ("files".equals(app) && "files-tools".equals(layer) && FILES_HANDOFF_REVIEWS.containsKey(control)) {
                    return "Files\n\n" + FILES_HANDOFF_REVIEWS.get(control);
                }
                if ("files".equals(app) && Set.of("files-tools", "files-info", "files-preview-actions").contains(layer)) {
                    return "Files\n\nThis opens the “" + control.label() + "” dialog. Only you can confirm the change.";
                }
                if ("photos".equals(app) && layer.startsWith("photos-")) {
                    return "Photos\n\nThis can play the selected video with sound.";
                }
                if ("inbox".equals(app) && SuiteScreenObservation.isInboxEmailPosition(layer, control.role(), control.label())) {
                    return "Inbox\n\nThis opens the email shown in that position on this phone. Gmail may mark it as read. Remote images may load if you allow them.";
                }
                if ("inbox".equals(app) && "Restore to Inbox".equals(control.label())) {
                    return "Inbox\n\nThis moves the open email back to the inbox in this account.";
                }
                if ("inbox".equals(app) && "Undo".equals(control.label())) {
                    return "Inbox\n\nThis reverses the mail change shown in the current Undo notice.";
                }
                if ("inbox".equals(app) && INBOX_COMPOSE.equals(layer) && INBOX_CLOSE.equals(control)) {
                    return "Inbox\n\nClosing the composer can discard this unsent email.";
                }
                if ("workflows".equals(app) && SuiteScreenObservation.WORKFLOWS_AUTOMATION_DRAFT.equals(layer)) {
                    return "Cancel".equals(control.label()) ? "Workflows\n\nCancel discards the unsaved automation." : null;
                }
                if ("workflows".equals(app) && WORKFLOWS_EDITOR.equals(layer)) {
                    if (WORKFLOW_PRESETS.contains(control.label())) {
                        return "Workflows\n\nThis changes the schedule to “" + control.label()
                            + "” in the new draft. It won’t save, schedule or run it.";
                    }
                    return switch (control.label()) {
                        case "Cancel" -> "Workflows\n\nCancel discards the unsaved workflow.";
                        case "Close editor" -> "Workflows\n\nClosing the editor discards the unsaved workflow.";
                        default -> null;
                    };
                }
                if ("telegram".equals(app) && TELEGRAM_CONVERSATION.equals(layer) && TELEGRAM_BACK.equals(control)) {
                    return "Telegram\n\nGoing back can discard the current unsent message.";
                }
                if ("contacts".equals(app) && contactsDraft(layer) && CONTACTS_CANCEL.equals(control)) {
                    return "Contacts\n\nCancel can discard unsaved changes to the current contact.";
                }
                if (REMINDERS_LIST.equals(layer) && REMINDER_QUICK_DAYS.contains(control.label())) {
                    return "Reminders\n\nThis toggles “" + control.label() + "” for the quick reminder. It won’t save or schedule it.";
                }
                if ("reminders".equals(app) && remindersDraft(layer) && !REMINDERS_BACK.equals(control)) {
                    return "Reminders\n\nChanging “" + control.label()
                        + "” can reset time, repeat or alert settings in this draft. It won’t save the reminder.";
                }
                if ((REMINDERS_PICK_LIST.equals(layer) && REMINDER_DESTINATION.matcher(control.label()).matches())
                    || SuiteScreenObservation.selectsReminderList(layer, control.role(), control.label())) {
                    return "Reminders\n\n" + control.label() + " for this draft. The reminder stays unsaved.";
                }
                if (REMINDERS_NEW_LIST.equals(layer) && REMINDER_LIST_EXITS.contains(control)) {
                    return "Reminders\n\nClosing the list editor discards the unsaved list.";
                }
                if ("reminders".equals(app) && REMINDERS_BACK.equals(control)) {
                    if (remindersDraft(layer)) return "Reminders\n\nGoing back can discard unsaved changes to this reminder.";
                    if (REMINDERS_LIST.equals(layer)) return "Reminders\n\nGoing back can discard the unsent quick reminder.";
                }
                if ("clock".equals(app) && clockAlarmDraft(layer) && CLOCK_CANCEL.equals(control)) {
                    return "Clock\n\nCancel can discard unsaved changes to the current alarm draft.";
                }
                if ("calendar".equals(app) && CALENDAR_NEW_EVENT.equals(layer) && CALENDAR_DESTINATION.matcher(control.label()).matches()) {
                    return "Calendar\n\n" + control.label() + " for this draft. The event stays unsaved.";
                }
                if ("calendar".equals(app) && (CALENDAR_NEW_EVENT.equals(layer) || CALENDAR_EDIT_EVENT.equals(layer))
                    && CALENDAR_CANCEL.equals(control)) {
                    return "Calendar\n\nCancel discards unsaved changes to the current event draft.";
                }
                if ("signal".equals(app) && SIGNAL_CONVERSATION.equals(layer) && SIGNAL_BACK.equals(control)) {
                    return "Signal\n\nGoing back can discard the current unsent message and attachments.";
                }
                if ("messages".equals(app) && NATIVE_MESSAGES_THREAD.equals(layer) && MESSAGES_BACK.equals(control)) {
                    return "Messages\n\nGoing back can discard the current unsent reply.";
                }
                if ("files".equals(app) && SuiteScreenObservation.movesFilesScannerPage(layer, control.role(), control.label())) {
                    int from = Integer.parseInt(control.label().split(" ")[2]);
                    int to = from + (control.label().endsWith(" earlier") ? -1 : 1);
                    return "Move page " + from + " to position " + to + " and save this draft.";
                }
                if ("notes".equals(app) && "notes-checklist-draft".equals(layer) && "Turn into text".equals(control.label())) {
                    return "Notes\n\nThis turns the checklist and pending item into text and can save the note automatically.";
                }
                if ("notes".equals(app) && "notes-checklist-draft".equals(layer)
                    && (control.label().startsWith("Check item ") || control.label().startsWith("Uncheck item "))) {
                    return "Notes\n\nThis changes the item’s checkmark and can save the checklist automatically.";
                }
                return "notes".equals(app) && "Done".equals(control.label())
                    ? "Notes\n\nDone closes the editor and can save the current changes."
                    : "Notes\n\nGoing back can save changes to the note.";
            }
            String text = value.isEmpty() ? "Clear the field." : value;
            String response = SuiteScreenObservation.inboxResponseTitle(layer);
            if ("inbox".equals(app) && (response != null || INBOX_COMPOSE.equals(layer))) {
                String draft = response == null ? "Inbox" : "Inbox · " + response;
                String change = "inbox-forward".equals(layer) && "Message".equals(control.label())
                    ? "This replaces the entire message, including the forwarded text."
                    : "This replaces the field in the open draft.";
                return text + "\n\n" + draft + "\n\n" + change + " It won’t send the email.";
            }
            if ("workflows".equals(app) && (WORKFLOWS_EDITOR.equals(layer) || SuiteScreenObservation.WORKFLOWS_AUTOMATION_DRAFT.equals(layer))) {
                return text + "\n\nWorkflows\n\nThis edits the new draft. It won’t save, schedule or run it.";
            }
            if ("notes".equals(app)) return text + "\n\nNotes\n\nThis edit can be saved automatically.";
            if ("maps".equals(app)) return text + "\n\nMaps\n\nThis replaces the place name draft on the open card.";
            if ("messages".equals(app)) return text + "\n\nMessages\n\n" + switch (layer) {
                case "messages-new" -> "This saves an unaddressed New message draft.";
                case NATIVE_NEW_CONVERSATION -> "This updates the unsent draft in New conversation.";
                case NATIVE_MESSAGES_THREAD -> "This replaces the unsent reply in the current conversation.";
                default -> "This saves an unsent draft in the current conversation.";
            };
            String label = Character.toUpperCase(app.charAt(0)) + app.substring(1);
            if (Set.of("signal", "slack", "telegram").contains(app)) {
                return text + "\n\n" + label + "\n\nThis replaces the unsent draft in the current conversation.";
            }
            return text + "\n\n" + label + "\n\nThis edits “" + control.label() + "” in the open draft. It won’t save it.";
        }
    }

    private final VoiceInteractionSession session;
    private final Context context;
    private final Handler handler;
    private final Consumer<CameraArrival> cameraArrived;
    private final Set<ActivityId> visibleActivities = new HashSet<>();
    private long visibilityEpoch;
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            visibilityEpoch++;
            retireInitialCaptureTarget();
            cancelCameraTransition();
            forgetForeground();
        }
    };

    private volatile Visibility visibility;
    private final Object captureTargetLock = new Object();
    private ActivityId captureTarget;
    private boolean captureTargetSeenVisible;
    private boolean captureTargetSoleVisible;
    private boolean captureTargetRetired;
    private Target foreground;
    private volatile boolean unsupportedAospHomeVisible;
    private volatile long foregroundGeneration;
    private Lease lease;
    private Prefetched prefetched;
    private Prepared prepared;
    private PendingRead pendingRead;
    private Runnable cancelAction;
    private CameraTransition cameraTransition;

    AlphaNativeScreen(VoiceInteractionSession session, Context context, Handler handler, Consumer<CameraArrival> cameraArrived) {
        this.session = session;
        this.context = context;
        this.handler = handler;
        this.cameraArrived = cameraArrived;
    }

    static boolean isOwnedScreenPackage(String packageName) {
        return APPS.stream().anyMatch(app -> app.activity().getPackageName().equals(packageName))
            || (packageName != null && AlphaSuitePolicy.defaults().ruleForSuiteActivity(packageName, AlphaSuitePolicy.SUITE_ACTIVITY) != null);
    }

    private static App appAt(ComponentName component) {
        if (BROWSER_ACTIVITY.equals(component)) return BROWSER;
        App nativeApp = APPS.stream().filter(app -> app.activity().equals(component)).findFirst().orElse(null);
        if (nativeApp != null) return nativeApp;
        SuiteScreenObservation.Profile suiteProfile = SuiteScreenObservation.profileFor(component);
        return suiteProfile == null ? null : new App(component, suiteProfile.app().view(), Map.of());
    }

    String targetView(ControlInstance deferred, ComponentName initial) {
        if (deferred == null && foreground != null) return foreground.app().view();
        var app = appAt(deferred != null ? deferred.component() : initial);
        return app == null ? null : app.view();
    }

    boolean isSignedOwnedActivity(ComponentName component) {
        return component != null && appAt(component) != null && hasOwnerSignature(component);
    }

    boolean isSelectedAospHome(ComponentName component) {
        if (!AOSP_LAUNCHER.equals(component)) return false;
        try {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            var selected = context.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            return selected != null && selected.activityInfo != null
                && component.equals(new ComponentName(selected.activityInfo.packageName, selected.activityInfo.name));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    boolean unsupportedAospHomeVisible() {
        return unsupportedAospHomeVisible;
    }

    boolean isSignedLocalAssistant(ComponentName component) {
        return NATIVE_ASSISTANT.equals(component) && hasOwnerSignature(component);
    }

    boolean currentLocalAssistant(String packageName) {
        return NATIVE_ASSISTANT.getPackageName().equals(packageName) && current(foreground)
            && foreground.app().localAssistant();
    }

    void show(int showFlags) {
        close();
        if (Build.VERSION.SDK_INT < 33 || (showFlags & VoiceInteractionSession.SHOW_WITH_ASSIST) == 0) return;
        Visibility active = new Visibility();
        boolean watchingPower = false;
        try {
            context.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
            watchingPower = true;
            visibility = active;
            session.registerVisibleActivityCallback(context.getMainExecutor(), active);
        } catch (RuntimeException unavailable) {
            visibility = null;
            if (watchingPower) context.unregisterReceiver(screenOff);
        }
    }

    void close() {
        cancelCameraTransition();
        if (visibility != null) {
            Visibility active = visibility;
            active.cancelRefresh();
            visibility = null;
            session.unregisterVisibleActivityCallback(active);
            context.unregisterReceiver(screenOff);
        }
        visibilityEpoch++;
        visibleActivities.clear();
        resetInitialCaptureTarget();
        forgetForeground();
    }

    /**
     * Binds live visibility monitoring to the single clear, unblocked activity observed by
     * initial AssistStructure. Any subsequent invisibility of that activity or appearance of any
     * other activity retires the target permanently for this visit.
     */
    void watchInitialCaptureTarget(ActivityId target) {
        synchronized (captureTargetLock) {
            if (visibility == null || target == null || !visibleActivities.stream().allMatch(target::equals)) {
                captureTarget = null;
                captureTargetSeenVisible = false;
                captureTargetSoleVisible = false;
                captureTargetRetired = true;
                return;
            }
            captureTarget = target;
            boolean seen = visibleActivities.contains(target);
            captureTargetSeenVisible = seen;
            captureTargetSoleVisible = seen && visibleActivities.size() == 1;
            captureTargetRetired = false;
        }
    }

    void retireInitialCaptureTarget() {
        synchronized (captureTargetLock) {
            captureTarget = null;
            captureTargetSeenVisible = false;
            captureTargetSoleVisible = false;
            captureTargetRetired = true;
        }
    }

    private void resetInitialCaptureTarget() {
        synchronized (captureTargetLock) {
            captureTarget = null;
            captureTargetSeenVisible = false;
            captureTargetSoleVisible = false;
            captureTargetRetired = false;
        }
    }

    boolean isInitialCaptureTargetClear(ActivityId expected) {
        if (expected == null || visibility == null || !unlockedOwner() || PasswordSurfaces.visible()
            || !allowsAssistScreenshotContext()) {
            return false;
        }
        synchronized (captureTargetLock) {
            return visibility != null && !captureTargetRetired && expected.equals(captureTarget)
                && captureTargetSeenVisible && captureTargetSoleVisible;
        }
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    boolean isInitialActivitySoleVisible(ActivityId expected) {
        if (expected == null || visibility == null || !unlockedOwner() || PasswordSurfaces.visible()
            || !allowsForegroundObservation()) {
            return false;
        }
        synchronized (captureTargetLock) {
            return visibility != null && !captureTargetRetired && expected.equals(captureTarget)
                && captureTargetSeenVisible && captureTargetSoleVisible;
        }
    }

    private boolean allowsAssistScreenshotContext() {
        try {
            return (session.getUserDisabledShowContext()
                & (VoiceInteractionSession.SHOW_WITH_ASSIST | VoiceInteractionSession.SHOW_WITH_SCREENSHOT)) == 0;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    String seeForeground(ActivityId activity, ComponentName component, int visibleCount) {
        App app = appAt(component);
        boolean observable = activity != null && app != null && allowsForegroundObservation();
        if (!observable || !hasOwnerSignature(app.activity())) {
            forgetForeground();
            if (observable && visibleCount == 1
                && visibleActivities.stream().allMatch(activity::equals) && isSelectedAospHome(component)) {
                visibility.watchUnsupportedAospHome(activity);
            }
            return null;
        }
        Roots roots;
        if (visibleCount == 1 && visibleActivities.stream().allMatch(activity::equals)) {
            roots = Roots.SINGLE;
        } else if (visibleCount == 2 && PHONE_USE_HUD.equals(component) && visibility.acceptsHud(activity)) {
            roots = Roots.HUD_WITH_UNDERLAY;
        } else {
            forgetForeground();
            return null;
        }
        Target target = new Target(activity, app, roots);
        if (!target.equals(foreground)) forgetForeground();
        foreground = target;
        return app.name();
    }

    void noteNonFocusedActivity(ActivityId activity, int count) {
        if (visibility == null || count <= 1) return;
        visibility.retireUnsupportedAospHome();
        if (activity != null && count == 2) visibility.noteUnderlay(activity);
    }

    void forgetForeground() {
        foreground = null;
        if (visibility != null) {
            visibility.cancelRefresh();
            visibility.retireUnsupportedAospHome();
        } else unsupportedAospHomeVisible = false;
        invalidateOffer();
        if (cancelAction != null) runNow(cancelAction);
    }

    void invalidate(ActivityId activity) {
        if (foreground != null && foreground.activity().equals(activity)) invalidateOffer();
    }

    boolean foregroundAvailable() {
        return current(foreground);
    }

    /** Identity only. After a window event even this activity needs a new, unprotected Assist response. */
    record ControlInstance(ComponentName component, ActivityId activity, BooleanSupplier current) {
        boolean accepts(ComponentName next, ActivityId focused) {
            return requiresAppControls(component) && component.equals(next) && activity.equals(focused)
                && current.getAsBoolean();
        }
    }

    private Target controlTarget(ComponentName component) {
        Target target = foreground;
        return requiresAppControls(component) && target != null && target.roots() == Roots.SINGLE
            && target.app().activity().equals(component) && current(target) ? target : null;
    }

    boolean hasControlTarget(ComponentName component) {
        return controlTarget(component) != null;
    }

    ControlInstance controlInstance(ComponentName component, BooleanSupplier permitted) {
        Target target = controlTarget(component);
        if (target == null) return null;
        long epoch = visibilityEpoch;
        return new ControlInstance(component, target.activity(), () -> permitted.getAsBoolean()
            && visibilityEpoch == epoch && visibleActivities.size() == 1 && visibleActivities.contains(target.activity())
            && allowed(target.app()));
    }

    boolean hasLease(String id) {
        Lease offered = lease;
        return offered != null && offered.id().equals(id) && SystemClock.elapsedRealtime() < offered.expires()
            && current(offered.target()) && selectionCurrent(offered.target(), offered.offer(), offered.selection());
    }

    private static String activeContext(Offer offer) {
        return offer.selectionVisit() == null ? null : AlphaContextRegistryService.currentActiveContextJson();
    }

    private static boolean selectionCurrent(Target target, Offer offer, JSONObject selected) {
        if (selected == null) return true;
        var current = selectedObjectFromActiveContext(target.app().activity().getPackageName(), offer,
            activeContext(offer), System.currentTimeMillis());
        return current != null && selected.toString().equals(current.toString());
    }

    private boolean readBusy() {
        PendingRead previous = pendingRead;
        if (previous != null && !previous.live.getAsBoolean()) previous.cancel(ReadOutcome.CANCELLED);
        if (pendingRead != null) pendingRead.trace(ReadOutcome.BUSY);
        return pendingRead != null || cancelAction != null;
    }

    void read(Description expected, BooleanSupplier live, Consumer<JSONObject> reply) {
        Target target = foreground;
        if (!live.getAsBoolean() || !current(target) || target.app().localControlsOnly() || readBusy()) {
            reply.accept(new JSONObject());
            return;
        }
        Prefetched captured = prefetched;
        if (expected != null && (captured == null || captured.description() != expected)) {
            reply.accept(new JSONObject());
            return;
        }
        prefetched = null;
        if (captured != null) {
            if (lease != captured.lease() || !target.equals(lease.target()) || !captured.description().current().getAsBoolean()) {
                clearLease();
                reply.accept(new JSONObject());
                return;
            }
            reply.accept(captured.lease().reply());
            return;
        }
        clearLease();
        requestOffer(target, live, offer -> {
            if (offer != null && !offer.actions().isEmpty()) {
                var selected = selectedObjectFromActiveContext(target.app().activity().getPackageName(), offer,
                    activeContext(offer), System.currentTimeMillis());
                lease = newLease(target, offer, SystemClock.elapsedRealtime() + SuiteScreenObservation.ACTION_TURN_LIMIT_MS, selected);
            }
            reply.accept(lease == null ? new JSONObject() : lease.reply());
        });
    }

    /** Captures the current app-owned screen fresh for one typed or dictated turn. */
    void describe(DescriptionRequest request) {
        var reply = request.reply();
        if (!request.current().getAsBoolean()) {
            if (BuildConfig.DEBUG) Log.d("AlphaNativeScreen", "event=screen_read reason=RETIRED_TURN");
            reply.accept(null);
            return;
        }
        Target target = foreground;
        if (!current(target)) {
            if (BuildConfig.DEBUG) Log.d("AlphaNativeScreen", "event=screen_read reason=" + (target == null ? "NO_TARGET" : "NOT_CURRENT"));
            reply.accept(null);
            return;
        }
        if (target.app().localAssistant() || readBusy()) {
            reply.accept(null);
            return;
        }
        invalidateOffer();
        long generation = foregroundGeneration;
        requestOffer(target, request.current(), offer -> {
            if (offer == null || generation != foregroundGeneration) {
                reply.accept(null);
                return;
            }
            try {
                long expires = SystemClock.elapsedRealtime() + (offer.actions().isEmpty() ? 1_500 : SuiteScreenObservation.ACTION_TURN_LIMIT_MS);
                var context = metadata(offer, target.app().activity().getPackageName(), activeContext(offer), System.currentTimeMillis());
                var selected = context.getJSONObject("observation").optJSONObject("selectedObject");
                var description = new Description(
                    context,
                    offer.summary(request.read(), target.app().name()),
                    () -> request.current().getAsBoolean() && generation == foregroundGeneration
                        && SystemClock.elapsedRealtime() < expires && unlockedOwner() && !PasswordSurfaces.visible()
                        && (session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) == 0
                        && selectionCurrent(target, offer, selected));
                if (!target.app().localControlsOnly() && !offer.actions().isEmpty()) {
                    lease = newLease(target, offer, expires, selected);
                    prefetched = new Prefetched(lease, description);
                }
                reply.accept(description);
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        });
    }

    void browserControl(BrowserCommand command, BooleanSupplier live, Consumer<String> reply) {
        Target target = foreground;
        String unavailable = "That control isn’t available on the current Browser screen.";
        if (!live.getAsBoolean() || !current(target) || target.app() != BROWSER || readBusy()) {
            reply.accept(unavailable);
            return;
        }
        invalidateOffer();
        requestOffer(target, live, offer -> {
            if (!live.getAsBoolean()) return;
            var offered = offer != null && command.availableOn(offer.layer()) ? offer.actions().get(command.control()) : null;
            if (offered == null || offered.action() == null || !current(target)) {
                reply.accept(unavailable);
                return;
            }
            Runnable unknown = () -> {
                if (live.getAsBoolean()) reply.accept("Alpha couldn’t confirm that Browser action.");
            };
            dispatch(offered.action(), offered.arguments(command.value(), false), CALL_TIMEOUT_MS, result -> {
                if (!live.getAsBoolean()) return;
                if (!current(target)) unknown.run();
                else completeAction(result, applied -> reply.accept(applied ? "Done." : unavailable), unknown);
            }, unknown);
        });
    }

    void localAssistantControl(AssistantCommand command, ScreenRead read, BooleanSupplier live, BiConsumer<String, BooleanSupplier> answer) {
        Consumer<String> reply = text -> answer.accept(text, null);
        Target target = foreground;
        if (!live.getAsBoolean() || !current(target) || !target.app().localAssistant() || readBusy()) {
            reply.accept(ASSISTANT_UNSEEN);
            return;
        }
        invalidateOffer();
        requestOffer(target, live, offer -> {
            if (!live.getAsBoolean()) return;
            if (offer == null || !current(target)) {
                reply.accept(ASSISTANT_UNSEEN);
                return;
            }
            if (command.readsControls()) {
                long generation = foregroundGeneration;
                long expires = SystemClock.elapsedRealtime() + SuiteScreenObservation.ACTION_TURN_LIMIT_MS;
                answer.accept(offer.localAssistantSummary(read), () -> generation == foregroundGeneration
                    && SystemClock.elapsedRealtime() < expires && live.getAsBoolean() && current(target));
                return;
            }
            OfferedAction action = command.layers().contains(offer.layer()) ? offer.actions().get(command.control()) : null;
            if (action == null || action.action() == null) {
                reply.accept("That control isn’t available on the Assistant app’s current screen.");
                return;
            }
            boolean fill = command instanceof AssistantFill;
            Bundle arguments = action.arguments(command instanceof AssistantFill draft ? draft.value() : null, false);
            Runnable unknown = () -> {
                if (live.getAsBoolean()) reply.accept(fill ? "Alpha could not confirm the Assistant draft."
                    : "Alpha could not confirm the Assistant navigation.");
            };
            dispatch(action.action(), arguments, CALL_TIMEOUT_MS, result -> {
                if (!live.getAsBoolean()) return;
                if (!current(target)) {
                    unknown.run();
                    return;
                }
                completeAction(result, applied -> reply.accept(fill
                    ? (applied ? "Filled " + command.control().label() + " in the Assistant app." : "Alpha couldn’t fill the Assistant draft.")
                    : (applied ? "Done." : "Alpha couldn’t start that Assistant navigation.")), unknown);
            }, unknown);
        });
    }

    private static Lease newLease(Target target, Offer offer, long expires, JSONObject selection) {
        return new Lease(target, UUID.randomUUID().toString(), expires, offer, selection);
    }

    private enum ReadOutcome {
        BUSY, TIMEOUT, CANCELLED, INVALIDATED, REQUEST_FAILED, LOST_REQUEST, NOT_CURRENT,
        EMPTY, REJECTED, MALFORMED, DESCRIPTION_ONLY, CURRENT
    }

    private final class PendingRead {
        private final long started = SystemClock.elapsedRealtime();
        private final long expires;
        private final BooleanSupplier live;
        private final Consumer<Offer> reply;
        private final CancellationSignal signal = new CancellationSignal();
        private final Runnable timeout = () -> cancel(ReadOutcome.TIMEOUT);

        private PendingRead(long budget, BooleanSupplier live, Consumer<Offer> reply) {
            this.expires = started + budget;
            this.live = live;
            this.reply = reply;
        }

        private void trace(ReadOutcome reason) {
            if (BuildConfig.DEBUG) Log.d("AlphaNativeScreen", "event=screen_read reason=" + reason
                + " elapsedMs=" + (SystemClock.elapsedRealtime() - started));
        }

        private boolean detach() {
            if (pendingRead != this) return false;
            pendingRead = null;
            handler.removeCallbacks(timeout);
            return true;
        }

        private void cancel(ReadOutcome reason) {
            if (!detach()) return;
            trace(reason);
            signal.cancel();
            reply.accept(null);
        }

        private void receive(Target target, List<DirectAction> actions) {
            if (!detach()) {
                trace(ReadOutcome.LOST_REQUEST);
                return;
            }
            ReadOutcome outcome;
            Offer offer = null;
            if (SystemClock.elapsedRealtime() >= expires) outcome = ReadOutcome.TIMEOUT;
            else if (!live.getAsBoolean()) outcome = ReadOutcome.CANCELLED;
            else if (!current(target)) outcome = ReadOutcome.NOT_CURRENT;
            else {
                try {
                    offer = Offer.parse(target.app().activity(), actions, foregroundGeneration);
                    if (offer != null) outcome = offer.actions().isEmpty() ? ReadOutcome.DESCRIPTION_ONLY : ReadOutcome.CURRENT;
                    else outcome = actions == null || actions.isEmpty() ? ReadOutcome.EMPTY : ReadOutcome.REJECTED;
                } catch (RuntimeException malformed) {
                    offer = null;
                    outcome = ReadOutcome.MALFORMED;
                }
            }
            trace(outcome);
            reply.accept(offer);
        }
    }

    private void requestOffer(Target target, BooleanSupplier live, Consumer<Offer> reply) {
        long budget = SuiteScreenObservation.profileFor(target.app().activity()) == null ? CALL_TIMEOUT_MS : WEBVIEW_READ_TIMEOUT_MS;
        PendingRead reading = new PendingRead(budget, live, reply);
        pendingRead = reading;
        handler.postDelayed(reading.timeout, budget);
        try {
            session.requestDirectActions(target.activity(), reading.signal, context.getMainExecutor(), actions -> reading.receive(target, actions));
        } catch (RuntimeException unavailable) {
            reading.cancel(ReadOutcome.REQUEST_FAILED);
        }
    }

    void prepare(String leaseId, String label, Supplier<Runnable> yieldFocus, Consumer<ReviewPreview> reply) {
        Lease offered = lease;
        if (!hasLease(leaseId) || cancelAction != null || offered == null) {
            reply.accept(null);
            return;
        }
        prepared = null;
        OfferedAction action = offered.offer().actions().get(new Control("button", label));
        if (action == null || action.reviewId() == null || action.action() == null) {
            reply.accept(null);
            return;
        }
        Runnable restoreFocus = yieldFocus.get();
        if (restoreFocus == null) {
            reply.accept(null);
            return;
        }
        Bundle arguments = new Bundle();
        arguments.putString(SuiteScreenObservation.PREPARE, action.reviewId());
        dispatch(action.action(), arguments, CALL_TIMEOUT_MS, result -> {
            restoreFocus.run();
            try {
                ReviewPreview preview = hasLease(leaseId) && lease == offered
                    ? ReviewPreview.parse(result, offered.target().app().activity(), offered.offer().layer(), label) : null;
                if (preview != null) prepared = new Prepared(offered, action.action(), preview.nonce());
                reply.accept(preview);
            } catch (RuntimeException malformed) {
                reply.accept(null);
            }
        }, () -> {
            restoreFocus.run();
            reply.accept(null);
        });
    }

    void commit(String leaseId, String nonce, AlphaCoreScreenTurn turn, Consumer<Boolean> reply, Runnable unconfirmed) {
        Prepared pending = prepared;
        if (pending == null || !pending.nonce().equals(nonce) || pending.lease() != lease
            || !hasLease(leaseId) || cancelAction != null) {
            reply.accept(false);
            return;
        }
        clearLease();
        Runnable restoreFocus = turn.yieldFocus();
        if (restoreFocus == null) {
            reply.accept(false);
            return;
        }
        Bundle arguments = new Bundle();
        arguments.putString(SuiteScreenObservation.COMMIT, nonce);
        if (!turn.beginAction()) {
            restoreFocus.run();
            reply.accept(false);
            return;
        }
        dispatch(pending.action(), arguments, CALL_TIMEOUT_MS, result -> {
            restoreFocus.run();
            completeAction(result, applied -> {
                turn.settleAction(applied);
                reply.accept(applied);
            }, unconfirmed);
        }, () -> {
            restoreFocus.run();
            unconfirmed.run();
        });
    }

    String reviewedDraftDetail(Operation operation) {
        Lease offered = lease;
        if (operation == null || offered == null || !hasLease(operation.lease())) return null;
        var selected = offered.offer().measured(operation);
        if (selected == null) return null;
        var profile = SuiteScreenObservation.profileFor(offered.target().app().activity());
        Control control = selected.getKey();
        if (requiresNativeReview(offered.target().app(), offered.offer().layer(), control)) {
            return selected.getValue().disabled() ? null : operation.draftReviewDetail(offered.offer().view(), offered.offer().layer());
        }
        if (SuiteScreenObservation.ownerReviewConsequence(profile, offered.offer().layer(), control.role(), control.label()) == null) {
            return null;
        }
        OfferedAction action = selected.getValue();
        return action.controlId() != null && !action.disabled()
            && (operation.value() == null || SuiteScreenObservation.acceptsInput(
                profile, offered.offer().layer(), control.role(), control.label(), operation.value()))
            ? operation.draftReviewDetail(offered.offer().view(), offered.offer().layer()) : null;
    }

    void perform(JSONObject input, AlphaCoreScreenTurn turn, Supplier<Runnable> yieldFocus, Predicate<Operation> consumeReview, BooleanSupplier cameraTurnCurrent,
        Consumer<Boolean> reply, Runnable unconfirmed) {
        Lease offered = lease;
        Operation operation = Operation.parse(input);
        if (offered == null || operation == null || !hasLease(operation.lease()) || cancelAction != null || cameraTransition != null) {
            reply.accept(false);
            return;
        }
        clearLease();
        var selected = offered.offer().measured(operation);
        if (selected == null || selected.getValue().reviewId() != null || selected.getValue().disabled()) {
            reply.accept(false);
            return;
        }
        Control control = selected.getKey();
        OfferedAction action = selected.getValue();
        var profile = SuiteScreenObservation.profileFor(offered.target().app().activity());
        boolean suiteReview = SuiteScreenObservation.ownerReviewConsequence(
            profile, offered.offer().layer(), control.role(), control.label()) != null;
        boolean needsReview = suiteReview || requiresNativeReview(offered.target().app(), offered.offer().layer(), control);
        if (needsReview && !consumeReview.test(operation)) {
            reply.accept(false);
            return;
        }
        String captureKind = AlphaCameraCaptureHandoff.kindFor(profile, offered.offer().layer(), control.role(), control.label());
        boolean cameraReturn = SuiteScreenObservation.returnsToCamera(profile, offered.offer().layer(), control.role(), control.label());
        boolean needsFocus = captureKind != null || cameraReturn
            || (NATIVE_MAPS.equals(offered.target().app().activity()) && MAPS_RECENTER.equals(control))
            || SuiteScreenObservation.needsActionFocus(profile, offered.offer().layer(), control.role(), control.label());
        Runnable restoreFocus = needsFocus ? yieldFocus.get() : () -> {};
        if (restoreFocus == null) {
            reply.accept(false);
            return;
        }
        if (turn != null && !turn.beginAction()) {
            restoreFocus.run();
            reply.accept(false);
            return;
        }
        Consumer<Boolean> outcome = applied -> {
            if (turn != null) turn.settleAction(applied);
            reply.accept(applied);
        };
        if (captureKind != null) {
            prepareCameraTransition(offered, action, captureKind, cameraTurnCurrent, restoreFocus, outcome, unconfirmed);
            return;
        }
        if (cameraReturn) {
            returnToCamera(offered, action, cameraTurnCurrent, restoreFocus, outcome, unconfirmed);
            return;
        }
        long timeout = SuiteScreenObservation.startsMediaPlayback(profile, offered.offer().layer(), control.role(), control.label())
            ? MEDIA_START_CALL_TIMEOUT_MS : CALL_TIMEOUT_MS;
        dispatch(action.action(), action.arguments(operation.value(), suiteReview), timeout, result -> {
            restoreFocus.run();
            completeAction(result, outcome, unconfirmed);
        }, () -> {
            restoreFocus.run();
            unconfirmed.run();
        });
    }

    private void prepareCameraTransition(Lease offered, OfferedAction action, String kind, BooleanSupplier currentTurn,
        Runnable restoreFocus, Consumer<Boolean> reply, Runnable unconfirmed) {
        String claim = UUID.randomUUID().toString();
        Bundle arguments = action.arguments(null, false);
        arguments.putString(AlphaCameraCaptureHandoff.CLAIM, claim);
        dispatch(action.action(), arguments, CALL_TIMEOUT_MS, result -> {
            IAlphaCameraCaptureSource source;
            try {
                if (!currentTurn.getAsBoolean() || !current(offered.target()) || result == null
                    || !AlphaCameraCaptureHandoff.READY.equals(result.getString(SuiteScreenObservation.STATUS)) || result.size() != 4
                    || !claim.equals(result.getString(AlphaCameraCaptureHandoff.CLAIM))
                    || !kind.equals(result.getString(AlphaCameraCaptureHandoff.KIND))) {
                    restoreFocus.run();
                    reply.accept(false);
                    return;
                }
                source = IAlphaCameraCaptureSource.Stub.asInterface(result.getBinder(AlphaCameraCaptureHandoff.SOURCE));
            } catch (RuntimeException malformed) {
                restoreFocus.run();
                reply.accept(false);
                return;
            }
            if (source == null || cameraTransition != null) {
                restoreFocus.run();
                reply.accept(false);
                return;
            }
            var arrival = new CameraArrival(CameraDestination.BORROWED_PHOTOS, offered.target().activity());
            CameraTransition pending = new CameraTransition(claim, arrival, currentTurn, restoreFocus, reply, unconfirmed);
            cameraTransition = pending;
            handler.postDelayed(pending.timeout, CAMERA_DESTINATION_TIMEOUT_MS);
            if (!AlphaCorePluginDispatch.launchCameraCapture(context, claim, kind, source, pending.callback)) {
                pending.finish(CaptureResult.REFUSED);
            }
        }, () -> {
            restoreFocus.run();
            unconfirmed.run();
        });
    }

    private void returnToCamera(Lease offered, OfferedAction action, BooleanSupplier currentTurn,
        Runnable restoreFocus, Consumer<Boolean> reply, Runnable unconfirmed) {
        String nonce = UUID.randomUUID().toString();
        var arrival = new CameraArrival(CameraDestination.CAMERA, offered.target().activity());
        CameraTransition pending = new CameraTransition(nonce, arrival, currentTurn, restoreFocus, reply, unconfirmed);
        cameraTransition = pending;
        handler.postDelayed(pending.timeout, CAMERA_DESTINATION_TIMEOUT_MS);
        Bundle arguments = action.arguments(null, false);
        arguments.putString(AlphaCameraCaptureHandoff.RETURN_NONCE, nonce);
        arguments.putBinder(AlphaCameraCaptureHandoff.RETURN_CALLBACK, pending.callback.asBinder());
        try {
            session.performDirectAction(action.action(), arguments, pending.signal, context.getMainExecutor(), result -> {
                String status = result == null ? null : result.getString(SuiteScreenObservation.STATUS);
                if ("refused".equals(status)) pending.finish(CaptureResult.REFUSED);
            });
        } catch (RuntimeException unavailable) {
            pending.finish(CaptureResult.REFUSED);
        }
    }

    enum CameraDestination {
        BORROWED_PHOTOS(AlphaCameraCaptureHandoff.PHOTOS_PACKAGE, AlphaCameraCaptureHandoff.PHOTOS_CAPTURE_ACTIVITY,
            AlphaCameraCaptureHandoff.DRAWN_RESULT),
        CAMERA(AlphaCameraCaptureHandoff.CAMERA_PACKAGE, AlphaSuitePolicy.SUITE_ACTIVITY,
            AlphaCameraCaptureHandoff.RETURNED_RESULT);

        final ComponentName component;
        final String receipt;

        CameraDestination(String packageName, String className, String receipt) {
            this.component = new ComponentName(packageName, className);
            this.receipt = receipt;
        }
    }

    record CameraArrival(CameraDestination destination, ActivityId source) {}

    private record PendingVisibility(ActivityId source, ActivityId destination, Consumer<Boolean> complete, boolean refresh) {}

    boolean soleVisible(ActivityId activity) {
        return visibleActivities.size() == 1 && visibleActivities.contains(activity);
    }

    /** Assist can arrive before Android retires the outgoing window. Keep only identity until then. */
    void awaitRefreshVisibility(ActivityId destination, long deadline, Runnable ready) {
        if (visibility == null || visibility.waiting != null || destination == null
            || SystemClock.uptimeMillis() >= deadline || soleVisible(destination)) return;
        ActivityId outgoing = null;
        for (ActivityId visible : visibleActivities) {
            if (visible.equals(destination)) continue;
            if (outgoing != null) return;
            outgoing = visible;
        }
        visibility.waiting = new PendingVisibility(outgoing, destination, visible -> {
            if (visible && SystemClock.uptimeMillis() < deadline) ready.run();
        }, true);
        handler.postAtTime(visibility.expireRefresh, deadline);
    }

    void awaitCameraVisibility(ActivityId source, ActivityId destination, Consumer<Boolean> complete) {
        if (visibility == null) {
            complete.accept(false);
            return;
        }
        visibility.cancelRefresh();
        visibility.waiting = new PendingVisibility(source, destination, complete, false);
        visibility.settleVisibility();
    }

    void cancelCameraVisibility() {
        if (visibility != null && visibility.waiting != null && !visibility.waiting.refresh()) visibility.waiting = null;
    }

    private enum CaptureResult { APPLIED, REFUSED, UNCERTAIN }

    private final class CameraTransition {
        private final String claim;
        private final CameraArrival arrival;
        private final CancellationSignal signal = new CancellationSignal();
        private final BooleanSupplier currentTurn;
        private final Runnable restoreFocus;
        private final Consumer<Boolean> reply;
        private final Runnable unconfirmed;
        private final Runnable timeout = () -> finish(CaptureResult.UNCERTAIN);
        private final IAlphaActionCallback callback = new IAlphaActionCallback.Stub() {
            @Override public void onResult(String id, boolean switched, String result, String error) {
                if (!claim.equals(id) || !AlphaCameraCaptureHandoff.signedOnlyPackage(
                    context, Binder.getCallingUid(), arrival.destination().component.getPackageName())) return;
                boolean confirmed = switched && (error == null || error.isEmpty()) && arrival.destination().receipt.equals(result);
                handler.post(() -> finish(confirmed ? CaptureResult.APPLIED : CaptureResult.UNCERTAIN));
            }
        };

        private CameraTransition(String claim, CameraArrival arrival, BooleanSupplier currentTurn, Runnable restoreFocus,
            Consumer<Boolean> reply, Runnable unconfirmed) {
            this.claim = claim;
            this.arrival = arrival;
            this.currentTurn = currentTurn;
            this.restoreFocus = restoreFocus;
            this.reply = reply;
            this.unconfirmed = unconfirmed;
        }

        private void finish(CaptureResult outcome) {
            if (cameraTransition != this) return;
            cameraTransition = null;
            handler.removeCallbacks(timeout);
            signal.cancel();
            boolean confirmed = outcome == CaptureResult.APPLIED && currentTurn.getAsBoolean() && allowsForegroundObservation();
            if (confirmed) cameraArrived.accept(arrival);
            restoreFocus.run();
            if (outcome == CaptureResult.REFUSED) reply.accept(false);
            else if (confirmed) reply.accept(true);
            else unconfirmed.run();
        }
    }

    boolean cameraHandoffPending() {
        return cameraTransition != null;
    }

    void cancelCameraTransition() {
        if (cameraTransition != null) cameraTransition.finish(CaptureResult.UNCERTAIN);
    }

    private static void completeAction(Bundle result, Consumer<Boolean> reply, Runnable unconfirmed) {
        String status;
        try {
            status = result == null ? null : result.getString(SuiteScreenObservation.STATUS);
        } catch (RuntimeException malformed) {
            unconfirmed.run();
            return;
        }
        if ("applied".equals(status)) reply.accept(true);
        else if ("refused".equals(status)) reply.accept(false);
        else unconfirmed.run();
    }

    private void dispatch(DirectAction action, Bundle arguments, long timeoutMs, Consumer<Bundle> reply, Runnable unconfirmed) {
        CancellationSignal signal = new CancellationSignal();
        Runnable timeout = () -> {
            cancelAction = null;
            signal.cancel();
            unconfirmed.run();
        };
        cancelAction = timeout;
        handler.postDelayed(timeout, timeoutMs);
        try {
            session.performDirectAction(action, arguments, signal, context.getMainExecutor(), result -> {
                if (cancelAction != timeout) return;
                handler.removeCallbacks(timeout);
                cancelAction = null;
                reply.accept(result);
            });
        } catch (RuntimeException unavailable) {
            if (cancelAction == timeout) runNow(timeout);
        }
    }

    private boolean allowed(App app) {
        return allowsForegroundObservation() && hasOwnerSignature(app.activity());
    }

    AlphaScreenContextActivity.Access screenAccess() {
        if (!unlockedOwner() || PasswordSurfaces.visible()) return AlphaScreenContextActivity.Access.HIDDEN;
        if (Build.VERSION.SDK_INT >= 37) return AlphaScreenContextActivity.access(context);
        try {
            if ((session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) != 0) {
                return AlphaScreenContextActivity.Access.BLOCKED;
            }
        } catch (RuntimeException unavailable) {
            // Losing the session says nothing about the user's preference.
        }
        return AlphaScreenContextActivity.Access.HIDDEN;
    }

    boolean allowsForegroundObservation() {
        return visibility != null && (session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) == 0
            && unlockedOwner() && !PasswordSurfaces.visible();
    }

    private boolean hasOwnerSignature(ComponentName component) {
        return AOSP_LAUNCHER.equals(component) ? isSignedAospHome()
            : AlphaIpcContract.hasCoreSignature(context, component.getPackageName());
    }

    private boolean isSignedAospHome() {
        if (!isSelectedAospHome(AOSP_LAUNCHER)) return false;
        PackageManager packages = context.getPackageManager();
        try {
            var installed = packages.getPackageInfo(AOSP_LAUNCHER.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
            var app = installed.applicationInfo;
            if (app == null || !app.enabled || (app.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                || !AOSP_LAUNCHER_APK.equals(app.sourceDir)) return false;
            var signing = installed.signingInfo;
            var signers = signing == null ? null : signing.getApkContentsSigners();
            if (signers == null || signers.length != 1) return false;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signers[0].toByteArray());
            return AOSP_LAUNCHER_CERTIFICATE_SHA256.equals(Base64.encodeToString(digest, Base64.NO_WRAP));
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException | RuntimeException unavailable) {
            return false;
        }
    }

    private boolean unlockedOwner() {
        return AlphaIpcContract.isInteractiveAndUnlocked(context);
    }

    private boolean current(Target target) {
        if (target == null || !target.equals(foreground) || !allowed(target.app()) || !visibleActivities.contains(target.activity())) return false;
        return switch (target.roots()) {
            case SINGLE -> visibleActivities.size() == 1;
            case HUD_WITH_UNDERLAY -> visibility.hasHudPair(target.activity());
        };
    }

    private void invalidateOffer() {
        foregroundGeneration += 1;
        clearLease();
        if (pendingRead != null) pendingRead.cancel(ReadOutcome.INVALIDATED);
    }

    private void clearLease() {
        lease = null;
        prefetched = null;
        prepared = null;
    }

    private void runNow(Runnable completion) {
        handler.removeCallbacks(completion);
        completion.run();
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    private final class Visibility implements VoiceInteractionSession.VisibleActivityCallback {
        private ActivityId underlay;
        private ActivityId unsupportedAospHome;
        private PendingVisibility waiting;
        private final Runnable expireRefresh = this::cancelRefresh;

        private void cancelRefresh() {
            if (waiting != null && waiting.refresh()) {
                waiting = null;
                handler.removeCallbacks(expireRefresh);
            }
        }
        private boolean retiredHud;

        private void watchUnsupportedAospHome(ActivityId activity) {
            unsupportedAospHome = activity;
            unsupportedAospHomeVisible = visibleActivities.contains(activity);
        }

        private void retireUnsupportedAospHome() {
            unsupportedAospHome = null;
            unsupportedAospHomeVisible = false;
        }

        private boolean acceptsHud(ActivityId focused) {
            return !retiredHud && visibleActivities.size() <= 2 && !focused.equals(underlay)
                && (underlay == null || visibleActivities.stream().allMatch(id -> id.equals(focused) || id.equals(underlay)));
        }

        private boolean hasHudPair(ActivityId focused) {
            return acceptsHud(focused) && underlay != null && visibleActivities.size() == 2
                && visibleActivities.contains(underlay);
        }

        private void noteUnderlay(ActivityId activity) {
            if (retiredHud) return;
            if (underlay != null && !underlay.equals(activity)) {
                retireHud();
                return;
            }
            underlay = activity;
            if (foreground != null && foreground.roots() == Roots.HUD_WITH_UNDERLAY && !acceptsHud(foreground.activity())) retireHud();
        }

        private void retireHud() {
            retiredHud = true;
            underlay = null;
            if (foreground != null && foreground.roots() == Roots.HUD_WITH_UNDERLAY) forgetForeground();
        }

        private void settleVisibility() {
            var pending = waiting;
            if (pending == null) return;
            boolean other = visibleActivities.stream().anyMatch(id -> !id.equals(pending.source()) && !id.equals(pending.destination()));
            if (!other && !soleVisible(pending.destination())) return;
            waiting = null;
            if (pending.refresh()) handler.removeCallbacks(expireRefresh);
            pending.complete().accept(!other);
        }

        @Override public void onVisible(VisibleActivityInfo info) {
            if (visibility != this) return;
            ActivityId visible = info.getActivityId();
            if (visibleActivities.add(visible)) visibilityEpoch++;
            synchronized (captureTargetLock) {
                if (captureTarget != null && !captureTargetRetired) {
                    if (visible.equals(captureTarget) && visibleActivities.size() == 1) {
                        captureTargetSeenVisible = true;
                        captureTargetSoleVisible = true;
                    } else {
                        captureTargetSoleVisible = false;
                        captureTargetRetired = true;
                    }
                }
            }
            if (unsupportedAospHome != null) {
                if (visible.equals(unsupportedAospHome) && visibleActivities.size() == 1) unsupportedAospHomeVisible = true;
                else retireUnsupportedAospHome();
            }
            if (visibleActivities.size() > 2) retireHud();
            if (foreground != null) {
                if (foreground.roots() == Roots.HUD_WITH_UNDERLAY) {
                    if (!acceptsHud(foreground.activity())) retireHud();
                } else if (!foreground.activity().equals(visible)) forgetForeground();
            }
            settleVisibility();
        }

        @Override public void onInvisible(ActivityId invisible) {
            if (visibility != this) return;
            if (invisible.equals(unsupportedAospHome)) retireUnsupportedAospHome();
            if (visibleActivities.remove(invisible)) {
                visibilityEpoch++;
                retireHud();
            }
            synchronized (captureTargetLock) {
                if (captureTarget != null && invisible.equals(captureTarget)) {
                    captureTargetSoleVisible = false;
                    captureTargetRetired = true;
                }
            }
            if (foreground != null && invisible.equals(foreground.activity())) forgetForeground();
            if (waiting != null && invisible.equals(waiting.destination())) cancelRefresh();
            settleVisibility();
        }
    }
}
