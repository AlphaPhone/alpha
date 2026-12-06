package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AlphaThemeOverlayController
import ai.alphacompute.nativeipc.InMemorySettingsPreferenceStore
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeSync
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlphaThemeProviderTest {
    @Test
    fun providerResolvesPersistedThemeFromSharedPrefsStoreWithMaterialYouFallback() {
        val prefs = InMemorySettingsPreferenceStore()
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeProvider.resolvePersistedThemeMode(prefs))

        prefs.putString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.TokyoNight.id)
        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeProvider.resolvePersistedThemeMode(prefs))

        prefs.putString(SettingsPreferenceStore.KEY_THEME_MODE, "corrupted-value")
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
    }

    @Test
    fun providerProjectionDefaultsToActiveThemeModeAndBuildsExpectedRowValues() {
        val defaultColumns = AlphaThemeProvider.resolveProjection(null)
        assertArrayEquals(arrayOf(AlphaThemeContract.COLUMN_THEME_MODE), defaultColumns)

        val defaultRow = AlphaThemeProvider.buildRowValues(defaultColumns, AlphaThemeMode.Gruvbox)
        assertEquals(1, defaultRow.size)
        assertEquals("gruvbox", defaultRow[0])

        val customColumns = AlphaThemeProvider.resolveProjection(
            arrayOf("unused_col", AlphaThemeContract.COLUMN_THEME_MODE),
        )
        val customRow = AlphaThemeProvider.buildRowValues(customColumns, AlphaThemeMode.Everforest)
        assertNull(customRow[0])
        assertEquals("everforest", customRow[1])
    }

    @Test
    fun overlayControllerPersistsAndNotifiesOnSuccessAndSkipsNotificationOnRollback() {
        val prefs = InMemorySettingsPreferenceStore()
        val notified = mutableListOf<AlphaThemeMode>()
        var failPackage: String? = null

        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported(): Boolean = true

            override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean =
                overlayPackage != failPackage
        }

        val controller = AlphaThemeOverlayController(
            backend = backend,
            prefs = prefs,
            phase1Bridge = null,
            onThemeChanged = { mode -> notified.add(mode) },
        )

        val reader = AlphaThemeSync.ThemeModeReader {
            AlphaThemeProvider.resolvePersistedThemeMode(prefs).id
        }

        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeSync.readActiveThemeMode(reader))

        controller.selectTheme(AlphaThemeMode.TokyoNight)
        assertEquals(listOf(AlphaThemeMode.TokyoNight), notified)
        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeSync.readActiveThemeMode(reader))

        failPackage = "ai.alphacompute.alpha.theme.gruvbox.launcher3"
        controller.selectTheme(AlphaThemeMode.Gruvbox)
        assertEquals(listOf(AlphaThemeMode.TokyoNight), notified)
        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeSync.readActiveThemeMode(reader))

        failPackage = null
        controller.selectTheme(AlphaThemeMode.MaterialYou)
        assertEquals(listOf(AlphaThemeMode.TokyoNight, AlphaThemeMode.MaterialYou), notified)
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeSync.readActiveThemeMode(reader))
    }
}
