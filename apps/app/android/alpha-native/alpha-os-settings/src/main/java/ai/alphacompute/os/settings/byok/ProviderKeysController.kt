package ai.alphacompute.os.settings.byok

import ai.alphacompute.ipc.ProviderKeyProbe
import ai.alphacompute.ipc.ProviderKeyProbe.Auth
import ai.alphacompute.nativeipc.LocalAiMode
import ai.alphacompute.os.settings.bridge.CorePluginReply
import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.bridge.SettingsPlatformBridge
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LlmAuthHeaderStyle {
    BEARER,
    ANTHROPIC,
}

data class ByokLlmPreset(
    val id: String,
    val label: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val keyPlaceholder: String,
    val authStyle: LlmAuthHeaderStyle = LlmAuthHeaderStyle.BEARER,
    val editableBaseUrl: Boolean = false,
)

data class ByokVoicePreset(
    val id: String,
    val label: String,
    val defaultModelId: String,
    val suggestedModels: List<String>,
    val defaultVoiceId: String,
    val suggestedVoices: List<String>,
    val keyPlaceholder: String,
)

data class KeyVerificationResult(
    val ok: Boolean,
    val statusCode: Int = 0,
    val message: String,
)

interface ProviderKeyVerifier {
    suspend fun verifyLlmKey(
        providerId: String,
        baseUrl: String,
        model: String,
        apiKey: String,
    ): KeyVerificationResult

    suspend fun verifyVoiceKey(
        providerId: String,
        apiKey: String,
    ): KeyVerificationResult
}

class HttpProviderKeyVerifier(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeoutMs: Int = ProviderKeyProbe.TIMEOUT_MS,
) : ProviderKeyVerifier {
    override suspend fun verifyLlmKey(
        providerId: String,
        baseUrl: String,
        model: String,
        apiKey: String,
    ): KeyVerificationResult = withContext(ioDispatcher) {
        val cleanBase = validateHttpsBaseUrl(baseUrl)
            ?: return@withContext KeyVerificationResult(
                ok = false,
                message = "Enter a valid HTTPS provider URL (for example https://api.openai.com/v1).",
            )
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext KeyVerificationResult(ok = false, message = "Enter an API key first.")
        }
        val endpoint = "$cleanBase/models"
        val preset = ByokPresets.findLlm(providerId)
        val authStyle = preset?.authStyle ?: LlmAuthHeaderStyle.BEARER
        performProbe(endpoint, if (authStyle == LlmAuthHeaderStyle.ANTHROPIC) Auth.ANTHROPIC else Auth.BEARER, trimmedKey)
    }

    override suspend fun verifyVoiceKey(
        providerId: String,
        apiKey: String,
    ): KeyVerificationResult = withContext(ioDispatcher) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isEmpty()) {
            return@withContext KeyVerificationResult(ok = false, message = "Enter a voice API key first.")
        }
        when (providerId.trim().lowercase(Locale.ROOT)) {
            "cartesia" -> performProbe(ProviderKeyProbe.CARTESIA, Auth.CARTESIA, trimmedKey)
            "openai" -> performProbe("https://api.openai.com/v1/models", Auth.BEARER, trimmedKey)
            else -> KeyVerificationResult(
                ok = false,
                message = "Unsupported voice provider: $providerId.",
            )
        }
    }

    private fun performProbe(endpoint: String, auth: Auth, key: String): KeyVerificationResult {
        return try {
            val code = ProviderKeyProbe.request(endpoint, auth, key, timeoutMs)
            when {
                code <= 0 -> KeyVerificationResult(ok = false, message = "Could not confirm the provider response.")
                code in 200..299 -> KeyVerificationResult(
                    ok = true,
                    statusCode = code,
                    message = "Connection verified (HTTP $code).",
                )
                code == 401 || code == 403 -> KeyVerificationResult(
                    ok = false,
                    statusCode = code,
                    message = "Provider rejected the API key (HTTP $code).",
                )
                code in 300..399 -> KeyVerificationResult(
                    ok = false,
                    statusCode = code,
                    message = "Provider endpoint redirected (HTTP $code). Check the base URL.",
                )
                else -> KeyVerificationResult(
                    ok = false,
                    statusCode = code,
                    message = "Provider verification failed (HTTP $code).",
                )
            }
        } catch (error: Exception) {
            KeyVerificationResult(
                ok = false,
                message = "Could not reach provider: ${error.javaClass.simpleName}.",
            )
        }
    }

    companion object {
        fun validateHttpsBaseUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
            if (!"https".equals(uri.scheme, ignoreCase = true)) return null
            if (uri.host.isNullOrBlank()) return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            if (uri.port != -1 && uri.port !in 1..65535) return null
            return trimmed
        }
    }
}

object ByokPresets {
    val LLM_PROVIDERS: List<ByokLlmPreset> = listOf(
        ByokLlmPreset(
            id = "cerebras",
            label = "Cerebras",
            defaultBaseUrl = ProviderKeyProbe.CEREBRAS,
            defaultModel = ProviderKeyProbe.TEXT_MODEL,
            suggestedModels = listOf("qwen-3.8-27b", "inkling-2-small", "gpt-oss-120b"),
            keyPlaceholder = "csk-...",
            authStyle = LlmAuthHeaderStyle.BEARER,
        ),
        ByokLlmPreset(
            id = "openai",
            label = "OpenAI",
            defaultBaseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o-mini",
            suggestedModels = listOf("gpt-4o-mini", "gpt-4o", "gpt-5-mini"),
            keyPlaceholder = "sk-...",
            authStyle = LlmAuthHeaderStyle.BEARER,
        ),
        ByokLlmPreset(
            id = "openrouter",
            label = "OpenRouter",
            defaultBaseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "openai/gpt-4o-mini",
            suggestedModels = listOf("openai/gpt-4o-mini", "anthropic/claude-sonnet-4.5"),
            keyPlaceholder = "sk-or-...",
            authStyle = LlmAuthHeaderStyle.BEARER,
        ),
        ByokLlmPreset(
            id = "anthropic",
            label = "Anthropic",
            defaultBaseUrl = "https://api.anthropic.com/v1",
            defaultModel = "claude-sonnet-4-5",
            suggestedModels = listOf("claude-sonnet-4-5", "claude-haiku-4-5"),
            keyPlaceholder = "sk-ant-...",
            authStyle = LlmAuthHeaderStyle.ANTHROPIC,
        ),
        ByokLlmPreset(
            id = "custom",
            label = "Custom",
            defaultBaseUrl = "",
            defaultModel = "",
            suggestedModels = emptyList(),
            keyPlaceholder = "sk-...",
            authStyle = LlmAuthHeaderStyle.BEARER,
            editableBaseUrl = true,
        ),
    )

    val VOICE_PROVIDERS: List<ByokVoicePreset> = listOf(
        ByokVoicePreset(
            id = "cartesia",
            label = "Cartesia Sonic",
            defaultModelId = ProviderKeyProbe.VOICE_MODEL,
            suggestedModels = listOf("sonic-3.5", "sonic-3.6", "sonic-3"),
            defaultVoiceId = ProviderKeyProbe.VOICE_ID,
            suggestedVoices = listOf("db6b0ed5-d5d3-463d-ae85-518a07d3c2b4"),
            keyPlaceholder = "sk_car_...",
        ),
        ByokVoicePreset(
            id = "openai",
            label = "OpenAI TTS",
            defaultModelId = "gpt-4o-mini-tts",
            suggestedModels = listOf("gpt-4o-mini-tts", "tts-1"),
            defaultVoiceId = "coral",
            suggestedVoices = listOf("coral", "marin", "alloy", "nova"),
            keyPlaceholder = "sk-...",
        ),
    )

    fun findLlm(providerId: String): ByokLlmPreset? {
        val needle = providerId.trim().lowercase(Locale.ROOT)
        return LLM_PROVIDERS.firstOrNull { it.id == needle }
    }

    fun findVoice(providerId: String): ByokVoicePreset? {
        val needle = providerId.trim().lowercase(Locale.ROOT)
        return VOICE_PROVIDERS.firstOrNull { it.id == needle }
    }
}

data class SavedLlmKeySummary(
    val providerId: String,
    val providerLabel: String,
    val baseUrl: String,
    val model: String,
    val maskedKey: String,
    val verifiedAtMs: Long?,
    val updatedAtMs: Long,
)

data class SavedVoiceKeySummary(
    val providerId: String,
    val providerLabel: String,
    val modelId: String,
    val voiceId: String,
    val maskedKey: String,
    val verifiedAtMs: Long?,
    val updatedAtMs: Long,
)

data class ProviderKeysUiState(
    val loaded: Boolean = false,
    val activeMode: LocalAiMode? = null,
    val llmProviderId: String = ByokPresets.LLM_PROVIDERS.first().id,
    val llmBaseUrl: String = ByokPresets.LLM_PROVIDERS.first().defaultBaseUrl,
    val llmModel: String = ByokPresets.LLM_PROVIDERS.first().defaultModel,
    val llmApiKeyInput: String = "",
    val savedLlm: SavedLlmKeySummary? = null,
    val voiceProviderId: String = ByokPresets.VOICE_PROVIDERS.first().id,
    val voiceModelId: String = ByokPresets.VOICE_PROVIDERS.first().defaultModelId,
    val voiceVoiceId: String = ByokPresets.VOICE_PROVIDERS.first().defaultVoiceId,
    val voiceApiKeyInput: String = "",
    val savedVoice: SavedVoiceKeySummary? = null,
    val busyAction: String? = null,
    val llmVerifiedMessage: String? = null,
    val voiceVerifiedMessage: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val coreBridgeSynced: Boolean = false,
) {
    fun matchesEndpoint(providerId: String, baseUrl: String): Boolean =
        providerId == llmProviderId && HttpProviderKeyVerifier.validateHttpsBaseUrl(llmBaseUrl)?.let {
            it == HttpProviderKeyVerifier.validateHttpsBaseUrl(baseUrl)
        } == true

    val matchingLlm: SavedLlmKeySummary?
        get() = savedLlm?.takeIf { matchesEndpoint(it.providerId, it.baseUrl) }

    val matchingVoice: SavedVoiceKeySummary?
        get() = savedVoice?.takeIf { it.providerId == voiceProviderId }

    val hasSavedLlmKey: Boolean
        get() = savedLlm != null

    val hasSavedVoiceKey: Boolean
        get() = savedVoice != null

    val hubStatusPill: String
        get() = when (activeMode) {
            null -> "Check"
            LocalAiMode.OWN_KEY -> if (savedLlm != null && coreBridgeSynced) "Own key" else "Setup"
            LocalAiMode.LOCAL -> "Local"
            LocalAiMode.CLOUD -> "Cloud"
        }

    val hubSummaryLine: String
        get() = when {
            activeMode == null -> "Connect to Alpha Core to check the AI engine"
            activeMode == LocalAiMode.LOCAL -> "On-device AI selected"
            activeMode == LocalAiMode.OWN_KEY && savedLlm == null -> "Save a provider key to finish setup"
            activeMode == LocalAiMode.OWN_KEY && !coreBridgeSynced -> "Confirm your provider key with Alpha Core"
            activeMode == LocalAiMode.OWN_KEY && savedLlm != null ->
                "${savedLlm.providerLabel} (${savedLlm.model}) - ${savedLlm.maskedKey}"
            savedLlm != null ->
                "Alpha Cloud active - ${savedLlm.providerLabel} key saved"
            else ->
                "Alpha Cloud - Or bring your own API keys"
        }

    override fun toString(): String =
        "ProviderKeysUiState(activeMode=$activeMode, llmProviderId=$llmProviderId, hasSavedLlmKey=$hasSavedLlmKey, hasSavedVoiceKey=$hasSavedVoiceKey)"
}

class ProviderKeysController(
    private val keyStore: ByokKeyStore,
    private val bridge: SettingsPlatformBridge,
    private val verifier: ProviderKeyVerifier = HttpProviderKeyVerifier(),
    private val onSelectLocalAiMode: (LocalAiMode) -> Unit = {},
    private val onByokConfiguredChanged: (Boolean) -> Unit = {},
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val _state = MutableStateFlow(ProviderKeysUiState())
    val state: StateFlow<ProviderKeysUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var checkingInput = false
    private var engineVisit = Any()
    private var savedLlmDigest: ByteArray? = null
    private var savedVoiceDigest: ByteArray? = null

    fun start(initialMode: LocalAiMode? = null) {
        checkingInput = false
        activeJob?.cancel()
        savedLlmDigest = null
        savedVoiceDigest = null
        val loaded = runCatching { keyStore.load() }.getOrElse {
            _state.value = ProviderKeysUiState(activeMode = initialMode, errorMessage = "Saved keys are unavailable. Unlock your device and try again.")
            return
        }
        val llmSummary = loaded.llm?.toSummary()
        val voiceSummary = loaded.voice?.toSummary()
        savedLlmDigest = loaded.llm?.apiKey?.keyDigest()
        savedVoiceDigest = loaded.voice?.apiKey?.keyDigest()
        val defaultLlmPreset = loaded.llm?.let { ByokPresets.findLlm(it.providerId) }
            ?: ByokPresets.LLM_PROVIDERS.first()
        val defaultVoicePreset = loaded.voice?.let { ByokPresets.findVoice(it.providerId) }
            ?: ByokPresets.VOICE_PROVIDERS.first()

        _state.value = ProviderKeysUiState(
            loaded = true,
            activeMode = initialMode,
            llmProviderId = loaded.llm?.providerId ?: defaultLlmPreset.id,
            llmBaseUrl = loaded.llm?.baseUrl ?: defaultLlmPreset.defaultBaseUrl,
            llmModel = loaded.llm?.model ?: defaultLlmPreset.defaultModel,
            savedLlm = llmSummary,
            voiceProviderId = loaded.voice?.providerId ?: defaultVoicePreset.id,
            voiceModelId = loaded.voice?.modelId?.ifBlank { defaultVoicePreset.defaultModelId }
                ?: defaultVoicePreset.defaultModelId,
            voiceVoiceId = loaded.voice?.voiceId?.ifBlank { defaultVoicePreset.defaultVoiceId }
                ?: defaultVoicePreset.defaultVoiceId,
            savedVoice = voiceSummary,
        )
        onByokConfiguredChanged(loaded.confirmedTextKey() != null)
    }

    fun syncExternalMode(mode: LocalAiMode) {
        if (_state.value.activeMode == mode) return
        val visit = Any()
        engineVisit = visit
        _state.update { it.copy(activeMode = mode, coreBridgeSynced = false) }
        if (mode == LocalAiMode.OWN_KEY) scope.launch { restoreConfirmedKey(visit) }
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    private suspend fun restoreConfirmedKey(visit: Any) {
        fun stored() = runCatching { keyStore.load().confirmedTextKey() }.getOrNull()
        val confirmed = stored() ?: return
        val reply = bridge.corePluginCall("ElizaDirectLlm", "getConfig", "{}")
        if (!reply.ok || !confirmed.matches(reply.result) || engineVisit !== visit || stored() != confirmed) return
        _state.update { if (it.activeMode == LocalAiMode.OWN_KEY) it.copy(coreBridgeSynced = true) else it }
    }

    // spec/app/account/provider.md, "The agent answers with the owner's key, with Cloud while the plan allows, or not at all"
    private fun currentEngine(visit: Any): Boolean {
        if (engineVisit === visit) return true
        unconfirmed("The AI engine changed. Review your settings before selecting an engine.")
        return false
    }

    // spec/app/account/provider.md, "A key typed in the form is sent to the phone to be checked, and Back during the check withdraws it and keeps the saved key"
    fun retireInput() {
        val withdraw = checkingInput
        checkingInput = false
        if (withdraw) activeJob?.cancel()
        _state.update { current ->
            current.copy(
                llmApiKeyInput = "",
                voiceApiKeyInput = "",
                llmVerifiedMessage = null,
                voiceVerifiedMessage = null,
                statusMessage = null,
                busyAction = if (withdraw) null else current.busyAction,
            )
        }
    }

    fun close() {
        retireInput()
        activeJob?.cancel()
        savedLlmDigest = null
        savedVoiceDigest = null
        scope.cancel()
    }

    fun selectAiEngine(mode: LocalAiMode) {
        if (activeJob?.isActive == true) return
        val visit = engineVisit
        val saved = _state.value.savedLlm
        val digest = savedLlmDigest
        if (mode == LocalAiMode.OWN_KEY && saved == null) {
            _state.update {
                it.copy(errorMessage = "Verify and save a provider key before choosing your own API key.")
            }
            return
        }
        activeJob = scope.launch {
            _state.update { it.copy(busyAction = "mode", errorMessage = null, statusMessage = null) }
            if (mode == LocalAiMode.OWN_KEY) {
                val credentials = currentLlm(saved, digest).getOrNull()
                if (credentials == null) {
                    unconfirmed("The saved key changed or is unavailable. Reopen Settings and verify the key.")
                    return@launch
                }
                selectConfirmedMode(mode, visit, credentials)
            } else {
                selectConfirmedMode(mode, visit)
            }
        }
    }

    private fun unconfirmed(message: String) {
        _state.update {
            it.copy(
                busyAction = null, coreBridgeSynced = false, statusMessage = null,
                llmVerifiedMessage = null, errorMessage = message,
            )
        }
    }

    private fun stillStored(expected: ByokLlmCredentials) =
        runCatching { keyStore.load().llm == expected }.getOrDefault(false)

    private suspend fun selectConfirmedMode(mode: LocalAiMode, visit: Any, expected: ByokLlmCredentials? = null) {
        if (!currentEngine(visit)) return
        val prior = if (expected == null) runCatching { keyStore.load().confirmedTextKey() }.getOrNull() else null
        val revision = if (mode == LocalAiMode.OWN_KEY) {
            saveToCore(requireNotNull(expected)) ?: return
        } else null
        if (!currentEngine(visit)) return
        val reply = bridge.corePluginCall(
            pluginName = "AlphaLocalLlm",
            method = "setMode",
            argsJson = SettingsJson.obj("mode" to SettingsJson.quote(mode.id), "directConfig" to revision?.json()),
        )
        currentCoroutineContext().ensureActive()
        if (!currentEngine(visit)) return
        val result = reply.result
        if (!reply.ok || result?.bool("ok") != true || result.str("mode") != mode.id ||
            (expected != null && (CoreKeyRevision.read(result.obj("directConfig")) != revision || !stillStored(expected)))
        ) {
            unconfirmed("Alpha Core did not confirm the AI engine. Check your selection before sending.")
            return
        }
        if (runCatching {
                if (expected != null) keyStore.confirmLlm(expected, requireNotNull(revision))
                else if (prior != null) keyStore.forgetSelection(prior)
                Unit
            }.isFailure
        ) {
            unconfirmed("Alpha Core selected an engine but Settings could not confirm the saved key. Reopen Settings.")
            return
        }
        _state.update {
            it.copy(
                activeMode = mode,
                busyAction = null,
                coreBridgeSynced = mode == LocalAiMode.OWN_KEY,
                statusMessage = "AI engine set to ${mode.title}.",
            )
        }
        if (mode == LocalAiMode.OWN_KEY) onByokConfiguredChanged(true)
        onSelectLocalAiMode(mode)
    }

    fun selectLlmProvider(providerId: String) {
        if (activeJob?.isActive == true) return
        val preset = ByokPresets.findLlm(providerId) ?: return
        _state.update { current ->
            current.copy(
                llmProviderId = preset.id,
                llmApiKeyInput = if (current.llmProviderId == preset.id) current.llmApiKeyInput else "",
                llmBaseUrl = if (preset.editableBaseUrl && current.llmProviderId == preset.id) {
                    current.llmBaseUrl
                } else {
                    preset.defaultBaseUrl
                },
                llmModel = if (preset.editableBaseUrl && current.llmProviderId == preset.id) {
                    current.llmModel
                } else {
                    preset.defaultModel
                },
                llmVerifiedMessage = null,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun updateLlmBaseUrl(url: String) {
        if (activeJob?.isActive == true) return
        _state.update {
            it.copy(
                llmBaseUrl = url,
                llmApiKeyInput = if (it.llmBaseUrl == url || it.matchesEndpoint(it.llmProviderId, url)) it.llmApiKeyInput else "",
                llmVerifiedMessage = null,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun updateLlmModel(model: String) {
        if (activeJob?.isActive == true) return
        _state.update { it.copy(llmModel = model, llmVerifiedMessage = null, statusMessage = null, errorMessage = null) }
    }

    fun updateLlmApiKeyInput(key: String) {
        if (activeJob?.isActive == true) return
        _state.update { it.copy(llmApiKeyInput = key, llmVerifiedMessage = null, statusMessage = null, errorMessage = null) }
    }

    fun testLlmConnection() {
        if (activeJob?.isActive == true) return
        val current = _state.value
        val keyToTest = resolveEffectiveLlmKey(current)
        val validatedBase = HttpProviderKeyVerifier.validateHttpsBaseUrl(current.llmBaseUrl)
        if (validatedBase == null) {
            _state.update {
                it.copy(errorMessage = "Enter a valid HTTPS base URL before testing.")
            }
            return
        }
        if (keyToTest.isBlank()) {
            _state.update { it.copy(errorMessage = "Enter an LLM API key to verify.") }
            return
        }
        checkingInput = true
        activeJob = scope.launch {
            _state.update {
                it.copy(
                    busyAction = "test-llm",
                    llmVerifiedMessage = null,
                    errorMessage = null,
                    statusMessage = null,
                )
            }
            val result = verifier.verifyLlmKey(
                providerId = current.llmProviderId,
                baseUrl = validatedBase,
                model = current.llmModel.trim(),
                apiKey = keyToTest,
            )
            if (!isActive) return@launch
            checkingInput = false
            if (result.ok) {
                _state.update {
                    it.copy(
                        busyAction = null,
                        llmVerifiedMessage = result.message,
                        statusMessage = result.message,
                        errorMessage = null,
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        busyAction = null,
                        llmVerifiedMessage = null,
                        errorMessage = result.message,
                    )
                }
            }
        }
    }

    fun saveLlmKey(verifyBeforeSave: Boolean = true) {
        if (activeJob?.isActive == true) return
        val current = _state.value
        val validatedBase = HttpProviderKeyVerifier.validateHttpsBaseUrl(current.llmBaseUrl)
        if (validatedBase == null) {
            _state.update { it.copy(errorMessage = "Base URL must be a valid HTTPS URL.") }
            return
        }
        val cleanModel = current.llmModel.trim()
        if (cleanModel.isEmpty()) {
            _state.update { it.copy(errorMessage = "Enter a model ID (for example gpt-4o-mini or qwen-3.8-27b).") }
            return
        }
        val previous = currentLlm(current.savedLlm, savedLlmDigest).getOrElse {
            unconfirmed("The saved key changed or is unavailable. Reopen Settings before saving.")
            return
        }
        val keyToSave = resolveEffectiveLlmKey(current, previous)
        if (keyToSave.isBlank()) {
            _state.update { it.copy(errorMessage = "Enter your provider API key.") }
            return
        }

        val visit = engineVisit
        checkingInput = verifyBeforeSave
        activeJob = scope.launch {
            if (!currentEngine(visit)) {
                checkingInput = false
                return@launch
            }
            _state.update {
                it.copy(
                    busyAction = "save-llm",
                    errorMessage = null,
                    statusMessage = null,
                )
            }
            var verifiedAt: Long? = null
            if (verifyBeforeSave) {
                val verification = verifier.verifyLlmKey(
                    providerId = current.llmProviderId,
                    baseUrl = validatedBase,
                    model = cleanModel,
                    apiKey = keyToSave,
                )
                if (!isActive) return@launch
                checkingInput = false
                if (!verification.ok) {
                    _state.update {
                        it.copy(
                            busyAction = null,
                            llmVerifiedMessage = null,
                            errorMessage = verification.message,
                        )
                    }
                    return@launch
                }
                verifiedAt = clockMs()
            }

            if (!currentEngine(visit)) return@launch
            val now = clockMs()
            val creds = ByokLlmCredentials(
                providerId = current.llmProviderId,
                baseUrl = validatedBase,
                model = cleanModel,
                apiKey = keyToSave,
                verifiedAtMs = verifiedAt,
                updatedAtMs = now,
            )
            if (runCatching { keyStore.saveLlm(creds, previous) }.isFailure) {
                unconfirmed("Could not save the key. Check for changes in Settings and try again.")
                return@launch
            }

            savedLlmDigest = creds.apiKey.keyDigest()
            _state.update {
                it.copy(
                    llmBaseUrl = validatedBase,
                    llmModel = cleanModel,
                    llmApiKeyInput = "",
                    savedLlm = creds.toSummary(),
                    coreBridgeSynced = false,
                    llmVerifiedMessage = if (verifiedAt != null) "Verified and saved in Android Keystore." else null,
                )
            }
            selectConfirmedMode(LocalAiMode.OWN_KEY, visit, creds)
        }
    }

    private fun directPayload(creds: ByokLlmCredentials) = SettingsJson.obj(
        "enabled" to "true",
        "provider" to SettingsJson.quote(creds.providerId),
        "baseUrl" to SettingsJson.quote(creds.baseUrl),
        "model" to SettingsJson.quote(creds.model),
        "apiKey" to SettingsJson.quote(creds.apiKey),
    )

    // spec/app/account/provider.md, "Story: See where my requests go"
    private suspend fun saveToCore(creds: ByokLlmCredentials): CoreKeyRevision? {
        if (!stillStored(creds)) {
            unconfirmed("The saved key changed or is unavailable. Reopen Settings and verify the key.")
            return null
        }
        val reply = bridge.corePluginCall("ElizaDirectLlm", "saveConfig", directPayload(creds))
        currentCoroutineContext().ensureActive()
        if (!stillStored(creds)) {
            unconfirmed("The saved key changed or is unavailable. Reopen Settings and verify the key.")
            return null
        }
        val result = reply.result
        val config = result?.obj("config")
        val confirmed = reply.ok && result?.bool("ok") == true && config?.bool("configured") == true &&
            config.str("maskedKey") == creds.maskedKey &&
            config.bool("enabled") == true && config.bool("hasApiKey") == true &&
            config.str("provider") == creds.providerId && config.str("baseUrl") == creds.baseUrl &&
            config.str("model") == creds.model
        if (reply.errorCode == "BUSY") {
            unconfirmed("Key saved on this device. Alpha Core is busy and still uses its previous settings. When the request finishes, select Own API key.")
            return null
        }
        val revision = if (confirmed) CoreKeyRevision.read(config) else null
        if (revision == null) unconfirmed("Saved on this device. Alpha Core did not confirm the key. Reconnect and verify before sending.")
        return revision
    }

    private fun CorePluginReply.confirmsRemoval(): Boolean {
        val config = result?.obj("config")
        return ok && result?.bool("ok") == true && config?.bool("enabled") == false &&
            config.bool("configured") == false && config.bool("hasApiKey") == false
    }

    // spec/app/account/provider.md, "Only removing the text key in use clears the provider choice in Account"
    fun removeLlmKey() {
        val saved = _state.value.savedLlm ?: return
        if (activeJob?.isActive == true) return
        val digest = savedLlmDigest
        activeJob = scope.launch {
            _state.update { it.copy(busyAction = "remove-llm", errorMessage = null, statusMessage = null) }
            val original = currentLlm(saved, digest).getOrNull()
            if (original == null) {
                unconfirmed("The stored key changed or is unavailable. Reopen Settings before removing it.")
                return@launch
            }
            val reply = bridge.corePluginCall("ElizaDirectLlm", "clearConfigIfCurrent", directPayload(original))
            if (reply.errorCode == "BUSY") {
                unconfirmed("Alpha Core is busy. Your key is still saved. When the request finishes, try removing it again.")
                return@launch
            }
            if (!reply.confirmsRemoval()) {
                unconfirmed("Alpha Core did not confirm removal. The saved key is still on this device. Reconnect and try again.")
                return@launch
            }
            if (!runCatching { keyStore.clearLlm(original).llm == null }.getOrDefault(false)) {
                unconfirmed("Alpha Core cleared the key. Reopen Settings to finish removing the saved copy.")
                return@launch
            }
            savedLlmDigest = null
            onByokConfiguredChanged(false)
            _state.update {
                it.copy(
                    savedLlm = null,
                    llmApiKeyInput = "",
                    llmVerifiedMessage = null,
                    busyAction = null,
                    coreBridgeSynced = false,
                    statusMessage = if (it.activeMode == LocalAiMode.OWN_KEY) {
                        "Key removed. Requests are paused until you choose an AI engine."
                    } else "Removed stored LLM API key.",
                    errorMessage = null,
                )
            }
        }
    }

    fun selectVoiceProvider(providerId: String) {
        if (activeJob?.isActive == true) return
        val preset = ByokPresets.findVoice(providerId) ?: return
        _state.update { current ->
            current.copy(
                voiceProviderId = preset.id,
                voiceApiKeyInput = if (current.voiceProviderId == preset.id) current.voiceApiKeyInput else "",
                voiceModelId = preset.defaultModelId,
                voiceVoiceId = preset.defaultVoiceId,
                voiceVerifiedMessage = null,
                statusMessage = null,
                errorMessage = null,
            )
        }
    }

    fun updateVoiceModelId(modelId: String) {
        if (activeJob?.isActive == true) return
        _state.update { it.copy(voiceModelId = modelId, voiceVerifiedMessage = null, statusMessage = null, errorMessage = null) }
    }

    fun updateVoiceVoiceId(voiceId: String) {
        if (activeJob?.isActive == true) return
        _state.update { it.copy(voiceVoiceId = voiceId, voiceVerifiedMessage = null, statusMessage = null, errorMessage = null) }
    }

    fun updateVoiceApiKeyInput(key: String) {
        if (activeJob?.isActive == true) return
        _state.update { it.copy(voiceApiKeyInput = key, voiceVerifiedMessage = null, statusMessage = null, errorMessage = null) }
    }

    fun testVoiceConnection() {
        if (activeJob?.isActive == true) return
        val current = _state.value
        val keyToTest = resolveEffectiveVoiceKey(current)
        if (keyToTest.isBlank()) {
            _state.update { it.copy(errorMessage = "Enter a voice API key to verify.") }
            return
        }
        checkingInput = true
        activeJob = scope.launch {
            _state.update {
                it.copy(
                    busyAction = "test-voice",
                    voiceVerifiedMessage = null,
                    errorMessage = null,
                    statusMessage = null,
                )
            }
            val result = verifier.verifyVoiceKey(current.voiceProviderId, keyToTest)
            if (!isActive) return@launch
            checkingInput = false
            if (result.ok) {
                _state.update {
                    it.copy(
                        busyAction = null,
                        voiceVerifiedMessage = result.message,
                        statusMessage = result.message,
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        busyAction = null,
                        voiceVerifiedMessage = null,
                        errorMessage = result.message,
                    )
                }
            }
        }
    }

    fun saveVoiceKey(verifyBeforeSave: Boolean = true) {
        if (activeJob?.isActive == true) return
        val current = _state.value
        val previous = currentVoice(current.savedVoice, savedVoiceDigest).getOrElse {
            voiceUnconfirmed("The saved voice key changed or is unavailable. Reopen Settings before saving.")
            return
        }
        val keyToSave = resolveEffectiveVoiceKey(current, previous)
        if (keyToSave.isBlank()) {
            _state.update { it.copy(errorMessage = "Enter your voice API key.") }
            return
        }
        val preset = ByokPresets.findVoice(current.voiceProviderId)
        val cleanModel = current.voiceModelId.trim().ifBlank { preset?.defaultModelId.orEmpty() }
        val cleanVoice = current.voiceVoiceId.trim().ifBlank { preset?.defaultVoiceId.orEmpty() }

        checkingInput = verifyBeforeSave
        activeJob = scope.launch {
            _state.update { it.copy(busyAction = "save-voice", errorMessage = null, statusMessage = null) }
            var verifiedAt: Long? = null
            if (verifyBeforeSave) {
                val verification = verifier.verifyVoiceKey(current.voiceProviderId, keyToSave)
                if (!isActive) return@launch
                checkingInput = false
                if (!verification.ok) {
                    _state.update {
                        it.copy(
                            busyAction = null,
                            voiceVerifiedMessage = null,
                            errorMessage = verification.message,
                        )
                    }
                    return@launch
                }
                verifiedAt = clockMs()
            }
            val creds = ByokVoiceCredentials(
                providerId = current.voiceProviderId,
                modelId = cleanModel,
                voiceId = cleanVoice,
                apiKey = keyToSave,
                verifiedAtMs = verifiedAt,
                updatedAtMs = clockMs(),
            )
            if (runCatching { keyStore.saveVoice(creds, previous) }.isFailure) {
                voiceUnconfirmed("Could not save the voice key. Check for changes in Settings and try again.")
                return@launch
            }
            val reply = bridge.corePluginCall("ElizaDirectVoice", "saveVoiceConfig", voicePayload(creds))
            if (!isActive) return@launch
            if (!runCatching { keyStore.load().voice == creds }.getOrDefault(false)) {
                voiceUnconfirmed("The saved voice key changed or is unavailable. Reopen Settings before using voice.")
                return@launch
            }
            val summary = creds.toSummary()
            savedVoiceDigest = creds.apiKey.keyDigest()
            val config = reply.result?.obj("config")
            val confirmed = reply.ok && reply.result?.bool("ok") == true && config?.bool("configured") == true &&
                config.bool("enabled") == true && config.bool("hasApiKey") == true && config.str("maskedKey") == creds.maskedKey &&
                config.str("provider") == creds.providerId && config.str("modelId") == cleanModel && config.str("voiceId") == cleanVoice &&
                config.str("preferredProvider") == creds.providerId &&
                ((config.get("updatedAtMs") as? SettingsJsonValue.Num)?.raw?.toLongOrNull() ?: 0L) > 0
            val voiceError = when {
                confirmed -> null
                reply.errorCode == "UNSUPPORTED_PLUGIN" ->
                    "Saved in Settings. This build cannot sync the voice key with Alpha Core."
                else -> "Saved in Settings. Alpha Core did not confirm the voice key. Verify and save again to retry."
            }
            _state.update {
                it.copy(
                    voiceModelId = cleanModel,
                    voiceVoiceId = cleanVoice,
                    voiceApiKeyInput = "",
                    savedVoice = summary,
                    busyAction = null,
                    voiceVerifiedMessage = if (confirmed && verifiedAt != null) "Voice key verified and saved." else null,
                    statusMessage = if (confirmed) "Saved ${summary.providerLabel} voice key (${summary.maskedKey}) and synced with Alpha Core." else null,
                    errorMessage = voiceError,
                )
            }
        }
    }

    private fun voicePayload(creds: ByokVoiceCredentials) = SettingsJson.obj(
        "enabled" to "true",
        "provider" to SettingsJson.quote(creds.providerId),
        "modelId" to SettingsJson.quote(creds.modelId),
        "voiceId" to SettingsJson.quote(creds.voiceId),
        "apiKey" to SettingsJson.quote(creds.apiKey),
    )

    private fun String.keyDigest(): ByteArray = MessageDigest.getInstance("SHA-256").digest(toByteArray())

    private fun String.matchesDigest(digest: ByteArray?) = digest != null && MessageDigest.isEqual(keyDigest(), digest)

    private fun currentLlm(saved: SavedLlmKeySummary?, digest: ByteArray?) = runCatching {
        keyStore.load().llm.also { check(it?.toSummary() == saved && (it == null || it.apiKey.matchesDigest(digest))) }
    }

    private fun currentVoice(saved: SavedVoiceKeySummary?, digest: ByteArray?) = runCatching {
        keyStore.load().voice.also { check(it?.toSummary() == saved && (it == null || it.apiKey.matchesDigest(digest))) }
    }

    private fun voiceUnconfirmed(message: String) {
        _state.update {
            it.copy(busyAction = null, errorMessage = message, statusMessage = null, voiceVerifiedMessage = null)
        }
    }

    fun removeVoiceKey() {
        if (activeJob?.isActive == true) return
        val saved = _state.value.savedVoice ?: return
        val digest = savedVoiceDigest ?: return
        activeJob = scope.launch {
            _state.update { it.copy(busyAction = "remove-voice", errorMessage = null, statusMessage = null) }
            val original = currentVoice(saved, digest).getOrNull()
            if (original == null) {
                voiceUnconfirmed("The saved voice key changed or is unavailable. Reopen Settings before removing it.")
                return@launch
            }
            val reply = bridge.corePluginCall("ElizaDirectVoice", "clearVoiceConfigIfCurrent", voicePayload(original))
            if (!reply.confirmsRemoval()) {
                voiceUnconfirmed("Alpha Core did not confirm removal. Check the saved voice key and try again.")
                return@launch
            }
            if (!runCatching { keyStore.clearVoice(original).voice == null }.getOrDefault(false)) {
                voiceUnconfirmed("Alpha Core cleared the voice key. Reopen Settings to check the saved copy.")
                return@launch
            }
            savedVoiceDigest = null
            _state.update {
                it.copy(
                    savedVoice = null,
                    voiceApiKeyInput = "",
                    voiceVerifiedMessage = null,
                    busyAction = null,
                    statusMessage = "Removed stored voice API key.",
                )
            }
        }
    }

    private fun resolveEffectiveLlmKey(
        state: ProviderKeysUiState,
        previous: ByokLlmCredentials? = currentLlm(state.savedLlm, savedLlmDigest).getOrNull(),
    ): String = state.llmApiKeyInput.trim().ifEmpty {
        if (state.matchingLlm == null) "" else previous?.apiKey.orEmpty()
    }

    private fun resolveEffectiveVoiceKey(
        state: ProviderKeysUiState,
        previous: ByokVoiceCredentials? = currentVoice(state.savedVoice, savedVoiceDigest).getOrNull(),
    ): String = state.voiceApiKeyInput.trim().ifEmpty {
        if (state.matchingVoice == null) "" else previous?.apiKey.orEmpty()
    }

    private fun ByokLlmCredentials.toSummary(): SavedLlmKeySummary {
        val preset = ByokPresets.findLlm(providerId)
        val label = if (preset != null && preset.defaultBaseUrl == baseUrl && baseUrl.isNotBlank()) {
            preset.label
        } else {
            HttpProviderKeyVerifier.validateHttpsBaseUrl(baseUrl)?.let { URI(it).host } ?: "Custom provider"
        }
        return SavedLlmKeySummary(
            providerId = providerId,
            providerLabel = label,
            baseUrl = baseUrl,
            model = model,
            maskedKey = maskedKey,
            verifiedAtMs = verifiedAtMs,
            updatedAtMs = updatedAtMs,
        )
    }

    private fun ByokVoiceCredentials.toSummary(): SavedVoiceKeySummary {
        val label = ByokPresets.findVoice(providerId)?.label ?: providerId
        return SavedVoiceKeySummary(
            providerId = providerId,
            providerLabel = label,
            modelId = modelId,
            voiceId = voiceId,
            maskedKey = maskedKey,
            verifiedAtMs = verifiedAtMs,
            updatedAtMs = updatedAtMs,
        )
    }
}
