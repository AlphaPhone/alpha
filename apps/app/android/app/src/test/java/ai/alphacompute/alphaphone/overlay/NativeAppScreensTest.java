package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.overlay.AlphaNativeScreen.Control;
import android.app.DirectAction;
import android.content.ComponentName;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class NativeAppScreensTest {
    private static final Map<String, String> ACTIVITIES = Map.ofEntries(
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

    @Test public void exactOwnersActivityNamesAndControlRolesAreRequired() {
        assertFalse(NativeAppScreens.owns(null));
        assertNull(NativeAppScreens.layers(null));
        assertNull(NativeAppScreens.view(null));
        assertFalse(NativeAppScreens.owns("ai.alphacompute.native.unknown"));
        for (String view : ACTIVITIES.keySet()) {
            var app = component(view);
            assertTrue(NativeAppScreens.owns(app.getPackageName()));
            assertEquals(view, NativeAppScreens.view(app));
            var wrongPackage = new ComponentName(app.getPackageName() + ".other", app.getClassName());
            var wrongClass = new ComponentName(app.getPackageName(), app.getClassName() + "Other");
            assertFalse(NativeAppScreens.owns(wrongPackage.getPackageName()));
            assertNull(NativeAppScreens.layers(wrongClass));
            assertNull(NativeAppScreens.view(wrongPackage));
            var layers = NativeAppScreens.layers(app);
            assertNotNull(layers);
            assertFalse(layers.isEmpty());
            layers.forEach((layer, controls) -> {
                assertTrue(layer.startsWith(view + "-"));
                assertTrue(controls.size() > 0 && controls.size() <= 16);
                for (Control control : controls) {
                    var wrongRole = new Control("field".equals(control.role()) ? "button" : "field", control.label());
                    assertTrue(NativeAppScreens.accepts(app, layer, control));
                    assertFalse(NativeAppScreens.withheld(app, layer, control));
                    assertFalse(NativeAppScreens.accepts(app, layer, wrongRole));
                    assertFalse(NativeAppScreens.needsReview(app, layer, wrongRole));
                    assertFalse(NativeAppScreens.accepts(app, layer, new Control(control.role(), control.label() + " ")));
                    assertFalse(NativeAppScreens.accepts(app, layer + "-other", control));
                    assertFalse(NativeAppScreens.accepts(wrongPackage, layer, control));
                    assertFalse(NativeAppScreens.accepts(wrongClass, layer, control));
                }
            });
        }
        assertNull(NativeAppScreens.layers(new ComponentName("ai.alphacompute.native.camera",
            "ai.alphacompute.nativeapp.camera.SecureCameraActivity")));
    }

    @Test public void onlyFiniteNativeEnumsAndApplicableLayersAreAccepted() {
        var camera = component("camera");
        for (String label : List.of("0.5x", "1x", "2x", "Flash: Auto", "Flash: On", "Flash: Off")) {
            assertTrue(NativeAppScreens.accepts(camera, "camera-photo", button(label)));
        }
        assertTrue(NativeAppScreens.accepts(camera, "camera-video", button("Timer: 10s")));
        assertTrue(NativeAppScreens.accepts(camera, "camera-scan", button("Filter: B&W")));
        assertFalse(NativeAppScreens.accepts(camera, "camera-scan", button("Timer: 10s")));
        assertFalse(NativeAppScreens.accepts(camera, "camera-photo", button("Filter: B&W")));
        for (String label : List.of("3x", "Timer: 30s", "Flash: Private data", "Open in Signal", "Call", "Copy text")) {
            assertFalse(NativeAppScreens.accepts(camera, "camera-photo", button(label)));
        }
        assertTrue(NativeAppScreens.accepts(component("calendar"), "calendar-agenda", button("Schedule")));
        assertFalse(NativeAppScreens.accepts(component("calendar"), "calendar-agenda", button("Agenda")));
        assertTrue(NativeAppScreens.accepts(component("reminders"), "reminders-list", button("Tab Upcoming")));
        assertTrue(NativeAppScreens.accepts(component("maps"), "maps-main", button("Zoom in")));
        assertTrue(NativeAppScreens.accepts(component("photos"), "photos-album", button("Back to albums")));
        assertFalse(NativeAppScreens.accepts(component("photos"), "photos-albums", button("Back to albums")));
        assertTrue(NativeAppScreens.accepts(component("files"), "files-browse", button("Parent folder")));
        assertFalse(NativeAppScreens.accepts(component("files"), "files-downloads", button("Parent folder")));
        assertTrue(NativeAppScreens.accepts(component("clock"), "clock-stopwatch", button("Pause")));
        assertFalse(NativeAppScreens.accepts(component("clock"), "clock-alarms", button("Pause")));
    }

    @Test public void everyNonSearchDraftFieldRequiresReview() {
        int reviewed = 0;
        for (String view : ACTIVITIES.keySet()) {
            var app = component(view);
            for (var entry : NativeAppScreens.layers(app).entrySet()) {
                for (Control control : entry.getValue()) {
                    boolean draft = "field".equals(control.role()) && !control.label().startsWith("Search ");
                    assertEquals(control.label(), draft, NativeAppScreens.needsReview(app, entry.getKey(), control));
                    if (draft) reviewed++;
                }
            }
        }
        assertEquals(37, reviewed);
    }

    @Test public void accessRingingApprovalGuidanceRecordingAndUntrustedDataDoNotExposeSiblingControls() {
        for (String layer : List.of("files-access", "photos-permission", "clock-ringing", "calendar-approval-pending",
            "camera-permission", "camera-recording", "reminders-review", "maps-guidance")) {
            String view = layer.substring(0, layer.indexOf('-'));
            assertFalse(NativeAppScreens.layers(component(view)).containsKey(layer));
        }
        for (String view : List.of("camera", "maps")) {
            String layer = "maps".equals(view) ? "maps-main" : "camera-photo";
            var accepted = action(view, layer, button("maps".equals(view) ? "Zoom in" : "1x"));
            var sensitive = action(view, layer, button("maps".equals(view) ? "My location" : "Dismiss detected code"));
            assertNull(AlphaNativeScreen.Offer.parse(component(view), List.of(accepted, sensitive), 1));
        }
    }

    @Test public void knownUnsafeSiblingsAreSkippedButUnknownOrAllWithheldOffersAreRejected() {
        record Mixed(String view, String layer, Control allowed, String local) {}
        for (var row : List.of(
            new Mixed("contacts", "contacts-new", field("Name"), "Cancel"),
            new Mixed("inbox", "inbox-compose", field("Subject"), "Send email"),
            new Mixed("inbox", "inbox-message", button("Back to list"), "Archive"),
            new Mixed("signal", "signal-conversation", field("Signal message"), "AI Draft Reply"),
            new Mixed("slack", "slack-thread", field("Message"), "AI Draft Reply"),
            new Mixed("telegram", "telegram-conversation", field("Message"), "AI Draft Reply"),
            new Mixed("wallet", "wallet-overview", button("Passes & Cards"), "Send"),
            new Mixed("workflows", "workflows-detail", button("Back to workflows"), "Review run"),
            new Mixed("clock", "clock-timer", field("Timer label"), "Start timer"),
            new Mixed("clock", "clock-stopwatch", button("Start"), "Reset"),
            new Mixed("calendar", "calendar-edit-event", field("Title"), "Cancel"),
            new Mixed("reminders", "reminders-editor", field("Reminder title"), "Save reminder"),
            new Mixed("reminders", "reminders-list", field("Search reminders"), "Sync reminders"),
            new Mixed("maps", "maps-main", field("Search places or coordinates"), "Search"),
            new Mixed("camera", "camera-photo", button("1x"), "Take photo"),
            new Mixed("camera", "camera-video", button("Photo"), "Start recording"),
            new Mixed("camera", "camera-scan", button("Filter: Original"), "Clear scanned pages"),
            new Mixed("photos", "photos-viewer", button("Close photo"), "Share"),
            new Mixed("photos", "photos-viewer", button("Previous photo"), "Ask Alpha about photo"),
            new Mixed("files", "files-info", button("Close info"), "Delete"),
            new Mixed("files", "files-preview", button("Previous page"), "Open with"))) {
            var app = component(row.view());
            var safe = action(row.view(), row.layer(), row.allowed());
            var local = action(row.view(), row.layer(), button(row.local()));
            assertFalse(NativeAppScreens.accepts(app, row.layer(), button(row.local())));
            assertTrue(NativeAppScreens.withheld(app, row.layer(), button(row.local())));
            assertFalse(NativeAppScreens.withheld(app, row.layer(), field(row.local())));
            assertFalse(NativeAppScreens.withheld(app, row.layer() + "-other", button(row.local())));
            var offer = AlphaNativeScreen.Offer.parse(app, List.of(local, safe), 1);
            assertNotNull(row.layer(), offer);
            assertEquals(Set.of(row.allowed()), offer.actions().keySet());
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(local), 1));
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(safe, action(row.view(), row.layer(), button("Unknown"))), 1));
            local.getExtras().putString("value", "private");
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(safe, local), 1));
            safe.getExtras().putString("value", "private");
            assertNull(AlphaNativeScreen.Offer.parse(app, List.of(safe), 1));
        }
    }

    @Test public void ownerReviewNamesTheSignedAppAndFieldWithoutReadingItsPreviousContents() {
        for (String view : ACTIVITIES.keySet()) {
            var app = component(view);
            assertTrue(AlphaNativeScreen.isOwnedScreenPackage(app.getPackageName()));
            NativeAppScreens.layers(app).forEach((layer, controls) -> {
                for (Control control : controls) {
                    var offer = AlphaNativeScreen.Offer.parse(app, List.of(action(view, layer, control)), 1);
                    assertNotNull(layer, offer);
                    assertEquals(view, offer.view());
                    if (NativeAppScreens.needsReview(app, layer, control)) {
                        var operation = new AlphaNativeScreen.Operation("lease", control, "Test value");
                        String detail = operation.draftReviewDetail(view, layer);
                        assertTrue(detail.contains("Test value"));
                        assertTrue(detail.toLowerCase(java.util.Locale.ROOT).contains(view));
                    }
                }
            });
        }
    }

    @Test public void mixedLayersAndDuplicateWithheldControlsCannotAuthorizeAnAction() {
        var app = component("inbox");
        var subject = action("inbox", "inbox-compose", field("Subject"));
        var send = action("inbox", "inbox-compose", button("Send email"));
        var second = new DirectAction.Builder("another").setExtras(send.getExtras()).build();
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(send, second, subject), 1));
        var archive = action("inbox", "inbox-message", button("Archive"));
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(archive, subject), 1));
        send.getExtras().putLong("revision", 43);
        assertNull(AlphaNativeScreen.Offer.parse(app, List.of(subject, send), 1));
    }

    @Test public void fullFilesOfferFitsTheLimitAndRetainsOnlySafeNavigation() {
        var app = component("files");
        var actions = new ArrayList<DirectAction>();
        var allowed = NativeAppScreens.layers(app).get("files-browse");
        for (var control : allowed) actions.add(action("files", "files-browse", control));
        for (String label : List.of("New folder", "Scan document", "Pick document")) {
            actions.add(action("files", "files-browse", button(label)));
        }
        assertEquals(16, actions.size());
        assertEquals(allowed, AlphaNativeScreen.Offer.parse(app, actions, 1).actions().keySet());
        actions.add(action("files", "files-browse", button("Delete")));
        assertNull(AlphaNativeScreen.Offer.parse(app, actions, 1));
    }
}
