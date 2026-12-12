package ai.alphacompute.nativeapp.messages

import ai.eliza.plugins.messages.ReviewedCarrierJournal
import ai.eliza.plugins.messages.SmsSendJournal
import android.content.Context
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object CarrierJournal {
    private var instance: ReviewedCarrierJournal? = null

    @Synchronized
    fun open(context: Context): ReviewedCarrierJournal = instance ?: ReviewedCarrierJournal(
        EncryptedStorage(File(context.noBackupFilesDir, "carrier-journal")),
        Settings.Global.getLong(context.contentResolver, Settings.Global.BOOT_COUNT, -1L),
    ).also { instance = it }

    fun receipt(context: Context, operation: String, index: Int, success: Boolean): LongArray? {
        val journal = open(context)
        val result = journal.result(operation, index, success)
        val status = journal.status(operation)
        if (status in setOf("failed", "sent", "delivered")) {
            runCatching { MessageDrafts.open(context).settle(operation, status != "failed") }
        }
        return result
    }

    private class EncryptedStorage(file: File) : SmsSendJournal.Storage {
        private val storage = AtomicFile(file)
        private val cipher = DraftCipher("alpha.carrier.journal")
        override fun read(): String? {
            if (!storage.baseFile.exists()) return null
            return cipher.decrypt(storage.readFully()).toString(Charsets.UTF_8)
        }

        override fun write(value: String) {
            val bytes = cipher.encrypt(value.toByteArray(), canCreate = !storage.baseFile.exists())
            val stream = storage.startWrite()
            try {
                stream.write(bytes)
                storage.finishWrite(stream)
            } catch (e: Exception) {
                storage.failWrite(stream)
                throw e
            }
        }
    }
}

internal class DraftCipher(private val alias: String) {
    private val cipher get() = Cipher.getInstance("AES/GCM/NoPadding")
    private var active: SecretKey? = null

    @Synchronized
    private fun key(canCreate: Boolean): SecretKey {
        active?.let { return it }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        val key = existing ?: run {
            check(canCreate)
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .apply { init(spec) }.generateKey()
        }
        active = key
        return key
    }

    fun decrypt(bytes: ByteArray, binding: String? = null): ByteArray = cipher.run {
        require(bytes.size >= 28)
        init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        binding?.let { updateAAD(it.toByteArray()) }
        doFinal(bytes, 12, bytes.size - 12)
    }

    fun encrypt(bytes: ByteArray, binding: String? = null, canCreate: Boolean): ByteArray = cipher.run {
        init(Cipher.ENCRYPT_MODE, key(canCreate))
        require(iv.size == 12)
        binding?.let { updateAAD(it.toByteArray()) }
        iv + doFinal(bytes)
    }
}
