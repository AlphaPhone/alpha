package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.overlay.AlphaNativeScreen.Control;
import android.content.ComponentName;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Exact split-app DirectAction vocabulary. An unrecognized sibling invalidates the entire offer. */
final class NativeAppScreens {
    private NativeAppScreens() {}

    private record App(String view, String activity, Map<String, Set<Control>> layers, Map<String, Set<Control>> withheld) {}

    private static Control button(String label) { return new Control("button", label); }
    private static Control field(String label) { return new Control("field", label); }

    private static Set<Control> plus(Set<Control> base, Control... extras) {
        var result = new HashSet<>(base);
        result.addAll(Set.of(extras));
        return Set.copyOf(result);
    }

    private static final Set<Control> CLOCK_TABS = Set.of(
        button("Alarms"), button("Timer"), button("Stopwatch"), button("World"));
    private static final Set<Control> ALARM_DRAFT = Set.of(field("Alarm label"));
    private static final Set<Control> CANCEL = Set.of(button("Cancel"));
    private static final App CLOCK = new App("clock", "ai.alphacompute.nativeapp.clock.ClockActivity",
        Map.of(
            "clock-alarms", plus(CLOCK_TABS, button("New alarm")),
            "clock-timer", plus(CLOCK_TABS, field("Timer label")),
            "clock-stopwatch", plus(CLOCK_TABS, button("Start"), button("Pause")),
            "clock-world", plus(CLOCK_TABS, button("Add city")),
            "clock-add-city", Set.of(field("Search cities"), button("Cancel")),
            "clock-new-alarm", ALARM_DRAFT,
            "clock-edit-alarm", ALARM_DRAFT),
        Map.of(
            "clock-timer", Set.of(button("Start timer")),
            "clock-stopwatch", Set.of(button("Lap"), button("Reset")),
            "clock-new-alarm", CANCEL,
            "clock-edit-alarm", CANCEL));

    private static final Set<Control> CALENDAR_HOME = Set.of(
        button("Month"), button("Schedule"), button("Day"), button("Today"), button("Previous"),
        button("Next"), button("New event"));
    private static final Set<Control> EVENT_DRAFT = Set.of(field("Title"), field("Location"), field("Notes"));
    private static final App CALENDAR = new App("calendar", "ai.alphacompute.nativeapp.calendar.CalendarActivity",
        Map.of(
            "calendar-month", CALENDAR_HOME,
            "calendar-agenda", CALENDAR_HOME,
            "calendar-day", CALENDAR_HOME,
            "calendar-event-detail", Set.of(button("Close event"), button("Edit event")),
            "calendar-new-event", EVENT_DRAFT,
            "calendar-edit-event", EVENT_DRAFT),
        Map.of("calendar-new-event", CANCEL, "calendar-edit-event", CANCEL));

    private static final App REMINDERS = new App("reminders", "ai.alphacompute.nativeapp.reminders.RemindersActivity",
        Map.of(
            "reminders-list", Set.of(field("Search reminders"), field("Quick reminder"), button("New reminder"),
                button("Tab Today"), button("Tab Overdue"), button("Tab Upcoming"), button("Tab Completed")),
            "reminders-editor", Set.of(field("Reminder title"), field("Notes"), field("Due date (YYYY-MM-DD)"))),
        Map.of(
            "reminders-list", Set.of(button("Add quick reminder"), button("Sync reminders")),
            "reminders-editor", Set.of(button("Close editor"), button("Save reminder"))));

    private static final App MAPS = new App("maps", "ai.alphacompute.nativeapp.maps.MapsActivity",
        Map.of("maps-main", Set.of(field("Search places or coordinates"), button("Saved places"),
            button("Zoom in"), button("Zoom out"))),
        Map.of("maps-main", Set.of(button("Search"), button("Directions"), button("Save place"))));

    private static final Set<Control> CAMERA_SETTINGS = Set.of(
        button("Photo"), button("Video"), button("Scan"), button("Switch camera"),
        button("Flash: Auto"), button("Flash: On"), button("Flash: Off"),
        button("0.5x"), button("1x"), button("2x"));
    private static final Set<Control> CAMERA_TIMED = plus(CAMERA_SETTINGS,
        button("Timer: Off"), button("Timer: 3s"), button("Timer: 10s"));
    private static final App CAMERA = new App("camera", "ai.alphacompute.nativeapp.camera.CameraActivity",
        Map.of(
            "camera-photo", CAMERA_TIMED,
            "camera-video", CAMERA_TIMED,
            "camera-scan", plus(CAMERA_SETTINGS, button("Filter: Enhanced"), button("Filter: B&W"), button("Filter: Original"))),
        Map.of(
            "camera-photo", Set.of(button("Take photo"), button("Open gallery")),
            "camera-video", Set.of(button("Start recording"), button("Open gallery")),
            "camera-scan", Set.of(button("Scan page"), button("Save PDF"), button("Clear scanned pages"))));

    private static final Set<Control> PHOTO_TABS = Set.of(
        field("Search photos and albums"), button("All"), button("Albums"), button("Videos"));
    private static final Set<Control> OPEN_CAMERA = Set.of(button("Open camera"));
    private static final App PHOTOS = new App("photos", "ai.alphacompute.nativeapp.photos.PhotosActivity",
        Map.of(
            "photos-all", PHOTO_TABS,
            "photos-albums", PHOTO_TABS,
            "photos-videos", PHOTO_TABS,
            "photos-album", plus(PHOTO_TABS, button("Back to albums")),
            "photos-viewer", Set.of(button("Close photo"), button("Previous photo"), button("Next photo"), button("Photo info")),
            "photos-info", Set.of(button("Close info"))),
        Map.of(
            "photos-all", OPEN_CAMERA, "photos-albums", OPEN_CAMERA, "photos-videos", OPEN_CAMERA, "photos-album", OPEN_CAMERA,
            "photos-viewer", Set.of(button("Share"), button("Ask Alpha about photo"), button("Delete"))));

    private static final Set<Control> FILE_LIST = Set.of(
        field("Search files"), button("Recents"), button("Downloads"), button("Images"), button("Videos"),
        button("Audio"), button("Documents"), button("Browse"), button("Trash"),
        button("Sort by Date"), button("Sort by Name"), button("Sort by Size"));
    private static final Set<Control> FILE_IMPORT = Set.of(button("Scan document"), button("Pick document"));
    private static final App FILES = new App("files", "ai.alphacompute.nativeapp.files.FilesActivity",
        Map.of(
            "files-recents", FILE_LIST, "files-downloads", FILE_LIST, "files-images", FILE_LIST, "files-videos", FILE_LIST,
            "files-audio", FILE_LIST, "files-documents", FILE_LIST, "files-trash", FILE_LIST,
            "files-browse", plus(FILE_LIST, button("Parent folder")),
            "files-info", Set.of(button("Close info"), button("Preview")),
            "files-preview", Set.of(button("Close preview"), button("Previous page"), button("Next page"))),
        Map.of(
            "files-recents", FILE_IMPORT, "files-downloads", FILE_IMPORT, "files-images", FILE_IMPORT,
            "files-videos", FILE_IMPORT, "files-audio", FILE_IMPORT, "files-documents", FILE_IMPORT, "files-trash", FILE_IMPORT,
            "files-browse", plus(FILE_IMPORT, button("New folder")),
            "files-info", Set.of(button("Open with"), button("Share"), button("Rename"), button("Delete")),
            "files-preview", Set.of(button("Open with"))));

    private static final Set<Control> CONTACT_LIST = Set.of(
        field("Search contacts"), button("All"), button("Favorites"), button("New contact"));
    private static final Set<Control> CONTACT_FIELDS = Set.of(
        field("Name"), field("Phone"), field("Email"), field("Company"), field("Job title"), field("Notes"));
    private static final App CONTACTS = new App("contacts", "ai.alphacompute.nativeapp.contacts.ContactsActivity",
        Map.of("contacts-list", CONTACT_LIST, "contacts-favorites", CONTACT_LIST,
            "contacts-new", CONTACT_FIELDS, "contacts-edit", CONTACT_FIELDS,
            "contacts-detail", Set.of(button("Close contact"), button("Edit contact"))),
        Map.of("contacts-new", CANCEL, "contacts-edit", CANCEL,
            "contacts-detail", Set.of(button("Add favorite"), button("Remove favorite"))));

    private static final App INBOX = new App("inbox", "ai.alphacompute.nativeapp.inbox.InboxActivity",
        Map.of("inbox-list", Set.of(field("Search mail"), button("Compose"), button("Unread filter"),
                button("Folder Inbox"), button("Folder Starred"), button("Folder Drafts"), button("Folder Sent"),
                button("Folder Archive"), button("Folder Trash"), button("Folder All Mail")),
            "inbox-message", Set.of(button("Back to list"), button("Reply"), button("Forward")),
            "inbox-compose", Set.of(field("To"), field("Subject"), field("Message body"))),
        Map.of("inbox-list", Set.of(button("Refresh mail"), button("Undo")),
            "inbox-message", Set.of(button("Restore to Inbox"), button("Archive"), button("Unstar"),
                button("Star"), button("Mark unread")), "inbox-compose", Set.of(button("Close compose"), button("Send email"))));

    private static final Set<Control> AI_DRAFT = Set.of(button("AI Draft Reply"));
    private static final Set<Control> REFRESH = Set.of(button("Refresh"));
    private static final App SIGNAL = new App("signal", "ai.alphacompute.nativeapp.signal.SignalActivity",
        Map.of("signal-chats", Set.of(field("Search Signal")),
            "signal-conversation", Set.of(button("Back to chats"), field("Signal message"))),
        Map.of("signal-chats", REFRESH, "signal-conversation", AI_DRAFT));
    private static final App TELEGRAM = new App("telegram", "ai.alphacompute.nativeapp.telegram.TelegramActivity",
        Map.of("telegram-chats", Set.of(field("Search Telegram"), button("New chat")),
            "telegram-conversation", Set.of(button("Back to chats"), field("Message"))),
        Map.of("telegram-chats", REFRESH, "telegram-conversation", AI_DRAFT));
    private static final App SLACK = new App("slack", "ai.alphacompute.nativeapp.slack.SlackActivity",
        Map.of("slack-channels", Set.of(field("Search Slack"), button("New message")),
            "slack-conversation", Set.of(button("Back to channels"), field("Message")),
            "slack-thread", Set.of(button("Back to channel"), field("Message"))),
        Map.of("slack-channels", REFRESH, "slack-conversation", AI_DRAFT, "slack-thread", AI_DRAFT));

    private static final App WALLET = new App("wallet", "ai.alphacompute.nativeapp.wallet.WalletActivity",
        Map.of("wallet-overview", Set.of(button("Passes & Cards")), "wallet-passes", Set.of(button("Add pass"), button("Crypto")),
            "wallet-pass-detail", Set.of(button("Close pass")),
            "wallet-add-pass", Set.of(button("Close add pass"), field("Pass title"), field("Issuer"), field("Subtitle"),
                button("Boarding pass"), button("Event ticket"), button("Loyalty card"), button("Membership card"), button("Transit pass"))),
        Map.of("wallet-overview", Set.of(button("Send"), button("Receive"), button("Refresh wallet")),
            "wallet-add-pass", Set.of(button("Bank quick-link"))));

    private static final App WORKFLOWS = new App("workflows", "ai.alphacompute.nativeapp.workflows.WorkflowsActivity",
        Map.of("workflows-list", Set.of(field("Search routines"), button("New scheduled workflow"),
                button("Tab Routines"), button("Tab Approvals"), button("Tab Run Logs")),
            "workflows-detail", Set.of(button("Back to workflows"), button("Edit schedule")),
            "workflows-editor", Set.of(field("Workflow name"), field("Instructions"))),
        Map.of("workflows-list", Set.of(button("Refresh workflows")),
            "workflows-detail", Set.of(button("Review pause"), button("Review activation"), button("Review run")),
            "workflows-editor", Set.of(button("Cancel workflow editor"), button("Review workflow"))));

    private static final Map<String, App> APPS = apps(CLOCK, CALENDAR, REMINDERS, MAPS, CAMERA, PHOTOS, FILES,
        CONTACTS, INBOX, SIGNAL, TELEGRAM, SLACK, WALLET, WORKFLOWS);

    private static Map<String, App> apps(App... owners) {
        var result = new java.util.HashMap<String, App>();
        for (App app : owners) result.put("ai.alphacompute.native." + app.view(), app);
        return Map.copyOf(result);
    }

    private static App find(ComponentName component) {
        if (component == null || component.getPackageName() == null) return null;
        App app = APPS.get(component.getPackageName());
        return app != null && app.activity().equals(component.getClassName()) ? app : null;
    }

    static boolean owns(String pkg) { return pkg != null && APPS.containsKey(pkg); }

    static String view(ComponentName component) {
        App app = find(component);
        return app == null ? null : app.view();
    }

    static Map<String, Set<Control>> layers(ComponentName component) {
        App app = find(component);
        return app == null ? null : app.layers();
    }

    /** Every dynamic label here comes from a finite enum. No arbitrary screen text is transferable. */
    static boolean accepts(ComponentName component, String layer, Control control) {
        var layers = layers(component);
        return layers != null && layer != null && control != null && layers.getOrDefault(layer, Set.of()).contains(control);
    }

    /** Skip only known local-only siblings. A sensitive layer or unrecognized control must fail closed. */
    static boolean withheld(ComponentName component, String layer, Control control) {
        App app = find(component);
        return app != null && layer != null && control != null && app.withheld().getOrDefault(layer, Set.of()).contains(control);
    }

    static boolean needsReview(ComponentName component, String layer, Control control) {
        if (!accepts(component, layer, control) || !"field".equals(control.role())) return false;
        return switch (layer) {
            case "clock-new-alarm", "clock-edit-alarm", "clock-timer", "calendar-new-event",
                "calendar-edit-event", "reminders-editor", "contacts-new", "contacts-edit", "inbox-compose",
                "signal-conversation", "slack-conversation", "slack-thread", "telegram-conversation",
                "wallet-add-pass", "workflows-editor" -> true;
            case "reminders-list" -> "Quick reminder".equals(control.label());
            default -> false;
        };
    }
}
