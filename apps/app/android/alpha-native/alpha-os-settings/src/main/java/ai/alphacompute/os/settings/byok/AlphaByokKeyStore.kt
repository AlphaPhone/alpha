package ai.alphacompute.os.settings.byok

import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import ai.alphacompute.os.settings.vault.AndroidKeystoreVaultCipher
import ai.alphacompute.os.settings.vault.VaultCipher
import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

object AlphaByokContract {
    const val DIRECTORY = "byok"
    const val FILE_NAME = "keys.enc"
    const val KEY_ALIAS = "alpha.byok.keys.v1"
    const val AAD = "alpha.byok.keys.v1"
}

data class ByokLlmCredentials(
    val providerId: String,
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val verifiedAtMs: Long? = null,
    val updatedAtMs: Long = 0L,
) {
    val maskedKey: String
        get() = AlphaByokKeyStore.maskApiKey(apiKey)

    override fun toString(): String =
        "ByokLlmCredentials(providerId=$providerId, baseUrl=$baseUrl, model=$model, apiKey=$maskedKey, verifiedAtMs=$verifiedAtMs)"
}

data class ByokVoiceCredentials(
    val providerId: String,
    val modelId: String,
    val voiceId: String,
    val apiKey: String,
    val verifiedAtMs: Long? = null,
    val updatedAtMs: Long = 0L,
) {
    val maskedKey: String
        get() = AlphaByokKeyStore.maskApiKey(apiKey)

    override fun toString(): String =
        "ByokVoiceCredentials(providerId=$providerId, modelId=$modelId, voiceId=$voiceId, apiKey=$maskedKey, verifiedAtMs=$verifiedAtMs)"
}

// spec/app/account/provider.md, "Story: See where my requests go"
data class CoreKeyRevision(val version: Long, val updatedAtMs: Long) {
    fun json() = SettingsJson.obj("version" to version.toString(), "updatedAtMs" to updatedAtMs.toString())

    companion object {
        fun read(obj: SettingsJsonValue.Obj?): CoreKeyRevision? {
            fun positive(name: String) = (obj?.get(name) as? SettingsJsonValue.Num)?.raw?.toLongOrNull()?.takeIf { it > 0 }
            return CoreKeyRevision(positive("version") ?: return null, positive("updatedAtMs") ?: return null)
        }
    }
}

data class ConfirmedTextKey(
    val revision: CoreKeyRevision,
    val provider: String,
    val baseUrl: String,
    val model: String,
    val maskedKey: String,
) {
    fun matches(config: SettingsJsonValue.Obj?): Boolean = config != null && config.bool("configured") == true &&
        config.bool("enabled") == true && config.bool("hasApiKey") == true &&
        CoreKeyRevision.read(config) == revision && config.str("provider") == provider &&
        config.str("baseUrl") == baseUrl && config.str("model") == model && config.str("maskedKey") == maskedKey
}

data class ByokStoredConfig(
    val llm: ByokLlmCredentials? = null,
    val voice: ByokVoiceCredentials? = null,
    val selectedLlm: CoreKeyRevision? = null,
) {
    internal fun confirmedTextKey(): ConfirmedTextKey? {
        val saved = llm ?: return null
        val selected = selectedLlm ?: return null
        return ConfirmedTextKey(selected, saved.providerId, saved.baseUrl, saved.model, saved.maskedKey)
    }

    val hasLlmKey: Boolean
        get() = llm != null && llm.apiKey.isNotBlank()

    val hasVoiceKey: Boolean
        get() = voice != null && voice.apiKey.isNotBlank()

    val hasAnyKey: Boolean
        get() = hasLlmKey || hasVoiceKey
}

interface ByokKeyStore {
    fun hasStoredFile(): Boolean
    fun load(): ByokStoredConfig
    fun saveLlm(credentials: ByokLlmCredentials, expected: ByokLlmCredentials? = null): ByokStoredConfig
    fun confirmLlm(expected: ByokLlmCredentials, revision: CoreKeyRevision)
    fun forgetSelection(expected: ConfirmedTextKey)
    fun clearLlm(expected: ByokLlmCredentials): ByokStoredConfig
    fun saveVoice(credentials: ByokVoiceCredentials, expected: ByokVoiceCredentials? = null): ByokStoredConfig
    fun clearVoice(expected: ByokVoiceCredentials): ByokStoredConfig
    fun clearAll()
}

class AlphaByokKeyStore(
    private val storeFile: File,
    private val cipher: VaultCipher,
    private val aad: ByteArray = AlphaByokContract.AAD.toByteArray(StandardCharsets.UTF_8),
) : ByokKeyStore {

    override fun hasStoredFile(): Boolean = synchronized(lock) {
        storeFile.exists() && storeFile.length() > 0L
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun load(): ByokStoredConfig = synchronized(lock) {
        if (!storeFile.exists()) {
            return ByokStoredConfig()
        }
        val envelope = storeFile.readBytes()
        val plaintext = cipher.decrypt(envelope, aad)
        val rawJson = String(plaintext, StandardCharsets.UTF_8)
        plaintext.fill(0)
        parseConfigJson(rawJson)
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun saveLlm(credentials: ByokLlmCredentials, expected: ByokLlmCredentials?): ByokStoredConfig = synchronized(lock) {
        require(credentials.providerId.isNotBlank()) { "Provider is required." }
        require(credentials.baseUrl.isNotBlank()) { "HTTPS base URL is required." }
        require(credentials.model.isNotBlank()) { "Model name is required." }
        require(credentials.apiKey.isNotBlank()) { "API key is required." }
        val current = load()
        check(current.llm == expected) { "The saved key changed." }
        val updated = current.copy(llm = credentials, selectedLlm = null)
        persistLocked(updated)
        updated
    }

    override fun confirmLlm(expected: ByokLlmCredentials, revision: CoreKeyRevision) = synchronized(lock) {
        require(revision.version > 0 && revision.updatedAtMs > 0)
        val current = load()
        check(current.llm == expected) { "The saved key changed." }
        persistLocked(current.copy(selectedLlm = revision))
    }

    override fun forgetSelection(expected: ConfirmedTextKey) = synchronized(lock) {
        val current = load()
        if (current.confirmedTextKey() == expected) persistLocked(current.copy(selectedLlm = null))
        Unit
    }

    internal fun confirmedTextKey(): ConfirmedTextKey? = runCatching { load().confirmedTextKey() }.getOrNull()

    internal fun mayUseSetupFlag(): Boolean = !storeFile.exists()

    internal fun cachedSetup(configured: Boolean): Boolean =
        if (storeFile.exists()) confirmedTextKey() != null else configured

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun clearLlm(expected: ByokLlmCredentials): ByokStoredConfig = synchronized(lock) {
        val current = load()
        check(current.llm == expected) { "The saved key changed." }
        val updated = current.copy(llm = null, selectedLlm = null)
        if (!updated.hasAnyKey) {
            clearAll()
        } else {
            persistLocked(updated)
        }
        updated
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun saveVoice(credentials: ByokVoiceCredentials, expected: ByokVoiceCredentials?): ByokStoredConfig = synchronized(lock) {
        require(credentials.providerId.isNotBlank()) { "Voice provider is required." }
        require(credentials.apiKey.isNotBlank()) { "Voice API key is required." }
        val current = load()
        check(current.voice == expected) { "The saved key changed." }
        val updated = current.copy(voice = credentials)
        persistLocked(updated)
        updated
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    override fun clearVoice(expected: ByokVoiceCredentials): ByokStoredConfig = synchronized(lock) {
        val current = load()
        check(current.voice == expected) { "The saved voice key changed." }
        val updated = current.copy(voice = null)
        if (!updated.hasAnyKey) {
            clearAll()
        } else {
            persistLocked(updated)
        }
        updated
    }

    @Throws(IOException::class)
    override fun clearAll() = synchronized(lock) {
        Files.deleteIfExists(storeFile.toPath())
        Unit
    }

    private fun persistLocked(config: ByokStoredConfig) {
        val parent = storeFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val json = encodeConfigJson(config)
        val plaintext = json.toByteArray(StandardCharsets.UTF_8)
        val envelope = try {
            cipher.encrypt(plaintext, aad)
        } finally {
            plaintext.fill(0)
        }
        val tempFile = File(storeFile.parentFile ?: File("."), "${storeFile.name}.tmp")
        try {
            tempFile.outputStream().use { stream ->
                stream.write(envelope)
                stream.fd.sync()
            }
            restrictOwnerOnly(tempFile)
            Files.move(tempFile.toPath(), storeFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tempFile.delete()
        }
    }

    private fun restrictOwnerOnly(file: File) {
        runCatching {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }

    companion object {
        private val lock = Any()

        fun forAndroid(context: Context): AlphaByokKeyStore {
            val dir = File(context.applicationContext.noBackupFilesDir, AlphaByokContract.DIRECTORY)
            val file = File(dir, AlphaByokContract.FILE_NAME)
            return AlphaByokKeyStore(
                storeFile = file,
                cipher = AndroidKeystoreVaultCipher(keyAlias = AlphaByokContract.KEY_ALIAS),
            )
        }

        fun maskApiKey(rawKey: String): String {
            val trimmed = rawKey.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.length <= 8) return "****"
            val prefix = trimmed.take(4)
            val suffix = trimmed.takeLast(4)
            return "$prefix...$suffix"
        }

        internal fun encodeConfigJson(config: ByokStoredConfig): String {
            val fields = linkedMapOf<String, SettingsJsonValue>(
                "schemaVersion" to SettingsJsonValue.Num("1"),
            )
            config.llm?.let { llm ->
                val llmMap = linkedMapOf<String, SettingsJsonValue>(
                    "providerId" to SettingsJsonValue.Str(llm.providerId),
                    "baseUrl" to SettingsJsonValue.Str(llm.baseUrl),
                    "model" to SettingsJsonValue.Str(llm.model),
                    "apiKey" to SettingsJsonValue.Str(llm.apiKey),
                    "updatedAtMs" to SettingsJsonValue.Num(llm.updatedAtMs.toString()),
                )
                llm.verifiedAtMs?.let { llmMap["verifiedAtMs"] = SettingsJsonValue.Num(it.toString()) }
                config.selectedLlm?.let {
                    llmMap["selection"] = SettingsJsonValue.Obj(mapOf(
                        "version" to SettingsJsonValue.Num(it.version.toString()),
                        "updatedAtMs" to SettingsJsonValue.Num(it.updatedAtMs.toString()),
                    ))
                }
                fields["llm"] = SettingsJsonValue.Obj(llmMap)
            }
            config.voice?.let { voice ->
                val voiceMap = linkedMapOf<String, SettingsJsonValue>(
                    "providerId" to SettingsJsonValue.Str(voice.providerId),
                    "modelId" to SettingsJsonValue.Str(voice.modelId),
                    "voiceId" to SettingsJsonValue.Str(voice.voiceId),
                    "apiKey" to SettingsJsonValue.Str(voice.apiKey),
                    "updatedAtMs" to SettingsJsonValue.Num(voice.updatedAtMs.toString()),
                )
                voice.verifiedAtMs?.let { voiceMap["verifiedAtMs"] = SettingsJsonValue.Num(it.toString()) }
                fields["voice"] = SettingsJsonValue.Obj(voiceMap)
            }
            return SettingsJson.encode(SettingsJsonValue.Obj(fields))
        }

        internal fun parseConfigJson(raw: String): ByokStoredConfig {
            val root = SettingsJson.parseObject(raw) ?: throw IOException("Invalid provider key store")
            if (root.long("schemaVersion") != 1L) throw IOException("Unsupported provider key store")
            val llmObj = root.obj("llm")
            val llm = if (llmObj != null) {
                val providerId = llmObj.str("providerId")?.trim().orEmpty()
                val baseUrl = llmObj.str("baseUrl")?.trim().orEmpty()
                val model = llmObj.str("model")?.trim().orEmpty()
                val apiKey = llmObj.str("apiKey")?.trim().orEmpty()
                if (providerId.isNotEmpty() && baseUrl.isNotEmpty() && model.isNotEmpty() && apiKey.isNotEmpty()) {
                    ByokLlmCredentials(
                        providerId = providerId,
                        baseUrl = baseUrl,
                        model = model,
                        apiKey = apiKey,
                        verifiedAtMs = llmObj.long("verifiedAtMs"),
                        updatedAtMs = llmObj.long("updatedAtMs") ?: 0L,
                    )
                } else {
                    null
                }
            } else {
                null
            }
            val voiceObj = root.obj("voice")
            val voice = if (voiceObj != null) {
                val providerId = voiceObj.str("providerId")?.trim().orEmpty()
                val apiKey = voiceObj.str("apiKey")?.trim().orEmpty()
                if (providerId.isNotEmpty() && apiKey.isNotEmpty()) {
                    ByokVoiceCredentials(
                        providerId = providerId,
                        modelId = voiceObj.str("modelId")?.trim().orEmpty(),
                        voiceId = voiceObj.str("voiceId")?.trim().orEmpty(),
                        apiKey = apiKey,
                        verifiedAtMs = voiceObj.long("verifiedAtMs"),
                        updatedAtMs = voiceObj.long("updatedAtMs") ?: 0L,
                    )
                } else {
                    null
                }
            } else {
                null
            }
            if ((llmObj != null && llm == null) || (voiceObj != null && voice == null) || (llm == null && voice == null)) {
                throw IOException("Incomplete provider key store")
            }
            return ByokStoredConfig(llm = llm, voice = voice, selectedLlm = CoreKeyRevision.read(llmObj?.obj("selection")))
        }
    }
}
