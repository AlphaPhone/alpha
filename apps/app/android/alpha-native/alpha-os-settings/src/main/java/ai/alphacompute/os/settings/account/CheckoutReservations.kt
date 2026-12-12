package ai.alphacompute.os.settings.account

import android.content.Context
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Settings and Welcome share a sign-in's reservation. Only its original controller knows the Stripe receipt. */
class CheckoutReservations internal constructor(
    private val read: suspend () -> Map<String, String> = { emptyMap() },
    private val write: suspend (Map<String, String>) -> Boolean = { true },
) {
    internal data class Hold(val owner: String, val id: String, val deadline: Long)

    private val mutex = Mutex()
    private val holds = MutableStateFlow<Map<String, Hold>>(emptyMap())
    internal val changes = holds.asStateFlow()
    private var loaded = false

    internal suspend fun restore(): Boolean = mutex.withLock {
        if (!loaded) {
            val restored = runCatching {
                read().mapValues { (owner, value) ->
                    Hold(owner, value.substringBefore(':'), value.substringAfter(':').toLong())
                }
            }.getOrNull() ?: return false
            holds.value = restored
            loaded = true
        }
        true
    }

    private fun key(owner: SignInAccountInfo): String? {
        if (!owner.signedIn || owner.credentialId.isNullOrBlank()) return null
        val parts = listOf(owner.userId, owner.organizationId, owner.credentialId)
        val bytes = parts.joinToString("") { "${it?.length}:$it" }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    internal fun active(owner: SignInAccountInfo, now: Long): Hold? =
        key(owner)?.let { holds.value[it] }?.takeIf { now < it.deadline }

    internal suspend fun reserve(owner: SignInAccountInfo, now: Long, deadline: Long): Hold? = mutex.withLock {
        val key = key(owner) ?: return null
        if (!loaded || now >= deadline || active(owner, now) != null) return null
        val hold = Hold(key, UUID.randomUUID().toString(), deadline)
        val live = holds.value.filterValues { now < it.deadline }
        hold.takeIf { save(live + (key to hold)) }
    }

    /** A late answer cannot shorten or release a replacement reservation. */
    internal suspend fun update(hold: Hold, deadline: Long? = null): Boolean = mutex.withLock {
        if (holds.value[hold.owner] != hold) return false
        when {
            deadline == null -> save(holds.value - hold.owner)
            deadline >= hold.deadline -> true
            else -> save(holds.value + (hold.owner to hold.copy(deadline = deadline)))
        }
    }

    private suspend fun save(next: Map<String, Hold>): Boolean = withContext(NonCancellable) {
        val saved = runCatching { write(next.mapValues { (_, hold) -> "${hold.id}:${hold.deadline}" }) }.getOrDefault(false)
        if (saved) holds.value = next
        saved
    }

    companion object {
        private var instance: CheckoutReservations? = null

        @Synchronized
        fun forSettings(context: Context): CheckoutReservations {
            instance?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences("billing_reservations", Context.MODE_PRIVATE)
            return CheckoutReservations(
                read = { withContext(Dispatchers.IO) { prefs.all.mapValues { it.value as String } } },
                write = { values ->
                    withContext(Dispatchers.IO) {
                        val editor = prefs.edit().clear()
                        values.forEach { (key, value) -> editor.putString(key, value) }
                        editor.commit()
                    }
                },
            ).also { instance = it }
        }
    }
}
