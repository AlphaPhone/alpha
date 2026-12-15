// spec/app/calendar/editor.md, "A private quick reminder is sent once, then checked by its own identity"
package ai.alphacompute.nativeapp.calendar

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One authenticated draft per owner. Never treat a missing key or damaged file as a vacant slot. */
internal class ReminderCreationFile(context: Context, owner: String) : CreationSlot {
    private val binding = "calendar-create-v1/$owner".toByteArray()
    private val path = File(context.noBackupFilesDir, "calendar-create-$owner")
    private val file = AtomicFile(path)

    override suspend fun read() = withContext(Dispatchers.IO) { synchronized(gate) { load() } }

    override suspend fun replace(expected: KeptCreation?, next: KeptCreation?) = withContext(Dispatchers.IO) {
        synchronized(gate) {
            check(load() == expected)
            if (next == null) file.delete() else {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key(expected == null))
                require(cipher.iv.size == 12)
                cipher.updateAAD(binding)
                val bytes = cipher.iv + cipher.doFinal(next.encode())
                val target = file.startWrite()
                try {
                    target.write(bytes)
                    file.finishWrite(target)
                } catch (error: Exception) {
                    file.failWrite(target)
                    throw error
                }
            }
            check(load() == next)
        }
    }

    private fun load(): KeptCreation? {
        if (!path.exists() && !File(path.path + ".bak").exists()) return null
        val bytes = file.openRead().use { input ->
            require(input.available() in 28..2_048)
            input.readBytes()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(binding)
        return KeptCreation.decode(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    private companion object {
        val gate = Any()
        const val alias = "alpha.calendar.creation.v1"
        var active: SecretKey? = null
        fun key(create: Boolean): SecretKey {
            active?.let { return it }
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = store.getKey(alias, null) as? SecretKey ?: run {
                check(create)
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
    }
}
