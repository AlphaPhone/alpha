package ai.alphacompute.os.settings.vault

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.screens.VaultAuthentication
import ai.alphacompute.os.settings.screens.VaultWindowProtection
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
        override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String? = null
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
        var copyResult: () -> Boolean = { true }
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
            if (!copyResult()) return false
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
        runCurrent()

        assertFalse(controller.state.value.unlocked)
        assertEquals(true, controller.state.value.autofill.coreVaultAvailable)
        assertEquals("held", controller.state.value.autofill.credentialManagerStatus)
        assertTrue(controller.state.value.protonPass.isVerifiedInstalled)

        controller.openNewEntryEditor()
        assertEquals(null, controller.state.value.editorDraft)
        controller.onRevealAuthenticated(VaultRow("pw-1", 1, 0L))
        assertTrue(controller.state.value.revealedEntryIds.isEmpty())

        controller.onUnlockAuthenticated()
        runCurrent()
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
        runCurrent()
        assertEquals(1, controller.state.value.entries.size)
        val entryId = controller.state.value.entries.first().id
        val selection = controller.state.value.run { row(entries.single()) }

        controller.openEditEntryEditor(selection)
        runCurrent()
        assertNull(controller.state.value.editorDraft)
        assertNotNull(controller.state.value.errorMessage)

        controller.onRevealAuthenticated(selection)
        runCurrent()
        assertTrue(entryId in controller.state.value.revealedEntryIds)
        controller.copyPassword(entryId, 1, controller.state.value.unlockVisit)
        runCurrent()
        assertEquals(1, adapter.copiedSecrets.size)
        assertEquals("VaultPassword#2026", adapter.copiedSecrets.first().second)
        assertFalse(controller.state.value.statusMessage.orEmpty().contains("VaultPassword#2026"))

        controller.openEditEntryEditor(selection)
        runCurrent()
        assertNotNull(controller.state.value.editorDraft)
        controller.updateEditorDraft { it.copy(username = "updated@alpha.test") }
        controller.saveEditorDraft()
        runCurrent()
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
        runCurrent()
        assertEquals(1, controller.state.value.entries.size)
        controller.deleteEntry(controller.state.value.run { row(entries.single()) })
        runCurrent()
        assertTrue(controller.state.value.entries.isEmpty())
        controller.close()
    }

    @Test
    fun clipboardRefusalOrExceptionClearsPriorSuccessAndNeverDisplaysCredentialDetails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vault = AlphaKeystorePasswordVault(
            File(tempFolder.newFolder("vault-copy"), "vault.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val row = vault.save(VaultCredentialDraft(label = "Private site", password = "test secret")).single()
        val adapter = FakePasswordSystemAdapter()
        val controller = PasswordVaultController(FakeVaultBridge(), vault, adapter, dispatcher, dispatcher)
        try {
            controller.onUnlockAuthenticated()
            runCurrent()
            val visit = controller.state.value.unlockVisit
            fun copy() {
                controller.copyPassword(row.id, row.revision, visit)
                runCurrent()
            }
            copy()
            assertEquals("Alpha password", adapter.copiedSecrets.single().first)
            assertEquals("Password copied.", controller.state.value.statusMessage)
            adapter.copyResult = { false }
            copy()
            assertNull(controller.state.value.statusMessage)
            assertEquals("Could not copy the password.", controller.state.value.errorMessage)
            controller.refreshStatus()
            runCurrent()
            assertNull(controller.state.value.statusMessage)
            adapter.copyResult = { throw SecurityException(row.label + row.password) }
            copy()
            assertNull(controller.state.value.statusMessage)
            assertEquals("Could not copy the password.", controller.state.value.errorMessage)
            controller.copyPassword("removed", row.revision, visit)
            runCurrent()
            assertNull(controller.state.value.statusMessage)
            assertEquals("This password is no longer available.", controller.state.value.errorMessage)
            adapter.copyResult = { true }
            copy()
            assertEquals(2, adapter.copiedSecrets.size)
            assertNull(controller.state.value.errorMessage)
        } finally {
            controller.close()
        }
    }

    @Test
    fun delayedCopyCannotCrossALockExpiryOrSavedRevisionChange() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vault = AlphaKeystorePasswordVault(
            File(tempFolder.newFolder("vault-copy-visit"), "vault.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val draft = VaultCredentialDraft(label = "Private site", password = "first value")
        val row = vault.save(draft).single()
        val adapter = FakePasswordSystemAdapter()
        val controller = PasswordVaultController(FakeVaultBridge(), vault, adapter, dispatcher, dispatcher)
        var now = 1_000L
        try {
            AlphaAutofillSession.monotonicClockMs = { now }
            controller.onUnlockAuthenticated()
            runCurrent()
            val old = controller.state.value.unlockVisit
            controller.copyPassword(row.id, row.revision, old)
            controller.lockVault()
            controller.onUnlockAuthenticated()
            runCurrent()
            val current = controller.state.value.unlockVisit
            controller.copyPassword(row.id, row.revision, old)
            runCurrent()
            assertTrue(adapter.copiedSecrets.isEmpty())
            assertTrue(controller.state.value.unlocked)

            vault.save(draft.copy(editingId = row.id, editingRevision = row.revision, password = "second value"))
            controller.copyPassword(row.id, row.revision, current)
            runCurrent()
            assertTrue(adapter.copiedSecrets.isEmpty())
            assertEquals("This password changed. Unlock the vault again.", controller.state.value.errorMessage)

            controller.lockVault()
            controller.onUnlockAuthenticated()
            runCurrent()
            val latest = controller.state.value
            controller.copyPassword(row.id, row.revision, latest.unlockVisit)
            runCurrent()
            assertTrue(adapter.copiedSecrets.isEmpty())
            controller.copyPassword(row.id, latest.entries.single().revision, latest.unlockVisit)
            now += AlphaAutofillSession.UNLOCK_TTL_MS
            runCurrent()
            assertFalse(controller.state.value.unlocked)
            assertTrue(controller.state.value.entries.isEmpty())
            assertTrue(adapter.copiedSecrets.isEmpty())
        } finally {
            controller.close()
            AlphaAutofillSession.resetClockForTest()
        }
    }

    // spec/app/passwords/index.md, "Story: Unlock my passwords"
    @Test
    fun overlappingVaultVisitsKeepTheirOwnWindowProtectedUntilTheLastExit() {
        val host = VaultWindowProtection()
        var secure = false
        fun enter() = host.acquire(secure) { secure = it }

        val leaving = enter()
        assertTrue(secure)
        val returning = enter()
        leaving.close()
        assertTrue(secure)

        val rotated = VaultWindowProtection()
        var otherSecure = false
        val replacement = rotated.acquire(otherSecure) { otherSecure = it }
        returning.close()
        assertFalse(secure)
        assertTrue(otherSecure)
        replacement.close()
        assertFalse(otherSecure)

        val first = enter()
        val second = enter()
        leaving.close()
        second.close()
        assertTrue(secure)
        first.close()
        assertFalse(secure)

        secure = true
        val inherited = enter()
        val nested = enter()
        inherited.close()
        nested.close()
        assertTrue(secure)
    }

    @Test
    fun vaultPromptWaitsForTheSameVisibleVisitAndRetiresOnExit() {
        var selected = true
        var locks = 0
        var accepted = 0
        var canceled = 0
        val auth = VaultAuthentication({ selected }) { locks++ }
        auth.resume()
        val unlock = checkNotNull(auth.begin(true) { canceled++ })
        auth.stop()
        auth.answer(unlock) { accepted++ }
        assertEquals(0, accepted)
        assertEquals(0, locks)
        auth.resume()
        auth.answer(unlock) { accepted++ }
        assertEquals(1, accepted)

        val reveal = checkNotNull(auth.begin(false) { canceled++ })
        auth.pause()
        auth.answer(reveal) { accepted++ }
        assertEquals(1, accepted)
        auth.resume()
        assertEquals(2, accepted)
        val edit = checkNotNull(auth.begin(false) { canceled++ })
        auth.stop()
        auth.resume()
        auth.answer(edit) { accepted++ }
        assertEquals(1, locks)
        assertEquals(1, canceled)

        val leaving = checkNotNull(auth.begin(true) { canceled++ })
        selected = false
        auth.pause()
        selected = true
        auth.resume()
        auth.answer(leaving) { accepted++ }
        assertEquals(2, accepted)
        assertEquals(2, canceled)
        assertFalse(auth.current())
    }

    @Test
    fun unlockTimesOutWhileVisibleAndNeverRevivesAnOldSelectionOrForm() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vault = AlphaKeystorePasswordVault(
            File(tempFolder.newFolder("vault-expiry"), "vault.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        vault.save(VaultCredentialDraft(label = "Account", password = "initial"))
        val controller = PasswordVaultController(FakeVaultBridge(), vault, FakePasswordSystemAdapter(), dispatcher, dispatcher)
        var selected = true
        try {
            AlphaAutofillSession.monotonicClockMs = { testScheduler.currentTime }
            controller.onUnlockAuthenticated { selected }
            selected = false
            runCurrent()
            assertFalse(controller.state.value.unlocked)
            selected = true
            controller.onUnlockAuthenticated { selected }
            runCurrent()
            val original = controller.state.value.run { row(entries.single()) }
            controller.onRevealAuthenticated(original)
            runCurrent()
            controller.openEditEntryEditor(original)
            runCurrent()
            controller.updateEditorDraft { it.copy(password = "unsaved") }
            controller.updateSearchQuery("account")
            advanceTimeBy(AlphaAutofillSession.UNLOCK_TTL_MS - 1L)
            assertTrue(original.id in controller.state.value.revealedEntryIds)
            assertNotNull(controller.state.value.editorDraft)
            AlphaAutofillSession.markUnlocked()
            advanceTimeBy(1L)
            runCurrent()
            val expired = controller.state.value
            assertFalse(expired.unlocked)
            assertTrue(expired.entries.isEmpty())
            assertTrue(expired.revealedEntryIds.isEmpty())
            assertTrue(expired.searchQuery.isEmpty())
            assertNull(expired.editorDraft)

            controller.onUnlockAuthenticated { selected }
            runCurrent()
            controller.onRevealAuthenticated(original)
            runCurrent()
            controller.openEditEntryEditor(original, authenticated = true)
            runCurrent()
            controller.deleteEntry(original)
            runCurrent()
            assertNull(controller.state.value.editorDraft)
            assertTrue(controller.state.value.revealedEntryIds.isEmpty())
            assertEquals("initial", vault.loadAll().single().password)
            val latest = controller.state.value.run { row(entries.single()) }
            controller.onRevealAuthenticated(latest)
            selected = false
            runCurrent()
            assertFalse(controller.state.value.unlocked)
        } finally {
            controller.close()
            AlphaAutofillSession.resetClockForTest()
        }
    }

    @Test
    fun aSessionChangeDuringEncryptionPreventsTheFinalWrite() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val real = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        var sameSession = true
        val cipher = object : VaultCipher by real {
            override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray =
                real.encrypt(plaintext, aad).also { sameSession = false }
        }
        val vault = AlphaKeystorePasswordVault(File(tempFolder.newFolder("vault-expired-write"), "vault.enc"), cipher)
        val controller = PasswordVaultController(FakeVaultBridge(), vault, FakePasswordSystemAdapter(), dispatcher, dispatcher)
        try {
            controller.onUnlockAuthenticated(session = { sameSession })
            runCurrent()
            controller.openNewEntryEditor()
            controller.updateEditorDraft { it.copy(label = "Account", password = "test") }
            controller.saveEditorDraft()
            runCurrent()
            assertFalse(sameSession)
            assertFalse(vault.hasVaultFile())
            assertFalse(controller.state.value.unlocked)
            assertNull(controller.state.value.editorDraft)
        } finally {
            controller.close()
        }
    }

    @Test
    fun editsFromAnotherVaultInstanceCannotBeRevealedOverwrittenOrDeletedByStaleRows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val file = File(tempFolder.newFolder("vault-revision"), "vault.enc")
        val cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        val vault = AlphaKeystorePasswordVault(file, cipher)
        val other = AlphaKeystorePasswordVault(file, cipher)
        val draft = VaultCredentialDraft(label = "Account", password = "first")
        vault.save(draft)
        val controller = PasswordVaultController(FakeVaultBridge(), vault, FakePasswordSystemAdapter(), dispatcher, dispatcher)
        try {
            controller.onUnlockAuthenticated()
            runCurrent()
            val selected = controller.state.value.run { row(entries.single()) }
            controller.openEditEntryEditor(selected, authenticated = true)
            runCurrent()
            assertNotNull(controller.state.value.editorDraft)
            controller.updateEditorDraft { it.copy(password = "conflict") }
            other.save(draft.copy(editingId = selected.id, editingRevision = selected.revision, password = "new value"))
            controller.saveEditorDraft()
            runCurrent()
            assertNotNull(controller.state.value.errorMessage)
            assertEquals("new value", other.loadAll().single().password)
            controller.dismissEditor()
            controller.onRevealAuthenticated(selected)
            runCurrent()
            assertTrue(controller.state.value.revealedEntryIds.isEmpty())
            controller.openEditEntryEditor(selected, authenticated = true)
            runCurrent()
            assertNull(controller.state.value.editorDraft)
            controller.deleteEntry(selected)
            runCurrent()
            assertNotNull(controller.state.value.errorMessage)
            assertEquals("new value", other.loadAll().single().password)

            val current = other.loadAll().single()
            val edit = draft.copy(editingId = current.id, editingRevision = current.revision)
            assertTrue(runCatching { vault.save(edit) { false } }.isFailure)
            assertTrue(runCatching { vault.delete(current.id, current.revision) { false } }.isFailure)
            assertEquals("new value", other.loadAll().single().password)
            other.delete(current.id, current.revision)
            assertTrue(runCatching { vault.save(edit) }.isFailure)
            assertTrue(other.loadAll().isEmpty())
        } finally {
            controller.close()
        }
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
