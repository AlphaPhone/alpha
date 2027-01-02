package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callStaticMethod;
import static org.robolectric.util.ReflectionHelpers.getField;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.NativeSettingsScreen;
import ai.alphacompute.ipc.SuiteScreenObservation;
import android.app.DirectAction;
import android.content.ComponentName;
import android.os.Bundle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class NativeAppScreensTest {
    private static final Map<String, String> ACTIVITIES = Map.ofEntries(
        Map.entry("assistant", "AssistantActivity"),
        Map.entry("browser", "BrowserActivity"),
        Map.entry("messages", "MessagesActivity"),
        Map.entry("notes", "NotesActivity"),
        Map.entry("phone", "PhoneActivity"),
        Map.entry("clock", "ClockActivity"),
        Map.entry("calendar", "CalendarActivity"),
        Map.entry("reminders", "RemindersActivity"),
        Map.entry("maps", "MapsActivity"),
        Map.entry("camera", "CameraActivity"),
        Map.entry("photos", "PhotosActivity"),
        Map.entry("files", "FilesActivity"),
        Map.entry("contacts", "ContactsActivity"),
        Map.entry("inbox", "InboxActivity"),
        Map.entry("signal", "SignalActivity"),
        Map.entry("slack", "SlackActivity"),
        Map.entry("telegram", "TelegramActivity"),
        Map.entry("wallet", "WalletActivity"),
        Map.entry("workflows", "WorkflowsActivity"));

    private static ComponentName component(String view) {
        return new ComponentName("ai.alphacompute.native." + view, "ai.alphacompute.nativeapp." + view + "." + ACTIVITIES.get(view));
    }

    private static Control button(String label) { return new Control("button", label); }
    private static Control field(String label) { return new Control("field", label); }
    private static Control selected(String label) { return new Control("selected", label); }

    private static DirectAction action(String view, String layer, Control control) {
        var extras = new Bundle();
        extras.putString("protocol", "ai.alphacompute.screen.v1");
        extras.putString("view", view);
        extras.putString("layer", layer);
        extras.putLong("revision", 42);
        extras.putString("role", control.role());
        extras.putString("label", control.label());
        return new DirectAction.Builder(layer + ":" + control.label()).setExtras(extras).build();
    }

    private record Control(String role, String label) {}

    private static final String SELECTION_VISIT = "cf2c0a6c-6394-4fe9-9515-180d9288d68b";

    private static DirectAction selectedAction(String view, String layer, Control control) {
        var direct = action(view, layer, control);
        direct.getExtras().putString("selectionVisit", SELECTION_VISIT);
        return direct;
    }

    private static AlphaNativeScreen.Offer parse(String view, String layer, Control... controls) {
        var actions = new ArrayList<DirectAction>();
        for (var control : controls) actions.add(action(view, layer, control));
        return AlphaNativeScreen.Offer.parse(component(view), actions, 1);
    }

    private static JSONObject screen(AlphaNativeScreen.Offer offer) throws Exception {
        assertNotNull(offer);
        JSONObject metadata = callStaticMethod(AlphaNativeScreen.class, "metadata", from(AlphaNativeScreen.Offer.class, offer));
        return metadata.getJSONObject("screen");
    }

    private static Map<String, Set<?>> layers(ComponentName activity) {
        Object app = callStaticMethod(AlphaNativeScreen.class, "appAt", from(ComponentName.class, activity));
        assertNotNull(activity.toString(), app);
        return getField(app, "layers");
    }

    private static List<DirectAction> withCompanions(String view, String layer, Control control) {
        var actions = new ArrayList<DirectAction>();
        actions.add(action(view, layer, control));
        if ("wallet-sections".equals(layer)) {
            if ("Receive".equals(control.label())) actions.add(action(view, layer, button("Passes & Cards")));
            if ("Add pass".equals(control.label())) actions.add(action(view, layer, button("Crypto")));
        } else if ("files-selection".equals(layer) && !"Cancel selection".equals(control.label())) {
            actions.add(action(view, layer, button("Cancel selection")));
        } else if ("telegram".equals(view) && "Clear search".equals(control.label())) {
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            String fieldName = "telegram-conversation".equals(layer) ? "Search messages in chat" : "Search Telegram";
            actions.add(action(view, layer, field(fieldName)));
        } else if ("messages-thread".equals(layer) && button("Load earlier messages").equals(control)) {
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            actions.add(action(view, layer, button("Back")));
        } else if ("reminders-filters".equals(layer) && Set.of("Sort ascending", "Sort descending").contains(control.label())) {
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            actions.add(action(view, layer, selected("Due date")));
        } else if ("maps".equals(view) && button("Recenter").equals(control)) {
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            actions.add(action(view, layer, field("Search")));
            actions.add(action(view, layer, button("Map credits")));
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            actions.add(action(view, layer, button("maps-main".equals(layer) ? "Search Maps" : "Show half the search")));
        } else if (("maps-main".equals(layer) && Set.of("Search Maps", "Map credits").contains(control.label()))
                || ("maps-search".equals(layer) && !field("Search").equals(control))) {
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            actions.add(action(view, layer, field("Search")));
            if (Set.of("Coffee", "Food", "Gas", "Pharmacy", "Groceries", "Gym").contains(control.label())) {
                assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
                actions.add(action(view, layer, button("Raise the search")));
            }
        } else if ("maps-place-name".equals(layer)) {
            assertNull(AlphaNativeScreen.Offer.parse(component(view), actions, 1));
            actions.add(action(view, layer, field("Place name").equals(control) ? button("Cancel") : field("Place name")));
        } else if ("photos".equals(view) && field("Video position").equals(control)) {
            var photos = component(view);
            assertNull(AlphaNativeScreen.Offer.parse(photos, actions, 1));
            var pause = action(view, layer, button("Pause"));
            assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(actions.get(0), pause), 1));
            actions.add(action(view, layer, button("Play")));
            assertNull(AlphaNativeScreen.Offer.parse(photos, List.of(actions.get(0), actions.get(1), pause), 1));
        } else if ("browser-find".equals(layer) || ("assistant-search".equals(layer)
            && Set.of("Previous match", "Next match").contains(control.label()))) {
            boolean browser = "browser-find".equals(layer);
            var query = field(browser ? "Find in page" : "Search messages");
            var close = button(browser ? "Close find in page" : "Close search");
            if (!query.equals(control)) actions.add(action(view, layer, query));
            if (!close.equals(control)) actions.add(action(view, layer, close));
            if ("Previous match".equals(control.label())) actions.add(action(view, layer, button("Next match")));
            if ("Next match".equals(control.label())) actions.add(action(view, layer, button("Previous match")));
        } else if ("browser-library".equals(layer) && "Retry".equals(control.label())) {
            for (String label : List.of("Bookmarks", "History", "Back to page")) actions.add(action(view, layer, button(label)));
        }
        return actions;
    }

    // spec/app/files/index.md, "The owner sees a listed item's details: what it is, how big it is, when it last changed and where it is; they close when the owner closes them or moves, or when the item is no longer listed"
    @Test public void fileSelectionOffersOnlyItsOwnNavigationAndNeverRevealsRows() throws Exception {
        assertNotNull(parse("files", "files-home", button("All files")));
        assertNull(parse("files", "files-home", button("Internal storage")));
        assertNotNull(parse("files", "files-tools", button("Select")));
        assertNull(parse("files", "files-home", button("Select")));
        assertNull(parse("files", "files-library", button("Select")));
        assertNull(parse("files", "files-tools", button("Select all")));
        assertNull(parse("files", "files-selection", button("Select all")));
        var cancel = button("Cancel selection");
        assertNotNull(parse("files", "files-selection", cancel));
        var choosing = parse("files", "files-selection", cancel, button("Select all"));
        assertNotNull(choosing);
        assertTrue(choosing.summary().contains("File selection"));
        var details = button("Details");
        assertNull(parse("files", "files-selection", details));
        assertNotNull(parse("files", "files-selection", cancel, details));
        assertNotNull(parse("files", "files-selection", cancel, button("Select all"), details));
        var item = button("Toggle item in position 2");
        var rows = parse("files", "files-selection", cancel, details, item);
        assertNotNull(rows);
        assertTrue(rows.summary().contains(item.label()));
        assertFalse(screen(rows).getJSONArray("controls").getJSONObject(2).has("value"));
        assertNull(parse("files", "files-selection", item));
        assertNull(parse("files", "files-selection", cancel, item, item));
        assertNull(parse("files", "files-selection", cancel, field(item.label())));
        assertNull(parse("files", "files-library", item));
        assertNull(parse("files", "files-info", button("Close"), item));
        for (String suffix : List.of("0", "01", "-1", "1000000000", "2 selected", "3 report.pdf")) {
            assertNull(parse("files", "files-selection", cancel, button("Toggle item in position " + suffix)));
        }
        assertNull(parse("files", "files-library", details));
        var info = parse("files", "files-info", button("Close"), button("Rename"));
        assertNotNull(info);
        assertTrue(info.summary().contains("File details"));
        var controls = screen(info).getJSONArray("controls");
        assertEquals(2, controls.length());
        for (int index = 0; index < controls.length(); index++) {
            var control = controls.getJSONObject(index);
            assertFalse(control.has("value"));
            if ("Rename".equals(control.getString("label"))) assertEquals("destructive", control.getString("consequence"));
        }
        var preview = screen(parse("files", "files-info", button("Close"), button("Preview"), button("Rename")));
        assertFalse(preview.getJSONArray("controls").getJSONObject(1).has("consequence"));
        assertNull(parse("files", "files-info", field("Preview")));
        for (String action : List.of("Share", "Delete", "Rename", "Preview", "Open folder in position 1", "Select report.pdf")) {
            assertNull(parse("files", "files-selection", cancel, button(action)));
        }
    }

    @Test public void exactOwnersActivityNamesAndControlRolesAreRequired() {
        assertFalse(AlphaNativeScreen.isOwnedScreenPackage(null));
        assertFalse(AlphaNativeScreen.isOwnedScreenPackage("ai.alphacompute.native.unknown"));
        assertNull(AlphaNativeScreen.Offer.parse(null, List.of(), 1));
        for (String view : ACTIVITIES.keySet()) {
            var app = component(view);
            assertTrue(view, AlphaNativeScreen.isOwnedScreenPackage(app.getPackageName()));
            var wrongPackage = new ComponentName(app.getPackageName() + ".other", app.getClassName());
            var wrongClass = new ComponentName(app.getPackageName(), app.getClassName() + "Other");
            assertFalse(AlphaNativeScreen.isOwnedScreenPackage(wrongPackage.getPackageName()));
            var layers = layers(app);
            assertFalse(view, layers.isEmpty());
            layers.forEach((layer, controls) -> {
                assertTrue(layer, layer.startsWith(view + "-"));
                assertFalse(layer, controls.isEmpty());
                for (Object registered : controls) {
                    String role = getField(registered, "role");
                    Control control = new Control("tab".equals(role) ? "button" : role, getField(registered, "label"));
                    String message = layer + " " + control.label();
                    var actions = withCompanions(view, layer, control);
                    var offer = AlphaNativeScreen.Offer.parse(app, actions, 1);
                    assertNotNull(message, offer);
                    assertEquals(view, offer.view());
                    assertEquals(layer, offer.layer());
                    assertEquals(42L, offer.revision());
                    assertTrue(message, offer.summary().contains(control.label()));
                    assertNull(message, AlphaNativeScreen.Offer.parse(wrongPackage, actions, 1));
                    assertNull(message, AlphaNativeScreen.Offer.parse(wrongClass, actions, 1));
                    var extras = actions.get(0).getExtras();
                    extras.putString("role", "field".equals(control.role()) ? "button" : "field");
                    assertNull(message, AlphaNativeScreen.Offer.parse(app, actions, 1));
                    extras.putString("role", control.role());
                    extras.putString("label", control.label() + " ");
                    assertNull(message, AlphaNativeScreen.Offer.parse(app, actions, 1));
                    extras.putString("label", control.label());
                    extras.putString("layer", layer + "-other");
                    assertNull(message, AlphaNativeScreen.Offer.parse(app, actions, 1));
                    extras.putString("layer", layer);
                    extras.putString("view", view + "-other");
                    assertNull(message, AlphaNativeScreen.Offer.parse(app, actions, 1));
                    extras.putString("view", view);
                    extras.putString("value", "private draft");
                    assertNull(message, AlphaNativeScreen.Offer.parse(app, actions, 1));
                }
            });
        }
        var secure = new ComponentName(component("camera").getPackageName(), "ai.alphacompute.nativeapp.camera.SecureCameraActivity");
        assertNull(AlphaNativeScreen.Offer.parse(secure, List.of(action("camera", "camera-photo", button("1x"))), 1));
    }

    // spec/app/camera/index.md, "Focus is written to the lens one tap at a time, and only for the newest tap"
    // spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
    @Test public void cameraFocusAndUnverifiedLocationControlsStayUnavailable() {
        for (String layer : List.of("camera-photo", "camera-video")) {
            assertNotNull(parse("camera", layer, button("Switch to front camera")));
            assertNotNull(parse("camera", layer, button("Switch to back camera")));
            assertNull(parse("camera", layer, button("Switch to front camera"), button("Switch to back camera")));
            assertNull(parse("camera", layer, button("Switch camera")));
            assertNull(parse("camera", layer, button("Switch to front camera"), button("Focus at center")));
        }
        assertNotNull(parse("maps", "maps-main", field("Search")));
        assertNotNull(parse("maps", "maps-search", field("Search"), button("Show half the search")));
        for (String label : List.of("Recenter", "Center on my location")) {
            assertNull(parse("maps", "maps-main", field("Search"), button(label)));
            assertNull(parse("maps", "maps-search", field("Search"), button("Show half the search"), button(label)));
        }
    }

    // spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
    @Test public void recenterRequiresReviewOnTheDrawnMapOrEmptyPeekOnly() throws Exception {
        var search = field("Search");
        var credits = button("Map credits");
        var press = button("Recenter");
        var open = button("Search Maps");
        var peek = button("Show half the search");
        for (String layer : List.of("maps-main", "maps-search")) {
            var other = "maps-main".equals(layer) ? open : peek;
            var offer = parse("maps", layer, search, credits, other, press);
            assertNotNull(offer);
            var request = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
                .put("role", "button").put("label", "Recenter");
            var operation = AlphaNativeScreen.Operation.parse(request);
            assertNotNull(operation);
            assertNotNull(offer.measured(operation));
            assertTrue(operation.draftReviewDetail("maps", layer).contains("Map providers"));
            var controls = screen(offer).getJSONArray("controls");
            int found = 0;
            for (int i = 0; i < controls.length(); i++) {
                var control = controls.getJSONObject(i);
                if (!"Recenter".equals(control.optString("label"))) continue;
                found++;
                assertEquals("outward", control.getString("consequence"));
                assertFalse(control.has("value"));
            }
            assertEquals(1, found);
            assertNull(parse("maps", layer, credits, other, press));
            assertNull(parse("maps", layer, search, other, press));
            assertNull(parse("maps", layer, search, credits, press));
            assertNull(parse("maps", layer, search, credits, other, button("Clear search"), press));
            assertNull(parse("maps", layer, search, credits, other, button("Center on my location")));
        }
        assertNull(parse("maps", "maps-search", search, credits, button("Raise the search"), press));
        assertNull(parse("maps", "maps-search", search, credits, peek, button("Coffee"), press));
        assertNull(parse("maps", "maps-results", search, press));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void onlyFiniteNativeEnumsAndApplicableLayersAreAccepted() throws Exception {
        var settings = new ComponentName("ai.alphacompute.os.settings", "ai.alphacompute.os.settings.AlphaSettingsHubActivity");
        var read = AlphaIpcContract.screenRead("Which buttons can I tap?");
        assertEquals(AlphaIpcContract.ScreenRead.AVAILABLE_BUTTONS, read);
        var notifications = NativeSettingsScreen.Panel.NOTIFICATIONS.layer;
        var back = action("settings", notifications, button("Back"));
        back.getExtras().putStringArray(NativeSettingsScreen.CHOICES,
            new String[] { "+Notification summaries", "-Smart bundles", "-Eliza Cloud fallback" });
        var panel = AlphaNativeScreen.Offer.parse(settings, List.of(back, action("settings", notifications, button("Smart bundles"))), 1);
        var switches = screen(panel).getJSONArray("controls");
        assertTrue(switches.getJSONObject(1).getBoolean("disabled"));
        assertEquals("on", switches.getJSONObject(1).getString("value"));
        assertFalse(switches.getJSONObject(2).optBoolean("disabled"));
        assertTrue(switches.getJSONObject(3).getBoolean("disabled"));
        assertTrue(panel.summary(read, "Settings").contains("Button “Smart bundles”"));
        assertFalse(panel.summary(read, "Settings").contains("Notification summaries"));
        var themes = NativeSettingsScreen.Panel.THEMES.layer;
        var close = action("settings", themes, button("Back"));
        close.getExtras().putStringArray(NativeSettingsScreen.CHOICES,
            new String[] { "+Ink Dark", "-Tokyo Night", "-Focused Home & Back" });
        for (boolean local : List.of(true, false)) {
            var actions = local ? List.of(close, action("settings", themes, button("Tokyo Night"))) : List.of(close);
            var theme = AlphaNativeScreen.Offer.parse(settings, actions, 1);
            var options = screen(theme).getJSONArray("controls");
            assertEquals("selected", options.getJSONObject(1).getString("value"));
            assertEquals(!local, options.getJSONObject(2).optBoolean("disabled"));
            assertTrue(options.getJSONObject(3).getBoolean("disabled"));
            assertEquals(local, theme.summary(read, "Settings").contains("Tokyo Night"));
        }
        var available = AlphaIpcContract.screenRead("What buttons are available?");
        var zoom = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616").put("role", "button");
        for (String layer : List.of("camera-photo", "camera-video")) {
            var camera = parse("camera", layer, selected("1x"), button("2x"));
            var visibleZoom = screen(camera).getJSONArray("controls");
            assertEquals("selected", visibleZoom.getJSONObject(0).getString("value"));
            assertEquals("option", visibleZoom.getJSONObject(1).getString("role"));
            assertTrue(camera.summary(available, "Camera").contains("Button “2x”"));
            assertEquals(camera.summary(available, "Camera"),
                camera.summary(AlphaIpcContract.screenRead("What buttons are visible?"), "Camera"));
            assertFalse(camera.summary(available, "Camera").contains("1x"));
            assertNull(camera.measured(AlphaNativeScreen.Operation.parse(zoom.put("label", "1x"))));
            assertNotNull(camera.measured(AlphaNativeScreen.Operation.parse(zoom.put("label", "2x"))));
            assertNull(parse("camera", layer, selected("1x"), selected("2x")));
            assertNull(parse("camera", layer, field("1x")));
        }
        for (String label : List.of("0.5x", "1x", "2x")) {
            assertNotNull(parse("camera", "camera-photo", button(label)));
        }
        assertNotNull(parse("camera", "camera-photo", selected("Flash auto"), button("Flash off"), button("Flash on")));
        var preview = parse("camera", "camera-photo", selected("1x"), button("2x"),
            selected("Flash auto"), button("Flash off"), button("Flash on"));
        assertTrue(preview.summary().contains("1x (selected)"));
        assertTrue(preview.summary().contains("Flash auto (selected)"));
        var tints = parse("notes", "notes-editor", selected("Default tint"), button("Sage tint"));
        var choices = screen(tints).getJSONArray("controls");
        assertEquals("selected", choices.getJSONObject(0).getString("value"));
        assertFalse(choices.getJSONObject(0).has("consequence"));
        assertEquals("outward", choices.getJSONObject(1).getString("consequence"));
        assertNull(parse("notes", "notes-list", selected("Default tint")));
        assertNull(parse("notes", "notes-editor", selected("Default tint"), selected("Sage tint")));
        assertNull(parse("notes", "notes-editor", selected("Private tint")));
        for (String layer : List.of("contacts-list", "contacts-favorites")) {
            String active = "contacts-list".equals(layer) ? "All" : "Favorites";
            String other = "All".equals(active) ? "Favorites" : "All";
            var directory = parse("contacts", layer, selected(active), button(other));
            assertEquals("selected", screen(directory).getJSONArray("controls").getJSONObject(0).getString("value"));
            assertTrue(directory.summary(available, "Contacts").contains("Button “" + other + "”"));
            assertNull(parse("contacts", layer, selected(other), button(active)));
            assertNull(parse("contacts", layer, selected(active)));
            assertNull(parse("contacts", layer, button(active), button(other)));
        }
        assertNull(parse("camera", "camera-photo", button("Flash auto"), button("Flash off"), button("Flash on")));
        assertNull(parse("camera", "camera-photo", selected("Flash auto"), selected("Flash on"), button("Flash off")));
        assertNull(parse("camera", "camera-photo", selected("Flash auto"), button("Flash on")));
        for (String label : List.of("3x", "Timer: 30s", "Flash: Auto", "Flash: On", "Flash: Off", "Flash: Private data", "Open in Signal", "Call", "Copy text")) {
            assertNull(parse("camera", "camera-photo", button(label)));
        }
        assertNotNull(parse("camera", "camera-video", selected("Light off"), button("Light on")));
        assertNull(parse("camera", "camera-video", button("Light on")));
        assertNull(parse("camera", "camera-photo", selected("Light off"), button("Light on")));
        assertNotNull(parse("calendar", "calendar-month", button("Schedule")));
        assertNull(parse("calendar", "calendar-agenda", button("Schedule")));
        assertNotNull(parse("reminders", "reminders-overview", button("Scheduled")));
        assertNotNull(parse("reminders", "reminders-overview", button("Reminders")));
        assertNull(parse("reminders", "reminders-list", button("Reminders")));
        assertNull(parse("reminders", "reminders-overview", field("Reminders")));
        assertNull(parse("reminders", "reminders-overview", button("Private errands")));
        String list = "reminders-new-list";
        var draft = parse("reminders", list, selected("Blue"), button("Green"), selected("List"), button("Personal"), field("List name"));
        assertTrue(draft.summary().contains("Blue (selected)"));
        assertTrue(draft.summary().contains("List (selected)"));
        var press = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616").put("role", "button");
        for (String current : List.of("Blue", "List")) {
            assertNull(draft.measured(AlphaNativeScreen.Operation.parse(press.put("label", current))));
        }
        for (String option : List.of("Green", "Personal")) {
            assertNotNull(draft.measured(AlphaNativeScreen.Operation.parse(press.put("label", option))));
            assertTrue(draft.summary(available, "Reminders").contains(option));
            assertNull(parse("reminders", "reminders-list", button(option)));
            assertNull(parse("reminders", list, selected("Blue"), selected("List"), selected(option)));
        }
        assertNull(parse("reminders", list, button("Create list")));
        assertNull(parse("reminders", list, selected("Private list")));
        var direction = button("Sort descending");
        assertNotNull(parse("reminders", "reminders-filters", selected("Title"), direction));
        assertNull(parse("reminders", "reminders-filters", selected("High priority"), direction));
        assertNull(parse("reminders", "reminders-filters", selected("Title"), direction, button("Sort ascending")));
        assertNull(parse("reminders", list, direction));
        assertNotNull(parse("maps", "maps-place-detail", button("Dismiss"), button("Rename")));
        assertNull(parse("maps", "maps-place-name", button("Dismiss"), field("Place name"), button("Cancel")));
        assertNotNull(parse("maps", "maps-main", field("Search"), button("Search Maps")));
        for (String removed : List.of("Zoom in", "Zoom out", "Light map", "Dark map")) {
            assertNull(parse("maps", "maps-main", field("Search"), button(removed)));
        }
        assertNotNull(parse("photos", "photos-album", button("Back to albums")));
        assertNull(parse("photos", "photos-albums", button("Back to albums")));
        assertNotNull(parse("files", "files-library", button("Parent folder")));
        assertNull(parse("files", "files-home", button("Parent folder")));
        assertNotNull(parse("files", "files-tools", button("Browse storage")));
        assertNull(parse("files", "files-tools", field("Browse storage")));
        assertNull(parse("files", "files-library", button("Browse storage")));
        assertNotNull(parse("clock", "clock-stopwatch", button("Pause")));
        assertNull(parse("clock", "clock-alarms", button("Pause")));
        var tab = AlphaIpcContract.screenRead("What tab is currently active here?");
        for (String app : List.of("Signal", "Slack", "Telegram")) {
            String view = app.toLowerCase(java.util.Locale.ROOT);
            String layer = view + ("slack".equals(view) ? "-channels" : "-chats");
            String filter = switch (view) {
                case "slack" -> "Direct";
                case "signal" -> "Groups";
                default -> "Archived";
            };
            var chats = parse(view, layer, selected(filter), button("Unread"));
            var current = screen(chats);
            assertEquals(filter, current.getString("tab"));
            var controls = current.getJSONArray("controls");
            assertEquals("tab", controls.getJSONObject(0).getString("role"));
            assertEquals("selected", controls.getJSONObject(0).getString("value"));
            assertEquals("tab", controls.getJSONObject(1).getString("role"));
            assertFalse(controls.getJSONObject(1).has("value"));
            assertEquals(app + " has the “" + filter + "” tab selected.", chats.summary(tab, app));
            var request = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616").put("role", "button");
            assertNull(chats.measured(AlphaNativeScreen.Operation.parse(request.put("label", filter))));
            assertNotNull(chats.measured(AlphaNativeScreen.Operation.parse(request.put("label", "Unread"))));
            var clipped = parse(view, layer, button("Unread"));
            assertFalse(screen(clipped).has("tab"));
            assertEquals(AlphaNativeScreen.TAB_UNAVAILABLE, clipped.summary(tab, app));
            assertNull(parse(view, layer, selected(filter), selected("Unread")));
            assertNull(parse(view, layer, selected("Unread (2)")));
            assertNull(parse(view, layer, new Control("tab", filter)));
            assertNull(parse(view, view + "-conversation", selected(filter)));
        }
        var world = parse("clock", "clock-world", button("World"), button("Alarms"));
        assertEquals("World Clock is open in Clock.", world.summary(tab, "Clock"));
        assertFalse(screen(world).has("tab"));
        // spec/app/clock/world.md, "Moving a city places it immediately before or after another pinned city without changing the set of cities"
        var firstCity = button("City options in position 1");
        var lastCity = button("City options in position 24");
        var pinned = new ArrayList<Control>();
        pinned.add(button("World"));
        for (int i = 1; i <= 24; i++) pinned.add(button("City options in position " + i));
        var cities = parse("clock", "clock-world", pinned.toArray(Control[]::new));
        assertNotNull(cities);
        var openCity = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
            .put("role", "button").put("label", lastCity.label());
        assertNotNull(cities.measured(AlphaNativeScreen.Operation.parse(openCity)));
        assertNull(parse("clock", "clock-world", firstCity, firstCity));
        assertNull(parse("clock", "clock-world", field(firstCity.label())));
        assertNull(parse("clock", "clock-add-city", field("Search cities"), firstCity));
        for (var position : List.of("0", "02", "25", "1 Tokyo")) {
            assertNull(parse("clock", "clock-world", button("City options in position " + position)));
        }
        var menu = new Control("heading", "City options");
        var cityMenu = parse("clock", "clock-city-options", menu);
        assertEquals("City options", cityMenu.summary());
        var openMenu = AlphaIpcContract.screenRead("What menu is in front right now?");
        assertEquals("City options is open.", cityMenu.summary(openMenu, "Clock"));
        assertEquals(AlphaNativeScreen.MENU_UNAVAILABLE, cities.summary(openMenu, "Clock"));
        record SuitePanel(String layer, Control item, String title, boolean menu) {}
        for (var shown : List.of(
            new SuitePanel("calendar-event-actions", button("Edit event"), "Event actions", true),
            new SuitePanel("inbox-folders", new Control("option", "Starred"), "Mail folders", true),
            new SuitePanel("messages-attachments", button("Close message attachments"), "Add to message", false),
            new SuitePanel("reminders-task-list", button("Back"), "List", false),
            new SuitePanel("workflows-actions", button("Change"), "Workflow actions", true))) {
            String view = shown.layer().substring(0, shown.layer().indexOf('-'));
            var activity = new ComponentName("ai.alphacompute." + view, AlphaSuitePolicy.SUITE_ACTIVITY);
            var extras = new Bundle();
            extras.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":5,
                 "controls":[{"role":"%s","label":"%s","id":"2adf3847-d962-41ef-8270-8a5fe31d2d5c"}]}
                """.formatted(view, shown.layer(), shown.item().role(), shown.item().label()));
            var carrier = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
            var opened = AlphaNativeScreen.Offer.parse(activity, List.of(carrier), 5);
            assertEquals(shown.title(), screen(opened).getString("text"));
            assertEquals(shown.menu() ? shown.title() + " is open." : AlphaNativeScreen.MENU_UNAVAILABLE, opened.summary(openMenu, view));
        }
        for (String layer : List.of("workflows-automation-actions", "workflows-automation-edit", "workflows-automation-detail")) {
            var activity = new ComponentName("ai.alphacompute.workflows", AlphaSuitePolicy.SUITE_ACTIVITY);
            var extras = new Bundle();
            extras.putString(SuiteScreenObservation.OFFER, """
                {"protocol":"ai.alphacompute.screen.v1","view":"workflows","layer":"%s","revision":6,"controls":[]}
                """.formatted(layer));
            var carrier = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
            var opened = AlphaNativeScreen.Offer.parse(activity, List.of(carrier), 6);
            assertEquals(layer.endsWith("-actions") ? "More automation actions is open." : AlphaNativeScreen.MENU_UNAVAILABLE,
                opened.summary(openMenu, "Workflows"));
        }
        var attachments = parse("messages", "messages-attachments", button("Close attachments"));
        assertEquals("Attachments", screen(attachments).getString("text"));
        assertEquals(AlphaNativeScreen.MENU_UNAVAILABLE, attachments.summary(openMenu, "Messages"));
        var picker = parse("reminders", "reminders-editor-list", button("Back"), button("Select list in position 2"));
        assertEquals("List", screen(picker).getString("text"));
        assertEquals(AlphaNativeScreen.MENU_UNAVAILABLE, picker.summary(openMenu, "Reminders"));
        assertNull(cityMenu.measured(AlphaNativeScreen.Operation.parse(openCity)));
        assertNull(parse("clock", "clock-city-options", new Control("heading", "Tokyo options")));
        assertNull(parse("clock", "clock-city-options", menu, firstCity));
        assertNull(parse("clock", "clock-city-options", button("Remove")));
        // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
        var alarmOptions = button("Alarm options");
        var secondOptions = button("Alarm options in row 2");
        var secondAlarm = button("Edit alarm in row 2");
        var singleAlarm = parse("clock", "clock-alarms", button("Edit alarm"), alarmOptions);
        var alarms = parse("clock", "clock-alarms", secondOptions, secondAlarm, button("Edit alarm in row 3"));
        var pressAlarm = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616").put("role", "button");
        assertNotNull(singleAlarm.measured(AlphaNativeScreen.Operation.parse(pressAlarm.put("label", alarmOptions.label()))));
        assertNull(alarms.measured(AlphaNativeScreen.Operation.parse(pressAlarm)));
        var openOptions = AlphaNativeScreen.Operation.parse(pressAlarm.put("label", secondOptions.label()));
        assertNotNull(alarms.measured(openOptions));
        assertNull(parse("clock", "clock-alarms", alarmOptions));
        assertNull(parse("clock", "clock-alarms", secondAlarm, alarmOptions));
        assertNull(parse("clock", "clock-alarms", secondAlarm, field(secondOptions.label())));
        assertNull(parse("clock", "clock-alarms", secondAlarm, button("Alarm options in row 3")));
        assertNull(parse("clock", "clock-alarms", secondAlarm, button("Alarm options in row 2 at 09:15")));
        var alarmMenu = parse("clock", "clock-alarm-options", button("Edit"));
        assertEquals("Alarm options is open.", alarmMenu.summary(openMenu, "Clock"));
        assertNull(alarmMenu.measured(openOptions));
        var edit = AlphaNativeScreen.Operation.parse(pressAlarm.put("label", "Edit"));
        assertNull(alarms.measured(edit));
        assertNotNull(alarmMenu.measured(edit));
        assertFalse(screen(alarmMenu).getJSONArray("controls").getJSONObject(0).has("consequence"));
        for (String other : List.of("Save", "Delete", "Dismiss", "Enable alarm", "Edit alarm in row 2")) {
            assertNull(parse("clock", "clock-alarm-options", button("Edit"), button(other)));
        }
        var privateEdit = action("clock", "clock-alarm-options", button("Edit"));
        privateEdit.getExtras().putString("alarmId", "private");
        assertNull(AlphaNativeScreen.Offer.parse(component("clock"), List.of(privateEdit), 1));
        var fullAlarms = new ArrayList<Control>();
        for (int row = 1; row <= 40; row++) {
            fullAlarms.add(button("Edit alarm in row " + row));
            fullAlarms.add(button("Alarm options in row " + row));
        }
        var denseAlarms = parse("clock", "clock-alarms", fullAlarms.toArray(Control[]::new));
        assertNotNull(denseAlarms);
        assertNotNull(denseAlarms.measured(AlphaNativeScreen.Operation.parse(pressAlarm.put("label", "Alarm options in row 40"))));
        assertNull(parse("clock", "clock-alarms", button("Edit alarm in row 65"), button("Alarm options in row 65")));
        fullAlarms.add(button("New alarm"));
        assertNull(parse("clock", "clock-alarms", fullAlarms.toArray(Control[]::new)));
        assertEquals("Photo library is open in Photos.", parse("photos", "photos-all", button("Albums")).summary(tab, "Photos"));
        assertEquals("I can’t tell which tab is selected here.",
            parse("photos", "photos-album", button("Back to albums")).summary(tab, "Photos"));
        var durations = AlphaIpcContract.screenRead("Which preset durations can I choose here?");
        for (String label : List.of("1m", "3m", "5m", "10m", "15m", "30m")) {
            var preset = new Control("option", label);
            var offer = parse("clock", "clock-timer", preset, button("New timer"));
            var option = screen(offer).getJSONArray("controls").getJSONObject(0);
            assertEquals("Available timer presets include " + label + ".", offer.summary(durations, "Clock"));
            assertFalse(offer.summary(available, "Clock").contains("Button “" + label + "”"));
            assertEquals("option", option.getString("role"));
            assertEquals(label, option.getString("label"));
            assertEquals(2, option.length());
            var request = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
                .put("role", "button").put("label", label);
            assertNull(offer.measured(AlphaNativeScreen.Operation.parse(request)));
            assertNotNull(offer.measured(AlphaNativeScreen.Operation.parse(request.put("label", "New timer"))));
            assertNull(parse("clock", "clock-timer", button(label)));
            assertNull(parse("clock", "clock-timer", selected(label)));
            assertNull(parse("clock", "clock-timer", preset, preset));
            assertNull(parse("clock", "clock-new-timer", preset));
        }
        assertNull(parse("clock", "clock-timer", new Control("option", "8m")));
        var full = new ArrayList<Control>();
        for (String label : List.of("Alarms", "Timers", "Stopwatch", "World", "New timer")) full.add(button(label));
        for (int row = 1; row <= 16; row++) full.add(button("Pause timer in row " + row));
        for (String label : List.of("1m", "3m", "5m", "10m", "15m", "30m")) full.add(new Control("option-disabled", label));
        var atLimit = parse("clock", "clock-timer", full.toArray(Control[]::new));
        var fullScreen = screen(atLimit);
        assertEquals("I don’t see any available preset durations here.", atLimit.summary(durations, "Clock"));
        var snooze = parse("clock", "clock-snooze", button("Close snooze duration"), selected("10m"), button("15m"));
        assertEquals(atLimit.summary(durations, "Clock"), snooze.summary(durations, "Clock"));
        assertFalse(fullScreen.getBoolean("truncated"));
        var visible = fullScreen.getJSONArray("controls");
        assertEquals(27, visible.length());
        for (int index = 21; index < visible.length(); index++) {
            var choice = visible.getJSONObject(index);
            assertEquals("option", choice.getString("role"));
            assertEquals(full.get(index).label(), choice.getString("label"));
            assertTrue(choice.getBoolean("disabled"));
            assertEquals(3, choice.length());
        }
        full.set(26, new Control("option", "30m"));
        assertNull(parse("clock", "clock-timer", full.toArray(Control[]::new)));
        full.set(26, button("Resume"));
        assertNull(parse("clock", "clock-timer", full.toArray(Control[]::new)));
        for (String pattern : List.of("contacts-list:Open contact", "maps-results:Open result", "photos-albums:Open album",
            "photos-all:Open item", "messages-list:Open conversation")) {
            String layer = pattern.substring(0, pattern.indexOf(':'));
            String view = layer.substring(0, layer.indexOf('-'));
            String prefix = pattern.substring(pattern.indexOf(':') + 1) + " in position ";
            for (String number : List.of("1", "60", "61", "999999999")) {
                assertNotNull(layer, parse(view, layer, button(prefix + number)));
                assertNull(layer, parse(view, layer, field(prefix + number)));
            }
            for (String number : List.of("0", "01", "1000000000", "1 extra", "999999999999999")) {
                assertNull(layer, parse(view, layer, button(prefix + number)));
            }
        }
    }

    private static String checkReview(String layer, Control control) throws Exception {
        String view = layer.substring(0, layer.indexOf('-'));
        var offer = parse(view, layer, control);
        assertNotNull(layer + " " + control.label(), offer);
        JSONObject target = screen(offer).getJSONArray("controls").getJSONObject(0);
        assertTrue(layer + " " + control.label(), Set.of("destructive", "outward").contains(target.getString("consequence")));
        assertFalse(target.has("value"));
        var request = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
            .put("role", control.role()).put("label", control.label());
        boolean fill = control.role().equals("field");
        if (fill) request.put("value", "Test value");
        var operation = AlphaNativeScreen.Operation.parse(request);
        assertNotNull(operation);
        assertNotNull(offer.measured(operation));
        assertTrue(operation.draftReviewTitle().contains(control.label()));
        String detail = operation.draftReviewDetail(view, layer);
        if (fill) assertTrue(detail, detail.contains("Test value"));
        assertTrue(detail, detail.toLowerCase(java.util.Locale.ROOT).contains(view));
        return detail;
    }

    @Test public void ownerReviewNamesTheSignedAppAndFieldWithoutReadingItsPreviousContents() throws Exception {
        for (String layer : List.of("clock-new-alarm", "clock-edit-alarm")) checkReview(layer, field("Alarm label"));
        checkReview("clock-new-timer", field("Timer label"));
        for (String layer : List.of("calendar-new-event", "calendar-edit-event")) {
            for (String name : List.of("Title", "Location", "Notes")) checkReview(layer, field(name));
        }
        for (String layer : List.of("contacts-new", "contacts-edit")) {
            for (String name : List.of("Name", "Phone", "Second phone (optional)", "Email", "Company", "Job title", "Address", "Notes")) {
                checkReview(layer, field(name));
            }
        }
        for (String layer : List.of("reminders-editor", "reminders-edit-editor")) {
            for (String name : List.of("Title", "Notes")) checkReview(layer, field(name));
        }
        for (String label : List.of("Pin note", "Unpin note")) {
            assertTrue(checkReview("notes-editor-options", button(label)).contains("saves the change"));
            assertNull(parse("notes", "notes-editor", button(label)));
            assertNull(parse("notes", "notes-editor-options", field(label)));
        }
        assertNull(parse("notes", "notes-editor-options", button("Pin note"), button("Unpin note")));
        checkReview("reminders-list", field("New reminder..."));
        var today = new Control("toggle-off", "Today");
        var tomorrow = new Control("toggle-on", "Tomorrow");
        var quick = parse("reminders", "reminders-list", today, tomorrow);
        var days = screen(quick).getJSONArray("controls");
        for (int i = 0; i < days.length(); i++) {
            var day = days.getJSONObject(i);
            assertEquals("toggle", day.getString("role"));
            assertEquals(i == 0 ? "off" : "on", day.getString("value"));
            assertEquals("destructive", day.getString("consequence"));
            var press = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
                .put("role", "button").put("label", day.getString("label")));
            assertNotNull(quick.measured(press));
            assertTrue(press.draftReviewDetail("reminders", "reminders-list").contains(day.getString("label")));
        }
        assertNotNull(parse("reminders", "reminders-list", today, new Control("toggle-off", "Tomorrow")));
        assertNull(parse("reminders", "reminders-list", new Control("toggle-on", "Today"), tomorrow));
        assertNull(parse("reminders", "reminders-list", today, button("Tomorrow")));
        assertNull(parse("reminders", "reminders-list", new Control("toggle-off", "Add")));
        assertNull(parse("reminders", "reminders-overview", today));
        assertNull(parse("reminders", "reminders-editor", tomorrow));
        for (String layer : List.of("reminders-editor", "reminders-edit-editor")) {
            checkReview(layer, button("Date"));
            checkReview(layer, button("Time"));
        }
        for (String name : List.of("To", "Cc", "Subject", "Message")) checkReview("inbox-compose", field(name));
        for (String name : List.of("Name", "Instructions", "Date (YYYY-MM-DD)", "Time (e.g. 09:00 or 8:30 AM)")) {
            checkReview("workflows-editor", field(name));
        }
        for (String name : List.of("Pass title", "Issuer", "Subtitle")) checkReview("wallet-add-pass", field(name));
        checkReview("signal-conversation", field("Signal message"));
        checkReview("signal-conversation", field("Add a caption to send"));
        checkReview("slack-thread", field("Message"));
        checkReview("slack-conversation", field("Message"));
        checkReview("telegram-conversation", field("Message"));
        checkReview("messages-thread", field("RCS message"));
        checkReview("messages-new-conversation", field("Message (optional)"));
        checkReview("notes-folder-draft", field("Folder name"));
    }

    @Test public void ownerCanReviewDiscardAndMailboxChangesButSearchDoesNotNeedReview() throws Exception {
        var exits = screen(parse("notes", "notes-editor", button("Back"), button("Done"))).getJSONArray("controls");
        for (int index = 0; index < exits.length(); index++) {
            var exit = exits.getJSONObject(index);
            assertEquals("destructive", exit.getString("consequence"));
            assertTrue(checkReview("notes-editor", button(exit.getString("label"))).contains("blank note"));
        }
        assertFalse(screen(parse("notes", "notes-selection", button("Done"))).getJSONArray("controls").getJSONObject(0).has("consequence"));
        var reminder = screen(parse("calendar", "calendar-reminder", button("Back to calendar"), button("Dismiss")));
        assertFalse(reminder.getJSONArray("controls").getJSONObject(1).has("consequence"));
        assertNull(parse("calendar", "calendar-reminder", button("Back to calendar"), button("Snooze reminder 10 minutes")));
        for (String layer : List.of("clock-new-alarm", "clock-edit-alarm", "calendar-new-event", "calendar-edit-event",
            "contacts-new", "contacts-edit")) checkReview(layer, button("Cancel"));
        for (String layer : List.of("reminders-editor", "reminders-edit-editor", "reminders-list")) checkReview(layer, button("Back"));
        for (String label : List.of("Cancel", "Close list editor")) {
            assertTrue(checkReview("reminders-new-list", button(label)).contains("discards"));
        }
        assertTrue(checkReview("files-tools", button("Open a file")).contains("read access"));
        assertTrue(checkReview("files-tools", button("Scan document")).contains("scanner"));
        assertNull(parse("files", "files-home", button("Open a file")));
        assertNull(parse("files", "files-tools", field("Open a file")));
        checkReview("signal-conversation", button("Back to chats"));
        checkReview("telegram-conversation", button("Back to chats"));
        checkReview("inbox-list", button("Undo"));
        checkReview("inbox-compose", button("Close compose"));
        checkReview("inbox-message", button("Restore to Inbox"));
        checkReview("workflows-editor", button("Close editor"));
        var discard = checkReview("workflows-editor", button("Cancel"));
        assertTrue(discard, discard.contains("Cancel") && discard.contains("discard"));
        for (String preset : List.of("Daily", "Weekdays", "Weekends", "Mondays", "One-time")) {
            var detail = checkReview("workflows-editor", button(preset));
            assertTrue(detail, detail.contains(preset) && !detail.contains("discard"));
        }
        for (String view : ACTIVITIES.keySet()) {
            for (var entry : layers(component(view)).entrySet()) {
                for (Object registered : entry.getValue()) {
                    String label = getField(registered, "label");
                    if (!"field".equals(getField(registered, "role")) || !label.startsWith("Search")) continue;
                    var result = screen(parse(view, entry.getKey(), field(label)));
                    assertFalse(entry.getKey(), result.getJSONArray("controls").getJSONObject(0).has("consequence"));
                }
            }
        }
    }

    @Test public void accessRingingApprovalGuidanceRecordingAndUntrustedDataDoNotExposeSiblingControls() {
        for (String layer : List.of("files-access", "photos-permission", "clock-ringing", "calendar-approval-pending",
            "camera-recording", "reminders-review", "maps-guidance", "inbox-review", "signal-settings", "slack-oauth",
            "telegram-auth", "wallet-backup", "wallet-approval", "workflows-approval", "browser-private")) {
            String view = layer.substring(0, layer.indexOf('-'));
            assertFalse(layer, layers(component(view)).containsKey(layer));
            assertNull(layer, parse(view, layer, button("Back")));
        }
        for (String view : List.of("contacts", "camera", "inbox")) {
            String layer = view + ("inbox".equals(view) ? "-signed-out" : "-permission");
            String title = switch (view) {
                case "camera" -> "Allow camera access";
                case "contacts" -> "Contacts off";
                default -> "Sign in to Alpha";
            };
            var heading = new Control("heading", title);
            var offer = parse(view, layer, heading);
            assertNotNull(offer);
            assertTrue(offer.actions().isEmpty());
            assertEquals(title, offer.summary());
            assertNull(parse(view, layer, button(title)));
            assertNull(parse(view, layer, heading, button("Allow")));
        }
    }

    @Test public void unrelatedAndPrivateControlsInvalidateTheEntireOffer() {
        record Mixed(String layer, Control allowed, String forbidden) {}
        for (var row : List.of(
            new Mixed("contacts-new", field("Name"), "Save contact"),
            new Mixed("inbox-compose", field("Subject"), "Send email"),
            new Mixed("inbox-message", button("Back"), "Archive"),
            new Mixed("signal-conversation", field("Signal message"), "AI Draft Reply"),
            new Mixed("slack-thread", field("Message"), "AI Draft Reply"),
            new Mixed("telegram-conversation", field("Message"), "AI Draft Reply"),
            new Mixed("wallet-sections", button("Passes & Cards"), "Send"),
            new Mixed("workflows-detail", button("Back"), "Review run"),
            new Mixed("clock-new-timer", field("Timer label"), "Start timer"),
            new Mixed("clock-stopwatch", button("Start"), "Reset"),
            new Mixed("calendar-edit-event", field("Title"), "Save"),
            new Mixed("reminders-editor", field("Title"), "Save reminder"),
            new Mixed("reminders-list", field("New reminder..."), "Sync reminders"),
            new Mixed("maps-main", field("Search"), "My location"),
            new Mixed("camera-photo", button("1x"), "Take photo"),
            new Mixed("camera-video", button("Photo"), "Start recording"),
            new Mixed("photos-viewer", button("Close photo"), "Share"),
            new Mixed("photos-viewer", button("Previous photo"), "Ask Alpha about photo"),
            new Mixed("files-info", button("Close"), "Share"),
            new Mixed("files-preview", button("Previous page"), "Open with"))) {
            String view = row.layer().substring(0, row.layer().indexOf('-'));
            assertNotNull(row.layer(), parse(view, row.layer(), row.allowed()));
            assertNull(row.layer(), parse(view, row.layer(), button(row.forbidden())));
            assertNull(row.layer(), parse(view, row.layer(), row.allowed(), button(row.forbidden())));
            assertNull(row.layer(), parse(view, row.layer(), row.allowed(), field(row.forbidden())));
        }
    }

    @Test public void walletSeparatesTheSelectedSectionFromAnEmptySheetOrAReviewedPassDraft() throws Exception {
        String layer = "wallet-sections";
        var passes = button("Passes & Cards");
        var crypto = button("Crypto");
        var receive = button("Receive");
        var add = button("Add pass");
        assertNotNull(parse("wallet", layer, passes, receive));
        var wallet = parse("wallet", layer, crypto, add);
        var sections = screen(wallet);
        assertEquals("Wallet has the “Passes & Cards” tab selected.",
            wallet.summary(AlphaIpcContract.screenRead("Which tab is selected?"), "Wallet"));
        assertEquals("Passes & Cards", sections.getString("tab"));
        var visible = sections.getJSONArray("controls");
        assertEquals(3, visible.length());
        assertEquals("Add pass", visible.getJSONObject(0).getString("label"));
        assertEquals("tab", visible.getJSONObject(2).getString("role"));
        assertEquals("Passes & Cards", visible.getJSONObject(2).getString("label"));
        assertEquals("selected", visible.getJSONObject(2).getString("value"));
        assertNull(parse("wallet", layer, crypto, receive));
        assertNull(parse("wallet", layer, passes, add));
        assertNull(parse("wallet", layer, crypto, passes));
        assertNull(parse("wallet", layer, add));
        for (String label : List.of("Barcode", "Token", "Pass number", "Amount", "Recipient", "Private key")) {
            assertNull(parse("wallet", "wallet-add-pass", field(label)));
        }
        for (String label : List.of("Send", "Save pass", "Confirm", "Copy address", "Show QR code")) {
            assertNull(parse("wallet", "wallet-add-pass", button(label)));
            assertNull(parse("wallet", "wallet-transfer-draft", button(label)));
        }
        var close = screen(parse("wallet", "wallet-add-pass", button("Close add pass"))).getJSONArray("controls").getJSONObject(0);
        assertFalse(close.has("consequence"));
    }

    // spec/app/browser/address.md, "Story: Go where I typed"
    @Test public void failedBrowserNavigationOffersOnlyAnAddressEdit() {
        var edit = button("Edit address");
        var failed = parse("browser", "browser-failed", edit);
        assertNotNull(failed);
        assertEquals("Page unavailable", failed.text());
        var command = AlphaNativeScreen.BrowserCommand.parse(new AlphaOverlayChatClient.NamedPhoneUse("press", "Edit address", null));
        assertNotNull(command);
        assertTrue(command.availableOn("browser-failed"));
        assertNull(parse("browser", "browser-failed", field("Edit address")));
        for (String label : List.of("Reload", "Menu", "Open in browser", "Go", "Tabs")) {
            assertNull(parse("browser", "browser-failed", edit, button(label)));
        }
        var leaked = action("browser", "browser-failed", edit);
        leaked.getExtras().putString("value", "private");
        assertNull(AlphaNativeScreen.Offer.parse(component("browser"), List.of(leaked), 1));
    }

    @Test public void browserRequiresTheRightRoleAnIntactFindPairAndAFullyDrawnLibraryRetry() throws Exception {
        var previous = button("Previous match");
        var next = button("Next match");
        var find = field("Find in page");
        var close = button("Close find in page");
        assertNull(parse("browser", "browser-find", find, close, previous));
        assertNull(parse("browser", "browser-find", find, close, next));
        assertNull(parse("browser", "browser-find", find, next, previous));
        assertNull(parse("browser", "browser-find", close, next, previous));
        assertNotNull(parse("browser", "browser-find", find, close));
        assertNotNull(parse("browser", "browser-find", find, close, next, previous));
        assertNull(parse("browser", "browser-menu", find));
        var browserMenu = parse("browser", "browser-menu", button("Find in page"));
        assertNotNull(browserMenu);
        String question = "Which menu is visible?";
        assertTrue(AlphaNativeScreen.BrowserCommand.readsControls(question, true));
        var read = AlphaIpcContract.screenRead(question);
        assertEquals("Browser menu is open.", browserMenu.summary(read, "Browser"));
        var retry = button("Retry");
        assertNull(parse("browser", "browser-page", retry));
        assertNull(parse("browser", "browser-library", retry));
        assertNull(parse("browser", "browser-library", retry, button("Bookmarks"), button("History")));
        assertNotNull(parse("browser", "browser-library", retry, button("Bookmarks"), button("History"), button("Back to page")));
        var chrome = button("Menu");
        var local = button("Reload");
        assertNull(parse("browser", "browser-page", local));
        var offer = parse("browser", "browser-page", chrome, local);
        assertEquals(AlphaNativeScreen.MENU_UNAVAILABLE, offer.summary(read, "Browser"));
        var page = screen(offer);
        assertEquals(1, page.getJSONArray("controls").length());
        assertFalse(page.toString().contains("Reload"));
        assertNull(parse("browser", "browser-page", chrome, field("Reload")));
        assertNull(parse("browser", "browser-page", chrome, button("Open in another app")));
        var hidden = action("browser", "browser-page", local);
        hidden.getExtras().putString("value", "private");
        var menu = action("browser", "browser-page", chrome);
        assertNull(AlphaNativeScreen.Offer.parse(component("browser"), List.of(menu, hidden), 1));
        var address = AlphaNativeScreen.BrowserCommand.parse(new AlphaOverlayChatClient.NamedPhoneUse("fill", "Address", "draft.example"));
        assertNotNull(address);
        assertTrue(address.availableOn("browser-address"));
        assertFalse(address.availableOn("browser-page"));
        assertFalse(address.summary().contains("draft.example"));
        assertNull(AlphaNativeScreen.BrowserCommand.parse(new AlphaOverlayChatClient.NamedPhoneUse("press", "Address", null)));
        assertNull(AlphaNativeScreen.BrowserCommand.parse(new AlphaOverlayChatClient.NamedPhoneUse("fill", "Address", " ")));
        assertNull(AlphaNativeScreen.BrowserCommand.parse(new AlphaOverlayChatClient.NamedPhoneUse("press", "Go", null)));
    }

    @Test public void mixedLayersWrongTypesAmbiguousIdentitiesAndStaleRevisionsCannotAuthorizeAnAction() {
        String layer = "inbox-compose";
        var app = component("inbox");
        var subject = action("inbox", layer, field("Subject"));
        var duplicate = new DirectAction.Builder("another").setExtras(subject.getExtras()).build();
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(duplicate, subject), 1));
        var to = action("inbox", layer, field("To"));
        var repeatedId = new DirectAction.Builder(subject.getId()).setExtras(to.getExtras()).build();
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(subject, repeatedId), 1));
        var archive = action("inbox", "inbox-message", button("Back"));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(archive, subject), 1));
        for (long revision : List.of(-1L, 9_007_199_254_740_992L)) {
            to.getExtras().putLong("revision", revision);
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(to), 1));
        }
        to.getExtras().putLong("revision", 43);
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(subject, to), 1));
        for (String key : subject.getExtras().keySet()) {
            var invalid = action("inbox", layer, field("Subject"));
            invalid.getExtras().putInt(key, 42);
            assertNull(key, AlphaNativeScreen.Offer.parse(app, List.of(invalid), 1));
            invalid.getExtras().remove(key);
            assertNull(key, AlphaNativeScreen.Offer.parse(app, List.of(invalid), 1));
        }
    }

    @Test public void oversizedOffersAreRejectedEvenForIndividuallyValidPositions() throws Exception {
        var actions = new ArrayList<DirectAction>();
        for (int i = 1; i <= 16; i++) actions.add(action("maps", "maps-results", button("Open result in position " + i)));
        assertNotNull(AlphaNativeScreen.Offer.parse(component("maps"), actions, 1));
        actions.add(action("maps", "maps-results", button("Open result in position 17")));
        assertNull(AlphaNativeScreen.Offer.parse(component("maps"), actions, 1));
        for (String layer : List.of("photos-all", "photos-videos", "photos-album", "photos-albums",
            "calendar-day", "calendar-agenda", "calendar-search", "workflows-list", "clock-add-city",
            "phone-contacts", "phone-recents", "messages-list", "maps-main", "maps-saved", "maps-search")) {
            String view = layer.substring(0, layer.indexOf('-'));
            String prefix = switch (layer) {
                case "calendar-day", "calendar-agenda", "calendar-search" -> "Open event";
                case "workflows-list" -> "Open routine";
                case "clock-add-city" -> "Add city in result";
                case "phone-recents" -> "Expand recent call";
                case "phone-contacts" -> "Open favorite contact";
                case "messages-list" -> "Open conversation";
                case "photos-albums" -> "Open album";
                case "maps-main", "maps-search", "maps-saved" -> "Open saved place";
                default -> "Open item";
            };
            var visible = new ArrayList<Control>();
            if (view.equals("maps")) visible.add(layer.equals("maps-saved") ? button("Close saved places") : field("Search"));
            if (view.equals("clock")) visible.add(field("Search cities"));
            int last = switch (view) {
                case "maps" -> 200;
                case "clock" -> 999;
                default -> 999999999;
            };
            String row = prefix + (view.equals("clock") ? " position " : " in position ");
            while (visible.size() < 80) visible.add(button(row + (last - 79 + visible.size())));
            var offer = parse(view, layer, visible.toArray(Control[]::new));
            assertNotNull(layer, offer);
            var description = screen(offer);
            assertTrue(layer, description.toString().getBytes(StandardCharsets.UTF_8).length <= 8192);
            var target = description.getJSONArray("controls").getJSONObject(79);
            assertEquals(layer, row + last, target.getString("label"));
            if ("Open item".equals(prefix)) assertEquals("outward", target.getString("consequence"));
            var operation = new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
                .put("role", "button").put("label", target.getString("label"));
            assertNotNull(layer, offer.measured(AlphaNativeScreen.Operation.parse(operation)));
            visible.add(button(row + 1));
            assertNull(layer, parse(view, layer, visible.toArray(Control[]::new)));
        }
    }

    @Test public void metadataAttachesValidatedSelectedObjectAndRedactsSensitiveOrProtectedContext() throws Exception {
        var back = selectedAction("notes", "notes-editor", button("Back"));
        var title = selectedAction("notes", "notes-editor", field("Title"));
        var notesOffer = AlphaNativeScreen.Offer.parse(component("notes"), List.of(back, title), 1);
        assertNotNull(notesOffer);
        String validCtx = new JSONObject()
            .put("packageName", "ai.alphacompute.native.notes")
            .put("view", "notes")
            .put("route", "/notes/note-42")
            .put("sensitive", false)
            .put("updatedAt", 1_000L)
            .put("expiresAt", 10_000L)
            .put("snapshot", new JSONObject().put("source", "native").put("screen", "editor")
                .put("meta", new JSONObject().put("selectionVisit", SELECTION_VISIT))
                .put("focusedEntityId", "note-42").put("selectedObject", new JSONObject()
                .put("kind", "saved-note")
                .put("id", "note-42")
                .put("revision", "1700000000")
                .put("unexpectedField", "must-drop")))
            .toString();
        JSONObject enriched = AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", validCtx, 5_000L);
        JSONObject obs = enriched.getJSONObject("observation");
        assertTrue(obs.has("selectedObject"));
        JSONObject selected = obs.getJSONObject("selectedObject");
        assertEquals("saved-note", selected.getString("kind"));
        assertEquals("note-42", selected.getString("id"));
        assertEquals("1700000000", selected.getString("revision"));
        assertFalse(selected.has("unexpectedField"));
        assertFalse(enriched.toString().contains(SELECTION_VISIT));
        var unbound = parse("notes", "notes-editor", button("Back"));
        assertFalse(AlphaNativeScreen.metadata(unbound, "ai.alphacompute.native.notes", validCtx, 5_000L)
            .getJSONObject("observation").has("selectedObject"));
        var stale = new JSONObject(validCtx);
        stale.getJSONObject("snapshot").getJSONObject("meta").put("selectionVisit", "09ccbb13-dad5-4902-bd5b-99fc90782bf4");
        assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", stale.toString(), 5_000L)
            .getJSONObject("observation").has("selectedObject"));
        title.getExtras().remove("selectionVisit");
        assertNull(AlphaNativeScreen.Offer.parse(component("notes"), List.of(back, title), 1));
        title.getExtras().putString("selectionVisit", "09ccbb13-dad5-4902-bd5b-99fc90782bf4");
        assertNull(AlphaNativeScreen.Offer.parse(component("notes"), List.of(title, back), 1));
        title.getExtras().putString("selectionVisit", "note-42");
        assertNull(AlphaNativeScreen.Offer.parse(component("notes"), List.of(title), 1));
        assertNull(AlphaNativeScreen.Offer.parse(component("notes"),
            List.of(selectedAction("notes", "notes-trash", button("Close recently deleted"))), 1));

        var trash = parse("notes", "notes-trash", button("Close recently deleted"));
        assertNotNull(trash);
        assertFalse(AlphaNativeScreen.metadata(trash, "ai.alphacompute.native.notes", validCtx, 5_000L)
            .getJSONObject("observation").has("selectedObject"));
        for (JSONObject invalid : List.of(
            new JSONObject(validCtx).put("sensitive", "false"),
            new JSONObject(validCtx).put("updatedAt", "1000"),
            new JSONObject(validCtx).put("expiresAt", 301_001L),
            new JSONObject(validCtx).put("route", "/notes/note-99")
        )) {
            assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", invalid.toString(), 5_000L)
                .getJSONObject("observation").has("selectedObject"));
        }
        for (Object invalid : List.of(7, JSONObject.NULL, "not valid", " v2")) {
            JSONObject malformed = new JSONObject(validCtx);
            malformed.getJSONObject("snapshot").getJSONObject("selectedObject").put("revision", invalid);
            assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", malformed.toString(), 5_000L)
                .getJSONObject("observation").has("selectedObject"));
        }

        String sensitiveCtx = new JSONObject(validCtx).put("sensitive", true).toString();
        assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", sensitiveCtx, 5_000L)
            .getJSONObject("observation").has("selectedObject"));

        JSONObject missingSensitive = new JSONObject(validCtx);
        missingSensitive.remove("sensitive");
        assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", missingSensitive.toString(), 5_000L)
            .getJSONObject("observation").has("selectedObject"));

        assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", validCtx, 10_000L)
            .getJSONObject("observation").has("selectedObject"));

        assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.calendar", validCtx, 5_000L)
            .getJSONObject("observation").has("selectedObject"));

        for (Object invalid : List.of(7, JSONObject.NULL, "has spaces invalid")) {
            JSONObject malformed = new JSONObject(validCtx).put("route", "/notes/" + invalid);
            malformed.getJSONObject("snapshot").put("focusedEntityId", invalid.toString())
                .getJSONObject("selectedObject").put("id", invalid);
            assertFalse(AlphaNativeScreen.metadata(notesOffer, "ai.alphacompute.native.notes", malformed.toString(), 5_000L)
                .getJSONObject("observation").has("selectedObject"));
        }

        var walletOffer = parse("wallet", "wallet-pass-detail", button("Close pass"));
        assertNotNull(walletOffer);
        String walletCtx = new JSONObject(validCtx)
            .put("packageName", "ai.alphacompute.native.wallet")
            .put("view", "wallet")
            .toString();
        assertFalse(AlphaNativeScreen.metadata(walletOffer, "ai.alphacompute.native.wallet", walletCtx, 5_000L)
            .getJSONObject("observation").has("selectedObject"));
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    // spec/app/maps/credits.md, "The credits panel opens from the badge or the information button of a drawn surface"
    // spec/app/maps/index.md, "Saved places open from the map or the search"
    @Test public void mapsSearchAndCreditsOnlyAcceptTheirDrawnControlCombinations() throws Exception {
        var field = field("Search");
        var raise = button("Raise the search");
        var clear = button("Clear search");
        var info = button("Map credits");
        var open = button("Search Maps");
        assertNull(parse("maps", "maps-main", open));
        assertNull(parse("maps", "maps-main", field, open, clear));
        assertNotNull(parse("maps", "maps-main", field, open, info));
        var closeCredits = button("Close map credits");
        assertNotNull(parse("maps", "maps-credits", closeCredits));
        assertNull(parse("maps", "maps-credits", closeCredits, field));
        assertNull(parse("maps", "maps-credits", info));
        assertNull(parse("maps", "maps-credits", info, field));
        assertNull(parse("maps", "maps-main", field, closeCredits));
        assertNull(parse("maps", "maps-search", field, raise, button("Lower the search")));
        for (String label : List.of("Coffee", "Food", "Gas", "Pharmacy", "Groceries", "Gym")) {
            var chip = button(label);
            assertNotNull(parse("maps", "maps-search", field, raise, chip));
            assertNull(parse("maps", "maps-search", field, clear, raise, chip));
            assertNull(parse("maps", "maps-search", field, button("Show half the search"), chip));
            assertNull(parse("maps", "maps-main", field, chip));
            assertNull(parse("maps", "maps-results", field, chip));
        }
        for (String label : List.of("Recenter", "My location", "Use once", "Recent query", "gas station")) {
            assertNull(parse("maps", "maps-search", field, raise, button(label)));
        }
        var closeSaved = button("Close saved places");
        String prefix = "Open saved place in position ";
        for (String layer : List.of("maps-main", "maps-search", "maps-saved")) {
            var companion = "maps-saved".equals(layer) ? closeSaved : field;
            String target = prefix + 61;
            var offer = parse("maps", layer, companion, button(target), button(prefix + 200));
            assertNotNull(offer);
            var operation = AlphaNativeScreen.Operation.parse(new JSONObject().put("lease", "2a2892d9-1cd3-4d88-a01a-d26744f13616")
                .put("role", "button").put("label", target));
            assertNotNull(operation);
            assertNotNull(offer.measured(operation));
            assertNull(parse("maps", layer, button(target)));
            assertNull(parse("maps", layer, companion, field(target)));
            assertNull(parse("maps", layer, companion, button(target), button(target)));
            assertNull(parse("maps", layer, companion, button("Remove from saved places")));
            for (String invalid : List.of("0", "01", "201", "1 Private gate", "36.5,-122.5")) {
                assertNull(parse("maps", layer, companion, button(prefix + invalid)));
            }
        }
        for (String layer : List.of("maps-results", "maps-place-detail", "maps-directions")) {
            assertNull(parse("maps", layer, field, button(prefix + 1)));
        }
    }

    @Test public void nativeSelectionsAreBoundToTheCurrentCalendarOrMapsLayer() throws Exception {
        JSONObject selection = new JSONObject().put("kind", "calendar-event").put("id", "event-17")
            .put("revision", "W/\"etag\"").put("accountId", "grant-1");
        JSONObject snapshot = new JSONObject().put("source", "native").put("screen", "event_detail").put("selectedObject", selection)
            .put("meta", new JSONObject().put("selectionVisit", SELECTION_VISIT));
        JSONObject active = new JSONObject().put("view", "calendar").put("packageName", "ai.alphacompute.native.calendar")
            .put("route", "alpha://calendar/event").put("sensitive", false).put("updatedAt", 1000L)
            .put("expiresAt", 10_000L).put("snapshot", snapshot);
        var event = AlphaNativeScreen.Offer.parse(component("calendar"),
            List.of(selectedAction("calendar", "calendar-event-detail", button("Close event"))), 1);
        assertNotNull(event);
        assertEquals("grant-1", AlphaNativeScreen.metadata(event, "ai.alphacompute.native.calendar", active.toString(), 5000L)
            .getJSONObject("observation").getJSONObject("selectedObject").getString("accountId"));
        selection.put("accountId", "invalid grant");
        assertFalse(AlphaNativeScreen.metadata(event, "ai.alphacompute.native.calendar", active.toString(), 5000L)
            .getJSONObject("observation").has("selectedObject"));

        String maps = "ai.alphacompute.native.maps";
        active.put("view", "maps").put("packageName", maps).put("route", "/maps/directions");
        snapshot.put("screen", "directions");
        selection.remove("accountId");
        selection.put("kind", "map-route").put("id", "maps_9bb48a58-01de-4920-8a28-c6a5d71eb536").put("revision", "12");
        var directions = AlphaNativeScreen.Offer.parse(component("maps"),
            List.of(selectedAction("maps", "maps-directions", button("Close directions"))), 1);
        var place = AlphaNativeScreen.Offer.parse(component("maps"),
            List.of(selectedAction("maps", "maps-place-detail", button("Close place detail"))), 1);
        assertNotNull(directions);
        assertNotNull(place);
        assertTrue(AlphaNativeScreen.metadata(directions, maps, active.toString(), 5000L).getJSONObject("observation").has("selectedObject"));
        assertFalse(AlphaNativeScreen.metadata(place, maps, active.toString(), 5000L).getJSONObject("observation").has("selectedObject"));
        selection.remove("revision");
        assertFalse(AlphaNativeScreen.metadata(directions, maps, active.toString(), 5000L).getJSONObject("observation").has("selectedObject"));
        selection.put("revision", "3").put("id", "osm-nominatim");
        assertFalse(AlphaNativeScreen.metadata(directions, maps, active.toString(), 5000L).getJSONObject("observation").has("selectedObject"));
    }
}
