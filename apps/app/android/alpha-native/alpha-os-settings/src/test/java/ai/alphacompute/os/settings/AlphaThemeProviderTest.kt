package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AlphaThemeOverlayController
import ai.alphacompute.nativeipc.InMemorySettingsPreferenceStore
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeSync
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun providerResolvesSeeScreenEnabledDefaultTrueAndPersistsTogglesWithNotification() {
        val prefs = InMemorySettingsPreferenceStore()
        var notificationCount = 0

        assertTrue(AlphaThemeProvider.resolvePersistedSeeScreenEnabled(prefs))
        assertEquals(1, AlphaThemeProvider.seeScreenColumnValue(true))
        assertEquals(0, AlphaThemeProvider.seeScreenColumnValue(false))

        val disabled = AlphaThemeProvider.persistSeeScreenEnabled(
            prefs = prefs,
            enabled = false,
            onChanged = { notificationCount += 1 },
        )
        assertFalse(disabled)
        assertFalse(AlphaThemeProvider.resolvePersistedSeeScreenEnabled(prefs))
        assertFalse(prefs.getBoolean(AlphaThemeProvider.PREF_KEY_SEE_SCREEN_ENABLED, true))
        assertEquals(1, notificationCount)

        val reenabled = AlphaThemeProvider.persistSeeScreenEnabled(
            prefs = prefs,
            enabled = true,
            onChanged = { notificationCount += 1 },
        )
        assertTrue(reenabled)
        assertTrue(AlphaThemeProvider.resolvePersistedSeeScreenEnabled(prefs))
        assertTrue(prefs.getBoolean(AlphaThemeProvider.PREF_KEY_SEE_SCREEN_ENABLED, false))
        assertEquals(2, notificationCount)
    }

    @Test
    fun providerResolvesAskBeforeActingEnabledDefaultTrueAndPersistsTogglesWithNotification() {
        val prefs = InMemorySettingsPreferenceStore()
        var notificationCount = 0

        assertTrue(AlphaThemeProvider.DEFAULT_ASK_BEFORE_ACTING_ENABLED)
        assertEquals("ask_before_acting_enabled", AlphaThemeProvider.COLUMN_ASK_BEFORE_ACTING_ENABLED)
        assertEquals("ask_before_acting_enabled", AlphaThemeProvider.PREF_KEY_ASK_BEFORE_ACTING_ENABLED)
        assertTrue(AlphaThemeProvider.resolvePersistedAskBeforeActingEnabled(prefs))
        assertEquals(1, AlphaThemeProvider.askBeforeActingColumnValue(true))
        assertEquals(0, AlphaThemeProvider.askBeforeActingColumnValue(false))

        val disabled = AlphaThemeProvider.persistAskBeforeActingEnabled(
            prefs = prefs,
            enabled = false,
            onChanged = { notificationCount += 1 },
        )
        assertFalse(disabled)
        assertFalse(AlphaThemeProvider.resolvePersistedAskBeforeActingEnabled(prefs))
        assertFalse(prefs.getBoolean(AlphaThemeProvider.PREF_KEY_ASK_BEFORE_ACTING_ENABLED, true))
        assertEquals(1, notificationCount)

        val reenabled = AlphaThemeProvider.persistAskBeforeActingEnabled(
            prefs = prefs,
            enabled = true,
            onChanged = { notificationCount += 1 },
        )
        assertTrue(reenabled)
        assertTrue(AlphaThemeProvider.resolvePersistedAskBeforeActingEnabled(prefs))
        assertTrue(prefs.getBoolean(AlphaThemeProvider.PREF_KEY_ASK_BEFORE_ACTING_ENABLED, false))
        assertEquals(2, notificationCount)
    }

    @Test
    fun providerMatchesActiveAndCurrentPathsAndRejectsUnknownPaths() {
        assertEquals(
            "content://ai.alphacompute.os.settings.theme/current",
            AlphaThemeProvider.CURRENT_URI_STRING,
        )
        assertTrue(AlphaThemeProvider.matchesSupportedPath("/active"))
        assertTrue(AlphaThemeProvider.matchesSupportedPath("active"))
        assertTrue(AlphaThemeProvider.matchesSupportedPath(" /active/ "))
        assertTrue(AlphaThemeProvider.matchesSupportedPath("/current"))
        assertTrue(AlphaThemeProvider.matchesSupportedPath("current"))
        assertTrue(AlphaThemeProvider.matchesSupportedPath(" /current/ "))

        assertFalse(AlphaThemeProvider.matchesSupportedPath(null))
        assertFalse(AlphaThemeProvider.matchesSupportedPath(""))
        assertFalse(AlphaThemeProvider.matchesSupportedPath("/other"))
        assertFalse(AlphaThemeProvider.matchesSupportedPath("/active/extra"))
        assertFalse(AlphaThemeProvider.matchesSupportedPath("/current/extra"))
    }

    @Test
    fun providerProjectionDefaultsToThemeSeeScreenAndAskBeforeActingAndBuildsExpectedRowValues() {
        val defaultColumns = AlphaThemeProvider.resolveProjection(null)
        assertArrayEquals(
            arrayOf(
                AlphaThemeContract.COLUMN_THEME_MODE,
                AlphaThemeProvider.COLUMN_SEE_SCREEN_ENABLED,
                AlphaThemeProvider.COLUMN_ASK_BEFORE_ACTING_ENABLED,
            ),
            defaultColumns,
        )
        assertArrayEquals(defaultColumns, AlphaThemeProvider.resolveProjection(emptyArray()))

        val defaultRow = AlphaThemeProvider.buildRowValues(defaultColumns, AlphaThemeMode.Gruvbox)
        assertEquals(3, defaultRow.size)
        assertEquals("gruvbox", defaultRow[0])
        assertEquals(1, defaultRow[1])
        assertEquals(1, defaultRow[2])

        val disabledRow = AlphaThemeProvider.buildRowValues(
            columns = defaultColumns,
            mode = AlphaThemeMode.InkDark,
            seeScreenEnabled = false,
            askBeforeActingEnabled = false,
        )
        assertEquals(3, disabledRow.size)
        assertEquals("ink-dark", disabledRow[0])
        assertEquals(0, disabledRow[1])
        assertEquals(0, disabledRow[2])

        val themeOnlyColumns = AlphaThemeProvider.resolveProjection(
            arrayOf(AlphaThemeContract.COLUMN_THEME_MODE),
        )
        val themeOnlyRow = AlphaThemeProvider.buildRowValues(
            columns = themeOnlyColumns,
            mode = AlphaThemeMode.TokyoNight,
            seeScreenEnabled = false,
            askBeforeActingEnabled = false,
        )
        assertEquals(1, themeOnlyRow.size)
        assertEquals("tokyo-night", themeOnlyRow[0])

        val seeScreenOnlyColumns = AlphaThemeProvider.resolveProjection(
            arrayOf(AlphaThemeProvider.COLUMN_SEE_SCREEN_ENABLED),
        )
        assertArrayEquals(
            arrayOf<Any?>(1),
            AlphaThemeProvider.buildRowValues(seeScreenOnlyColumns, AlphaThemeMode.MaterialYou, true),
        )
        assertArrayEquals(
            arrayOf<Any?>(0),
            AlphaThemeProvider.buildRowValues(seeScreenOnlyColumns, AlphaThemeMode.MaterialYou, false),
        )

        val askBeforeActingOnlyColumns = AlphaThemeProvider.resolveProjection(
            arrayOf(AlphaThemeProvider.COLUMN_ASK_BEFORE_ACTING_ENABLED),
        )
        assertArrayEquals(
            arrayOf<Any?>(1),
            AlphaThemeProvider.buildRowValues(
                columns = askBeforeActingOnlyColumns,
                mode = AlphaThemeMode.MaterialYou,
                seeScreenEnabled = false,
                askBeforeActingEnabled = true,
            ),
        )
        assertArrayEquals(
            arrayOf<Any?>(0),
            AlphaThemeProvider.buildRowValues(
                columns = askBeforeActingOnlyColumns,
                mode = AlphaThemeMode.MaterialYou,
                seeScreenEnabled = true,
                askBeforeActingEnabled = false,
            ),
        )

        val customColumns = AlphaThemeProvider.resolveProjection(
            arrayOf(
                "unused_col",
                AlphaThemeContract.COLUMN_THEME_MODE,
                AlphaThemeProvider.COLUMN_SEE_SCREEN_ENABLED,
                AlphaThemeProvider.COLUMN_ASK_BEFORE_ACTING_ENABLED,
            ),
        )
        val customRow = AlphaThemeProvider.buildRowValues(
            columns = customColumns,
            mode = AlphaThemeMode.Everforest,
            seeScreenEnabled = false,
            askBeforeActingEnabled = true,
        )
        assertNull(customRow[0])
        assertEquals("everforest", customRow[1])
        assertEquals(0, customRow[2])
        assertEquals(1, customRow[3])
    }

    @Test
    fun persistedThemeSeeScreenAndAskBeforeActingSyncTogetherInProviderRows() {
        val prefs = InMemorySettingsPreferenceStore()
        prefs.putString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.InkDark.id)
        AlphaThemeProvider.persistSeeScreenEnabled(prefs, enabled = false)
        AlphaThemeProvider.persistAskBeforeActingEnabled(prefs, enabled = false)

        val columns = AlphaThemeProvider.resolveProjection(null)
        val row = AlphaThemeProvider.buildRowValues(
            columns = columns,
            mode = AlphaThemeProvider.resolvePersistedThemeMode(prefs),
            seeScreenEnabled = AlphaThemeProvider.resolvePersistedSeeScreenEnabled(prefs),
            askBeforeActingEnabled = AlphaThemeProvider.resolvePersistedAskBeforeActingEnabled(prefs),
        )
        assertArrayEquals(arrayOf<Any?>("ink-dark", 0, 0), row)

        AlphaThemeProvider.persistAskBeforeActingEnabled(prefs, enabled = true)
        val updatedRow = AlphaThemeProvider.buildRowValues(
            columns = columns,
            mode = AlphaThemeProvider.resolvePersistedThemeMode(prefs),
            seeScreenEnabled = AlphaThemeProvider.resolvePersistedSeeScreenEnabled(prefs),
            askBeforeActingEnabled = AlphaThemeProvider.resolvePersistedAskBeforeActingEnabled(prefs),
        )
        assertArrayEquals(arrayOf<Any?>("ink-dark", 0, 1), updatedRow)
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
