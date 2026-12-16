package ai.alphacompute.nativeapp.common.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaSplashThemeTest {
    private fun findAndroidRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "alpha-native/native-ui/src/main/res/drawable/ic_alpha_splash_starburst.xml")
            if (candidate.isFile) return dir
            val direct = File(dir, "native-ui/src/main/res/drawable/ic_alpha_splash_starburst.xml")
            if (direct.isFile) return checkNotNull(dir.parentFile)
            dir = dir.parentFile
        }
        error("Could not locate android root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun splashStarburstDrawableMatchesCanonicalAlphaComputeMarkAndSafeMaskBounds() {
        val androidRoot = findAndroidRoot()
        val canonicalXml = File(androidRoot, "app/src/main/res/drawable-v26/app_icon_foreground.xml").readText()
        val canonicalPath = Regex("""android:pathData="(M0 9\.59625[^"]+)"""").find(canonicalXml)?.groupValues?.get(1)
        assertNotNull("Canonical Alpha Compute starburst path missing", canonicalPath)

        val splashXml = File(
            androidRoot,
            "alpha-native/native-ui/src/main/res/drawable/ic_alpha_splash_starburst.xml",
        ).readText()
        assertTrue(splashXml.contains("""android:width="288dp""""))
        assertTrue(splashXml.contains("""android:height="288dp""""))
        assertTrue(splashXml.contains("""android:viewportWidth="200""""))
        assertTrue(splashXml.contains("""android:viewportHeight="200""""))
        assertTrue(splashXml.contains("""android:translateX="62""""))
        assertTrue(splashXml.contains("""android:translateY="62""""))
        assertTrue(splashXml.contains("""android:scaleX="0.38""""))
        assertTrue(splashXml.contains("""android:scaleY="0.38""""))
        assertTrue(splashXml.contains("""android:fillColor="#FFFFFFFF""""))
        assertTrue(splashXml.contains("""android:fillType="evenOdd""""))
        assertTrue(splashXml.contains("""android:pathData="@string/alpha_native_starburst_path""""))
        val contours = File(androidRoot, "alpha-native/native-ui/src/main/res/values/alpha_starburst.xml").readText()
        assertTrue(contours.contains("""<string name="alpha_native_starburst_path" translatable="false">$canonicalPath</string>"""))
    }

    @Test
    fun commonAndSettingsThemesUsePureOledBlackWithApi31StarburstSplashAndNoNightShadowing() {
        val androidRoot = findAndroidRoot()
        val commonRes = File(androidRoot, "alpha-native/alpha-apps/common/src/main/res")
        val settingsRes = File(androidRoot, "alpha-native/alpha-os-settings/src/main/res")

        val commonValues = File(commonRes, "values/themes.xml").readText()
        val commonNight = File(commonRes, "values-night/themes.xml").readText()
        val commonV31 = File(commonRes, "values-v31/themes.xml").readText()
        val settingsValues = File(settingsRes, "values/themes.xml").readText()
        val settingsNight = File(settingsRes, "values-night/themes.xml").readText()

        assertTrue(commonValues.contains("""<style name="Base.Theme.AlphaNativeApp" parent="android:Theme.Material.NoActionBar">"""))
        assertTrue(commonValues.contains("""<item name="android:windowBackground">#FF000000</item>"""))
        assertTrue(commonValues.contains("""<style name="Theme.AlphaNativeApp" parent="Base.Theme.AlphaNativeApp" />"""))
        assertFalse(commonValues.contains("Light"))
        assertFalse(commonValues.contains("#FFFAF9FD"))

        assertEquals(
            true,
            commonNight.contains("""<style name="Theme.AlphaNativeApp" parent="Base.Theme.AlphaNativeApp" />"""),
        )
        assertFalse(commonNight.contains("Base.Theme.AlphaNativeApp\" parent="))
        assertFalse(commonNight.contains("#FF121316"))

        assertTrue(commonV31.contains("""<style name="Base.Theme.AlphaNativeApp" parent="android:Theme.Material.NoActionBar">"""))
        assertTrue(commonV31.contains("""<item name="android:windowBackground">#FF000000</item>"""))
        assertTrue(commonV31.contains("""<item name="android:windowSplashScreenBackground">#FF000000</item>"""))
        assertTrue(commonV31.contains("""<item name="android:windowSplashScreenAnimatedIcon">@drawable/ic_alpha_splash_starburst</item>"""))

        for (settingsXml in listOf(settingsValues, settingsNight)) {
            assertTrue(settingsXml.contains("""<style name="Theme.AlphaOsSettings" parent="Theme.AlphaNativeApp" />"""))
            assertFalse(settingsXml.contains("Light"))
        }
    }
}
