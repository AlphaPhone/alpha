// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.SuiteScreenObservation;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.Test;

public final class SuiteScreenResultTest {
    private static final long DEADLINE = 1_200;
    private static final String DISPATCH = "perform(exactId)";
    private static final String STATUS = "status(exactId)";

    @Test public void readsTheSameAppliedReceiptWithNoDispatchOrFirstStatusCallback() {
        var webView = new WebViewBoundary();
        webView.start();
        webView.nextPoll();
        webView.nextPoll();
        webView.respond(2, "\"applied\"");
        webView.respond(0, "\"pending\"");
        webView.respond(1, "\"applied\"");
        assertEquals(List.of(DISPATCH, STATUS, STATUS), webView.scripts());
        assertEquals(List.of("applied"), webView.replies);
        assertNull(webView.scheduled);
    }

    @Test public void reportsUnconfirmedWhenTheOriginalVisitEndsOrTheDeadlinePasses() {
        var backgrounded = new WebViewBoundary();
        backgrounded.start();
        backgrounded.nextPoll();
        backgrounded.current = false;
        backgrounded.respond(1, "\"applied\"");
        assertEquals(List.of("uncertain"), backgrounded.replies);
        assertNull(backgrounded.scheduled);

        var expired = new WebViewBoundary();
        expired.start();
        expired.now = DEADLINE;
        expired.respond(0, "\"applied\"");
        assertEquals(List.of("uncertain"), expired.replies);
        assertNull(expired.scheduled);
    }

    @Test public void keepsARefusalAndBoundsAnUnresponsiveRenderer() {
        var refused = new WebViewBoundary();
        refused.start();
        refused.respond(0, "\"refused\"");
        assertEquals(List.of(DISPATCH), refused.scripts());
        assertEquals(List.of("refused"), refused.replies);
        assertNull(refused.scheduled);

        var unresponsive = new WebViewBoundary();
        unresponsive.start();
        for (int probe = 0; probe < 12 && unresponsive.scheduled != null; probe++) unresponsive.nextPoll();
        assertNull(unresponsive.scheduled);
        assertEquals(DEADLINE, unresponsive.now);
        assertEquals(1, unresponsive.scripts().stream().filter(DISPATCH::equals).count());
        assertEquals(List.of("uncertain"), unresponsive.replies);
    }

    @Test public void readsDelayedPlaybackOnceAfterFocusWithoutReplayingThePress() {
        long focusWait = SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS - 200;
        long playbackDeadline = focusWait + SuiteScreenObservation.MEDIA_START_READBACK_LIMIT_MS;
        var playback = new WebViewBoundary();
        playback.now = focusWait;
        playback.start(playbackDeadline);
        playback.respond(0, "\"pending\"");
        while (playback.now < SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS + 1_000) {
            playback.nextPoll();
            playback.respond(playback.calls.size() - 1, "\"pending\"");
        }
        assertEquals(List.of(), playback.replies);
        playback.nextPoll();
        playback.respond(playback.calls.size() - 1, "\"applied\"");
        assertEquals(List.of("applied"), playback.replies);
        assertEquals(1, playback.scripts().stream().filter(DISPATCH::equals).count());
        assertNull(playback.scheduled);

        var expired = new WebViewBoundary();
        expired.now = focusWait;
        expired.start(playbackDeadline);
        while (expired.scheduled != null) expired.nextPoll();
        assertEquals(playbackDeadline, expired.now);
        assertEquals(List.of("uncertain"), expired.replies);
        assertEquals(1, expired.scripts().stream().filter(DISPATCH::equals).count());
    }

    @Test public void confirmsWalletPassFieldsAfterAnOrdinaryCallbackDeadlineWithoutRepeatingTheFill() {
        var profile = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Wallet"), SuiteScreenObservation.APP_ACTION);
        var offer = SuiteScreenObservation.offer(profile, """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-add-pass","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"field","label":"Pass title"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","role":"field","label":"Issuer"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5","role":"field","label":"Subtitle"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"Close add pass"}]}
            """);
        for (var field : offer.controls().subList(0, 3)) {
            boolean needsFocus = SuiteScreenObservation.needsActionFocus(profile, offer.layer(), field.role(), field.label());
            assertFalse(needsFocus);
            long deadline = AlphaBaseActivity.screenReadbackDuration(profile, offer, field, needsFocus, false);

            var retained = new WebViewBoundary();
            retained.start(deadline);
            retained.respond(0, "\"pending\"");
            while (retained.scheduled != null && retained.now < 1_800) retained.nextPoll();
            retained.respond(retained.calls.size() - 1, "\"applied\"");
            assertEquals(List.of("applied"), retained.replies);
            assertEquals(1, retained.scripts().stream().filter(DISPATCH::equals).count());

            var replaced = new WebViewBoundary();
            replaced.start(deadline);
            replaced.respond(0, "\"pending\"");
            while (replaced.scheduled != null && replaced.now < 1_800) replaced.nextPoll();
            replaced.current = false;
            replaced.respond(replaced.calls.size() - 1, "\"applied\"");
            assertEquals(List.of("uncertain"), replaced.replies);
            assertEquals(1, replaced.scripts().stream().filter(DISPATCH::equals).count());
        }
        assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(profile, offer, offer.controls().get(3), false, false));
    }

    @Test public void confirmsFilesParentAfterAnOrdinaryCallbackDeadlineWithoutRepeatingThePress() {
        var profile = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Files"), SuiteScreenObservation.APP_ACTION);
        var offer = SuiteScreenObservation.offer(profile, """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-copy-to","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Parent folder"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"Cancel"}]}
            """);
        var parent = offer.controls().getFirst();
        var cancel = offer.controls().getLast();
        var retained = new WebViewBoundary();
        retained.start(AlphaBaseActivity.screenReadbackDuration(profile, offer, parent, false, false));
        retained.respond(0, "\"pending\"");
        while (retained.scheduled != null && retained.now < 1_800) retained.nextPoll();
        retained.respond(retained.calls.size() - 1, "\"applied\"");
        assertEquals(List.of("applied"), retained.replies);
        assertEquals(1, retained.scripts().stream().filter(DISPATCH::equals).count());
        assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(profile, offer, cancel, false, false));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void waitsForInboxNavigationAndReviewedEditsWithoutRepeatingTheAction() {
        var inbox = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), SuiteScreenObservation.APP_ACTION);
        var offer = SuiteScreenObservation.offer(inbox, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-search","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Back to inbox"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"field","label":"Search mail"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","role":"button","label":"Clear search"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5","role":"button","label":"Open email in position 4","consequence":"destructive"}]}
            """);
        var reader = SuiteScreenObservation.offer(inbox, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-message","revision":2,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c8","role":"button","label":"Back to the list"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c9","role":"button","label":"More actions"}]}
            """);
        var actions = SuiteScreenObservation.offer(inbox, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-message-actions","revision":3,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63ca","role":"button","label":"Reply"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63cb","role":"button","label":"Reply all"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63cc","role":"button","label":"Forward"}]}
            """);
        var forward = SuiteScreenObservation.offer(inbox, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-forward","revision":4,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c6","role":"field","label":"Subject","consequence":"destructive"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c7","role":"field","label":"Message","consequence":"destructive"}]}
            """);
        for (var screen : List.of(offer, reader, actions, forward)) {
            for (var control : screen.controls()) {
                long duration = AlphaBaseActivity.screenReadbackDuration(inbox, screen, control, false, control.consequence() != null);
                if ("Search mail".equals(control.label()) || "Back to the list".equals(control.label())) {
                    assertEquals(DEADLINE, duration);
                    continue;
                }
                var pending = new WebViewBoundary();
                pending.start(duration);
                pending.respond(0, "\"pending\"");
                while (pending.scheduled != null && pending.now < 1_800) pending.nextPoll();
                pending.respond(pending.calls.size() - 1, "\"applied\"");
                assertEquals(List.of("applied"), pending.replies);
                assertEquals(1, pending.scripts().stream().filter(DISPATCH::equals).count());
            }
        }
    }

    @Test public void waitsForTheOriginalScreenWithoutRepeatingThePress() {
        record Press(String view, String layer, String role, String label, long budget) {}
        long extended = SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS;
        var policy = AlphaSuitePolicy.defaults();
        for (var press : List.of(
            new Press("Slack", "slack-list-unreachable", "button", "Try again", extended),
            new Press("Telegram", "telegram-list-unreachable", "button", "Try again", extended),
            new Press("Notes", "notes-list-unavailable", "button", "Reconnect", extended),
            new Press("Messages", "messages-list", "toggle", "All", extended),
            new Press("Messages", "messages-list", "toggle", "Unread", extended),
            new Press("Messages", "messages-search", "toggle", "All", extended),
            new Press("Messages", "messages-search", "toggle", "Unread", extended),
            new Press("Messages", "messages-search", "field", "Search conversations", DEADLINE),
            new Press("Calendar", "calendar-day", "button", "Schedule view", extended),
            new Press("Calendar", "calendar-day", "button", "Day view", extended),
            new Press("Calendar", "calendar-date", "button", "Today", extended),
            new Press("Calendar", "calendar-date", "button", "Search events", extended),
            new Press("Calendar", "calendar-date", "button", "Refresh calendar", extended),
            new Press("Calendar", "calendar-date", "toggle", "Schedule", extended),
            new Press("Calendar", "calendar-date", "toggle", "Day", extended),
            new Press("Calendar", "calendar-day", "button", "Today", DEADLINE),
            new Press("Calendar", "calendar-search", "field", "Search events", DEADLINE),
            new Press("Reminders", "reminders-lists", "field", "Search reminders", extended),
            new Press("Reminders", "reminders-search", "field", "Search reminders", extended),
            new Press("Reminders", "reminders-search", "button", "Clear", extended),
            new Press("Reminders", "reminders-lists", "button", "Clear", extended),
            new Press("Reminders", "reminders-search", "button", "New reminder", DEADLINE),
            new Press("Reminders", "reminders-task-draft", "toggle", "Today", extended),
            new Press("Reminders", "reminders-task-draft", "toggle", "Tomorrow", extended),
            new Press("Reminders", "reminders-task-draft", "toggle", "Next week", extended),
            new Press("Reminders", "reminders-task-draft", "toggle", "Morning (9 AM)", extended),
            new Press("Reminders", "reminders-task-draft", "toggle", "Afternoon (1 PM)", extended),
            new Press("Reminders", "reminders-task-draft", "toggle", "Evening (6 PM)", extended),
            new Press("Reminders", "reminders-task-draft", "field", "Title", DEADLINE)
        )) {
            var app = policy.ruleForView(press.view());
            boolean notes = "Notes".equals(press.view());
            var profile = new SuiteScreenObservation.Profile(app, notes ? SuiteScreenObservation.ACTION : SuiteScreenObservation.APP_ACTION);
            String selectedFilter = "Messages".equals(press.view()) && "toggle".equals(press.role())
                ? ",{\"role\":\"toggle\",\"label\":\"%s\"}".formatted("Unread".equals(press.label()) ? "All" : "Unread") : "";
            var offer = SuiteScreenObservation.offer(profile, """
                {"protocol":"ai.alphacompute.screen.v1","view":"%s","layer":"%s","revision":1,
                 "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"%s","label":"%s"}%s]}
                """.formatted(app.id(), press.layer(), press.role(), press.label(), selectedFilter));
            assertNotNull(press.toString(), offer);
            var control = offer.controls().getFirst();
            assertNotNull(control.id());
            assertNull(SuiteScreenObservation.ownerReviewConsequence(profile, offer.layer(), control.role(), control.label()));
            assertReadback(profile, offer, control, press.budget());
        }
        var notes = new SuiteScreenObservation.Profile(policy.ruleForView("Notes"), SuiteScreenObservation.ACTION);
        var checklist = SuiteScreenObservation.offer(notes, """
            {"protocol":"ai.alphacompute.screen.v1","view":"notes","layer":"notes-checklist-draft","revision":2,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1","role":"field","label":"Title","consequence":"outward"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"field","label":"Item","consequence":"outward"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"field","label":"Item (2)","consequence":"outward"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","role":"field","label":"New item"}]}
            """);
        for (var field : checklist.controls()) assertReadback(notes, checklist, field, extended);
        var files = new SuiteScreenObservation.Profile(policy.ruleForView("Files"), SuiteScreenObservation.APP_ACTION);
        var folder = SuiteScreenObservation.offer(files, """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-destination-folder-draft","revision":3,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c1","role":"field","label":"Name"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Cancel"}]}
            """);
        for (var control : folder.controls()) assertReadback(files, folder, control, extended);
    }

    private static void assertReadback(SuiteScreenObservation.Profile profile, SuiteScreenObservation.Offer offer,
        SuiteScreenObservation.Control control, long budget) {
        var app = profile.app();
        boolean reviewed = control.consequence() != null;
        var other = new SuiteScreenObservation.Profile(app, SuiteScreenObservation.APP_ACTION.equals(profile.carrier())
            ? SuiteScreenObservation.ACTION : SuiteScreenObservation.APP_ACTION);
        assertFalse(SuiteScreenObservation.needsActionFocus(profile, offer.layer(), control.role(), control.label()));
        long expiry = AlphaBaseActivity.screenReadbackDuration(profile, offer, control, false, reviewed);
        assertEquals(control.label(), budget, expiry);
        assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(other, offer, control, false, reviewed));
        if (expiry == DEADLINE) return;
        var otherPackage = new AlphaSuitePolicy.AppRule(app.id(), app.view(), app.surface(), "com.example." + app.id(),
            app.agentRoutePrefixes(), app.cloudRoutePrefixes(), app.secureStoreSlots(), app.imageOnly());
        var mislabeled = new SuiteScreenObservation.Profile(otherPackage, profile.carrier());
        assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(mislabeled, offer, control, false, reviewed));
        for (boolean sameVisit : List.of(true, false)) {
            var pending = new WebViewBoundary();
            pending.start(expiry);
            pending.respond(0, "\"pending\"");
            while (pending.scheduled != null && pending.now < 1_800) pending.nextPoll();
            pending.current = sameVisit;
            pending.respond(pending.calls.size() - 1, "\"applied\"");
            assertEquals(List.of(sameVisit ? "applied" : "uncertain"), pending.replies);
            assertEquals(1, pending.scripts().stream().filter(DISPATCH::equals).count());
        }
        var late = new WebViewBoundary();
        late.start(expiry);
        late.now = expiry;
        late.respond(0, "\"applied\"");
        assertEquals(List.of("uncertain"), late.replies);
    }

    @Test public void waitsForTheOriginalBrowserPageToConfirmAnEditorPressWithoutRepeatingIt() {
        var browser = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Browser"), SuiteScreenObservation.APP_ACTION);
        var other = new SuiteScreenObservation.Profile(browser.app(), SuiteScreenObservation.ACTION);
        record Press(String layer, String label) {}
        for (var press : List.of(
            new Press("browser-menu", "Find in page"), new Press("browser-find", "Close find in page"),
            new Press("browser-page", "Edit address"), new Press("browser-failed", "Edit address"),
            new Press("browser-loaded-address", "Clear address"), new Press("browser-loaded-address", "Cancel editing")
        )) {
            var offer = SuiteScreenObservation.offer(browser, """
                {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"%s","revision":1,
                 "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"%s"}]}
                """.formatted(press.layer(), press.label()));
            var control = offer.controls().getFirst();
            long expiry = AlphaBaseActivity.screenReadbackDuration(browser, offer, control, false, false);
            assertEquals(SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS, expiry);
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(other, offer, control, false, false));
            assertFalse(SuiteScreenObservation.changesPageAddressEditor(browser, "browser-address", "button", press.label()));
            assertFalse(SuiteScreenObservation.changesPageAddressEditor(browser, press.layer(), "field", press.label()));
            assertFalse(SuiteScreenObservation.changesBrowserFindBar(browser, "browser-page", "button", press.label()));
            assertFalse(SuiteScreenObservation.changesBrowserFindBar(browser, press.layer(), "field", press.label()));
            for (boolean samePage : List.of(true, false)) {
                var pending = new WebViewBoundary();
                pending.start(expiry);
                pending.respond(0, "\"pending\"");
                while (pending.scheduled != null && pending.now < 1_800) pending.nextPoll();
                pending.current = samePage;
                pending.respond(pending.calls.size() - 1, "\"applied\"");
                assertEquals(List.of(samePage ? "applied" : "uncertain"), pending.replies);
                assertEquals(1, pending.scripts().stream().filter(DISPATCH::equals).count());
            }
            var late = new WebViewBoundary();
            late.start(expiry);
            late.now = expiry;
            late.respond(0, "\"applied\"");
            assertEquals(List.of("uncertain"), late.replies);
        }
    }

    // spec/app/clock/world.md, "Story: Track times around the world"
    @Test public void waitsForTheOriginalClockPanelWithoutRepeatingThePress() {
        var clock = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Clock"), SuiteScreenObservation.APP_ACTION);
        var offer = SuiteScreenObservation.offer(clock, """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-world","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Add city"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","role":"button","label":"Clock options"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"City options in position 1"}]}
            """);
        var add = offer.controls().getFirst();
        var options = offer.controls().get(1);
        long expiry = AlphaBaseActivity.screenReadbackDuration(clock, offer, add, false, false);
        assertEquals(SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS, expiry);
        assertEquals(expiry, AlphaBaseActivity.screenReadbackDuration(clock, offer, options, false, false));
        assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(clock, offer, offer.controls().getLast(), false, false));
        var otherCarrier = new SuiteScreenObservation.Profile(clock.app(), SuiteScreenObservation.ACTION);
        var otherApp = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Browser"), clock.carrier());
        for (var other : List.of(otherCarrier, otherApp)) {
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(other, offer, add, false, false));
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(other, offer, options, false, false));
        }
        assertFalse(SuiteScreenObservation.opensClockCityPicker(clock, "clock-add-city", "button", "Add city"));
        assertFalse(SuiteScreenObservation.opensClockCityPicker(clock, "clock-world", "field", "Add city"));
        for (boolean current : List.of(true, false)) {
            var pending = new WebViewBoundary();
            pending.start(expiry);
            pending.respond(0, "\"pending\"");
            while (pending.scheduled != null && pending.now < 1_800) pending.nextPoll();
            pending.current = current;
            pending.respond(pending.calls.size() - 1, "\"applied\"");
            assertEquals(List.of(current ? "applied" : "uncertain"), pending.replies);
            assertEquals(1, pending.scripts().stream().filter(DISPATCH::equals).count());
        }
        var late = new WebViewBoundary();
        late.start(expiry);
        late.now = expiry;
        late.respond(0, "\"applied\"");
        assertEquals(List.of("uncertain"), late.replies);
    }

    // spec/app/maps/index.md, "The sheet can be raised or lowered in search, on a place and on directions"
    @Test public void mapsSearchAndResizeWaitForTheDestinationWithoutRepeatingThePress() {
        var maps = new SuiteScreenObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Maps"), SuiteScreenObservation.APP_ACTION);
        var other = new SuiteScreenObservation.Profile(maps.app(), SuiteScreenObservation.ACTION);
        record Sheet(String layer, String button, String ordinary) {}
        for (var sheet : List.of(
            new Sheet("maps-place", "Resize place sheet", "Close place"),
            new Sheet("maps-directions", "Resize directions sheet", "Steps"),
            new Sheet("maps-directions", "Back to place", "Steps"),
            new Sheet("maps-search", "Raise the search", "Clear search"),
            new Sheet("maps-search", "Gas", "Back"),
            new Sheet("maps-browse", "Recenter", "Map credits"),
            new Sheet("maps-browse", "Search", "Map credits"),
            new Sheet("maps-search", "Recenter", "Back"),
            new Sheet("maps-search", "Open result in position 2", "Clear search")
        )) {
            String layer = sheet.layer();
            String button = sheet.button();
            var offer = SuiteScreenObservation.offer(maps, """
                {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"%s","revision":1,
                 "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"%s"},
                             {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"%s"}]}
                """.formatted(layer, button, sheet.ordinary()));
            long expiry = AlphaBaseActivity.screenReadbackDuration(maps, offer, offer.controls().getFirst(), false, false);
            assertEquals(SuiteScreenObservation.FOCUSED_ACTION_LIMIT_MS, expiry);
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(maps, offer, offer.controls().getLast(), false, false));
            assertFalse(SuiteScreenObservation.waitsForMapsSheet(other, layer, "button", button));
            assertFalse(SuiteScreenObservation.waitsForMapsSheet(maps, layer, "field", button));
            assertEquals("Recenter".equals(button) || "Search".equals(button), SuiteScreenObservation.waitsForMapsSheet(maps, "maps-browse", "button", button));
            assertFalse(SuiteScreenObservation.waitsForMapsSheet(maps, "maps-credits", "button", button));
            var pending = new WebViewBoundary();
            pending.start(expiry);
            pending.respond(0, "\"pending\"");
            while (pending.scheduled != null && pending.now < 1_800) pending.nextPoll();
            pending.respond(pending.calls.size() - 1, "\"applied\"");
            assertEquals(List.of("applied"), pending.replies);
            assertEquals(1, pending.scripts().stream().filter(DISPATCH::equals).count());
            var late = new WebViewBoundary();
            late.start(expiry);
            late.now = expiry;
            late.respond(0, "\"applied\"");
            assertEquals(List.of("uncertain"), late.replies);
        }
    }

    private static final class WebViewBoundary {
        private record Evaluation(String javascript, Consumer<String> callback) {}

        private final List<Evaluation> calls = new ArrayList<>();
        private final List<String> replies = new ArrayList<>();
        private boolean current = true;
        private long now;
        private long when;
        private Runnable scheduled;

        void start() {
            start(DEADLINE);
        }

        void start(long expiry) {
            var clock = new SuiteScreenResult.Schedule(() -> now, (task, at) -> {
                scheduled = task;
                when = at;
            }, task -> {
                if (scheduled == task) scheduled = null;
            });
            SuiteScreenResult.waitFor(DISPATCH, STATUS, expiry, clock, () -> current,
                (javascript, callback) -> calls.add(new Evaluation(javascript, callback)), replies::add);
        }

        List<String> scripts() {
            return calls.stream().map(Evaluation::javascript).toList();
        }

        void respond(int index, String result) {
            calls.get(index).callback().accept(result);
        }

        void nextPoll() {
            var next = scheduled;
            scheduled = null;
            now = when;
            next.run();
        }
    }
}
