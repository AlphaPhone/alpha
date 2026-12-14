package ai.alphacompute.nativeapp.common.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class AlphaTextScaleTest {
    @Test fun appScaleComposesWithAndroidAndIgnoresUnsupportedValues() {
        assertEquals(1.2f, alphaFontScale(1.2f, 100), 0.001f)
        assertEquals(1.38f, alphaFontScale(1.2f, 115), 0.001f)
        assertEquals(1.5f, alphaFontScale(1f, 150), 0.001f)
        assertEquals(0.75f, alphaFontScale(1f, 75), 0.001f)
        assertEquals(1f, alphaFontScale(1f, 85), 0.001f)
    }
}
