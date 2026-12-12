package ai.alphacompute.os.settings

import ai.alphacompute.nativeui.theme.AlphaThemeContract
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
        primary: Boolean = false,
        preinstalled: Boolean = false,
        platform: Boolean = false,
    ) = SettingsProviderReader.resolve(
        sameUser = sameUser,
        callerUid = 10123,
        packageName = name,
        packageUid = uid,
        suiteSigned = signed,
        systemUser = primary,
        preinstalled = preinstalled,
        platformSigned = platform,
    )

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

        val caller = requireNotNull(reader(name, signed = false, platform = true, primary = true, preinstalled = true))
        assertNull(AlphaThemeProvider.readableProjection(caller, null))
        assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, null))
        assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, emptyArray()))
        assertArrayEquals(arrayOf(completed), AlphaOobeStatusProvider.readableProjection(caller, arrayOf(completed)))
        assertNull(AlphaOobeStatusProvider.readableProjection(caller, arrayOf(configured)))
        assertNull(AlphaOobeStatusProvider.readableProjection(caller, arrayOf(completed, configured)))
    }
}
