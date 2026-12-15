// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.ThinNotesObservation;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.Test;

public final class ThinScreenResultTest {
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
        long focusWait = ThinNotesObservation.FOCUSED_ACTION_LIMIT_MS - 200;
        long playbackDeadline = focusWait + ThinNotesObservation.MEDIA_START_READBACK_LIMIT_MS;
        var playback = new WebViewBoundary();
        playback.now = focusWait;
        playback.start(playbackDeadline);
        playback.respond(0, "\"pending\"");
        while (playback.now < ThinNotesObservation.FOCUSED_ACTION_LIMIT_MS + 1_000) {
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
        var profile = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Wallet"), ThinNotesObservation.APP_ACTION);
        var offer = ThinNotesObservation.offer(profile, """
            {"protocol":"ai.alphacompute.screen.v1","view":"wallet","layer":"wallet-add-pass","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"field","label":"Pass title"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","role":"field","label":"Issuer"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5","role":"field","label":"Subtitle"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"Close add pass"}]}
            """);
        for (var field : offer.controls().subList(0, 3)) {
            boolean needsFocus = ThinNotesObservation.needsActionFocus(profile, offer.layer(), field.role(), field.label());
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
        var profile = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Files"), ThinNotesObservation.APP_ACTION);
        var offer = ThinNotesObservation.offer(profile, """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-copy-to","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Parent folder"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"Cancel"}]}
            """);
        var library = ThinNotesObservation.offer(profile, """
            {"protocol":"ai.alphacompute.screen.v1","view":"files","layer":"files-library","revision":2,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"All files"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"Files tools"}]}
            """);
        for (var screen : List.of(offer, library)) {
            var retained = new WebViewBoundary();
            retained.start(AlphaBaseActivity.screenReadbackDuration(profile, screen, screen.controls().getFirst(), false, false));
            retained.respond(0, "\"pending\"");
            while (retained.scheduled != null && retained.now < 1_800) retained.nextPoll();
            retained.respond(retained.calls.size() - 1, "\"applied\"");
            assertEquals(List.of("applied"), retained.replies);
            assertEquals(1, retained.scripts().stream().filter(DISPATCH::equals).count());
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(profile, screen, screen.controls().getLast(), false, false));
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void backFromMailResultsWaitsForTheMailboxWithoutRepeatingThePress() {
        var inbox = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Inbox"), ThinNotesObservation.APP_ACTION);
        var offer = ThinNotesObservation.offer(inbox, """
            {"protocol":"ai.alphacompute.screen.v1","view":"inbox","layer":"inbox-search","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Back to inbox"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"field","label":"Search mail"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c4","role":"button","label":"Clear search"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c5","role":"button","label":"Open email in position 4","consequence":"destructive"}]}
            """);
        for (var button : List.of(offer.controls().getFirst(), offer.controls().get(2), offer.controls().getLast())) {
            var pending = new WebViewBoundary();
            pending.start(AlphaBaseActivity.screenReadbackDuration(inbox, offer, button, false, button.consequence() != null));
            pending.respond(0, "\"pending\"");
            while (pending.scheduled != null && pending.now < 1_800) pending.nextPoll();
            pending.respond(pending.calls.size() - 1, "\"applied\"");
            assertEquals(List.of("applied"), pending.replies);
            assertEquals(1, pending.scripts().stream().filter(DISPATCH::equals).count());
        }
    }

    @Test public void waitsForTheOriginalBrowserPageToConfirmAnEditorPressWithoutRepeatingIt() {
        var browser = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Browser"), ThinNotesObservation.APP_ACTION);
        var other = new ThinNotesObservation.Profile(browser.app(), ThinNotesObservation.ACTION);
        record Press(String layer, String label) {}
        for (var press : List.of(
            new Press("browser-menu", "Find in page"), new Press("browser-find", "Close find in page"),
            new Press("browser-page", "Edit address"), new Press("browser-failed", "Edit address"),
            new Press("browser-loaded-address", "Clear address"), new Press("browser-loaded-address", "Cancel editing")
        )) {
            var offer = ThinNotesObservation.offer(browser, """
                {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"%s","revision":1,
                 "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"%s"}]}
                """.formatted(press.layer(), press.label()));
            var control = offer.controls().getFirst();
            long expiry = AlphaBaseActivity.screenReadbackDuration(browser, offer, control, false, false);
            assertEquals(ThinNotesObservation.FOCUSED_ACTION_LIMIT_MS, expiry);
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(other, offer, control, false, false));
            assertFalse(ThinNotesObservation.changesPageAddressEditor(browser, "browser-address", "button", press.label()));
            assertFalse(ThinNotesObservation.changesPageAddressEditor(browser, press.layer(), "field", press.label()));
            assertFalse(ThinNotesObservation.changesBrowserFindBar(browser, "browser-page", "button", press.label()));
            assertFalse(ThinNotesObservation.changesBrowserFindBar(browser, press.layer(), "field", press.label()));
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
    @Test public void waitsForTheOriginalAddCitySheetWithoutRepeatingThePress() {
        var clock = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Clock"), ThinNotesObservation.APP_ACTION);
        var offer = ThinNotesObservation.offer(clock, """
            {"protocol":"ai.alphacompute.screen.v1","view":"clock","layer":"clock-world","revision":1,
             "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"Add city"},
                         {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"City options in position 1"}]}
            """);
        var add = offer.controls().getFirst();
        long expiry = AlphaBaseActivity.screenReadbackDuration(clock, offer, add, false, false);
        assertEquals(ThinNotesObservation.FOCUSED_ACTION_LIMIT_MS, expiry);
        assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(clock, offer, offer.controls().getLast(), false, false));
        var otherCarrier = new ThinNotesObservation.Profile(clock.app(), ThinNotesObservation.ACTION);
        var otherApp = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Browser"), clock.carrier());
        for (var other : List.of(otherCarrier, otherApp)) {
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(other, offer, add, false, false));
        }
        assertFalse(ThinNotesObservation.opensClockCityPicker(clock, "clock-add-city", "button", "Add city"));
        assertFalse(ThinNotesObservation.opensClockCityPicker(clock, "clock-world", "field", "Add city"));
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
        var maps = new ThinNotesObservation.Profile(AlphaSuitePolicy.defaults().ruleForView("Maps"), ThinNotesObservation.APP_ACTION);
        var other = new ThinNotesObservation.Profile(maps.app(), ThinNotesObservation.ACTION);
        record Sheet(String layer, String button, String ordinary) {}
        for (var sheet : List.of(
            new Sheet("maps-place", "Resize place sheet", "Close place"),
            new Sheet("maps-directions", "Resize directions sheet", "Steps"),
            new Sheet("maps-search", "Raise the search", "Clear search"),
            new Sheet("maps-search", "Gas", "Back"),
            new Sheet("maps-browse", "Recenter", "Map credits"),
            new Sheet("maps-browse", "Search", "Map credits"),
            new Sheet("maps-search", "Recenter", "Back"),
            new Sheet("maps-search", "Open result in position 2", "Clear search")
        )) {
            String layer = sheet.layer();
            String button = sheet.button();
            var offer = ThinNotesObservation.offer(maps, """
                {"protocol":"ai.alphacompute.screen.v1","view":"maps","layer":"%s","revision":1,
                 "controls":[{"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c2","role":"button","label":"%s"},
                             {"id":"c54c40df-7eb4-4cfe-ad11-6095294b63c3","role":"button","label":"%s"}]}
                """.formatted(layer, button, sheet.ordinary()));
            long expiry = AlphaBaseActivity.screenReadbackDuration(maps, offer, offer.controls().getFirst(), false, false);
            assertEquals(ThinNotesObservation.FOCUSED_ACTION_LIMIT_MS, expiry);
            assertEquals(DEADLINE, AlphaBaseActivity.screenReadbackDuration(maps, offer, offer.controls().getLast(), false, false));
            assertFalse(ThinNotesObservation.waitsForMapsSheet(other, layer, "button", button));
            assertFalse(ThinNotesObservation.waitsForMapsSheet(maps, layer, "field", button));
            assertEquals("Recenter".equals(button) || "Search".equals(button), ThinNotesObservation.waitsForMapsSheet(maps, "maps-browse", "button", button));
            assertFalse(ThinNotesObservation.waitsForMapsSheet(maps, "maps-credits", "button", button));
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
            var clock = new ThinScreenResult.Schedule(() -> now, (task, at) -> {
                scheduled = task;
                when = at;
            }, task -> {
                if (scheduled == task) scheduled = null;
            });
            ThinScreenResult.waitFor(DISPATCH, STATUS, expiry, clock, () -> current,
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
