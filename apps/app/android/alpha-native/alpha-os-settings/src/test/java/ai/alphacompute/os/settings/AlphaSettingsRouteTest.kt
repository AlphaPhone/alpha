package ai.alphacompute.os.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AlphaSettingsRouteTest {
    @Test
    fun routeNormalizationHandlesAllFiveNativeScreensAndFallback() {
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize(null))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize(""))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize("unknown"))
        assertEquals(AlphaSettingsRoute.HUB, AlphaSettingsRoute.normalize("HUB"))
        assertEquals(AlphaSettingsRoute.PHONE_USE, AlphaSettingsRoute.normalize("phone-use"))
        assertEquals(AlphaSettingsRoute.NOTIFICATIONS, AlphaSettingsRoute.normalize("Notifications"))
        assertEquals(AlphaSettingsRoute.SANDBOXED_PLAY, AlphaSettingsRoute.normalize("sandboxed-play"))
        assertEquals(AlphaSettingsRoute.THEMES, AlphaSettingsRoute.normalize(" themes "))
    }
}
