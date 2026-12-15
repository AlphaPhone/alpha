package ai.alphacompute.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;
import java.time.LocalTime;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaCalendarDeleteTest {
    @Test
    public void parsesValidNamedDeletePayloads() {
        AlphaCalendarDelete byName = AlphaCalendarDelete.parse(
            "{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\"}"
        );
        assertNotNull(byName);
        assertEquals("Dentist", byName.name());
        assertNull(byName.date());
        assertNull(byName.time());

        AlphaCalendarDelete dated = AlphaCalendarDelete.parse(
            "{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\",\"date\":\"2026-12-15\",\"time\":\"18:00\"}"
        );
        assertNotNull(dated);
        assertEquals("Dentist", dated.name());
        assertEquals(LocalDate.of(2026, 12, 15), dated.date());
        assertEquals(LocalTime.of(18, 0), dated.time());
        assertNotNull(AlphaCalendarDelete.parse(dated.payload()));
    }

    @Test
    public void rejectsInvalidActionOrFields() {
        assertNull(AlphaCalendarDelete.parse(null));
        assertNull(AlphaCalendarDelete.parse("{\"type\":\"calendar_named\",\"action\":\"read\",\"name\":\"Dentist\"}"));
        assertNull(AlphaCalendarDelete.parse("{\"type\":\"calendar_named\",\"action\":\"update\",\"name\":\"Dentist\"}"));
        assertNull(AlphaCalendarDelete.parse("{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"   \"}"));
        assertNull(AlphaCalendarDelete.parse("{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\",\"extra\":1}"));
        assertNull(AlphaCalendarDelete.parse("{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\",\"date\":\"2026-02-30\"}"));
        assertNull(AlphaCalendarDelete.parse("{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\",\"time\":\"25:00\"}"));
    }

    @Test
    public void validatesNoMatchAndOwnerChosenReceipts() throws Exception {
        AlphaCalendarDelete req = AlphaCalendarDelete.parse(
            "{\"type\":\"calendar_named\",\"action\":\"delete\",\"name\":\"Dentist\"}"
        );
        assertNotNull(req);

        String noMatch = req.noMatchResult();
        JSONObject parsedNoMatch = req.checkedResult(noMatch);
        assertNotNull(parsedNoMatch);
        assertEquals("no-match", parsedNoMatch.getString("basis"));

        String sourceRev = AlphaCalendarDelete.sha256Hex("src");
        String eventRev = AlphaCalendarDelete.sha256Hex("ev");
        String chosen = req.ownerChosenResult("device-local", sourceRev, "local-ev-1", eventRev);
        assertNotNull(chosen);
        JSONObject parsedChosen = req.checkedResult(chosen);
        assertNotNull(parsedChosen);
        assertEquals("owner-chosen", parsedChosen.getString("basis"));
        assertEquals("calendar_delete", parsedChosen.getJSONObject("operation").getString("type"));
        assertEquals("local-ev-1", parsedChosen.getJSONObject("record").getString("eventId"));

        // Mismatched name or tampered record/revision must be rejected.
        JSONObject wrongName = new JSONObject(noMatch).put("name", "Other");
        assertNull(req.checkedResult(wrongName.toString()));

        JSONObject tamperedRecord = new JSONObject(chosen);
        tamperedRecord.getJSONObject("record").put("eventId", "local-ev-2");
        assertNull(req.checkedResult(tamperedRecord.toString()));

        assertNull(req.ownerChosenResult("bad space", sourceRev, "local-ev-1", eventRev));
        assertNull(req.ownerChosenResult("device-local", "not-hex", "local-ev-1", eventRev));

        String safe = AlphaCalendarDelete.safeIdentifier("cal", "bad id with spaces");
        assertTrue(AlphaCalendarDelete.isValidIdentifier(safe));
    }
}
