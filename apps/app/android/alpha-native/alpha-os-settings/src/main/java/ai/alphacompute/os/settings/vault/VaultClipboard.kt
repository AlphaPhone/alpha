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
    private var deadlines = emptyMap<String, Long>()

    fun copied(label: String, now: Long, readLabel: () -> CharSequence?): Boolean {
        val observed = try {
            readLabel()?.toString()
        } catch (_: RuntimeException) {
            null
        }
        val expiresAt = now + TTL_MS
        deadlines = when (observed) {
            label -> mapOf(label to expiresAt)
            null -> deadlines + (label to expiresAt)
            else -> deadlines.filterKeys { it == observed }
        }
        return observed == label
    }

    fun expireIfDue(now: Long, readLabel: () -> CharSequence?, clear: () -> Unit) {
        val pending = deadlines
        if (pending.values.none { now >= it }) return
        try {
            val label = readLabel()?.toString() ?: return
            if (pending !== deadlines) return
            val expiresAt = pending[label]
            if (expiresAt != null && now >= expiresAt) clear()
            if (pending === deadlines) {
                deadlines = if (expiresAt != null && now < expiresAt) mapOf(label to expiresAt) else emptyMap()
            }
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
            val verified = active.copied(label, SystemClock.elapsedRealtime()) {
                app.getSystemService(ClipboardManager::class.java)?.primaryClipDescription?.label
            }
            handler.postDelayed({ expire(app) }, TTL_MS)
            return verified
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
