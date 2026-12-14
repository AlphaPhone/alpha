package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.AlphaIpcContract
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Shared contract for signature-protected `ai.alphacompute.action.AGENT_OPEN` deep links
 * (`alpha://<view>/<path>?...`) and `IAlphaActionCallback` oneway replies.
 */
object AlphaAgentOpenContract {
    const val ACTION_AGENT_OPEN: String = "ai.alphacompute.action.AGENT_OPEN"
    const val SCHEME_ALPHA: String = "alpha"
    const val EXTRA_CLAIM_ID: String = "alpha.claimId"
    const val EXTRA_TICKET: String = "alpha.ticket"
    const val EXTRA_NONCE: String = "alpha.nonce"
    const val EXTRA_PAYLOAD: String = "alpha.payload"
    const val EXTRA_CALLBACK: String = "alpha.callback"
    const val EXTRA_INTERNAL_HANDOFF: String = "alpha.native.internal.handoff"

    const val ACTION_CALLBACK_DESCRIPTOR: String = "ai.alphacompute.ipc.IAlphaActionCallback"
    const val TRANSACTION_CALLBACK_ON_RESULT: Int = IBinder.FIRST_CALL_TRANSACTION + 0
    const val MAX_INTENT_PAYLOAD_BYTES: Int = 32_768

    const val FAIL_UNAUTHORIZED: String = "Unauthorized"
    const val FAIL_TOO_LARGE: String = "TooLarge"
    const val FAIL_NOT_READY: String = "NotReady"
    const val FAIL_BROKEN: String = "Broken"
    const val FAIL_ROUTE_REFUSED: String = "RouteRefused"
}

/** Parsed target extracted from a verified `alpha://<host>/<path>?<query>` deep link. */
data class AgentOpenTarget(
    val host: String,
    val pathSegments: List<String>,
    val queryParams: Map<String, String>,
    val payloadJson: String?,
) {
    fun firstSegment(): String? = pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }

    fun secondSegment(): String? = pathSegments.getOrNull(1)?.takeIf { it.isNotBlank() }

    fun query(vararg keys: String): String? {
        for (key in keys) {
            val value = queryParams[key]?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    fun payloadString(vararg keys: String): String? =
        BinderJsonCodec.extractStringField(payloadJson, *keys)

    fun queryOrPayload(vararg keys: String): String? =
        query(*keys) ?: payloadString(*keys)
}

/** Pure-Kotlin parser and validator for verified `ACTION_AGENT_OPEN` `alpha://` URIs. */
object AlphaAgentOpenRouter {
    internal fun filesActivity(uri: String, payload: String?, nonce: String?): String? {
        return when (parse(uri, payload)?.host) {
            "files", "native_files" -> "ai.alphacompute.nativeapp.files.FilesActivity"
            "drive" -> if (uri == "alpha://drive/" && payload == "{\"view\":\"Drive\"}" &&
                nonce != null && runCatching { UUID.fromString(nonce).toString() == nonce }.getOrDefault(false)
            ) "ai.alphacompute.nativeapp.files.drive.DriveActivity" else null
            else -> null
        }
    }

    private val VALID_HOST_PATTERN = Regex("^[a-z0-9][a-z0-9._-]*$")

    fun parse(rawUri: String?, payloadJson: String? = null): AgentOpenTarget? {
        val trimmed = rawUri?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!AlphaAgentOpenContract.SCHEME_ALPHA.equals(parsed.scheme, ignoreCase = true)) {
            return null
        }
        if (parsed.rawUserInfo != null || parsed.port != -1) {
            return null
        }
        val rawHost = parsed.host
            ?: parsed.rawAuthority?.takeIf { auth ->
                auth.isNotEmpty() && !auth.contains('@') && !auth.contains(':')
            }
        val host = rawHost?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty() || !VALID_HOST_PATTERN.matches(host)) return null
        if (payloadJson != null &&
            payloadJson.toByteArray(StandardCharsets.UTF_8).size > AlphaAgentOpenContract.MAX_INTENT_PAYLOAD_BYTES
        ) {
            return null
        }
        val segments = parsed.rawPath
            .orEmpty()
            .split('/')
            .filter { it.isNotEmpty() }
            .map { decodePathSegment(it) }
            .filter { it.isNotEmpty() }
        val query = parseQuery(parsed.rawQuery)
        return AgentOpenTarget(
            host = host,
            pathSegments = segments,
            queryParams = query,
            payloadJson = payloadJson,
        )
    }

    fun hostMatchesView(host: String, expectedView: String): Boolean {
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        val normalizedView = expectedView.trim().lowercase(Locale.ROOT)
        return normalizedHost == normalizedView || normalizedHost == "native_$normalizedView"
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decodeQueryComponent(if (eq >= 0) pair.substring(0, eq) else pair).trim()
            if (key.isEmpty()) continue
            val value = if (eq >= 0) decodeQueryComponent(pair.substring(eq + 1)) else ""
            out[key] = value
        }
        return out
    }

    private fun decodePathSegment(raw: String): String =
        runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(raw)

    private fun decodeQueryComponent(raw: String): String =
        runCatching { URLDecoder.decode(raw, StandardCharsets.UTF_8.name()) }.getOrDefault(raw)
}

fun interface AgentOpenReplySink {
    fun onResult(claimId: String, switched: Boolean, resultJson: String?, errorCode: String?)
}

/**
 * Single-use process-private record minted exclusively by [AlphaNativeAgentOpenActivity]
 * after verifying AlphaCore signing certificate and API 34+ caller identity.
 */
class VerifiedAgentOpen(
    val uri: String,
    val claimId: String?,
    val ticket: Int,
    val nonce: String?,
    val payload: String?,
    private val replySink: AgentOpenReplySink? = null,
) {
    private val replied = AtomicBoolean(false)
    internal var admission: ResidentSession? = null
    internal var retained: AlphaNativeAgentOpenActivity.Companion.PendingEntry? = null

    val expectsReceipt: Boolean get() = replySink != null && !claimId.isNullOrBlank() && !nonce.isNullOrBlank()

    fun admissionCurrent(maxAgeMs: Long = Long.MAX_VALUE): Boolean =
        (retained?.remainingMs(maxAgeMs, SystemClock.elapsedRealtime()) ?: 0L) > 0L

    suspend fun awaitAdmissionLost(maxAgeMs: Long = Long.MAX_VALUE) {
        val entry = retained ?: return
        val original = admission ?: return
        val remaining = entry.remainingMs(maxAgeMs, SystemClock.elapsedRealtime())
        withTimeoutOrNull(remaining) { entry.probe?.ownerSession?.first { it !== original } }
    }

    fun matchesSession(current: ResidentSession?): Boolean =
        current != null && admission?.ownerScope == current.ownerScope && admission?.epoch == current.epoch

    fun parseTarget(): AgentOpenTarget? = AlphaAgentOpenRouter.parse(uri, payload)

    fun reply(switched: Boolean, resultJson: String? = null, errorCode: String? = null): Boolean {
        if (!replied.compareAndSet(false, true)) return false
        val valid = !switched || retained == null || admissionCurrent()
        retained?.release()
        val sink = replySink ?: return false
        runCatching {
            if (valid) sink.onResult(claimId.orEmpty(), switched, resultJson, errorCode)
            else sink.onResult(claimId.orEmpty(), false, null, "Unconfirmed")
        }
        return true
    }
}

/**
 * Signature-permission-guarded entry trampoline for `ai.alphacompute.action.AGENT_OPEN`
 * shared by pure-native Alpha apps. Verifies AlphaCore caller identity and resident session
 * fail-closed and forwards verified requests in-process via a single-use handoff token.
 */
class AlphaNativeAgentOpenActivity : Activity() {
    private val scope = MainScope()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            finish()
            return
        }
        scope.launch {
            try {
                handleIncoming(intent)
            } finally {
                finish()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun handleIncoming(incoming: Intent?) {
        if (incoming == null || incoming.action != AlphaAgentOpenContract.ACTION_AGENT_OPEN) return
        val claimId = incoming.getStringExtra(AlphaAgentOpenContract.EXTRA_CLAIM_ID)
        val callbackSink = extractCallbackSink(incoming.extras)
        if (!isVerifiedCoreCaller()) {
            deliverReply(callbackSink, claimId, false, null, AlphaAgentOpenContract.FAIL_UNAUTHORIZED)
            return
        }
        val rawUri = incoming.dataString?.trim().orEmpty()
        if (AlphaAgentOpenRouter.parse(rawUri, null) == null) {
            deliverReply(callbackSink, claimId, false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
            return
        }
        val payload = incoming.getStringExtra(AlphaAgentOpenContract.EXTRA_PAYLOAD)
        if (payload != null &&
            payload.toByteArray(StandardCharsets.UTF_8).size > AlphaAgentOpenContract.MAX_INTENT_PAYLOAD_BYTES
        ) {
            deliverReply(callbackSink, claimId, false, null, AlphaAgentOpenContract.FAIL_TOO_LARGE)
            return
        }
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch == null) {
            deliverReply(callbackSink, claimId, false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return
        }
        val request = VerifiedAgentOpen(
            uri = rawUri,
            claimId = claimId,
            ticket = incoming.getIntExtra(AlphaAgentOpenContract.EXTRA_TICKET, 0),
            nonce = incoming.getStringExtra(AlphaAgentOpenContract.EXTRA_NONCE),
            payload = payload,
            replySink = callbackSink,
        )
        if (packageName == "ai.alphacompute.native.files") {
            val activity = AlphaAgentOpenRouter.filesActivity(rawUri, payload, request.nonce)
            if (activity == null) {
                request.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                return
            }
            launch.setClassName(packageName, activity)
        }
        val owner = incoming.getStringExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE)
        val epoch = incoming.getLongExtra(AlphaIpcContract.EXTRA_OWNER_EPOCH, 0)
        val requestedAt = incoming.getLongExtra(AlphaIpcContract.EXTRA_REQUESTED_ELAPSED_MS, -1)
        if (!AlphaCrossAppIntents.isUnlocked(this) || owner.isNullOrBlank() || epoch <= 0 ||
            !fresh(requestedAt, SystemClock.elapsedRealtime())
        ) {
            request.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return
        }
        val probe = AndroidBinderBrokerProbe(applicationContext)
        var transferred = false
        var interrupted = false
        var pending: String? = null
        val screenOff = AlphaCrossAppIntents.onScreenOff(applicationContext) {
            interrupted = true
            pending?.let(::rejectHandoff)
            request.retained?.release()
        }
        try {
            if (!probe.tryBind({}, {})) return
            val session = withTimeoutOrNull(3_000L) { probe.ownerSession.first { it != null } }
            if (session == null || session !== probe.ownerSession.value ||
                !admit(session, owner, epoch, requestedAt, SystemClock.elapsedRealtime()) ||
                interrupted || isFinishing || isDestroyed || !AlphaCrossAppIntents.isUnlocked(this)
            ) return
            request.admission = session
            val token = enqueueHandoff(request, probe = probe, requestedAt = requestedAt, screenOff = screenOff)
            pending = token
            expireUnclaimed(token, requestedAt)
            launch.action = AlphaAgentOpenContract.ACTION_AGENT_OPEN
            launch.putExtra(AlphaAgentOpenContract.EXTRA_INTERNAL_HANDOFF, token)
            launch.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            try {
                startActivity(launch)
                transferred = true
            } catch (_: RuntimeException) {
                pendingHandoffs.remove(token)
                request.reply(false, null, AlphaAgentOpenContract.FAIL_BROKEN)
            }
        } finally {
            if (!transferred) {
                screenOff.close()
                probe.unbind()
                request.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            }
        }
    }

    private fun isVerifiedCoreCaller(): Boolean {
        val signatureMatch = runCatching {
            packageManager.checkSignatures(packageName, AlphaBinderContract.CORE_PACKAGE) ==
                PackageManager.SIGNATURE_MATCH
        }.getOrDefault(false)
        if (!signatureMatch) return false
        if (Build.VERSION.SDK_INT >= 34) {
            return launchedFromPackage == AlphaBinderContract.CORE_PACKAGE
        }
        return true
    }

    companion object {
        private const val HANDOFF_TTL_MS: Long = 30_000L
        private const val MAX_PENDING_HANDOFFS: Int = 16

        internal class PendingEntry(
            val verified: VerifiedAgentOpen,
            val createdAtMs: Long,
            val probe: BinderBrokerProbe?,
            val screenOff: AutoCloseable?,
        ) {
            private val released = AtomicBoolean(false)

            fun remainingMs(maxAgeMs: Long, nowMs: Long): Long {
                val binding = probe ?: return 0L
                if (released.get() || !binding.isConnected || verified.admission == null ||
                    verified.admission !== binding.ownerSession.value || createdAtMs !in 0L..nowMs
                ) return 0L
                val age = nowMs - createdAtMs
                val limit = minOf(maxAgeMs, HANDOFF_TTL_MS)
                return if (age < limit) limit - age else 0L
            }

            fun release() {
                if (!released.compareAndSet(false, true)) return
                screenOff?.close()
                probe?.unbind()
            }

            fun reject() {
                release()
                verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            }
        }

        private val pendingHandoffs = ConcurrentHashMap<String, PendingEntry>()

        internal fun admit(
            session: ResidentSession?,
            owner: String?,
            epoch: Long,
            requestedAt: Long,
            nowMs: Long,
        ): Boolean = session != null && session.ownerScope == owner && session.epoch == epoch &&
            fresh(requestedAt, nowMs)

        @Synchronized
        internal fun enqueueHandoff(
            verified: VerifiedAgentOpen,
            nowMs: Long = SystemClock.elapsedRealtime(),
            probe: BinderBrokerProbe? = null,
            requestedAt: Long = nowMs,
            screenOff: AutoCloseable? = null,
        ): String {
            evictStaleLocked(nowMs)
            val token = UUID.randomUUID().toString()
            pendingHandoffs[token] = PendingEntry(verified, requestedAt, probe, screenOff)
            return token
        }

        internal fun consumeHandoffToken(
            token: String?,
            nowMs: Long = SystemClock.elapsedRealtime(),
            retain: Boolean = false,
        ): VerifiedAgentOpen? {
            if (token.isNullOrEmpty()) return null
            val entry = pendingHandoffs.remove(token) ?: return null
            if (!fresh(entry.createdAtMs, nowMs) || (retain && entry.remainingMs(HANDOFF_TTL_MS, nowMs) == 0L) ||
                (entry.probe != null && (entry.verified.admission == null ||
                    entry.verified.admission !== entry.probe.ownerSession.value))
            ) {
                entry.reject()
                return null
            }
            if (retain) entry.verified.retained = entry else entry.release()
            return entry.verified
        }

        internal fun rejectHandoff(token: String) {
            pendingHandoffs.remove(token)?.reject()
        }

        private fun expireUnclaimed(token: String, requestedAt: Long) {
            Handler(Looper.getMainLooper()).postDelayed(
                { rejectHandoff(token) },
                (requestedAt + HANDOFF_TTL_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L),
            )
        }

        private fun fresh(createdAtMs: Long, nowMs: Long): Boolean =
            createdAtMs in 0L..nowMs && nowMs - createdAtMs <= HANDOFF_TTL_MS

        private fun evictStaleLocked(nowMs: Long) {
            val iterator = pendingHandoffs.entries.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (!fresh(item.value.createdAtMs, nowMs) && pendingHandoffs.remove(item.key, item.value)) {
                    item.value.reject()
                }
            }
            while (pendingHandoffs.size >= MAX_PENDING_HANDOFFS) {
                val oldest = pendingHandoffs.entries.minByOrNull { it.value.createdAtMs } ?: break
                if (pendingHandoffs.remove(oldest.key, oldest.value)) {
                    oldest.value.reject()
                }
            }
        }

        fun consumeHandoff(intent: Intent?, current: ResidentSession?): VerifiedAgentOpen? {
            val request = consumeHandoff(intent) ?: return null
            if (request.matchesSession(current)) return request
            request.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
            return null
        }

        fun consumeHandoff(intent: Intent?): VerifiedAgentOpen? = consume(intent, retain = false)

        fun consumeLiveHandoff(intent: Intent?): VerifiedAgentOpen? = consume(intent, retain = true)

        private fun consume(intent: Intent?, retain: Boolean): VerifiedAgentOpen? {
            if (intent == null || intent.action != AlphaAgentOpenContract.ACTION_AGENT_OPEN) {
                return null
            }
            val token = intent.getStringExtra(AlphaAgentOpenContract.EXTRA_INTERNAL_HANDOFF)
            intent.removeExtra(AlphaAgentOpenContract.EXTRA_INTERNAL_HANDOFF)
            return consumeHandoffToken(token, retain = retain)
        }

        private fun extractCallbackSink(extras: Bundle?): AgentOpenReplySink? {
            val binder = extras?.getBinder(AlphaAgentOpenContract.EXTRA_CALLBACK) ?: return null
            return AgentOpenReplySink { claimId, switched, resultJson, errorCode ->
                sendBinderCallback(binder, claimId, switched, resultJson, errorCode)
            }
        }

        private fun deliverReply(
            sink: AgentOpenReplySink?,
            claimId: String?,
            switched: Boolean,
            resultJson: String?,
            errorCode: String?,
        ) {
            if (sink == null) return
            runCatching { sink.onResult(claimId.orEmpty(), switched, resultJson, errorCode) }
        }

        private fun sendBinderCallback(
            binder: IBinder,
            claimId: String,
            switched: Boolean,
            resultJson: String?,
            errorCode: String?,
        ) {
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(AlphaAgentOpenContract.ACTION_CALLBACK_DESCRIPTOR)
                data.writeString(claimId)
                data.writeInt(if (switched) 1 else 0)
                data.writeString(resultJson)
                data.writeString(errorCode)
                binder.transact(
                    AlphaAgentOpenContract.TRANSACTION_CALLBACK_ON_RESULT,
                    data,
                    null,
                    IBinder.FLAG_ONEWAY,
                )
            } catch (_: RemoteException) {
            } catch (_: RuntimeException) {
            } finally {
                data.recycle()
            }
        }
    }
}
