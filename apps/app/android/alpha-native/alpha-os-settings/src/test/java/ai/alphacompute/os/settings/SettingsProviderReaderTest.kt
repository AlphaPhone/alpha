package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.InMemorySettingsPreferenceStore
import ai.alphacompute.nativeipc.SettingsPreferenceStore
import ai.alphacompute.nativeui.theme.AlphaThemeContract
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.os.settings.oobe.AlphaOobeContract
import ai.alphacompute.os.settings.oobe.AlphaOobeStatusProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsProviderReaderTest {
    private val theme = AlphaThemeContract.COLUMN_THEME_MODE
    private val screen = AlphaThemeProvider.COLUMN_SEE_SCREEN_ENABLED
    private val completed = AlphaOobeContract.COLUMN_OOBE_COMPLETED
    private val configured = AlphaOobeContract.COLUMN_CONFIGURED

    private fun reader(
        name: String,
        sameUser: Boolean = true,
        uid: Int = 10123,
        signed: Boolean = true,
        solePackage: Boolean = true,
        primary: Boolean = false,
        preinstalled: Boolean = false,
        platform: Boolean = false,
    ) = SettingsProviderReader.resolve(
        sameUser = sameUser,
        callerUid = 10123,
        packageName = name,
        packageUid = uid,
        suiteSigned = signed,
        solePackage = solePackage,
        systemUser = primary,
        preinstalled = preinstalled,
        platformSigned = platform,
    )

    @Test
    fun onlyCoreCanRequestTheThreeClosedAppearanceChoices() {
        val core = SettingsProviderReader.CORE
        assertEquals(AlphaThemeMode.CrispLight, AlphaThemeProvider.requestedMode(core, "light"))
        assertEquals(AlphaThemeMode.InkDark, AlphaThemeProvider.requestedMode(core, "dark"))
        assertEquals(AlphaThemeMode.MaterialYou, AlphaThemeProvider.requestedMode(core, "system"))
        for (other in SettingsProviderReader.entries.filterNot { it == core }) {
            assertNull(AlphaThemeProvider.requestedMode(other, "light"))
        }
        for (invalid in listOf(null, "dark ", "crisp-light", "theme", "settings", "LIGHT", "115")) {
            assertNull(AlphaThemeProvider.requestedMode(core, invalid))
        }
    }

    @Test
    fun packageNameAloneAndCrossUserOrMismatchedUidNeverAuthorize() {
        for (name in listOf(
            "ai.alphacompute.os.settings",
            "ai.alphacompute.alphaphone",
            "ai.alphacompute.native.assistant",
            "ai.alphacompute.os.overlay",
            "ai.alphacompute.native.messages",
            "com.android.launcher3",
            "com.android.shell",
            "unrelated.app",
        )) {
            assertNull(reader(name, signed = false, primary = true, preinstalled = true, platform = true))
            assertNull(reader(name, sameUser = false))
            assertNull(reader(name, solePackage = false))
            assertNull(reader(name, uid = 10124))
        }
    }

    @Test
    fun themeClientsReadOnlyThemeEvenOnImplicitAndMixedProjections() {
        val client = requireNotNull(reader("ai.alphacompute.native.messages"))
        assertEquals(SettingsProviderReader.THEME_CLIENT, client)
        assertNull(AlphaOobeStatusProvider.readableProjection(client, null))
        assertNull(AlphaOobeStatusProvider.readableProjection(client, arrayOf(completed)))
        val assistant = requireNotNull(reader("ai.alphacompute.native.assistant"))
        for (caller in listOf(client, assistant)) {
            assertArrayEquals(arrayOf(theme), AlphaThemeProvider.readableProjection(caller, null))
            assertArrayEquals(arrayOf(theme), AlphaThemeProvider.readableProjection(caller, emptyArray()))
            assertArrayEquals(arrayOf(theme), AlphaThemeProvider.readableProjection(caller, arrayOf(theme)))
            assertNull(AlphaThemeProvider.readableProjection(caller, arrayOf(screen)))
            assertNull(AlphaThemeProvider.readableProjection(caller, arrayOf(theme, screen)))
        }
        assertArrayEquals(arrayOf(completed, configured), AlphaOobeStatusProvider.readableProjection(assistant, null))
    }

    @Test
    fun signedOverlayGetsImplicitSeeScreenButCannotReadOnboarding() {
        val caller = requireNotNull(reader("ai.alphacompute.os.overlay"))
        assertArrayEquals(arrayOf(theme, screen), AlphaThemeProvider.readableProjection(caller, null))
        assertArrayEquals(arrayOf(screen), AlphaThemeProvider.readableProjection(caller, arrayOf(screen)))
        assertNull(AlphaOobeStatusProvider.readableProjection(caller, null))
        assertNull(AlphaOobeStatusProvider.readableProjection(caller, arrayOf(configured)))
    }

    @Test
    fun digestRepliesOnlyToTheSignedOverlayAndOnlyForRequestedPackages() {
        val overlay = requireNotNull(reader("ai.alphacompute.os.overlay"))
        val candidates = listOf("org.example.muted", "ai.alphacompute.native.calendar")
        val prefs = InMemorySettingsPreferenceStore()
        prefs.putStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES, setOf(" org.example.muted ", "unrequested.private"))
        for (caller in SettingsProviderReader.entries.filter { it != overlay }) {
            assertNull(AlphaThemeProvider.digestDecisions(caller, candidates, prefs))
        }
        assertArrayEquals(booleanArrayOf(false, true), AlphaThemeProvider.digestDecisions(overlay, candidates, prefs)?.allowed)
        prefs.putBoolean(SettingsPreferenceStore.KEY_SHADE_SUMMARIES, false)
        assertArrayEquals(booleanArrayOf(false, false), AlphaThemeProvider.digestDecisions(overlay, candidates, prefs)?.allowed)
        prefs.putBoolean(SettingsPreferenceStore.KEY_SHADE_SUMMARIES, true)
        prefs.putStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES, setOf(candidates.last()))
        assertArrayEquals(booleanArrayOf(true, false), AlphaThemeProvider.digestDecisions(overlay, candidates, prefs)?.allowed)
    }

    @Test
    fun digestBundlingTracksTheLivePreferenceOnlyForAllowedPackages() {
        val prefs = InMemorySettingsPreferenceStore()
        fun decision() = requireNotNull(AlphaThemeProvider.digestDecisions(
            SettingsProviderReader.OVERLAY, listOf("org.reader"), prefs,
        ))
        assertEquals(true, decision().smartBundles)
        prefs.putBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, false)
        assertEquals(false, decision().smartBundles)
        assertArrayEquals(booleanArrayOf(true), decision().allowed)
        prefs.putBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, true)
        prefs.putStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES, setOf("org.reader"))
        assertEquals(false, decision().smartBundles)
        assertArrayEquals(booleanArrayOf(false), decision().allowed)
    }

    @Test
    fun malformedOrUnavailableDigestPolicyNeverGrantsAccess() {
        val prefs = InMemorySettingsPreferenceStore()
        val overlay = SettingsProviderReader.OVERLAY
        for (packages in listOf(
            emptyList(), listOf(""), listOf("org.a", "org.a"), listOf("org.name/secret"),
            listOf("a".repeat(256)), List(257) { "org.a$it" },
        )) assertNull(AlphaThemeProvider.digestDecisions(overlay, packages, prefs))
        val broken = object : SettingsPreferenceStore by prefs {
            override fun getStringSet(key: String, defaultValue: Set<String>): Set<String> = error("unreadable")
        }
        assertNull(AlphaThemeProvider.digestDecisions(overlay, listOf("org.a"), broken))
    }

    @Test
    fun settingsAndCoreKeepTheirSameProfileQueries() {
        for (name in listOf("ai.alphacompute.os.settings", "ai.alphacompute.alphaphone")) {
            val caller = requireNotNull(reader(name))
            assertArrayEquals(arrayOf(theme, screen), AlphaThemeProvider.readableProjection(caller, null))
            assertArrayEquals(arrayOf(screen), AlphaThemeProvider.readableProjection(caller, arrayOf(screen)))
            assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, arrayOf(completed)))
            assertArrayEquals(
                arrayOf(completed, configured),
                AlphaOobeStatusProvider.readableProjection(caller, arrayOf(completed, configured)),
            )
        }
    }

    @Test
    fun provisionNeedsPlatformSignatureSystemInstallationAndSystemUserAndSeesOnlyCompletion() {
        val name = "com.android.provision"
        assertNull(reader(name, primary = true, preinstalled = true))
        assertNull(reader(name, platform = true, primary = true))
        assertNull(reader(name, platform = true, preinstalled = true))
        assertNull(reader(name, platform = true, primary = true, preinstalled = true, sameUser = false))
        assertNull(reader(name, platform = true, primary = true, preinstalled = true, uid = 10124))

        val caller = requireNotNull(reader(
            name, signed = false, solePackage = false, platform = true, primary = true, preinstalled = true,
        ))
        assertNull(AlphaThemeProvider.readableProjection(caller, null))
        assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, null))
        assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, emptyArray()))
        assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, arrayOf(completed)))
        assertNull(AlphaOobeStatusProvider.readableProjection(caller, arrayOf(configured)))
        assertNull(AlphaOobeStatusProvider.readableProjection(caller, arrayOf(completed, configured)))
    }
}
