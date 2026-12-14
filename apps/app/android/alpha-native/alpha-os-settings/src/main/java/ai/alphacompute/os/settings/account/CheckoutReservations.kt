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

    internal data class Code(val key: String, val id: String)
    internal data class Journal(val holds: Map<String, Hold> = emptyMap(), val codes: Map<String, String> = emptyMap())

    private val mutex = Mutex()
    private val journal = MutableStateFlow(Journal())
    internal val changes = journal.asStateFlow()
    private val holds get() = journal.value.holds
    private val codes get() = journal.value.codes
    private val sending = mutableSetOf<String>()
    private val billing = mutableSetOf<String>()
    private var loaded = false

    internal suspend fun restore(): Boolean = mutex.withLock {
        if (!loaded) {
            val restored = runCatching {
                val rows = read()
                val receipts = rows.filterKeys { it.startsWith("code:") }
                require(receipts.all { (key, value) ->
                    key.matches(Regex("code:[a-f0-9]{64}:[a-f0-9]{64}")) &&
                        (value == CHECKED || UUID.fromString(value).toString() == value)
                })
                val restoredHolds = (rows - receipts.keys).mapValues { (owner, value) ->
                    val id = value.substringBefore(':')
                    val deadline = value.substringAfter(':').toLong()
                    require(owner.matches(Regex("[a-f0-9]{64}")) && UUID.fromString(id).toString() == id)
                    require(deadline > 0 && value == "$id:$deadline")
                    Hold(owner, id, deadline)
                }
                Journal(restoredHolds, receipts)
            }.getOrNull() ?: return false
            journal.value = restored
            loaded = true
        }
        true
    }

    private fun key(owner: SignInAccountInfo): String? {
        if (!owner.signedIn || owner.credentialId.isNullOrBlank()) return null
        val parts = listOf(owner.userId, owner.organizationId, owner.credentialId)
        return digest(parts.joinToString("") { "${it?.length}:$it" })
    }

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it) }

    // spec/app/account/codes.md, "Story: Keep codes to their sign-in"
    private fun prefix(owner: SignInAccountInfo): String? = owner.credentialId
        ?.takeIf { owner.signedIn && it.isNotBlank() }?.let { "code:${digest(it)}:" }

    private fun pending(owner: SignInAccountInfo): Code? {
        val prefix = prefix(owner) ?: return null
        return codes.entries.firstOrNull { it.key.startsWith(prefix) && it.value != CHECKED }?.let { Code(it.key, it.value) }
    }

    internal fun blocksBilling(owner: SignInAccountInfo): Boolean =
        owner.signedIn && (!loaded || pending(owner) != null)

    internal fun checkable(owner: SignInAccountInfo): Code? = pending(owner)?.takeUnless { it.id in sending }

    internal suspend fun enterBilling(owner: SignInAccountInfo): Boolean = mutex.withLock {
        val prefix = prefix(owner) ?: return false
        !blocksBilling(owner) && billing.add(prefix)
    }

    internal suspend fun leaveBilling(owner: SignInAccountInfo) = mutex.withLock {
        prefix(owner)?.let { billing.remove(it) }
    }

    private fun codeKey(prefix: String, credential: String, code: String) =
        prefix + digest("${credential.length}:$credential$code")

    internal fun checkedCode(owner: SignInAccountInfo): ((String) -> Boolean)? {
        val prefix = prefix(owner) ?: return null
        val credential = owner.credentialId ?: return null
        val checked = codes.filter { (key, value) -> value == CHECKED && key.startsWith(prefix) }.keys
        if (checked.isEmpty()) return null
        return { code -> codeKey(prefix, credential, code) in checked }
    }

    internal suspend fun reserveCode(owner: SignInAccountInfo, code: String, now: Long): Code? = mutex.withLock {
        val prefix = prefix(owner) ?: return null
        if (prefix in billing || blocksBilling(owner) || active(owner, now) != null) return null
        val key = codeKey(prefix, owner.credentialId ?: return null, code)
        if (key in codes) return null
        val receipt = Code(key, UUID.randomUUID().toString())
        sending.add(receipt.id)
        if (save(nextCodes = codes + (key to receipt.id))) return receipt
        sending.remove(receipt.id)
        null
    }

    internal fun holdsCode(receipt: Code): Boolean = codes[receipt.key] == receipt.id && receipt.id in sending

    internal suspend fun finishCode(receipt: Code, known: Boolean) = mutex.withLock {
        if (!sending.remove(receipt.id) || codes[receipt.key] != receipt.id) return@withLock
        if (known) save(nextCodes = codes - receipt.key)
    }

    internal suspend fun planChecked(receipt: Code): Boolean = mutex.withLock {
        if (receipt.id in sending || codes[receipt.key] != receipt.id) return false
        save(nextCodes = codes + (receipt.key to CHECKED))
    }

    internal suspend fun forgetCodes(owner: SignInAccountInfo) = mutex.withLock {
        val prefix = prefix(owner) ?: return@withLock
        if (codes.keys.any { it.startsWith(prefix) }) save(nextCodes = codes.filterKeys { !it.startsWith(prefix) })
    }

    internal suspend fun retireOtherCodes(owner: SignInAccountInfo, observed: Map<String, String>): Boolean = mutex.withLock {
        if (codes !== observed || codes.isEmpty()) return false
        val prefix = prefix(owner)
        if (owner.signedIn && prefix == null) return false
        val retained = codes.filterKeys { prefix != null && it.startsWith(prefix) }
        retained != codes && save(nextCodes = retained)
    }

    internal fun active(owner: SignInAccountInfo, now: Long): Hold? =
        key(owner)?.let { holds[it] }?.takeIf { now < it.deadline }

    internal suspend fun reserve(owner: SignInAccountInfo, now: Long, deadline: Long): Hold? = mutex.withLock {
        val key = key(owner) ?: return null
        if (!loaded || now >= deadline || active(owner, now) != null || blocksBilling(owner)) return null
        val hold = Hold(key, UUID.randomUUID().toString(), deadline)
        val live = holds.filterValues { now < it.deadline }
        hold.takeIf { save(live + (key to hold)) }
    }

    /** A late answer cannot shorten or release a replacement reservation. */
    internal suspend fun update(hold: Hold, deadline: Long? = null): Boolean = mutex.withLock {
        if (holds[hold.owner] != hold) return false
        when {
            deadline == null -> save(holds - hold.owner)
            deadline >= hold.deadline -> true
            else -> save(holds + (hold.owner to hold.copy(deadline = deadline)))
        }
    }

    private suspend fun save(
        next: Map<String, Hold> = holds,
        nextCodes: Map<String, String> = codes,
    ): Boolean = withContext(NonCancellable) {
        val saved = runCatching {
            write(next.mapValues { (_, hold) -> "${hold.id}:${hold.deadline}" } + nextCodes)
        }.getOrDefault(false)
        if (saved) journal.value = Journal(next, nextCodes)
        saved
    }

    companion object {
        private const val CHECKED = "checked"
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
