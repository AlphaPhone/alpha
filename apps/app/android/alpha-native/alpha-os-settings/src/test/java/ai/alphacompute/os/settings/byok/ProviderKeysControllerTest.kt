package ai.alphacompute.os.settings.byok

import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsBrokerReply
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import ai.alphacompute.os.settings.vault.AesGcmVaultCipher
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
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
        val coreCalls = mutableListOf<Triple<String, String, String>>()

        override val isPlatformConnected: Boolean = true
        override val isAgentConnected: Boolean = true

        override fun start() = Unit
        override fun close() = Unit

        override suspend fun agentRequest(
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

        override suspend fun signInCall(method: String, argsJson: String): String = """{"signedIn":false}"""

        override suspend fun corePluginCall(
            pluginName: String,
            method: String,
            argsJson: String,
        ): CorePluginReply {
            coreCalls += Triple(pluginName, method, argsJson)
            if (pluginName in unsupportedPlugins) {
                return CorePluginReply(
                    ok = false,
                    errorCode = "UNSUPPORTED_PLUGIN",
                    errorMessage = "Unsupported plugin: $pluginName",
                )
            }
            return CorePluginReply(ok = true)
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

        override suspend fun verifyLlmKey(
            providerId: String,
            baseUrl: String,
            model: String,
            apiKey: String,
        ): KeyVerificationResult {
            llmProbes += listOf(providerId, baseUrl, model, apiKey)
            return llmResult
        }

        override suspend fun verifyVoiceKey(
            providerId: String,
            apiKey: String,
        ): KeyVerificationResult {
            voiceProbes += providerId to apiKey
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

        assertTrue(runCatching { store.saveLlm(llmCreds) }.isFailure)
        assertTrue(runCatching { store.clearVoice() }.isFailure)
        assertTrue(tampered.contentEquals(file.readBytes()))
        store.clearAll()
        assertFalse(store.hasStoredFile())
        store.saveLlm(llmCreds)
        val voiceCreds = ByokVoiceCredentials(
            providerId = "cartesia",
            modelId = "sonic-3.5",
            voiceId = "voice-abc",
            apiKey = "sk_car_voice_123456",
            verifiedAtMs = 1_700_000_000_500L,
            updatedAtMs = 1_700_000_000_500L,
        )
        assertFalse(voiceCreds.toString().contains("voice_123456"))
        store.saveVoice(voiceCreds)
        assertEquals(voiceCreds, store.load().voice)

        store.clearLlm()
        assertNull(store.load().llm)
        assertNotNull(store.load().voice)
        store.clearVoice()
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
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertTrue(modeCallbacks.isEmpty())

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
        assertTrue(controller.state.value.coreBridgeSynced)
        assertTrue(bridge.coreCalls.any { it.first == "ElizaDirectLlm" && it.second == "saveConfig" })
        assertTrue(bridge.coreCalls.any { it.first == "AlphaLocalLlm" && it.second == "setMode" && it.third.contains("own-key") })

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
        assertTrue(bridge.coreCalls.any { it.first == "ElizaDirectVoice" && it.second == "saveVoiceConfig" && it.third.contains("\"clearKey\":true") })

        controller.removeLlmKey()
        advanceUntilIdle()
        assertNull(controller.state.value.savedLlm)
        assertEquals(LocalAiMode.CLOUD, controller.state.value.activeMode)
        assertEquals(LocalAiMode.CLOUD, modeCallbacks.last())
        assertEquals(false, configuredCallbacks.last())
        assertTrue(bridge.coreCalls.any { it.first == "ElizaDirectLlm" && it.second == "clearConfig" })

        controller.close()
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
        assertEquals(LocalAiMode.OWN_KEY, controller.state.value.activeMode)
        assertFalse(controller.state.value.coreBridgeSynced)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Android Keystore"))
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("not yet registered"))

        controller.updateVoiceApiKeyInput("sk_car_fallback_9999")
        controller.saveVoiceKey(verifyBeforeSave = true)
        advanceUntilIdle()

        assertNotNull(controller.state.value.savedVoice)
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("Android Keystore"))
        assertTrue(controller.state.value.statusMessage.orEmpty().contains("not yet registered"))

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
