package ai.alphacompute.nativeapp.common.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Binder IPC contract matching `ai.alphacompute.ipc.IAlphaContextRegistry` and
 * `AlphaIpcContract` byte-for-byte.
 */
object AlphaContextContract {
    const val CORE_PACKAGE: String = AlphaBinderContract.CORE_PACKAGE
    const val ACTION_CONTEXT_REGISTRY: String = "ai.alphacompute.ipc.ACTION_CONTEXT_REGISTRY"
    const val DESCRIPTOR: String = "ai.alphacompute.ipc.IAlphaContextRegistry"

    const val MAX_SNAPSHOT_BYTES: Int = 32_768
    const val MIN_LEASE_MS: Long = 1_000L
    const val DEFAULT_LEASE_MS: Long = 120_000L
    const val MAX_LEASE_MS: Long = 300_000L

    const val TRANSACTION_REGISTER_CLIENT: Int = IBinder.FIRST_CALL_TRANSACTION + 0
    const val TRANSACTION_PUBLISH_CONTEXT: Int = IBinder.FIRST_CALL_TRANSACTION + 1
    const val TRANSACTION_CLEAR_CONTEXT: Int = IBinder.FIRST_CALL_TRANSACTION + 2

    fun clampLeaseMs(requestedMs: Long): Long =
        requestedMs.coerceIn(MIN_LEASE_MS, MAX_LEASE_MS)

    fun sanitizeSummary(raw: String, maxChars: Int = 120): String {
        val cleaned = buildString(raw.length.coerceAtMost(maxChars + 8)) {
            var lastWasSpace = true
            for (ch in raw) {
                if (ch.code < 0x20 || ch.code == 0x7f || ch.isWhitespace()) {
                    if (!lastWasSpace) {
                        append(' ')
                        lastWasSpace = true
                    }
                } else {
                    append(ch)
                    lastWasSpace = false
                }
                if (length >= maxChars + 4) break
            }
        }.trim()
        if (cleaned.length <= maxChars) return cleaned
        return cleaned.take(maxChars).trimEnd()
    }
}

/**
 * Bounded, privacy-screened foreground UI context snapshot published to AlphaCore's
 * `IAlphaContextRegistry` so Ask Alpha knows which screen or entity is active without
 * exposing raw message bodies, note bodies, or sensitive verification secrets.
 */
data class ForegroundContextSnapshot(
    val view: String,
    val route: String,
    val screen: String,
    val focusedEntityId: String? = null,
    val summary: String = "",
    val sensitive: Boolean = false,
    val leaseMs: Long = AlphaContextContract.DEFAULT_LEASE_MS,
    val metadata: Map<String, String> = emptyMap(),
) {
    fun toBoundedSnapshotJson(): String {
        val cleanScreen = AlphaContextContract.sanitizeSummary(screen, 48)
        val cleanSummary = AlphaContextContract.sanitizeSummary(summary, 140)
        val cleanEntityId = focusedEntityId
            ?.let { AlphaContextContract.sanitizeSummary(it, 128) }
            ?.takeIf { it.isNotEmpty() }

        val full = buildString {
            append("""{"source":"native","screen":"""")
            append(BinderJsonCodec.escape(cleanScreen))
            append('"')
            if (cleanEntityId != null) {
                append(""","focusedEntityId":"""")
                append(BinderJsonCodec.escape(cleanEntityId))
                append('"')
            }
            if (cleanSummary.isNotEmpty()) {
                append(""","summary":"""")
                append(BinderJsonCodec.escape(cleanSummary))
                append('"')
            }
            if (metadata.isNotEmpty()) {
                append(""","meta":{""")
                var first = true
                for ((k, v) in metadata.entries.take(12)) {
                    val key = AlphaContextContract.sanitizeSummary(k, 40)
                    val value = AlphaContextContract.sanitizeSummary(v, 96)
                    if (key.isEmpty()) continue
                    if (!first) append(',')
                    append('"')
                    append(BinderJsonCodec.escape(key))
                    append("""":"""")
                    append(BinderJsonCodec.escape(value))
                    append('"')
                    first = false
                }
                append('}')
            }
            append('}')
        }
        if (full.toByteArray(StandardCharsets.UTF_8).size <= AlphaContextContract.MAX_SNAPSHOT_BYTES) {
            return full
        }
        return """{"source":"native","screen":"${BinderJsonCodec.escape(cleanScreen)}"}"""
    }
}

interface ContextRegistryChannel {
    val isConnected: Boolean
    fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit)
    fun disconnect()
    fun registerClient(clientToken: IBinder): Boolean
    fun publishContext(
        view: String,
        route: String,
        snapshotJson: String,
        sensitive: Boolean,
        leaseMs: Long,
    ): Boolean
    fun clearContext(view: String): Boolean
}

class AndroidBinderContextRegistryChannel(
    context: Context,
) : ContextRegistryChannel {
    private val appContext: Context = context.applicationContext
    private val bound = AtomicBoolean(false)
    @Volatile
    private var remote: IBinder? = null
    @Volatile
    private var onConnectedCallback: (() -> Unit)? = null
    @Volatile
    private var onDisconnectedCallback: (() -> Unit)? = null

    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remote = service
            if (service != null) {
                onConnectedCallback?.invoke()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remote = null
            onDisconnectedCallback?.invoke()
        }

        override fun onBindingDied(name: ComponentName?) {
            remote = null
            if (bound.compareAndSet(true, false)) {
                runCatching { appContext.unbindService(this) }
            }
            onDisconnectedCallback?.invoke()
        }

        override fun onNullBinding(name: ComponentName?) {
            remote = null
            if (bound.compareAndSet(true, false)) {
                runCatching { appContext.unbindService(this) }
            }
            onDisconnectedCallback?.invoke()
        }
    }

    override val isConnected: Boolean
        get() = remote != null

    override fun connect(onConnected: () -> Unit, onDisconnected: () -> Unit) {
        onConnectedCallback = onConnected
        onDisconnectedCallback = onDisconnected
        if (remote != null) {
            onConnected()
            return
        }
        if (!bound.compareAndSet(false, true)) return
        val intent = Intent(AlphaContextContract.ACTION_CONTEXT_REGISTRY).apply {
            setPackage(AlphaContextContract.CORE_PACKAGE)
        }
        val ok = runCatching {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!ok) {
            bound.set(false)
            remote = null
        }
    }

    override fun disconnect() {
        onConnectedCallback = null
        onDisconnectedCallback = null
        if (bound.compareAndSet(true, false)) {
            runCatching { appContext.unbindService(connection) }
        }
        remote = null
    }

    override fun registerClient(clientToken: IBinder): Boolean {
        val binder = remote ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AlphaContextContract.DESCRIPTOR)
            data.writeStrongBinder(clientToken)
            val ok = binder.transact(AlphaContextContract.TRANSACTION_REGISTER_CLIENT, data, reply, 0)
            if (ok) reply.readException()
            ok
        } catch (_: RemoteException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    override fun publishContext(
        view: String,
        route: String,
        snapshotJson: String,
        sensitive: Boolean,
        leaseMs: Long,
    ): Boolean {
        val binder = remote ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AlphaContextContract.DESCRIPTOR)
            data.writeString(view)
            data.writeString(route)
            data.writeString(snapshotJson)
            data.writeInt(if (sensitive) 1 else 0)
            data.writeLong(leaseMs)
            val ok = binder.transact(AlphaContextContract.TRANSACTION_PUBLISH_CONTEXT, data, reply, 0)
            if (ok) reply.readException()
            ok
        } catch (_: RemoteException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    override fun clearContext(view: String): Boolean {
        val binder = remote ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AlphaContextContract.DESCRIPTOR)
            data.writeString(view)
            val ok = binder.transact(AlphaContextContract.TRANSACTION_CLEAR_CONTEXT, data, reply, 0)
            if (ok) reply.readException()
            ok
        } catch (_: RemoteException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}

/**
 * Lifecycle-aware, fail-safe publisher that binds `IAlphaContextRegistry`, registers a Binder
 * death-link token, publishes bounded foreground context on resume/state changes, and clears
 * context immediately on pause/stop.
 */
class AlphaContextPublisher(
    private val view: String,
    private val channel: ContextRegistryChannel,
    private val executor: Executor = defaultExecutor(),
    private val clientTokenProvider: () -> IBinder? = { runCatching { Binder() }.getOrNull() },
) {
    private data class EncodedSnapshot(
        val view: String,
        val route: String,
        val snapshotJson: String,
        val sensitive: Boolean,
        val leaseMs: Long,
    )

    private val lock = Any()
    private val clientToken: IBinder? by lazy { clientTokenProvider() }
    private var connectionWanted = false
    private var foreground = false
    private var clientRegistered = false
    private var pending: EncodedSnapshot? = null
    private var lastDelivered: EncodedSnapshot? = null

    fun connect() {
        synchronized(lock) {
            connectionWanted = true
        }
        dispatch {
            if (!synchronized(lock) { connectionWanted }) return@dispatch
            channel.connect(
                onConnected = {
                    dispatch { flushPendingLocked() }
                },
                onDisconnected = {
                    synchronized(lock) {
                        clientRegistered = false
                        lastDelivered = null
                    }
                },
            )
            flushPendingLocked()
        }
    }

    fun publish(snapshot: ForegroundContextSnapshot) {
        val targetView = snapshot.view.ifBlank { view }
        val encoded = EncodedSnapshot(
            view = targetView,
            route = snapshot.route,
            snapshotJson = snapshot.toBoundedSnapshotJson(),
            sensitive = snapshot.sensitive,
            leaseMs = AlphaContextContract.clampLeaseMs(snapshot.leaseMs),
        )
        val shouldDispatch = synchronized(lock) {
            foreground = true
            pending = encoded
            lastDelivered != encoded
        }
        if (shouldDispatch) {
            dispatch { flushPendingLocked() }
        }
    }

    fun clear() {
        val shouldClear = synchronized(lock) {
            val wasActive = foreground || lastDelivered != null || pending != null
            foreground = false
            pending = null
            lastDelivered = null
            wasActive
        }
        if (shouldClear) {
            dispatch {
                if (channel.isConnected) {
                    runCatching { channel.clearContext(view) }
                }
            }
        }
    }

    fun disconnect() {
        clear()
        synchronized(lock) {
            connectionWanted = false
            clientRegistered = false
        }
        dispatch {
            if (synchronized(lock) { connectionWanted }) return@dispatch
            runCatching { channel.disconnect() }
        }
    }

    fun close() {
        disconnect()
        val owned = executor as? ExecutorService
        if (owned != null) {
            owned.shutdown()
        }
    }

    private fun flushPendingLocked() {
        val next = synchronized(lock) {
            if (!foreground) return
            val candidate = pending ?: return
            if (candidate == lastDelivered) return
            candidate
        }
        if (!channel.isConnected) return
        val needsRegister = synchronized(lock) { !clientRegistered }
        if (needsRegister) {
            val token = clientToken
            if (token != null && runCatching { channel.registerClient(token) }.getOrDefault(false)) {
                synchronized(lock) { clientRegistered = true }
            }
        }
        val ok = runCatching {
            channel.publishContext(
                view = next.view,
                route = next.route,
                snapshotJson = next.snapshotJson,
                sensitive = next.sensitive,
                leaseMs = next.leaseMs,
            )
        }.getOrDefault(false)
        if (ok) {
            synchronized(lock) {
                if (foreground && pending == next) {
                    lastDelivered = next
                }
            }
        }
    }

    private fun dispatch(task: () -> Unit) {
        runCatching { executor.execute(task) }
    }

    companion object {
        fun create(context: Context, view: String): AlphaContextPublisher =
            AlphaContextPublisher(
                view = view,
                channel = AndroidBinderContextRegistryChannel(context.applicationContext),
            )

        private fun defaultExecutor(): ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "AlphaNativeContext").apply { isDaemon = true }
        }
    }
}
