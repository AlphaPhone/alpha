// spec/app/settings/facts.md, "Revealing or copying passes the displayed revision to Android, and deletion first asks for confirmation"
package ai.alphacompute.os.settings.vault

import ai.alphacompute.os.settings.SensitiveClipboard
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

internal class VaultClipboard {
    private class Copy(val label: String, val expiresAt: Long)

    private var current: Copy? = null

    fun copied(label: String, now: Long) {
        current = Copy(label, now + TTL_MS)
    }

    fun expireIfDue(now: Long, readLabel: () -> CharSequence?, clear: () -> Unit) {
        val copy = current ?: return
        if (now < copy.expiresAt) return
        try {
            val label = readLabel() ?: return
            if (current !== copy) return
            if (copy.label.contentEquals(label)) clear()
            if (current === copy) current = null
        } catch (_: RuntimeException) {
            return
        }
    }

    companion object {
        const val TTL_MS = 45_000L
        private val active = VaultClipboard()
        private val handler by lazy { Handler(Looper.getMainLooper()) }

        fun copy(app: Context, secret: String): Boolean {
            val label = UUID.randomUUID().toString()
            if (!SensitiveClipboard.copySensitiveText(app, label, secret)) return false
            active.copied(label, SystemClock.elapsedRealtime())
            handler.postDelayed({ expire(app) }, TTL_MS)
            return true
        }

        fun expire(app: Context) {
            val clipboard by lazy { app.getSystemService(ClipboardManager::class.java) }
            active.expireIfDue(
                SystemClock.elapsedRealtime(),
                readLabel = { clipboard?.primaryClipDescription?.label },
                clear = { clipboard?.clearPrimaryClip() },
            )
        }
    }
}
