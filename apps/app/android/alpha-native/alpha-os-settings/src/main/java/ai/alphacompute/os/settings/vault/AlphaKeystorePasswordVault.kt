package ai.alphacompute.os.settings.vault

import ai.alphacompute.os.settings.bridge.SettingsJson
import ai.alphacompute.os.settings.bridge.SettingsJsonValue
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object AlphaVaultContract {
    const val VAULT_DIRECTORY = "passwords"
    const val VAULT_FILE_NAME = "vault.enc"
    const val KEY_ALIAS = "alpha.passwords.vault.v1"
    const val VAULT_AAD = "alpha.passwords.vault.v1"
    const val UNLOCK_TITLE = "Unlock Alpha passwords"
    const val UNLOCK_SUBTITLE = "Confirm it's you to use the passwords saved in Alpha"
    const val PROTON_PASS_PACKAGE = "proton.android.pass"
    const val PROTON_PASS_CERTIFICATE_SHA256 =
        "dcc9439ec1a6c6a8d0203f3423ee42bcc8b970628e53cb73a0393f398dd5b853"
    const val PROTON_PASS_DOWNLOAD_URL = "https://proton.me/pass/download"
    const val ENVELOPE_VERSION: Byte = 1
    const val GCM_TAG_BITS = 128
    const val GCM_IV_BYTES = 12
}

data class VaultCredentialRecord(
    val id: String,
    val label: String,
    val username: String,
    val password: String,
    val website: String,
    val notes: String = "",
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val revision: Int = 1,
) {
    override fun toString(): String =
        "VaultCredentialRecord(id=$id, label=$label, username=$username, website=$website, password=***, revision=$revision)"
}

data class VaultCredentialDraft(
    val editingId: String? = null,
    val label: String = "",
    val username: String = "",
    val password: String = "",
    val website: String = "",
    val notes: String = "",
    val editingRevision: Int? = null,
) {
    override fun toString(): String =
        "VaultCredentialDraft(editingId=$editingId, label=$label, username=$username, website=$website, password=***)"
}

class VaultCorruptionException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

interface VaultCipher {
    @Throws(GeneralSecurityException::class)
    fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray

    @Throws(GeneralSecurityException::class)
    fun decrypt(envelope: ByteArray, aad: ByteArray): ByteArray
}

class AesGcmVaultCipher(
    private val secretKey: SecretKey,
    private val random: SecureRandom = SecureRandom(),
) : VaultCipher {
    override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val iv = ByteArray(AlphaVaultContract.GCM_IV_BYTES)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(AlphaVaultContract.GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(plaintext)
        return packEnvelope(iv, ciphertext)
    }

    override fun decrypt(envelope: ByteArray, aad: ByteArray): ByteArray {
        val (iv, ciphertext) = unpackEnvelope(envelope)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(AlphaVaultContract.GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    companion object {
        fun generateEphemeralKey(): SecretKey {
            val generator = KeyGenerator.getInstance("AES")
            generator.init(256, SecureRandom())
            return generator.generateKey()
        }

        internal fun packEnvelope(iv: ByteArray, ciphertext: ByteArray): ByteArray {
            require(iv.size in 1..64) { "Invalid IV length: ${iv.size}" }
            val out = ByteArray(2 + iv.size + ciphertext.size)
            out[0] = AlphaVaultContract.ENVELOPE_VERSION
            out[1] = iv.size.toByte()
            System.arraycopy(iv, 0, out, 2, iv.size)
            System.arraycopy(ciphertext, 0, out, 2 + iv.size, ciphertext.size)
            return out
        }

        internal fun unpackEnvelope(envelope: ByteArray): Pair<ByteArray, ByteArray> {
            if (envelope.size < 2 + AlphaVaultContract.GCM_IV_BYTES + 16) {
                throw GeneralSecurityException("Encrypted vault payload is truncated.")
            }
            if (envelope[0] != AlphaVaultContract.ENVELOPE_VERSION) {
                throw GeneralSecurityException("Unsupported vault envelope version.")
            }
            val ivLen = envelope[1].toInt() and 0xFF
            if (ivLen < 12 || envelope.size < 2 + ivLen + 16) {
                throw GeneralSecurityException("Malformed vault IV header.")
            }
            val iv = envelope.copyOfRange(2, 2 + ivLen)
            val ciphertext = envelope.copyOfRange(2 + ivLen, envelope.size)
            return iv to ciphertext
        }
    }
}

class AndroidKeystoreVaultCipher(
    private val keyAlias: String = AlphaVaultContract.KEY_ALIAS,
) : VaultCipher {
    override fun encrypt(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val key = getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad)
        val iv = cipher.iv ?: throw GeneralSecurityException("Keystore cipher produced no IV.")
        val ciphertext = cipher.doFinal(plaintext)
        return AesGcmVaultCipher.packEnvelope(iv, ciphertext)
    }

    override fun decrypt(envelope: ByteArray, aad: ByteArray): ByteArray {
        val key = getOrCreateKey()
        val (iv, ciphertext) = AesGcmVaultCipher.unpackEnvelope(envelope)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(AlphaVaultContract.GCM_TAG_BITS, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}

class AlphaKeystorePasswordVault(
    private val vaultFile: File,
    private val cipher: VaultCipher,
    private val aad: ByteArray = AlphaVaultContract.VAULT_AAD.toByteArray(StandardCharsets.UTF_8),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    fun hasVaultFile(): Boolean = synchronized(lock) { vaultFile.exists() && vaultFile.length() > 0L }

    @Throws(GeneralSecurityException::class, IOException::class)
    fun loadAll(): List<VaultCredentialRecord> = synchronized(lock) {
        if (!vaultFile.exists() || vaultFile.length() == 0L) {
            return emptyList()
        }
        val envelope = vaultFile.readBytes()
        val plaintext = cipher.decrypt(envelope, aad)
        val rawJson = String(plaintext, StandardCharsets.UTF_8)
        plaintext.fill(0)
        parseRecordsJson(rawJson)
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    fun save(
        draft: VaultCredentialDraft,
        stillCurrent: () -> Boolean = { true },
    ): List<VaultCredentialRecord> = synchronized(lock) {
        val cleanLabel = draft.label.trim()
        val cleanUser = draft.username.trim()
        val cleanWebsite = normalizeWebsite(draft.website)
        val cleanNotes = draft.notes.trim()
        require(cleanLabel.isNotEmpty()) { "Entry name is required." }
        require(draft.password.isNotEmpty()) { "Password is required." }

        val current = loadAll().toMutableList()
        val now = clockMs()
        val editingIndex = draft.editingId?.let { id -> current.indexOfFirst { it.id == id } } ?: -1
        if (draft.editingId != null) {
            val existing = current.single { it.id == draft.editingId }
            check(existing.revision == draft.editingRevision && existing.revision < Int.MAX_VALUE)
            current[editingIndex] = existing.copy(
                label = cleanLabel,
                username = cleanUser,
                password = draft.password,
                website = cleanWebsite,
                notes = cleanNotes,
                updatedAtMs = now,
                revision = existing.revision + 1,
            )
        } else {
            current.add(
                VaultCredentialRecord(
                    id = idGenerator(),
                    label = cleanLabel,
                    username = cleanUser,
                    password = draft.password,
                    website = cleanWebsite,
                    notes = cleanNotes,
                    createdAtMs = now,
                    updatedAtMs = now,
                    revision = 1,
                ),
            )
        }
        val sorted = current.sortedWith(
            compareBy<VaultCredentialRecord>({ it.label.lowercase(Locale.ROOT) }, { it.username.lowercase(Locale.ROOT) }),
        )
        persistLocked(sorted, stillCurrent)
        sorted
    }

    @Throws(GeneralSecurityException::class, IOException::class)
    fun delete(
        id: String,
        expectedRevision: Int,
        stillCurrent: () -> Boolean = { true },
    ): List<VaultCredentialRecord> = synchronized(lock) {
        val current = loadAll()
        check(current.single { it.id == id }.revision == expectedRevision)
        val updated = current.filterNot { it.id == id }
        persistLocked(updated, stillCurrent)
        updated
    }

    @Throws(IOException::class)
    fun clearAll() = synchronized(lock) {
        if (vaultFile.exists()) {
            vaultFile.delete()
        }
    }

    private fun persistLocked(records: List<VaultCredentialRecord>, stillCurrent: () -> Boolean) {
        val json = encodeRecordsJson(records)
        val plaintext = json.toByteArray(StandardCharsets.UTF_8)
        val envelope = try {
            cipher.encrypt(plaintext, aad)
        } finally {
            plaintext.fill(0)
        }
        writeAtomically(vaultFile, envelope, stillCurrent)
    }

    private fun restrictOwnerOnly(file: File) {
        try {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        } catch (_: SecurityException) {
            Unit
        }
    }

    internal fun writeAtomically(targetFile: File, bytes: ByteArray, stillCurrent: () -> Boolean = { true }) {
        val dir = targetFile.parentFile ?: File(".")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val tempFile = File(dir, "${targetFile.name}.tmp")
        var moved = false
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            restrictOwnerOnly(tempFile)
            check(stillCurrent())
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
                moved = true
            } catch (_: AtomicMoveNotSupportedException) {
                try {
                    Files.move(
                        tempFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                    moved = true
                } catch (_: IOException) {
                    if (tempFile.renameTo(targetFile)) {
                        moved = true
                    } else {
                        throw IOException("Unable to atomically replace encrypted password vault file.")
                    }
                }
            }
            restrictOwnerOnly(targetFile)
        } finally {
            if (!moved && tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    companion object {
        private val lock = Any()
        private const val CURRENT_SCHEMA_VERSION = 1
        private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
        private const val DIGITS = "23456789"
        private const val SYMBOLS = "!@#%^&*-_=+?"
        private val ALL_CHARS = UPPER + LOWER + DIGITS + SYMBOLS

        fun forAndroid(context: Context): AlphaKeystorePasswordVault {
            val dir = File(context.applicationContext.noBackupFilesDir, AlphaVaultContract.VAULT_DIRECTORY)
            val file = File(dir, AlphaVaultContract.VAULT_FILE_NAME)
            return AlphaKeystorePasswordVault(
                vaultFile = file,
                cipher = AndroidKeystoreVaultCipher(),
            )
        }

        fun normalizeWebsite(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            val withoutScheme = trimmed
                .removePrefix("https://")
                .removePrefix("http://")
                .trimEnd('/')
            return withoutScheme
        }

        fun filterRecords(
            records: List<VaultCredentialRecord>,
            query: String,
        ): List<VaultCredentialRecord> {
            val needle = query.trim().lowercase(Locale.ROOT)
            if (needle.isEmpty()) return records
            return records.filter { record ->
                record.label.lowercase(Locale.ROOT).contains(needle) ||
                    record.username.lowercase(Locale.ROOT).contains(needle) ||
                    record.website.lowercase(Locale.ROOT).contains(needle)
            }
        }

        fun generateStrongPassword(
            length: Int = 20,
            random: SecureRandom = SecureRandom(),
        ): String {
            val targetLength = length.coerceIn(12, 64)
            val chars = CharArray(targetLength)
            chars[0] = UPPER[random.nextInt(UPPER.length)]
            chars[1] = LOWER[random.nextInt(LOWER.length)]
            chars[2] = DIGITS[random.nextInt(DIGITS.length)]
            chars[3] = SYMBOLS[random.nextInt(SYMBOLS.length)]
            for (i in 4 until targetLength) {
                chars[i] = ALL_CHARS[random.nextInt(ALL_CHARS.length)]
            }
            for (i in targetLength - 1 downTo 1) {
                val j = random.nextInt(i + 1)
                val tmp = chars[i]
                chars[i] = chars[j]
                chars[j] = tmp
            }
            return String(chars)
        }

        internal fun encodeRecordsJson(records: List<VaultCredentialRecord>): String {
            val items = records.map { rec ->
                SettingsJsonValue.Obj(
                    linkedMapOf(
                        "id" to SettingsJsonValue.Str(rec.id),
                        "label" to SettingsJsonValue.Str(rec.label),
                        "username" to SettingsJsonValue.Str(rec.username),
                        "password" to SettingsJsonValue.Str(rec.password),
                        "website" to SettingsJsonValue.Str(rec.website),
                        "notes" to SettingsJsonValue.Str(rec.notes),
                        "createdAtMs" to SettingsJsonValue.Num(rec.createdAtMs.toString()),
                        "updatedAtMs" to SettingsJsonValue.Num(rec.updatedAtMs.toString()),
                        "revision" to SettingsJsonValue.Num(rec.revision.toString()),
                    ),
                )
            }
            val root = SettingsJsonValue.Obj(
                linkedMapOf(
                    "schemaVersion" to SettingsJsonValue.Num("1"),
                    "entries" to SettingsJsonValue.Arr(items),
                ),
            )
            return SettingsJson.encode(root)
        }

        internal fun parseRecordsJson(raw: String): List<VaultCredentialRecord> {
            val root = SettingsJson.parseObject(raw)
                ?: throw VaultCorruptionException("Decrypted password vault payload is malformed.")
            val schemaVersion = root.int("schemaVersion")
            if (schemaVersion != null && schemaVersion > CURRENT_SCHEMA_VERSION) {
                throw VaultCorruptionException("Unsupported password vault schema version: $schemaVersion.")
            }
            val entriesArr = root.arr("entries")
                ?: throw VaultCorruptionException("Decrypted password vault is missing entries list.")
            val parsed = ArrayList<VaultCredentialRecord>(entriesArr.items.size)
            for (item in entriesArr.items) {
                val obj = item as? SettingsJsonValue.Obj
                    ?: throw VaultCorruptionException("Decrypted password vault entry is malformed.")
                val id = obj.str("id")?.trim().orEmpty()
                val label = obj.str("label")?.trim().orEmpty()
                val password = obj.str("password").orEmpty()
                if (id.isEmpty() || label.isEmpty()) {
                    throw VaultCorruptionException("Decrypted password vault entry is missing required fields.")
                }
                parsed += VaultCredentialRecord(
                    id = id,
                    label = label,
                    username = obj.str("username").orEmpty(),
                    password = password,
                    website = obj.str("website").orEmpty(),
                    notes = obj.str("notes").orEmpty(),
                    createdAtMs = obj.long("createdAtMs") ?: 0L,
                    updatedAtMs = obj.long("updatedAtMs") ?: 0L,
                    revision = obj.int("revision") ?: 1,
                )
            }
            return parsed
        }
    }
}
