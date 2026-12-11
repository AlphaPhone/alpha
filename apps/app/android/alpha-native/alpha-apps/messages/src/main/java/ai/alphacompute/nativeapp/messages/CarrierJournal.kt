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

    private class EncryptedStorage(file: File) : SmsSendJournal.Storage {
        private val storage = AtomicFile(file)
        private val alias = "alpha.carrier.journal"
        private val cipher get() = Cipher.getInstance("AES/GCM/NoPadding")

        private fun key(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            check(!storage.baseFile.exists())
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
                .apply { init(spec) }.generateKey()
        }

        override fun read(): String? {
            if (!storage.baseFile.exists()) return null
            val bytes = storage.readFully()
            require(bytes.size >= 28)
            return cipher.run {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
                doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
            }
        }

        override fun write(value: String) {
            val bytes = cipher.run {
                init(Cipher.ENCRYPT_MODE, key())
                require(iv.size == 12)
                iv + doFinal(value.toByteArray())
            }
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
