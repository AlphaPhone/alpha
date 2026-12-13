package ai.alphacompute.ipc;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

// spec/app/maps/index.md, "Story: Let the agent help with Maps"
public final class PlacePresentationTest {
    @Test public void resultsKeepTheStreetAndUnitWhileDetailsKeepTheFullLocation() {
        String address = "Market Cafe, 388, Market Street, Suite 4, Financial District, San Francisco, CA 94111, USA";
        assertAddress("Market Cafe", address, "388 Market Street, Suite 4",
            "388 Market Street, Suite 4, Financial District, San Francisco, CA 94111, USA");
        assertAddress("Roasters", "1, Ferry Building, Shop 46, San Francisco", "1 Ferry Building, Shop 46",
            "1 Ferry Building, Shop 46, San Francisco");
        assertAddress("Espresso", "Unit B, 11A, King St, London", "Unit B, 11A King St", "Unit B, 11A King St, London");
        assertAddress(null, "12, rue de Rivoli, Paris, France", "12 rue de Rivoli", "12 rue de Rivoli, Paris, France");
        assertAddress("Kaffee", "Schönhauser Allee 4, Berlin", "Schönhauser Allee 4", "Schönhauser Allee 4, Berlin");
        assertAddress(null, "東京都中央区銀座１丁目", "東京都中央区銀座１丁目", "東京都中央区銀座１丁目");
        assertAddress("Pier", "PIER, , Pier, 7 Embarcadero, SF", "7 Embarcadero", "7 Embarcadero, SF");
        assertEquals("Coffee near Ferry Building", PlacePresentation.searchTitle("coffee near Ferry Building", "Ferry Building"));
        assertEquals("Latte near LA", PlacePresentation.searchTitle("latte", "LA"));
    }

    @Test public void coordinatePairsStayTogetherAndMissingLabelsStayEmpty() {
        for (String point : new String[]{"37.79550, -122.39370", "-33.85,151.2", "37, -122"}) {
            assertAddress("Dropped Pin", point, point, point);
        }
        for (String empty : new String[]{null, "", "  ", ", ,", "market"}) {
            assertAddress("Market", empty, "", "");
        }
    }

    private static void assertAddress(String name, String raw, String street, String details) {
        assertEquals(street, PlacePresentation.shortAddress(name, raw));
        assertEquals(details, PlacePresentation.fullAddress(name, raw));
    }
}
