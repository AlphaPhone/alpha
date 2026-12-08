package ai.alphacompute.os.settings.vault

import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PasswordVaultControllerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeVaultBridge : SettingsPlatformBridge {
        override var isPlatformConnected: Boolean = true
        override var isAgentConnected: Boolean = false
        var pluginHandler: (String, String, String) -> CorePluginReply = { _, _, _ ->
            CorePluginReply(ok = false)
        }

        override fun start() {}
        override fun close() {}
        override suspend fun agentRequest(method: String, path: String, bodyJson: String?, timeoutMs: Long) =
            SettingsBrokerReply(status = 404)
        override suspend fun cloudRequest(
            method: String,
            path: String,
            queryJson: String,
            headersJson: String,
            bodyJson: String?,
            expectedCredentialId: String?,
            timeoutMs: Long,
        ) = SettingsBrokerReply(status = 404)
        override suspend fun signInCall(method: String, argsJson: String): String? = null
        override suspend fun corePluginCall(pluginName: String, method: String, argsJson: String): CorePluginReply =
            pluginHandler(pluginName, method, argsJson)
        override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean = false
        override suspend fun diagnosticsFactsJson(): String? = null
        override fun openExternalUrl(url: String): Boolean = true
        override fun observePlatformEvents(listener: (String, String) -> Unit): () -> Unit = {}
    }

    private class FakePasswordSystemAdapter(
        var localStatus: AutofillRoleStatus = AutofillRoleStatus(
            deviceSecure = true,
            biometricReady = true,
            autofillSupported = true,
            autofillSelection = "this-app",
            autofillServicePackage = "ai.alphacompute.alphaphone",
            credentialManagerSupported = true,
            credentialManagerStatus = "held",
        ),
        var localProton: ProtonPassProviderStatus = ProtonPassProviderStatus(
            installation = "installed",
            selection = "other",
            support = "available",
        ),
    ) : PasswordSystemAdapter {
        val copiedSecrets = mutableListOf<Pair<String, String>>()
        var autofillSettingsOpenedWith: String? = null
        var credentialSettingsOpenedCount = 0
        var protonOpenedCount = 0
        var protonInstallOpenedCount = 0

        override fun readLocalSystemStatus(): AutofillRoleStatus = localStatus
        override fun readLocalProtonPassStatus(): ProtonPassProviderStatus = localProton
        override fun openAutofillSettings(preferPackage: String?): Boolean {
            autofillSettingsOpenedWith = preferPackage ?: "default"
            return true
        }
        override fun openCredentialProviderSettings(): Boolean {
            credentialSettingsOpenedCount += 1
            return true
        }
        override fun openSecurityLockSettings(): Boolean = true
        override fun openProtonPassApp(): Boolean {
            protonOpenedCount += 1
            return true
        }
        override fun openProtonPassInstallPage(): Boolean {
            protonInstallOpenedCount += 1
            return true
        }
        override fun copySecretToClipboard(label: String, secret: String): Boolean {
            copiedSecrets.add(label to secret)
            return true
        }
    }

    @Test
    fun encryptedVaultPersistsAesGcmCiphertextEnforcesAadAndRedactsToString() {
        val vaultFile = File(tempFolder.newFolder("passwords"), "vault.enc")
        val cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        val vault = AlphaKeystorePasswordVault(
            vaultFile = vaultFile,
            cipher = cipher,
            clockMs = { 1_700_000_000_000L },
            idGenerator = { "entry-1" },
        )

        val saved = vault.save(
            VaultCredentialDraft(
                label = "GitHub",
                username = "nubs@alpha.test",
                password = "SuperSecret!Password99",
                website = "https://github.com/",
                notes = "Primary developer account",
            ),
        )
        assertEquals(1, saved.size)
        assertEquals("github.com", saved.first().website)
        assertFalse(saved.first().toString().contains("SuperSecret!Password99"))

        val rawBytes = vaultFile.readBytes()
        val rawText = String(rawBytes, StandardCharsets.ISO_8859_1)
        assertFalse(rawText.contains("SuperSecret!Password99"))
        assertFalse(rawText.contains("nubs@alpha.test"))

        val reloaded = vault.loadAll()
        assertEquals("SuperSecret!Password99", reloaded.first().password)

        val wrongAadVault = AlphaKeystorePasswordVault(
            vaultFile = vaultFile,
            cipher = cipher,
            aad = "wrong.aad".toByteArray(StandardCharsets.UTF_8),
        )
        var aadFailed = false
        try {
            wrongAadVault.loadAll()
        } catch (_: GeneralSecurityException) {
            aadFailed = true
        }
        assertTrue(aadFailed)

        val tampered = rawBytes.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        vaultFile.writeBytes(tampered)
        var tamperFailed = false
        try {
            vault.loadAll()
        } catch (_: GeneralSecurityException) {
            tamperFailed = true
        }
        assertTrue(tamperFailed)
    }

    @Test
    fun strongPasswordGeneratorCreatesHighEntropyMixedCharacterPasswords() {
        val first = AlphaKeystorePasswordVault.generateStrongPassword(20)
        val second = AlphaKeystorePasswordVault.generateStrongPassword(20)
        assertEquals(20, first.length)
        assertNotEquals(first, second)
        assertTrue(first.any { it.isUpperCase() })
        assertTrue(first.any { it.isLowerCase() })
        assertTrue(first.any { it.isDigit() })
        assertTrue(first.any { !it.isLetterOrDigit() })
    }

    @Test
    fun controllerEnforcesBiometricGateCrudSearchRevealCopyLockAndProviderStatus() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vaultFile = File(tempFolder.newFolder("vault-ctrl"), "vault.enc")
        var nextId = 1
        val vault = AlphaKeystorePasswordVault(
            vaultFile = vaultFile,
            cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
            idGenerator = { "pw-${nextId++}" },
        )
        val bridge = FakeVaultBridge().apply {
            pluginHandler = { plugin, method, _ ->
                when (plugin to method) {
                    "ElizaPasswords" to "status" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject(
                            """{"available":true,"locked":true,"unlockRemainingMs":0,"autofill":{"supported":true,"selected":"this-app"}}""",
                        ),
                    )
                    "AlphaDevice" to "passwordProviderStatus" -> CorePluginReply(
                        ok = true,
                        result = SettingsJson.parseObject(
                            """{"installation":"installed","selection":"other","support":"available"}""",
                        ),
                    )
                    else -> CorePluginReply(ok = false)
                }
            }
        }
        val adapter = FakePasswordSystemAdapter()
        val controller = PasswordVaultController(bridge, vault, adapter, dispatcher)
        controller.refreshStatus()
        advanceUntilIdle()

        assertFalse(controller.state.value.unlocked)
        assertEquals(true, controller.state.value.autofill.coreVaultAvailable)
        assertEquals("held", controller.state.value.autofill.credentialManagerStatus)
        assertTrue(controller.state.value.protonPass.isVerifiedInstalled)

        controller.openNewEntryEditor()
        assertEquals(null, controller.state.value.editorDraft)
        controller.onRevealAuthenticated("pw-1")
        assertTrue(controller.state.value.revealedEntryIds.isEmpty())

        controller.onUnlockAuthenticated()
        assertTrue(controller.state.value.unlocked)

        controller.openNewEntryEditor()
        controller.updateEditorDraft {
            it.copy(
                label = "Alpha Cloud",
                username = "owner@alpha.test",
                website = "https://cloud.alphaphone.dev",
                password = "VaultPassword#2026",
            )
        }
        controller.saveEditorDraft()
        assertEquals(1, controller.state.value.entries.size)
        val entryId = controller.state.value.entries.first().id

        controller.onRevealAuthenticated(entryId)
        assertTrue(entryId in controller.state.value.revealedEntryIds)
        controller.copyPassword(entryId)
        assertEquals(1, adapter.copiedSecrets.size)
        assertEquals("VaultPassword#2026", adapter.copiedSecrets.first().second)
        assertFalse(controller.state.value.statusMessage.orEmpty().contains("VaultPassword#2026"))

        controller.openEditEntryEditor(entryId)
        controller.updateEditorDraft { it.copy(username = "updated@alpha.test") }
        controller.saveEditorDraft()
        assertEquals("updated@alpha.test", controller.state.value.entries.first().username)
        assertEquals(2, controller.state.value.entries.first().revision)

        controller.updateSearchQuery("nomatch")
        assertTrue(controller.state.value.visibleEntries.isEmpty())
        controller.updateSearchQuery("alpha")
        assertEquals(1, controller.state.value.visibleEntries.size)

        controller.openAutofillSettings(preferProton = true)
        assertEquals(AlphaVaultContract.PROTON_PASS_PACKAGE, adapter.autofillSettingsOpenedWith)
        controller.openCredentialProviderSettings()
        assertEquals(1, adapter.credentialSettingsOpenedCount)
        controller.openProtonPass()
        assertEquals(1, adapter.protonOpenedCount)

        controller.lockVault()
        assertFalse(controller.state.value.unlocked)
        assertTrue(controller.state.value.entries.isEmpty())
        assertTrue(controller.state.value.revealedEntryIds.isEmpty())

        controller.onUnlockAuthenticated()
        assertEquals(1, controller.state.value.entries.size)
        controller.deleteEntry(entryId)
        assertTrue(controller.state.value.entries.isEmpty())
        controller.close()
    }
}
