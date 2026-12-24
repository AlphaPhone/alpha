package ai.alphacompute.os.settings.byok

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.vault.AesGcmVaultCipher
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ProviderKeysControllerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingBridge(
        private val unsupportedPlugins: Set<String> = emptySet(),
    ) : SettingsPlatformBridge {
        var malformedMethod: String? = null
        var failedMethod: String? = null
        var confirmsRevision = true
        var busyMethod: String? = null
        var beforeReply: (String) -> Unit = {}
        var savedConfig = "{}"
        val coreCalls = mutableListOf<Triple<String, String, String>>()

        override val isPlatformConnected: Boolean = true
        override val residentSession = MutableStateFlow<ResidentSession?>(null)

        override fun start() = Unit
        override fun close() = Unit

        override suspend fun agentRequest(
            session: ResidentSession,
            method: String,
            path: String,
            bodyJson: String?,
            timeoutMs: Long,
        ): SettingsBrokerReply = SettingsBrokerReply(status = 200, body = "{}")

        override suspend fun cloudRequest(
            method: String,
            path: String,
            queryJson: String,
            headersJson: String,
            bodyJson: String?,
            expectedCredentialId: String?,
            timeoutMs: Long,
        ): SettingsBrokerReply = SettingsBrokerReply(status = 200, body = "{}")

        override suspend fun signInCall(method: String, argsJson: String, current: (() -> Boolean)?): String = """{"signedIn":false}"""

        override suspend fun corePluginCall(
            pluginName: String,
            method: String,
            argsJson: String,
        ): CorePluginReply {
            coreCalls += Triple(pluginName, method, argsJson)
            if (method == busyMethod) {
                return CorePluginReply(ok = false, errorCode = "BUSY", errorMessage = "private fixture")
            }
            if (pluginName in unsupportedPlugins || method == failedMethod) {
                return CorePluginReply(
                    ok = false,
                    errorCode = "UNSUPPORTED_PLUGIN",
                    errorMessage = "Unsupported plugin: $pluginName",
                )
            }
            val args = requireNotNull(SettingsJson.parseObject(argsJson))
            val body = when {
                malformedMethod == method -> """{"ok":true,"mode":"local","config":{}}"""
                method == "saveConfig" || method == "saveVoiceConfig" -> {
                    val config = SettingsJson.obj(
                        "configured" to "true",
                        "hasApiKey" to "true",
                        "enabled" to "true",
                        "version" to "7",
                        "updatedAtMs" to "1750000000123",
                        "maskedKey" to SettingsJson.quote(AlphaByokKeyStore.maskApiKey(requireNotNull(args.str("apiKey")))),
                        "provider" to SettingsJson.quote(requireNotNull(args.str("provider"))),
                        "baseUrl" to args.str("baseUrl")?.let(SettingsJson::quote),
                        "model" to args.str("model")?.let(SettingsJson::quote),
                        "preferredProvider" to args.str("provider")?.let(SettingsJson::quote),
                        "modelId" to args.str("modelId")?.let(SettingsJson::quote),
                        "voiceId" to args.str("voiceId")?.let(SettingsJson::quote),
                    )
                    if (method == "saveConfig") savedConfig = config
                    """{"ok":true,"config":$config}"""
                }
                method == "getConfig" -> savedConfig
                method == "clearConfigIfCurrent" || method == "clearVoiceConfigIfCurrent" ->
                    """{"ok":true,"config":{"configured":false,"hasApiKey":false,"enabled":false}}"""
                method == "setMode" -> SettingsJson.obj(
                    "ok" to "true",
                    "mode" to SettingsJson.quote(requireNotNull(args.str("mode"))),
                    "directConfig" to if (confirmsRevision) args.obj("directConfig")?.let(SettingsJson::encode) else null,
                )
                else -> """{"ok":true}"""
            }
            beforeReply(method)
            return CorePluginReply(ok = true, result = SettingsJson.parseObject(body))
        }

        override suspend fun setAgentGoogleConsent(gmailChanges: Boolean, calendarEdits: Boolean): Boolean = true

        override suspend fun diagnosticsFactsJson(): String? = null

        override fun openExternalUrl(url: String): Boolean = true

        override fun observePlatformEvents(listener: (eventName: String, payloadJson: String) -> Unit): () -> Unit = {}
    }

    private class FakeVerifier(
        var llmResult: KeyVerificationResult = KeyVerificationResult(ok = true, statusCode = 200, message = "Connection verified (HTTP 200)."),
        var voiceResult: KeyVerificationResult = KeyVerificationResult(ok = true, statusCode = 200, message = "Connection verified (HTTP 200)."),
    ) : ProviderKeyVerifier {
        val llmProbes = mutableListOf<List<String>>()
        val voiceProbes = mutableListOf<Pair<String, String>>()
        var beforeAnswer: suspend () -> Unit = {}

        override suspend fun verifyLlmKey(
            providerId: String,
            baseUrl: String,
            model: String,
            apiKey: String,
        ): KeyVerificationResult {
            llmProbes += listOf(providerId, baseUrl, model, apiKey)
            beforeAnswer()
            return llmResult
        }

        override suspend fun verifyVoiceKey(
            providerId: String,
            apiKey: String,
        ): KeyVerificationResult {
            voiceProbes += providerId to apiKey
            beforeAnswer()
            return voiceResult
        }
    }

    @Test
    fun byokKeyStoreEncryptsAtRestDetectsTamperAndRedactsToString() {
        val file = File(tempFolder.root, "byok/keys.enc")
        val cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        val store = AlphaByokKeyStore(storeFile = file, cipher = cipher)

        val llmCreds = ByokLlmCredentials(
            providerId = "cerebras",
            baseUrl = "https://api.cerebras.ai/v1",
            model = "qwen-3.8-27b",
            apiKey = "csk-secret-value-9876",
            verifiedAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L,
        )
        assertFalse(llmCreds.toString().contains("secret-value"))
        assertEquals("csk-...9876", llmCreds.maskedKey)
        assertEquals("****", AlphaByokKeyStore.maskApiKey("short"))

        store.saveLlm(llmCreds)
        assertTrue(store.hasStoredFile())
        val rawDiskText = String(file.readBytes(), StandardCharsets.UTF_8)
        assertFalse(rawDiskText.contains("csk-secret-value-9876"))

        val reloaded = store.load()
        assertEquals(llmCreds, reloaded.llm)
        assertNull(reloaded.voice)

        val wrongKeyStore = AlphaByokKeyStore(
            storeFile = file,
            cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        try {
            wrongKeyStore.load()
            fail("Expected decryption failure with wrong key")
        } catch (_: GeneralSecurityException) {
        }

        val tampered = file.readBytes()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        file.writeBytes(tampered)
        try {
            store.load()
            fail("Expected AEAD failure on tampered ciphertext")
        } catch (_: GeneralSecurityException) {
        }

        val voiceCreds = ByokVoiceCredentials(
            providerId = "cartesia",
            modelId = "sonic-3.5",
            voiceId = "voice-abc",
            apiKey = "sk_car_voice_123456",
            verifiedAtMs = 1_700_000_000_500L,
            updatedAtMs = 1_700_000_000_500L,
        )
        assertTrue(runCatching { store.saveLlm(llmCreds) }.isFailure)
        assertTrue(runCatching { store.clearVoice(voiceCreds) }.isFailure)
        assertTrue(tampered.contentEquals(file.readBytes()))
        store.clearAll()
        assertFalse(store.hasStoredFile())
        store.saveLlm(llmCreds)
        assertFalse(voiceCreds.toString().contains("voice_123456"))
        store.saveVoice(voiceCreds)
        assertEquals(voiceCreds, store.load().voice)

        assertTrue(runCatching { store.clearVoice(voiceCreds.copy(apiKey = "sk_car_private_123456")) }.isFailure)
        assertEquals(voiceCreds, store.load().voice)
        assertTrue(runCatching { store.clearLlm(llmCreds.copy(apiKey = "csk-another-value-9876")) }.isFailure)
        assertEquals(llmCreds, store.load().llm)
        store.clearLlm(llmCreds)
        assertNull(store.load().llm)
        assertNotNull(store.load().voice)
        store.clearVoice(voiceCreds)
        assertFalse(store.hasStoredFile())
    }

    @Test
    fun httpsBaseUrlValidatorAcceptsHttpsOnlyAndRejectsUnsafeUrls() {
        assertEquals(
            "https://api.openai.com/v1",
            HttpProviderKeyVerifier.validateHttpsBaseUrl("  https://api.openai.com/v1/ "),
        )
        assertNull(HttpProviderKeyVerifier.validateHttpsBaseUrl("http://api.openai.com/v1"))
        assertNull(HttpProviderKeyVerifier.validateHttpsBaseUrl("https://user:pass@api.openai.com/v1"))
        assertNull(HttpProviderKeyVerifier.validateHttpsBaseUrl("https://api.openai.com/v1?foo=bar"))
        assertNull(HttpProviderKeyVerifier.validateHttpsBaseUrl("https://api.openai.com/v1#frag"))
        assertNull(HttpProviderKeyVerifier.validateHttpsBaseUrl("https://api.openai.com /v1"))
        assertNull(HttpProviderKeyVerifier.validateHttpsBaseUrl(""))
    }

    @Test
    fun controllerVerifiesSavesSwitchesToOwnKeyAndRemovesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val file = File(tempFolder.root, "byok/controller.enc")
        val store = AlphaByokKeyStore(
            storeFile = file,
            cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val verifier = FakeVerifier()
        val modeCallbacks = mutableListOf<LocalAiMode>()
        val configuredCallbacks = mutableListOf<Boolean>()

        val controller = ProviderKeysController(
            keyStore = store,
            bridge = bridge,
            verifier = verifier,
            onSelectLocalAiMode = { modeCallbacks += it },
            onByokConfiguredChanged = { configuredCallbacks += it },
            dispatcher = dispatcher,
            clockMs = { 1_750_000_000_000L },
        )
        controller.start(LocalAiMode.CLOUD)
        assertEquals(listOf(false), configuredCallbacks)

        controller.selectAiEngine(LocalAiMode.OWN_KEY)
        advanceUntilIdle()
        assertEquals(LocalAiMode.CLOUD, controller.state.value.activeMode)
        assertNotNull(controller.state.value.errorMessage)
        assertTrue(modeCallbacks.isEmpty())
        assertTrue(bridge.coreCalls.isEmpty())

        controller.selectLlmProvider("anthropic")
        assertEquals("https://api.anthropic.com/v1", controller.state.value.llmBaseUrl)
        assertEquals("claude-sonnet-4-5", controller.state.value.llmModel)

        controller.updateLlmApiKeyInput("sk-ant-bad-key-0001")
        verifier.llmResult = KeyVerificationResult(ok = false, statusCode = 401, message = "Provider rejected the API key (HTTP 401).")
        controller.saveLlmKey(verifyBeforeSave = true)
        advanceUntilIdle()
        assertNull(controller.state.value.savedLlm)
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("401"))
        assertFalse(store.hasStoredFile())

        verifier.llmResult = KeyVerificationResult(ok = true, statusCode = 200, message = "Connection verified (HTTP 200).")
        controller.updateLlmApiKeyInput("sk-ant-valid-key-7788")
        controller.saveLlmKey(verifyBeforeSave = true)
        advanceUntilIdle()

        val saved = requireNotNull(controller.state.value.savedLlm)
        assertEquals("anthropic", saved.providerId)
        assertEquals("sk-a...7788", saved.maskedKey)
        assertEquals("", controller.state.value.llmApiKeyInput)
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertEquals(listOf(LocalAiMode.OWN_KEY), modeCallbacks)
        assertEquals(true, configuredCallbacks.last())
        assertEquals(CoreKeyRevision(7, 1750000000123L), store.load().selectedLlm)
        assertTrue(store.cachedSetup(false))
        assertTrue(controller.state.value.coreBridgeSynced)
        assertTrue(bridge.coreCalls.any { it.first == "ElizaDirectLlm" && it.second == "saveConfig" })
        assertTrue(bridge.coreCalls.any { it.first == "AlphaLocalLlm" && it.second == "setMode" && it.third.contains("own-key") })
        val modePayload = bridge.coreCalls.single { it.second == "setMode" }.third
        val guard = requireNotNull(SettingsJson.parseObject(modePayload)?.obj("directConfig"))
        assertEquals(7L, guard.long("version"))
        assertEquals(1_750_000_000_123L, guard.long("updatedAtMs"))
        assertFalse(modePayload.contains("apiKey") || modePayload.contains("sk-ant-valid-key-7788"))

        controller.selectVoiceProvider("openai")
        assertEquals("gpt-4o-mini-tts", controller.state.value.voiceModelId)
        assertEquals("coral", controller.state.value.voiceVoiceId)
        controller.updateVoiceApiKeyInput("sk-voice-valid-5566")
        controller.testVoiceConnection()
        advanceUntilIdle()
        assertEquals("Connection verified (HTTP 200).", controller.state.value.voiceVerifiedMessage)

        controller.saveVoiceKey(verifyBeforeSave = true)
        advanceUntilIdle()
        assertEquals("sk-v...5566", controller.state.value.savedVoice?.maskedKey)
        assertTrue(bridge.coreCalls.any { it.first == "ElizaDirectVoice" && it.second == "saveVoiceConfig" && it.third.contains("\"enabled\":true") })
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("synced with Alpha"))

        controller.updateLlmModel("claude-haiku-4-5")
        controller.testLlmConnection()
        advanceUntilIdle()
        assertEquals("anthropic", verifier.llmProbes.last().first())
        val probes = verifier.llmProbes.size to verifier.voiceProbes.size
        val calls = bridge.coreCalls.size
        controller.updateLlmBaseUrl("https://proxy.example/v1")
        assertNull(controller.state.value.matchingLlm)
        controller.testLlmConnection()
        advanceUntilIdle()
        controller.saveLlmKey()
        advanceUntilIdle()
        assertEquals("https://api.anthropic.com/v1", store.load().llm?.baseUrl)
        controller.updateLlmBaseUrl("https://api.anthropic.com/v1/")
        assertEquals(saved, controller.state.value.matchingLlm)
        controller.updateLlmApiKeyInput("typed-for-anthropic")
        controller.selectLlmProvider("custom")
        assertEquals("", controller.state.value.llmApiKeyInput)
        controller.updateLlmBaseUrl("https://custom.example/v1")
        controller.updateLlmModel("chat")
        controller.updateLlmApiKeyInput("typed-for-custom")
        controller.updateLlmBaseUrl("https://different.example/v1")
        assertEquals("", controller.state.value.llmApiKeyInput)
        assertNull(controller.state.value.matchingLlm)
        controller.testLlmConnection()
        advanceUntilIdle()
        controller.saveLlmKey()
        advanceUntilIdle()
        controller.updateVoiceApiKeyInput("typed-for-openai")
        controller.selectVoiceProvider("cartesia")
        assertEquals("", controller.state.value.voiceApiKeyInput)
        assertNull(controller.state.value.matchingVoice)
        controller.testVoiceConnection()
        advanceUntilIdle()
        controller.saveVoiceKey()
        advanceUntilIdle()
        assertEquals(probes, verifier.llmProbes.size to verifier.voiceProbes.size)
        assertEquals(calls, bridge.coreCalls.size)
        assertEquals("anthropic", store.load().llm?.providerId)
        assertEquals("openai", store.load().voice?.providerId)

        controller.removeVoiceKey()
        advanceUntilIdle()
        assertNull(controller.state.value.savedVoice)
        val voiceRemoval = bridge.coreCalls.single { it.first == "ElizaDirectVoice" && it.second == "clearVoiceConfigIfCurrent" }
        assertTrue(voiceRemoval.third == bridge.coreCalls.single { it.second == "saveVoiceConfig" }.third)
        assertNull(store.load().voice)
        assertNotNull(store.load().llm)

        controller.removeLlmKey()
        advanceUntilIdle()
        assertNull(controller.state.value.savedLlm)
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertEquals("Setup", controller.state.value.hubStatusPill)
        assertFalse(controller.state.value.coreBridgeSynced)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("paused"))
        assertEquals(listOf(LocalAiMode.OWN_KEY), modeCallbacks)
        assertEquals(1, bridge.coreCalls.count { it.second == "setMode" })
        assertFalse(bridge.coreCalls.any { it.second == "setMode" && it.third.contains("cloud") })
        assertEquals(false, configuredCallbacks.last())
        val clear = bridge.coreCalls.single { it.first == "ElizaDirectLlm" && it.second == "clearConfigIfCurrent" }
        assertTrue(clear.third == bridge.coreCalls.single { it.second == "saveConfig" }.third)
        controller.selectAiEngine(LocalAiMode.CLOUD)
        advanceUntilIdle()
        assertEquals(listOf(LocalAiMode.OWN_KEY, LocalAiMode.CLOUD), modeCallbacks)
        assertEquals(LocalAiMode.CLOUD, controller.state.value.activeMode)
        assertNull(SettingsJson.parseObject(bridge.coreCalls.last().third)?.get("directConfig"))

        controller.close()
    }

    // spec/app/account/provider.md, "The agent answers with the owner's key, with Cloud while the plan allows, or not at all"
    @Test
    fun anObservedEngineChangeRetiresOlderChecksAndReceiptsEvenAfterReturningToCloud() = runTest {
        for (change in listOf("verification", "saveConfig", "setMode", "unchanged")) {
            val store = AlphaByokKeyStore(
                File(tempFolder.root, "engine-$change.enc"),
                AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
            )
            val bridge = RecordingBridge()
            val started = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val verifier = FakeVerifier().apply { beforeAnswer = { started.complete(Unit); answer.await() } }
            val selected = mutableListOf<LocalAiMode>()
            val controller = ProviderKeysController(
                store, bridge, verifier, onSelectLocalAiMode = { selected += it },
                dispatcher = StandardTestDispatcher(testScheduler),
            )
            try {
                controller.start(LocalAiMode.CLOUD)
                controller.updateLlmApiKeyInput("csk-proposed-9999")
                bridge.beforeReply = { method ->
                    if (change == method) controller.syncExternalMode(LocalAiMode.LOCAL)
                }
                controller.saveLlmKey()
                started.await()
                if (change == "verification") controller.syncExternalMode(LocalAiMode.LOCAL)
                controller.syncExternalMode(LocalAiMode.CLOUD)
                answer.complete(Unit)
                advanceUntilIdle()
                val state = controller.state.value
                assertNull(state.busyAction)
                assertEquals(change != "verification", store.hasStoredFile())
                val expected = when (change) {
                    "verification" -> emptyList()
                    "saveConfig" -> listOf("saveConfig")
                    else -> listOf("saveConfig", "setMode")
                }
                assertEquals(expected, bridge.coreCalls.map { it.second })
                if (change == "unchanged") {
                    assertEquals(listOf(LocalAiMode.OWN_KEY), selected)
                    assertTrue(state.coreBridgeSynced)
                    assertEquals(LocalAiMode.OWN_KEY, state.activeMode)
                } else {
                    assertTrue(selected.isEmpty())
                    assertFalse(state.coreBridgeSynced)
                    assertNull(store.load().confirmedTextKey())
                    assertEquals(if (change == "verification") LocalAiMode.CLOUD else LocalAiMode.LOCAL, state.activeMode)
                    assertTrue(state.errorMessage.orEmpty().contains("engine changed"))
                }
            } finally {
                answer.complete(Unit)
                controller.close()
            }
        }
    }

    // spec/app/account/provider.md, "Story: Use my own key"
    @Test
    fun leavingTheEditorRetiresTypedKeysAndPendingChecksBeforeSaving() = runTest {
        for (voice in listOf(false, true)) {
            val store = AlphaByokKeyStore(
                File(tempFolder.root, "leaving-$voice.enc"),
                AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
            )
            val bridge = RecordingBridge()
            val started = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val verifier = FakeVerifier().apply { beforeAnswer = { started.complete(Unit); answer.await() } }
            val controller = ProviderKeysController(store, bridge, verifier, dispatcher = StandardTestDispatcher(testScheduler))
            controller.start(LocalAiMode.CLOUD)
            controller.updateLlmApiKeyInput("csk-proposed-9999")
            controller.updateVoiceApiKeyInput("sk_car_proposed_9999")
            if (voice) controller.saveVoiceKey() else controller.saveLlmKey()
            started.await()
            controller.retireInput()
            answer.complete(Unit)
            advanceUntilIdle()
            val state = controller.state.value
            assertEquals("", state.llmApiKeyInput)
            assertEquals("", state.voiceApiKeyInput)
            assertNull(state.busyAction)
            assertNull(state.statusMessage)
            assertNull(state.llmVerifiedMessage)
            assertNull(state.voiceVerifiedMessage)
            assertTrue(bridge.coreCalls.isEmpty())
            assertFalse(store.hasStoredFile())
            controller.close()
        }
    }

    // spec/app/account/provider.md, "Story: Use my own key"
    @Test
    fun unreachableVoiceProviderLeavesBothCopiesAloneAndClearsThePreviousSuccess() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "offline-voice.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val verifier = FakeVerifier()
        val controller = ProviderKeysController(store, bridge, verifier, dispatcher = StandardTestDispatcher(testScheduler))
        controller.start(LocalAiMode.LOCAL)
        controller.updateVoiceApiKeyInput("sk_car_first_9999")
        controller.saveVoiceKey()
        advanceUntilIdle()
        val saved = requireNotNull(store.load().voice)
        assertNotNull(controller.state.value.voiceVerifiedMessage)
        assertNotNull(controller.state.value.statusMessage)
        bridge.coreCalls.clear()
        controller.updateVoiceApiKeyInput("sk_car_next_8888")
        assertNull(controller.state.value.voiceVerifiedMessage)
        assertNull(controller.state.value.statusMessage)
        verifier.voiceResult = KeyVerificationResult(ok = false, message = "Provider unreachable.")
        controller.saveVoiceKey()
        advanceUntilIdle()
        assertEquals(saved, store.load().voice)
        assertEquals(saved.maskedKey, controller.state.value.savedVoice?.maskedKey)
        assertEquals("Provider unreachable.", controller.state.value.errorMessage)
        assertNull(controller.state.value.statusMessage)
        assertNull(controller.state.value.voiceVerifiedMessage)
        assertTrue(bridge.coreCalls.isEmpty())
        controller.close()
    }

    // spec/app/account/provider.md, "Story: Restart or erase"
    @Test
    fun onlyTheExactConfirmedTextKeySurvivesOfflineSetupChecks() {
        val file = File(tempFolder.root, "setup.enc")
        val cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey())
        val store = AlphaByokKeyStore(file, cipher)
        val voice = ByokVoiceCredentials("cartesia", "model", "voice", "sk_car_voice_9999")
        val original = ByokLlmCredentials("custom", "https://one.example/v1", "model", "same-original-9999")
        val first = CoreKeyRevision(1, 456L)
        store.saveVoice(voice)
        assertFalse(store.cachedSetup(true))
        store.saveLlm(original)
        assertFalse(store.cachedSetup(true))
        store.confirmLlm(original, first)
        assertTrue(AlphaByokKeyStore(file, cipher).cachedSetup(false))
        store.clearVoice(voice)
        assertTrue(store.cachedSetup(false))
        val oldSelection = requireNotNull(store.confirmedTextKey())
        val rebound = original.copy(baseUrl = "https://two.example/v1")
        store.saveLlm(rebound, original)
        assertFalse(store.cachedSetup(true))
        assertTrue(runCatching { store.confirmLlm(original, first) }.isFailure)
        store.confirmLlm(rebound, first)
        store.forgetSelection(oldSelection)
        assertTrue(store.cachedSetup(false))
        val rotated = rebound.copy(apiKey = "same-replaced-9999")
        assertEquals(rebound.maskedKey, rotated.maskedKey)
        store.saveLlm(rotated, rebound)
        assertFalse(store.cachedSetup(true))
        assertTrue(runCatching { store.confirmLlm(rebound, first) }.isFailure)
        file.writeText("damaged")
        assertFalse(store.cachedSetup(true))
    }

    @Test
    fun controllerReportsHonestFallbackStatusWhenCoreDirectPluginsAreNotRegistered() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val file = File(tempFolder.root, "byok/fallback.enc")
        val store = AlphaByokKeyStore(
            storeFile = file,
            cipher = AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge(unsupportedPlugins = setOf("ElizaDirectLlm", "ElizaDirectVoice"))
        val verifier = FakeVerifier()

        val controller = ProviderKeysController(
            keyStore = store,
            bridge = bridge,
            verifier = verifier,
            dispatcher = dispatcher,
            clockMs = { 1_750_000_000_000L },
        )
        controller.start(LocalAiMode.CLOUD)

        controller.updateLlmApiKeyInput("csk-fallback-key-4321")
        controller.saveLlmKey(verifyBeforeSave = true)
        advanceUntilIdle()

        assertNotNull(controller.state.value.savedLlm)
        assertEquals(LocalAiMode.CLOUD, controller.state.value.activeMode)
        assertFalse(controller.state.value.coreBridgeSynced)
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("did not confirm"))
        assertFalse(bridge.coreCalls.any { it.second == "setMode" })
        assertFalse(store.cachedSetup(true))

        controller.updateVoiceApiKeyInput("sk_car_fallback_9999")
        controller.saveVoiceKey(verifyBeforeSave = true)
        advanceUntilIdle()

        assertNotNull(controller.state.value.savedVoice)
        assertNull(controller.state.value.statusMessage)
        assertNull(controller.state.value.voiceVerifiedMessage)
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("Saved in Settings"))
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("cannot sync"))

        controller.close()
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    @Test
    fun saveAndSelectionRequireBothTheMatchingKeyAndTheExactModeReceipt() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "provider.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val selected = mutableListOf<LocalAiMode>()
        val controller = ProviderKeysController(
            store, bridge, FakeVerifier(), onSelectLocalAiMode = { selected += it },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        controller.start(LocalAiMode.LOCAL)
        assertEquals("Local", controller.state.value.hubStatusPill)
        bridge.busyMethod = "saveConfig"
        controller.updateLlmApiKeyInput("csk-fixture-secret")
        controller.saveLlmKey()
        advanceUntilIdle()
        val busy = requireNotNull(controller.state.value.errorMessage)
        assertTrue(busy.contains("busy"))
        assertFalse(busy.contains("private fixture"))
        assertFalse(busy.contains("csk-fixture-secret"))
        assertEquals("csk-fixture-secret", store.load().llm?.apiKey)
        assertEquals("", controller.state.value.llmApiKeyInput)
        assertNull(controller.state.value.busyAction)
        controller.selectAiEngine(LocalAiMode.OWN_KEY)
        advanceUntilIdle()
        assertEquals(busy, controller.state.value.errorMessage)
        assertFalse(controller.state.value.coreBridgeSynced)
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        assertTrue(selected.isEmpty())
        assertEquals(listOf("saveConfig", "saveConfig"), bridge.coreCalls.map { it.second })
        bridge.coreCalls.clear()
        bridge.busyMethod = null
        bridge.malformedMethod = "saveConfig"
        controller.updateLlmApiKeyInput("csk-fixture-secret")
        controller.saveLlmKey()
        advanceUntilIdle()
        assertEquals(listOf("saveConfig"), bridge.coreCalls.map { it.second })
        assertFalse(controller.state.value.coreBridgeSynced)
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        bridge.malformedMethod = "setMode"
        controller.selectAiEngine(LocalAiMode.OWN_KEY)
        advanceUntilIdle()
        assertEquals(listOf("saveConfig", "saveConfig", "setMode"), bridge.coreCalls.map { it.second })
        assertTrue(selected.isEmpty())
        assertFalse(controller.state.value.coreBridgeSynced)
        assertNotNull(controller.state.value.errorMessage)
        bridge.malformedMethod = null
        bridge.confirmsRevision = false
        controller.selectAiEngine(LocalAiMode.OWN_KEY)
        advanceUntilIdle()
        assertTrue(selected.isEmpty())
        assertFalse(controller.state.value.coreBridgeSynced)
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        bridge.confirmsRevision = true
        controller.selectAiEngine(LocalAiMode.OWN_KEY)
        advanceUntilIdle()
        assertTrue(controller.state.value.coreBridgeSynced)
        assertEquals(listOf(LocalAiMode.OWN_KEY), selected)
        for (current in listOf(true, false)) {
            if (!current) bridge.savedConfig = bridge.savedConfig.replace("\"version\":7", "\"version\":8")
            val reopened = ProviderKeysController(
                store, bridge, FakeVerifier(), dispatcher = StandardTestDispatcher(testScheduler),
            )
            reopened.start()
            reopened.syncExternalMode(LocalAiMode.OWN_KEY)
            advanceUntilIdle()
            assertEquals(current, reopened.state.value.coreBridgeSynced)
            reopened.close()
        }
        bridge.failedMethod = "setMode"
        controller.selectAiEngine(LocalAiMode.CLOUD)
        advanceUntilIdle()
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertNull(controller.state.value.statusMessage)
        assertNotNull(controller.state.value.errorMessage)
        assertEquals(listOf(LocalAiMode.OWN_KEY), selected)
        controller.close()
    }

    // spec/app/account/provider.md, "Only removing the text key in use clears the provider choice in Account"
    @Test
    fun removalKeepsTheLocalCopyUntilCoreConfirmsAndNeverReassignsTheProvider() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "provider.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val controller = ProviderKeysController(
            store, bridge, FakeVerifier(), dispatcher = StandardTestDispatcher(testScheduler),
        )
        controller.start(LocalAiMode.CLOUD)
        controller.updateLlmApiKeyInput("csk-fixture-secret")
        controller.saveLlmKey()
        advanceUntilIdle()
        val expected = requireNotNull(store.load().llm)
        bridge.coreCalls.clear()
        bridge.busyMethod = "clearConfigIfCurrent"
        controller.removeLlmKey()
        advanceUntilIdle()
        assertEquals(listOf("clearConfigIfCurrent"), bridge.coreCalls.map { it.second })
        assertEquals(expected, store.load().llm)
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertFalse(controller.state.value.coreBridgeSynced)
        assertNull(controller.state.value.busyAction)
        val busy = requireNotNull(controller.state.value.errorMessage)
        assertTrue(busy.contains("busy"))
        assertFalse(busy.contains("private fixture"))
        bridge.coreCalls.clear()
        bridge.busyMethod = null
        bridge.failedMethod = "clearConfigIfCurrent"
        controller.removeLlmKey()
        advanceUntilIdle()
        assertEquals(expected, store.load().llm)
        assertNotNull(controller.state.value.savedLlm)
        assertNotNull(controller.state.value.errorMessage)
        assertFalse(controller.state.value.coreBridgeSynced)
        bridge.failedMethod = null
        bridge.malformedMethod = "clearConfigIfCurrent"
        controller.removeLlmKey()
        advanceUntilIdle()
        assertEquals(expected, store.load().llm)
        assertNotNull(controller.state.value.errorMessage)
        bridge.malformedMethod = null
        controller.syncExternalMode(LocalAiMode.LOCAL)
        controller.removeLlmKey()
        advanceUntilIdle()
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        assertNull(store.load().llm)
        assertNull(controller.state.value.savedLlm)
        assertEquals(List(3) { "clearConfigIfCurrent" }, bridge.coreCalls.map { it.second })
        controller.close()
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    @Test
    fun unreadableSavedKeyCannotSelectCloudOrActivateAnOlderCoreKey() = runTest {
        val file = File(tempFolder.root, "provider.enc")
        val store = AlphaByokKeyStore(file, AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()))
        val bridge = RecordingBridge()
        val controller = ProviderKeysController(
            store, bridge, FakeVerifier(), dispatcher = StandardTestDispatcher(testScheduler),
        )
        controller.start(LocalAiMode.CLOUD)
        controller.updateLlmApiKeyInput("csk-fixture-secret")
        controller.saveLlmKey()
        advanceUntilIdle()
        bridge.coreCalls.clear()
        file.writeBytes(byteArrayOf(1, 2, 3))
        controller.selectAiEngine(LocalAiMode.OWN_KEY)
        advanceUntilIdle()
        assertFalse(controller.state.value.coreBridgeSynced)
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertTrue(bridge.coreCalls.isEmpty())
        controller.start(LocalAiMode.OWN_KEY)
        assertEquals("Setup", controller.state.value.hubStatusPill)
        assertNotNull(controller.state.value.errorMessage)
        assertTrue(file.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        controller.close()
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    @Test
    fun delayedProviderReceiptsCannotSelectOrRemoveAReplacementWithTheSameMask() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "replacement.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val selected = mutableListOf<LocalAiMode>()
        val configured = mutableListOf<Boolean>()
        val controller = ProviderKeysController(
            store, bridge, FakeVerifier(),
            onSelectLocalAiMode = { selected += it },
            onByokConfiguredChanged = { configured += it },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        controller.start(LocalAiMode.LOCAL)
        bridge.beforeReply = {
            val saved = requireNotNull(store.load().llm)
            store.saveLlm(saved.copy(apiKey = "csk-second-9876"), saved)
        }
        controller.updateLlmApiKeyInput("csk-first-9876")
        controller.saveLlmKey()
        advanceUntilIdle()
        assertEquals(listOf("saveConfig"), bridge.coreCalls.map { it.second })
        assertFalse(controller.state.value.coreBridgeSynced)
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        controller.start(LocalAiMode.LOCAL)
        bridge.beforeReply = {
            val saved = requireNotNull(store.load().llm)
            store.saveLlm(saved.copy(apiKey = "csk-third-9876"), saved)
        }
        controller.removeLlmKey()
        advanceUntilIdle()
        assertEquals(listOf("saveConfig", "clearConfigIfCurrent"), bridge.coreCalls.map { it.second })
        assertEquals("csk-third-9876", store.load().llm?.apiKey)
        assertNotNull(controller.state.value.errorMessage)
        assertFalse(controller.state.value.coreBridgeSynced)
        for (reselect in listOf(false, true)) {
            controller.start(LocalAiMode.LOCAL)
            configured.clear()
            bridge.coreCalls.clear()
            bridge.beforeReply = { method ->
                if (method == "setMode") {
                    val saved = requireNotNull(store.load().llm)
                    store.saveLlm(saved.copy(apiKey = if (reselect) "csk-sixth-9876" else "csk-fifth-9876"), saved)
                }
            }
            if (reselect) {
                controller.selectAiEngine(LocalAiMode.OWN_KEY)
            } else {
                controller.updateLlmApiKeyInput("csk-fourth-9876")
                controller.saveLlmKey()
            }
            advanceUntilIdle()
            assertEquals(listOf("saveConfig", "setMode"), bridge.coreCalls.map { it.second })
            assertTrue(selected.isEmpty() && configured.isEmpty())
            assertFalse(controller.state.value.coreBridgeSynced)
            assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
            assertNotNull(controller.state.value.errorMessage)
        }
        controller.close()
    }

    @Test
    fun voiceRemovalWaitsForCoreAndRefusesReplacementsEvenWithTheSameMaskAndTimestamp() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "voice.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val verifier = FakeVerifier()
        val controller = ProviderKeysController(store, bridge, verifier, dispatcher = StandardTestDispatcher(testScheduler))
        controller.start(LocalAiMode.LOCAL)
        bridge.malformedMethod = "saveVoiceConfig"
        controller.updateVoiceApiKeyInput("sk-v-first-9876")
        controller.saveVoiceKey()
        advanceUntilIdle()
        assertNull(controller.state.value.statusMessage)
        assertNull(controller.state.value.voiceVerifiedMessage)
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("did not confirm"))
        val original = requireNotNull(store.load().voice)
        val replacement = original.copy(apiKey = "sk-v-second-9876")
        assertEquals(original.maskedKey, replacement.maskedKey)
        val guarded = "clearVoiceConfigIfCurrent"
        bridge.coreCalls.clear()
        for (failed in listOf(true, false)) {
            bridge.failedMethod = if (failed) guarded else null
            bridge.malformedMethod = if (failed) null else guarded
            controller.removeVoiceKey()
            advanceUntilIdle()
            assertEquals(original, store.load().voice)
            val state = controller.state.value
            assertNotNull(state.savedVoice)
            assertNull(state.busyAction)
            assertNull(state.statusMessage)
            assertFalse(requireNotNull(state.errorMessage).contains(original.apiKey))
        }
        assertEquals(listOf(guarded, guarded), bridge.coreCalls.map { it.second })
        bridge.malformedMethod = null
        bridge.coreCalls.clear()
        store.saveVoice(replacement, original)
        controller.testVoiceConnection()
        advanceUntilIdle()
        assertEquals(1, verifier.voiceProbes.size)
        controller.removeVoiceKey()
        advanceUntilIdle()
        assertTrue(bridge.coreCalls.isEmpty())
        assertEquals(replacement, store.load().voice)
        controller.start(LocalAiMode.LOCAL)
        bridge.beforeReply = { store.saveVoice(original, replacement) }
        controller.removeVoiceKey()
        advanceUntilIdle()
        assertEquals(listOf(guarded), bridge.coreCalls.map { it.second })
        assertEquals(original, store.load().voice)
        assertNotNull(controller.state.value.errorMessage)
        assertNull(controller.state.value.statusMessage)
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        controller.start(LocalAiMode.LOCAL)
        bridge.beforeReply = {}
        controller.removeVoiceKey()
        advanceUntilIdle()
        assertNull(store.load().voice)
        assertNull(controller.state.value.savedVoice)
        assertEquals(LocalAiMode.LOCAL, controller.state.value.activeMode)
        controller.close()
    }

    @Test
    fun returningFromVerificationCannotOverwriteAKeyAnotherSettingsVisitSavedOrRemoved() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        for (voice in listOf(false, true)) for (change in listOf("insert", "replace", "remove")) {
            val store = AlphaByokKeyStore(
                File(tempFolder.root, "race-$voice-$change.enc"),
                AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
            )
            val started = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val verifier = FakeVerifier().apply { beforeAnswer = { started.complete(Unit); answer.await() } }
            val bridge = RecordingBridge()
            val selected = mutableListOf<LocalAiMode>()
            val configured = mutableListOf<Boolean>()
            val stale = ProviderKeysController(
                store, bridge, verifier, onSelectLocalAiMode = { selected += it },
                onByokConfiguredChanged = { configured += it }, dispatcher = dispatcher, clockMs = { 123L },
            )
            val fresh = ProviderKeysController(store, RecordingBridge(), FakeVerifier(), dispatcher = dispatcher, clockMs = { 123L })
            fun save(controller: ProviderKeysController, key: String) {
                if (voice) {
                    controller.updateVoiceApiKeyInput(key)
                    controller.saveVoiceKey()
                } else {
                    controller.updateLlmApiKeyInput(key)
                    controller.saveLlmKey()
                }
            }
            fresh.start(LocalAiMode.LOCAL)
            if (change != "insert") {
                save(fresh, "same-original-9876")
                advanceUntilIdle()
            }
            stale.start(LocalAiMode.LOCAL)
            configured.clear()
            save(stale, if (change == "replace") "" else "same-pending-9876")
            started.await()
            assertTrue(bridge.coreCalls.isEmpty())
            assertEquals(if (voice) "save-voice" else "save-llm", stale.state.value.busyAction)
            if (change == "remove") {
                if (voice) fresh.removeVoiceKey() else fresh.removeLlmKey()
            } else {
                save(fresh, "same-replacement-9876")
            }
            advanceUntilIdle()
            val latest = store.load()
            assertEquals(if (change == "remove") null else "same-replacement-9876", if (voice) latest.voice?.apiKey else latest.llm?.apiKey)
            answer.complete(Unit)
            advanceUntilIdle()
            assertEquals(latest, store.load())
            assertTrue(bridge.coreCalls.isEmpty())
            assertTrue(selected.isEmpty() && configured.isEmpty())
            val state = stale.state.value
            assertEquals(LocalAiMode.LOCAL, state.activeMode)
            assertFalse(state.coreBridgeSynced)
            assertNull(state.busyAction)
            assertNull(state.statusMessage)
            assertFalse(requireNotNull(state.errorMessage).contains("same-"))
            if (!voice && change == "replace") {
                stale.selectAiEngine(LocalAiMode.OWN_KEY)
                advanceUntilIdle()
                stale.removeLlmKey()
                advanceUntilIdle()
                assertTrue(bridge.coreCalls.isEmpty())
                assertEquals(latest, store.load())
            }
            stale.close()
            fresh.close()
        }
    }

    @Test
    fun reopeningSettingsWhileAProbeCompletesRetiresTheOldDraftBeforeSaving() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "reopen.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val verifier = FakeVerifier()
        val controller = ProviderKeysController(store, bridge, verifier, dispatcher = StandardTestDispatcher(testScheduler))
        controller.start(LocalAiMode.LOCAL)
        verifier.beforeAnswer = { controller.start(LocalAiMode.CLOUD) }
        controller.selectLlmProvider("custom")
        controller.updateLlmBaseUrl("https://example.test/v1")
        controller.updateLlmModel("chat")
        controller.updateLlmApiKeyInput("secret-for-custom")
        controller.saveLlmKey()
        advanceUntilIdle()
        assertEquals(1, verifier.llmProbes.size)
        assertTrue(bridge.coreCalls.isEmpty())
        assertFalse(store.hasStoredFile())
        val state = controller.state.value
        assertEquals(LocalAiMode.CLOUD, state.activeMode)
        assertEquals("cerebras", state.llmProviderId)
        assertEquals("", state.llmApiKeyInput)
        assertNull(state.busyAction)
        controller.close()
    }

    @Test
    fun independentSlotChangesSurviveVerificationAndALateCoreReplyCannotConfirmAnotherVoiceKey() = runTest {
        val store = AlphaByokKeyStore(
            File(tempFolder.root, "independent.enc"),
            AesGcmVaultCipher(AesGcmVaultCipher.generateEphemeralKey()),
        )
        val bridge = RecordingBridge()
        val verifier = FakeVerifier()
        val controller = ProviderKeysController(store, bridge, verifier, dispatcher = StandardTestDispatcher(testScheduler))
        controller.start(LocalAiMode.LOCAL)
        val voice = ByokVoiceCredentials("openai", "tts", "coral", "sk-v-original-1234")
        verifier.beforeAnswer = { store.saveVoice(voice) }
        controller.updateLlmApiKeyInput("text-original-1234")
        controller.saveLlmKey()
        advanceUntilIdle()
        assertEquals(voice, store.load().voice)
        assertEquals("text-original-1234", store.load().llm?.apiKey)
        assertTrue(controller.state.value.coreBridgeSynced)
        controller.start(LocalAiMode.OWN_KEY)
        verifier.beforeAnswer = {}
        bridge.beforeReply = {
            val previous = requireNotNull(store.load().voice)
            store.saveVoice(previous.copy(apiKey = "sk-v-later-1234"), previous)
        }
        controller.updateVoiceApiKeyInput("sk-v-verified-1234")
        controller.saveVoiceKey()
        advanceUntilIdle()
        assertEquals(listOf("saveConfig", "setMode", "saveVoiceConfig"), bridge.coreCalls.map { it.second })
        assertEquals("sk-v-later-1234", store.load().voice?.apiKey)
        assertEquals("text-original-1234", store.load().llm?.apiKey)
        val state = controller.state.value
        assertEquals(LocalAiMode.OWN_KEY, state.activeMode)
        assertNull(state.statusMessage)
        assertNull(state.voiceVerifiedMessage)
        assertFalse(requireNotNull(state.errorMessage).contains("sk-v-"))
        controller.close()
    }

    @Test
    fun cerebrasPresetListsInkling2SmallWhileKeepingQwenDefault() {
        val cerebras = requireNotNull(ByokPresets.findLlm("cerebras"))
        assertEquals("https://api.cerebras.ai/v1", cerebras.defaultBaseUrl)
        assertEquals("qwen-3.8-27b", cerebras.defaultModel)
        assertTrue(cerebras.suggestedModels.contains("qwen-3.8-27b"))
        assertTrue(cerebras.suggestedModels.contains("inkling-2-small"))
    }
}
