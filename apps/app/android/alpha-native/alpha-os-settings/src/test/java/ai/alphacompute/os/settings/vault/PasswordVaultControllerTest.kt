package ai.alphacompute.os.settings.vault

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
        override val residentSession = MutableStateFlow<ResidentSession?>(null)
        var pluginHandler: suspend (String, String, String) -> CorePluginReply = { _, _, _ ->
            CorePluginReply(ok = false)
        }

        override fun start() {}
        override fun close() {}
        override suspend fun agentRequest(session: ResidentSession, method: String, path: String, bodyJson: String?, timeoutMs: Long) =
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
        val controller = PasswordVaultController(bridge, vault, adapter, dispatcher, dispatcher)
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
        advanceUntilIdle()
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
        advanceUntilIdle()
        assertEquals(1, controller.state.value.entries.size)
        val entryId = controller.state.value.entries.first().id

        controller.openEditEntryEditor(entryId)
        assertNull(controller.state.value.editorDraft)
        assertNotNull(controller.state.value.errorMessage)

        controller.onRevealAuthenticated(entryId)
        assertTrue(entryId in controller.state.value.revealedEntryIds)
        controller.copyPassword(entryId)
        assertEquals(1, adapter.copiedSecrets.size)
        assertEquals("VaultPassword#2026", adapter.copiedSecrets.first().second)
        assertFalse(controller.state.value.statusMessage.orEmpty().contains("VaultPassword#2026"))

        controller.openEditEntryEditor(entryId)
        assertNotNull(controller.state.value.editorDraft)
        controller.updateEditorDraft { it.copy(username = "updated@alpha.test") }
        controller.saveEditorDraft()
        advanceUntilIdle()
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
        advanceUntilIdle()
        assertEquals(1, controller.state.value.entries.size)
        controller.deleteEntry(entryId)
        advanceUntilIdle()
        assertTrue(controller.state.value.entries.isEmpty())
        controller.close()
    }

    @Test
    fun atomicVaultPersistencePreservesExistingFileOnErrorAndRejectsCorruptPayloads() {
        val dir = tempFolder.newFolder("atomic-vault")
        val vaultFile = File(dir, "vault.enc")
        val baseCipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        var failNextEncrypt = false
        val flakyCipher = object : VaultCipher {
            override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
                if (failNextEncrypt) throw GeneralSecurityException("Simulated encrypt failure")
                return baseCipher.encrypt(plaintext, aad)
            }

            override fun decrypt(envelope: ByteArray, aad: ByteArray): ByteArray =
                baseCipher.decrypt(envelope, aad)
        }
        val vault = AlphaKeystorePasswordVault(
            vaultFile = vaultFile,
            cipher = flakyCipher,
            clockMs = { 1_750_000_000_000L },
            idGenerator = { "rec-1" },
        )
        vault.save(
            VaultCredentialDraft(
                label = "Primary",
                username = "nubs@alpha.test",
                password = "KeepSafe!Password1",
                website = "https://alpha.example",
            ),
        )
        assertFalse(File(dir, "vault.enc.tmp").exists())

        failNextEncrypt = true
        var encryptFailed = false
        try {
            vault.save(
                VaultCredentialDraft(
                    label = "Second",
                    username = "other@alpha.test",
                    password = "Second!Password2",
                    website = "https://second.example",
                ),
            )
        } catch (_: GeneralSecurityException) {
            encryptFailed = true
        }
        assertTrue(encryptFailed)
        assertFalse(File(dir, "vault.enc.tmp").exists())
        failNextEncrypt = false
        val intact = vault.loadAll()
        assertEquals(1, intact.size)
        assertEquals("KeepSafe!Password1", intact.single().password)

        val aad = AlphaVaultContract.VAULT_AAD.toByteArray(StandardCharsets.UTF_8)
        for (badJson in listOf(
            "not-valid-json",
            "{}",
            """{"schemaVersion":99,"entries":[]}""",
            """{"schemaVersion":1,"entries":["bad-item"]}""",
        )) {
            val badEnvelope = baseCipher.encrypt(badJson.toByteArray(StandardCharsets.UTF_8), aad)
            vaultFile.writeBytes(badEnvelope)
            var loadThrew = false
            try {
                vault.loadAll()
            } catch (_: VaultCorruptionException) {
                loadThrew = true
            }
            assertTrue(loadThrew)

            var saveThrew = false
            try {
                vault.save(
                    VaultCredentialDraft(
                        label = "OverwriteAttempt",
                        username = "u",
                        password = "p",
                        website = "example.com",
                    ),
                )
            } catch (_: VaultCorruptionException) {
                saveThrew = true
            }
            assertTrue(saveThrew)
            assertTrue(vaultFile.readBytes().contentEquals(badEnvelope))
        }
    }

    @Test
    fun controllerDefersIoOffInitResetsLoadingOnErrorOrCancelAndGuardsLockRace() = runTest {
        val mainDispatcher = StandardTestDispatcher(testScheduler)
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val vaultFile = File(tempFolder.newFolder("vault-async"), "vault.enc")
        val cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        val vault = AlphaKeystorePasswordVault(
            vaultFile = vaultFile,
            cipher = cipher,
            idGenerator = { "async-1" },
        )
        vault.save(
            VaultCredentialDraft(
                label = "GitHub",
                username = "nubs",
                password = "Secret!Async99",
                website = "github.com",
            ),
        )

        val statusReads = AtomicInteger()
        val adapter = object : PasswordSystemAdapter by FakePasswordSystemAdapter() {
            override fun readLocalSystemStatus(): AutofillRoleStatus {
                statusReads.incrementAndGet()
                return AutofillRoleStatus(deviceSecure = true, biometricReady = true, autofillSupported = true)
            }
        }
        val bridgeGate = CompletableDeferred<Unit>()
        var throwOnBridge = true
        val bridge = FakeVaultBridge().apply {
            pluginHandler = { _, _, _ ->
                if (throwOnBridge) {
                    throw IllegalStateException("Broker offline")
                }
                bridgeGate.await()
                CorePluginReply(ok = false)
            }
        }

        val controller = PasswordVaultController(bridge, vault, adapter, mainDispatcher, ioDispatcher)
        assertEquals(0, statusReads.get())
        assertFalse(controller.state.value.loading)

        controller.refreshStatus()
        assertTrue(controller.state.value.loading)
        advanceUntilIdle()
        assertFalse(controller.state.value.loading)
        assertNotNull(controller.state.value.errorMessage)
        assertEquals(1, statusReads.get())

        controller.onUnlockAuthenticated()
        assertFalse(controller.state.value.unlocked)
        controller.lockVault()
        advanceUntilIdle()
        assertFalse(controller.state.value.unlocked)
        assertTrue(controller.state.value.entries.isEmpty())
        assertFalse(controller.state.value.loading)

        throwOnBridge = false
        controller.refreshStatus()
        assertTrue(controller.state.value.loading)
        controller.close()
        advanceUntilIdle()
        assertFalse(controller.state.value.loading)
    }
}
