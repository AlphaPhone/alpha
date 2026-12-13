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
}
