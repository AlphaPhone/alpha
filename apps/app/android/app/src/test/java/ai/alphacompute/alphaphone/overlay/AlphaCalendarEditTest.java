// spec/app/calendar/sharing.md, "A change the owner asked for opens the one event they pointed at in its form, and otherwise says why not"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarDayEvent;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.CalendarEditLocalOperation;
import ai.alphacompute.alphaphone.overlay.AlphaHeadlessDeviceActionClient.MatchedCalendarInstance;
import java.time.ZoneId;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaCalendarEditTest {
    private static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");
    private static final CalendarDayEvent ORIGINAL = new CalendarDayEvent(
        "Maple", "2026-12-14T01:00:00.000Z", "2026-12-14T01:15:00.000Z", false);
    private static final MatchedCalendarInstance MATCH = new MatchedCalendarInstance(42, ORIGINAL, true);
    private static final CalendarEditLocalOperation MOVE = new CalendarEditLocalOperation(
        "Maple", "2026-12-13", "17:00", null, null, "18:00", null, null, null);

    @Test public void onlyTheMatchingVisibleDraftCanConfirmAnEdit() throws Exception {
        var payload = new JSONObject(AlphaCalendarEdit.payload(MATCH, MOVE));
        assertEquals("42", payload.get("eventId"));
        assertEquals("edit-draft", payload.get("operation"));
        assertEquals(ORIGINAL.title(), payload.getJSONObject("original").get("title"));
        assertEquals(1, payload.getJSONObject("changes").length());
        assertEquals("18:00", payload.getJSONObject("changes").get("time"));
        var expected = AlphaCalendarEdit.expected(ORIGINAL, MOVE, ZONE);
        assertEquals("2026-12-14T02:00:00.000Z", expected.startIso());
        assertEquals("2026-12-14T02:15:00.000Z", expected.endIso());
        var view = new JSONObject().put("view", "calendar").put("eventId", "42").put("action", "edit-draft");
        var ok = view.put("shown", AlphaHeadlessDeviceActionClient.toDayEventJson(expected)).toString();
        var result = AlphaCalendarEdit.confirmed(MATCH, expected, ZONE, new ActionOpenReceipt(true, ok, null));
        assertEquals("opened", result.status());
        assertEquals(List.of(ORIGINAL), result.events());
        assertEquals(expected, result.shown());
        for (String wrong : List.of(ok.replace("42", "43"), ok.replace("edit-draft", "event"),
            ok.replace("02:15", "02:00"), ok.replace("Maple", "Other"), "{}", "bad",
            view.put("shown", AlphaHeadlessDeviceActionClient.toDayEventJson(ORIGINAL)).toString())) {
            var invalid = AlphaCalendarEdit.confirmed(MATCH, expected, ZONE, new ActionOpenReceipt(true, wrong, null));
            assertEquals("unconfirmed", invalid.status());
            assertNull(invalid.shown());
        }
        assertNull(AlphaCalendarEdit.confirmed(MATCH, expected, ZONE, null));
        assertEquals("draft-open", AlphaCalendarEdit.confirmed(MATCH, expected, ZONE,
            new ActionOpenReceipt(false, null, "CalendarDraftOpen")).status());
        assertEquals("unconfirmed", AlphaCalendarEdit.confirmed(MATCH, expected, ZONE,
            new ActionOpenReceipt(false, null, "Timeout")).status());
    }

    @Test public void exactMatchesWinEvenAfterFivePartialMatchesButDuplicatesRemainAmbiguous() {
        var matches = new AlphaCalendarEdit.Candidates(MOVE, ZONE, 5);
        for (int i = 1; i <= 9; i++) matches.consider(new MatchedCalendarInstance(i,
            new CalendarDayEvent("Maple " + i, ORIGINAL.startIso(), ORIGINAL.endIso(), false), true));
        assertEquals(5, matches.matches().size());
        matches.consider(MATCH);
        assertEquals(List.of(MATCH), matches.matches());
        matches.consider(new MatchedCalendarInstance(43, ORIGINAL, false));
        assertEquals(2, matches.matches().size());
        assertNull(AlphaCalendarEdit.payload(matches.matches().get(1), MOVE));
        var next = new CalendarDayEvent("Maple", "2026-12-15T01:00:00.000Z", "2026-12-15T01:15:00.000Z", false);
        var later = new MatchedCalendarInstance(44, next, true);
        var byName = new AlphaCalendarEdit.Candidates(new CalendarEditLocalOperation(
            "Maple", null, null, null, null, "19:00", null, null, null), ZONE, 5);
        byName.consider(later);
        byName.consider(MATCH);
        byName.consider(later);
        assertEquals(List.of(MATCH), byName.matches());
    }

    @Test public void anExplicitClearIsDifferentFromAnOmission() throws Exception {
        var query = new JSONObject().put("type", "calendar_edit_local")
            .put("event", new JSONObject().put("title", "Maple"));
        var changes = new JSONObject().put("location", "");
        var op = (CalendarEditLocalOperation) AlphaHeadlessDeviceActionClient.parseDeviceOperation(query.put("change", changes));
        assertNotNull(op);
        var fields = new JSONObject(AlphaCalendarEdit.payload(MATCH, op)).getJSONObject("changes");
        assertEquals("", fields.get("location"));
        assertFalse(fields.has("description"));
        assertTrue(AlphaCalendarEdit.validFields(query.getJSONObject("event"), changes));
        for (var invalid : List.of(new JSONObject(), new JSONObject().put("time", "30:50"),
                new JSONObject().put("title", " "), new JSONObject().put("date", "2026-02-29"),
                new JSONObject().put("durationMinutes", 2.5), new JSONObject().put("durationMinutes", "25"),
                new JSONObject().put("title", "a".repeat(501)), new JSONObject().put("save", true))) {
            assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(query.put("change", invalid)));
        }
        assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            query.put("change", changes).put("event", new JSONObject())));
    }

    @Test public void daylightSavingGapsAndOverlapsNeverInventAClockTime() {
        for (String[] pair : new String[][] {{"2027-03-14", "02:15"}, {"2027-11-07", "01:30"}}) {
            var change = new CalendarEditLocalOperation("Maple", null, null, null, pair[0], pair[1], null, null, null);
            assertNull(AlphaCalendarEdit.expected(ORIGINAL, change, ZONE));
        }
    }

    @Test public void blankRecurrenceColumnsStayEditableWhileNonBlankRecurrenceValuesStayReadOnly() {
        assertFalse(AlphaCalendarEdit.isRecurring(null, null, null, null));
        assertFalse(AlphaCalendarEdit.isRecurring("", "", "", ""));
        assertFalse(AlphaCalendarEdit.isRecurring("   ", "\t", " ", ""));
        assertTrue(AlphaCalendarEdit.isRecurring("FREQ=WEEKLY", null, null, null));
        assertTrue(AlphaCalendarEdit.isRecurring("", "20261215T090000Z", "", ""));
        assertTrue(AlphaCalendarEdit.isRecurring(null, null, "42", null));
        assertTrue(AlphaCalendarEdit.isRecurring(null, null, null, "sync-42"));
    }

    @Test public void onlyAnEmptyAmbiguousRefusalCanRequestOneFreshProviderLookup() throws Exception {
        var expected = AlphaCalendarEdit.expected(ORIGINAL, MOVE, ZONE);
        var ambiguous = new ActionOpenReceipt(false, null, "CalendarAmbiguous");
        var other = new MatchedCalendarInstance(43L, new CalendarDayEvent(
            "Maple", ORIGINAL.startIso(), "2026-12-14T01:30:00.000Z", false), false);
        var unrelated = new CalendarDayEvent("Unrelated", ORIGINAL.startIso(), ORIGINAL.endIso(), false);
        var supplied = new JSONObject().put("view", "calendar").put("action", "edit-draft")
            .put("events", new JSONArray().put(AlphaHeadlessDeviceActionClient.toDayEventJson(ORIGINAL))
                .put(AlphaHeadlessDeviceActionClient.toDayEventJson(unrelated))).toString();
        for (var refusal : List.of(
            new ActionOpenReceipt(false, supplied, "CalendarAmbiguous"),
            new ActionOpenReceipt(false, "", "CalendarAmbiguous"),
            new ActionOpenReceipt(true, null, "CalendarAmbiguous"),
            new ActionOpenReceipt(false, null, "Timeout"),
            new ActionOpenReceipt(false, supplied, "CalendarNoMatch")
        )) {
            var result = AlphaCalendarEdit.afterLaunch(MATCH, expected, ZONE, refusal, () -> true,
                () -> { throw new AssertionError("Unexpected provider lookup"); });
            assertEquals("unconfirmed", result.status());
            assertTrue(result.events().isEmpty());
            assertNull(result.shown());
        }

        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var result = AlphaCalendarEdit.afterLaunch(MATCH, expected, ZONE, ambiguous, () -> true, () -> {
            assertEquals(1, reads.incrementAndGet());
            var fresh = new AlphaCalendarEdit.Candidates(MOVE, ZONE, 5);
            fresh.consider(new MatchedCalendarInstance(45L, unrelated, true));
            fresh.consider(new MatchedCalendarInstance(46L, new CalendarDayEvent(
                "Maple", "2026-12-14T02:00:00.000Z", "2026-12-14T02:15:00.000Z", false), true));
            fresh.consider(MATCH);
            fresh.consider(other);
            return fresh;
        });
        assertEquals(1, reads.get());
        assertEquals("several", result.status());
        assertEquals(List.of(ORIGINAL, other.event()), result.events());
        assertNull(result.shown());
    }

    @Test public void missingChangedDuplicateOrRetiredMatchesNeverSupplyEvidence() {
        var expected = AlphaCalendarEdit.expected(ORIGINAL, MOVE, ZONE);
        var ambiguous = new ActionOpenReceipt(false, null, "CalendarAmbiguous");
        for (String failure : List.of("missing", "changed", "same-id", "one", "earlier", "denied", "lost", "retired", "unavailable")) {
            var live = new java.util.concurrent.atomic.AtomicBoolean(!failure.equals("retired"));
            var result = AlphaCalendarEdit.afterLaunch(MATCH, expected, ZONE, ambiguous, live::get, () -> {
                assertTrue(live.get());
                if (failure.equals("denied")) throw new SecurityException();
                if (failure.equals("unavailable")) return null;
                var fresh = new AlphaCalendarEdit.Candidates(MOVE, ZONE, 5);
                fresh.consider(switch (failure) {
                    case "missing" -> new MatchedCalendarInstance(44L, ORIGINAL, true);
                    case "changed" -> new MatchedCalendarInstance(42L, new CalendarDayEvent(
                        "Maple", ORIGINAL.startIso(), "2026-12-14T01:25:00.000Z", false), true);
                    default -> MATCH;
                });
                if (!failure.equals("one")) fresh.consider(switch (failure) {
                    case "same-id" -> MATCH;
                    case "earlier" -> new MatchedCalendarInstance(43L, new CalendarDayEvent(
                        "Maple", "2026-12-13T01:00:00.000Z", "2026-12-13T01:15:00.000Z", false), true);
                    default -> new MatchedCalendarInstance(43L, ORIGINAL, true);
                });
                if (failure.equals("lost")) live.set(false);
                return fresh;
            });
            assertEquals(failure, "unconfirmed", result.status());
            assertTrue(failure, result.events().isEmpty());
            assertNull(result.shown());
        }
    }
}
