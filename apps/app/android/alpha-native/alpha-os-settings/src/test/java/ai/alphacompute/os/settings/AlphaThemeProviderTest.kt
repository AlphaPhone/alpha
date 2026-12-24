package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AlphaThemeOverlayController
import ai.alphacompute.nativeipc.InMemorySettingsPreferenceStore
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.AlphaThemeSync
import ai.alphacompute.os.settings.screens.overlaySummary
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
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.resolvePersistedThemeMode(prefs, AlphaThemeMode.InkDark))

        prefs.putString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.TokyoNight.id)
        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        assertEquals(AlphaThemeMode.TokyoNight, AlphaThemeProvider.resolvePersistedThemeMode(prefs, AlphaThemeMode.InkDark))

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
    fun unreadableOrMalformedSeeScreenSettingsNeverSupplyConsent() {
        val unreadable = object : SettingsPreferenceStore by InMemorySettingsPreferenceStore() {
            override fun getBoolean(key: String, defaultValue: Boolean): Boolean = throw ClassCastException()
        }
        assertFalse(AlphaThemeProvider.resolvePersistedSeeScreenEnabled(null))
        assertFalse(AlphaThemeProvider.resolvePersistedSeeScreenEnabled(unreadable))
        assertFalse(AlphaThemeProvider.persistSeeScreenEnabled(unreadable, true))
        assertTrue(AlphaThemeProvider.resolvePersistedSeeScreenEnabled(InMemorySettingsPreferenceStore()))
    }

    @Test
    fun seeScreenToggleReportsTheObservedValueWhenStorageRejectsAChange() {
        val previous = InMemorySettingsPreferenceStore()
        val locked = object : SettingsPreferenceStore by previous {
            override fun putBoolean(key: String, value: Boolean): Unit = throw SecurityException()
        }
        previous.putBoolean(AlphaThemeProvider.PREF_KEY_SEE_SCREEN_ENABLED, false)
        var notified = false
        assertFalse(AlphaThemeProvider.persistSeeScreenEnabled(locked, true) { notified = true })
        assertTrue(notified)
        previous.putBoolean(AlphaThemeProvider.PREF_KEY_SEE_SCREEN_ENABLED, true)
        assertTrue(AlphaThemeProvider.persistSeeScreenEnabled(locked, false))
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
    fun providerProjectionDefaultsToThemeAndSeeScreenAndBuildsExpectedRowValues() {
        val defaultColumns = AlphaThemeProvider.resolveProjection(null)
        assertArrayEquals(
            arrayOf(AlphaThemeContract.COLUMN_THEME_MODE, AlphaThemeProvider.COLUMN_SEE_SCREEN_ENABLED),
            defaultColumns,
        )
        assertArrayEquals(defaultColumns, AlphaThemeProvider.resolveProjection(emptyArray()))

        val defaultRow = AlphaThemeProvider.buildRowValues(defaultColumns, AlphaThemeMode.Gruvbox)
        assertEquals(2, defaultRow.size)
        assertEquals("gruvbox", defaultRow[0])
        assertEquals(1, defaultRow[1])

        val disabledRow = AlphaThemeProvider.buildRowValues(
            columns = defaultColumns,
            mode = AlphaThemeMode.InkDark,
            seeScreenEnabled = false,
        )
        assertEquals(2, disabledRow.size)
        assertEquals("ink-dark", disabledRow[0])
        assertEquals(0, disabledRow[1])

        val themeOnlyColumns = AlphaThemeProvider.resolveProjection(
            arrayOf(AlphaThemeContract.COLUMN_THEME_MODE),
        )
        val themeOnlyRow = AlphaThemeProvider.buildRowValues(
            columns = themeOnlyColumns,
            mode = AlphaThemeMode.TokyoNight,
            seeScreenEnabled = false,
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

        val customColumns = AlphaThemeProvider.resolveProjection(
            arrayOf(
                "unused_col",
                AlphaThemeContract.COLUMN_THEME_MODE,
                AlphaThemeProvider.COLUMN_SEE_SCREEN_ENABLED,
            ),
        )
        val customRow = AlphaThemeProvider.buildRowValues(
            columns = customColumns,
            mode = AlphaThemeMode.Everforest,
            seeScreenEnabled = false,
        )
        assertNull(customRow[0])
        assertEquals("everforest", customRow[1])
        assertEquals(0, customRow[2])
    }

    @Test
    fun persistedThemeAndSeeScreenSyncTogetherInProviderRows() {
        val prefs = InMemorySettingsPreferenceStore()
        prefs.putString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.InkDark.id)
        AlphaThemeProvider.persistSeeScreenEnabled(prefs, enabled = false)

        val columns = AlphaThemeProvider.resolveProjection(null)
        val row = AlphaThemeProvider.buildRowValues(
            columns = columns,
            mode = AlphaThemeProvider.resolvePersistedThemeMode(prefs),
            seeScreenEnabled = AlphaThemeProvider.resolvePersistedSeeScreenEnabled(prefs),
        )
        assertArrayEquals(arrayOf<Any?>("ink-dark", 0), row)
    }

    // spec/app/settings/index.md, "A row opens only an admitted page that hangs from the page showing, at its top"
    @Test
    fun onlyConfirmedSystemOverlaysCountForTheSelectedTheme() {
        var supported = false
        var allEnabled = false
        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported() = supported
            override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean = error("Reading status applied an overlay")
            override fun isOverlayEnabled(overlayPackage: String): Boolean {
                check(supported)
                return when {
                    allEnabled -> true
                    overlayPackage.endsWith(".systemui") -> error("Unavailable")
                    else -> !overlayPackage.endsWith(".launcher3")
                }
            }
        }
        val controller = AlphaThemeOverlayController(backend)
        val local = controller.selectTheme(AlphaThemeMode.InkDark, localOnly = true)
        assertEquals(AlphaThemeMode.InkDark, local.activeThemeMode)
        assertEquals(0, local.activeSystemOverlayCount)
        assertTrue(local.rroTargets.isEmpty())
        assertTrue(local.overlaySummary().contains("Alpha apps only"))
        supported = true
        val partial = controller.currentState()
        assertEquals(2, partial.activeSystemOverlayCount)
        assertEquals(setOf("framework", "settings"), partial.rroTargets.filter { it.activeOnSystem }.map { it.targetKey }.toSet())
        assertTrue(partial.overlaySummary().contains("SystemUI, Launcher3"))
        allEnabled = true
        val active = controller.currentState()
        assertEquals(4, active.activeSystemOverlayCount)
        assertTrue(active.overlaySummary().contains("confirmed all four"))
        val dynamic = controller.selectTheme(AlphaThemeMode.MaterialYou)
        assertEquals(0, dynamic.activeSystemOverlayCount)
        assertTrue(dynamic.rroTargets.isEmpty())
        assertTrue(dynamic.overlaySummary().contains("unchanged"))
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
            themeBridge = null,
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

    @Test
    fun reviewedAppearanceRefusesPreClaimWithoutMutationWhenSystemCannotConfirm() {
        val prefs = InMemorySettingsPreferenceStore()
        val notified = mutableListOf<AlphaThemeMode>()
        val activeOverlays = mutableSetOf<String>()
        var supported = false
        var unreadable = false
        var applySucceeds = true
        var claimCalls = 0

        val backend = object : AlphaThemeOverlayController.OverlayBackend {
            override fun isSupported(): Boolean = supported
            override fun isOverlayEnabled(overlayPackage: String): Boolean? =
                if (unreadable) null else overlayPackage in activeOverlays
            override fun setEnabledExclusiveInCategory(overlayPackage: String): Boolean {
                if (!applySucceeds) return false
                val targetSuffix = overlayPackage.substringAfterLast('.')
                activeOverlays.removeAll { it.endsWith(".$targetSuffix") }
                activeOverlays.add(overlayPackage)
                return true
            }
        }
        val controller = AlphaThemeOverlayController(
            backend = backend,
            prefs = prefs,
            themeBridge = null,
            onThemeChanged = { mode -> notified.add(mode) },
        )

        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.CrispLight,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.InkDark,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(0, claimCalls)
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        assertTrue(notified.isEmpty())

        prefs.putString(SettingsPreferenceStore.KEY_THEME_MODE, AlphaThemeMode.InkDark.id)
        assertEquals(
            AlphaThemeMode.MaterialYou,
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.MaterialYou,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(1, claimCalls)
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        assertEquals(listOf(AlphaThemeMode.MaterialYou), notified)

        supported = true
        assertEquals(
            AlphaThemeMode.InkDark,
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.InkDark,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(2, claimCalls)
        assertEquals(4, activeOverlays.size)
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.resolvePersistedThemeMode(prefs))

        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.MaterialYou,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(2, claimCalls)
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        assertEquals(listOf(AlphaThemeMode.MaterialYou, AlphaThemeMode.InkDark), notified)

        unreadable = true
        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.CrispLight,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(2, claimCalls)
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        unreadable = false

        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.CrispLight,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { false },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(2, claimCalls)

        var unlocked = true
        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.CrispLight,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { unlocked },
                claim = {
                    claimCalls += 1
                    unlocked = false
                    true
                },
            ),
        )
        assertEquals(3, claimCalls)
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        assertEquals(listOf(AlphaThemeMode.MaterialYou, AlphaThemeMode.InkDark), notified)

        applySucceeds = false
        assertNull(
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.CrispLight,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(4, claimCalls)
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
        applySucceeds = true

        assertEquals(
            AlphaThemeMode.CrispLight,
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.CrispLight,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(5, claimCalls)
        assertEquals(AlphaThemeMode.CrispLight, AlphaThemeProvider.resolvePersistedThemeMode(prefs))

        activeOverlays.clear()
        assertEquals(
            AlphaThemeMode.MaterialYou,
            AlphaThemeProvider.applyReviewedThemeMode(
                mode = AlphaThemeMode.MaterialYou,
                controller = controller,
                prefs = prefs,
                isInteractiveAndUnlocked = { true },
                claim = { claimCalls += 1; true },
            ),
        )
        assertEquals(6, claimCalls)
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeProvider.resolvePersistedThemeMode(prefs))
    }
}
