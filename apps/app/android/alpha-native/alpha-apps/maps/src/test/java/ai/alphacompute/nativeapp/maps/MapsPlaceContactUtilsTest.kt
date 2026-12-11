package ai.alphacompute.nativeapp.maps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MapsPlaceContactUtilsTest {

    @Test
    fun sanitizeWebsiteUrlAllowsOnlySafeHttpAndHttpsAndRejectsDangerousSchemes() {
        assertEquals(
            "https://bluebottlecoffee.com/us/eng/cafes",
            MapsPlaceContactUtils.sanitizeWebsiteUrl("  https://bluebottlecoffee.com/us/eng/cafes  "),
        )
        assertEquals(
            "http://example.org/menu",
            MapsPlaceContactUtils.sanitizeWebsiteUrl("http://example.org/menu"),
        )
        assertEquals(
            "bluebottlecoffee.com",
            MapsPlaceContactUtils.formatWebsiteHost("https://www.bluebottlecoffee.com/menu"),
        )

        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("javascript:alert(1)"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("file:///etc/passwd"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("data:text/html,<h1>x</h1>"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("intent://open#Intent;end"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("https://user:pass@example.com"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("https://localhost/admin"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl("https://example.com/has space"))
        assertNull(MapsPlaceContactUtils.sanitizeWebsiteUrl(""))
    }

    @Test
    fun sanitizeDialablePhoneAndOpeningHoursFormatCleanly() {
        assertEquals("+14155550199", MapsPlaceContactUtils.sanitizeDialablePhone("+1 (415) 555-0199"))
        assertEquals("4155550199", MapsPlaceContactUtils.sanitizeDialablePhone("415-555-0199"))
        assertNull(MapsPlaceContactUtils.sanitizeDialablePhone("12"))
        assertNull(MapsPlaceContactUtils.sanitizeDialablePhone("call us"))
        assertNull(MapsPlaceContactUtils.sanitizeDialablePhone(""))

        assertEquals(
            "Mon-Fri 7:00 AM - 6:00 PM",
            MapsPlaceContactUtils.formatOpeningHours("  Mon-Fri\n  7:00 AM - 6:00 PM  "),
        )
        assertNull(MapsPlaceContactUtils.formatOpeningHours("   "))
    }

    @Test
    fun cloudSearchResponsePreservesPhoneWebsiteAndOpeningHours() {
        val json = """
            {
              "providerId": "google",
              "attribution": "Alpha Cloud Maps",
              "places": [
                {
                  "id": "p-1",
                  "name": "Ferry Building",
                  "address": "1 Ferry Building, San Francisco, CA",
                  "coordinate": {"latitude": 37.7955, "longitude": -122.3937},
                  "categories": ["Market"],
                  "phone": "+1 415-983-8030",
                  "website": "https://www.ferrybuildingmarketplace.com",
                  "openingHours": "Daily 7:00 AM - 10:00 PM"
                }
              ]
            }
        """.trimIndent()
        val parsed = MapsJsonCodec.parseCloudSearchResponse(json)
        val place = parsed!!.places.single()
        assertEquals("+1 415-983-8030", place.phone)
        assertEquals("https://www.ferrybuildingmarketplace.com", place.website)
        assertEquals("Daily 7:00 AM - 10:00 PM", place.openingHours)
    }
}
