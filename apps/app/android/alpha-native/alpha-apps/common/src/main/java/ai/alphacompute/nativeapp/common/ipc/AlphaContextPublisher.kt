package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.IAlphaBrowserPageSource
import ai.alphacompute.ipc.IAlphaContextRegistry
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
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
    const val MAX_BROWSER_PAGE_URL_CHARS: Int = 2_048
    const val MAX_BROWSER_PAGE_TITLE_CHARS: Int = 300
    const val MAX_BROWSER_PAGE_TEXT_CHARS: Int = 6_000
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
        return trimTrailingHighSurrogate(cleaned.take(maxChars)).trimEnd()
    }

    fun sanitizeMultilineText(
        raw: String,
        maxChars: Int = MAX_BROWSER_PAGE_TEXT_CHARS,
    ): Pair<String, Boolean> {
        if (raw.isEmpty() || maxChars <= 0) return "" to false
        val normalized = StringBuilder(raw.length.coerceAtMost(maxChars + 64))
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            when {
                ch == '\r' -> {
                    normalized.append('\n')
                    if (i + 1 < raw.length && raw[i + 1] == '\n') i += 1
                }
                ch == '\u2028' || ch == '\u2029' -> normalized.append('\n')
                isInvisibleOrBidi(ch) -> Unit
                ch == '\n' -> normalized.append('\n')
                ch.code < 0x20 || ch.code in 0x7F..0x9F -> normalized.append(' ')
                else -> normalized.append(ch)
            }
            i += 1
        }
        val lines = ArrayList<String>()
        for (rawLine in normalized.toString().split('\n')) {
            val collapsed = buildString(rawLine.length) {
                var lastWasSpace = true
                for (ch in rawLine) {
                    if (ch.isWhitespace()) {
                        if (!lastWasSpace) {
                            append(' ')
                            lastWasSpace = true
                        }
                    } else {
                        append(ch)
                        lastWasSpace = false
                    }
                }
            }.trim()
            if (collapsed.isEmpty()) continue
            if (lines.isNotEmpty() && lines.last() == collapsed) continue
            lines.add(collapsed)
        }
        val joined = lines.joinToString("\n")
        if (joined.length <= maxChars) {
            return joined to false
        }
        val cut = "\n[…]\n"
        if (maxChars < cut.length + 4) return trimTrailingHighSurrogate(joined.take(maxChars)).trimEnd() to true
        val headChars = (maxChars - cut.length) / 2
        val head = trimTrailingHighSurrogate(joined.take(headChars)).trimEnd()
        val tail = joined.takeLast(maxChars - cut.length - headChars).dropWhile { it.isLowSurrogate() || it.isWhitespace() }
        return head + cut + tail to true
    }

    /** The canonical page address without its query, so sign-in codes, tokens and signatures never leave the phone. */
    fun publishableHttpUrl(raw: String?): String? = canonicalHttpUrl(raw)?.substringBefore('?')

    fun canonicalHttpUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_BROWSER_PAGE_URL_CHARS * 2) return null
        if (trimmed.any { it.code < 0x20 || it.code in 0x7F..0x9F || isInvisibleOrBidi(it) }) return null
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!parsed.rawUserInfo.isNullOrEmpty()) return null
        val rawAuthority = parsed.rawAuthority.orEmpty()
        if (rawAuthority.isEmpty() || rawAuthority.contains('@')) return null
        val host = parsed.host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty()) return null
        val port = parsed.port
        if (port != -1 && (port < 1 || port > 65_535)) return null
        val defaultPort = (scheme == "https" && port == 443) || (scheme == "http" && port == 80)
        val authority = if (port == -1 || defaultPort) host else "$host:$port"
        val rawPath = parsed.rawPath.orEmpty().ifEmpty { "/" }
        val base = runCatching {
            URI(scheme, authority, null, null, null).toASCIIString()
        }.getOrNull() ?: return null
        val withPath = buildString {
            append(base)
            append(if (rawPath.startsWith('/')) rawPath else "/$rawPath")
            val rawQuery = parsed.rawQuery
            if (rawQuery != null) {
                append('?')
                append(rawQuery)
            }
        }
        return withPath.takeIf { it.length <= MAX_BROWSER_PAGE_URL_CHARS }
    }

    private fun isInvisibleOrBidi(ch: Char): Boolean {
        val code = ch.code
        return code in 0x200B..0x200D ||
            code == 0x2060 ||
            code == 0xFEFF ||
            code == 0x00AD ||
            code in 0x202A..0x202E ||
            code in 0x2066..0x2069
    }

    private fun trimTrailingHighSurrogate(value: String): String {
        if (value.isEmpty()) return value
        return if (Character.isHighSurrogate(value.last())) {
            value.substring(0, value.length - 1)
        } else {
            value
        }
    }
}

data class BrowserPageContext(
    val tabId: String,
    val revision: String = "1",
    val url: String,
    val title: String = "",
    val text: String = "",
    val truncated: Boolean = false,
    val capturedAtMs: Long = 0L,
)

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
    val browserPage: BrowserPageContext? = null,
) {
    fun toBoundedSnapshotJson(): String {
        val cleanScreen = AlphaContextContract.sanitizeSummary(screen, 48)
        val cleanSummary = AlphaContextContract.sanitizeSummary(summary, 140)
        val cleanEntityId = focusedEntityId
            ?.let { AlphaContextContract.sanitizeSummary(it, 128) }
            ?.takeIf { it.isNotEmpty() }

        val safeBrowserPage = if (sensitive) null else sanitizeBrowserPage(browserPage)

        val full = encodeSnapshotJson(cleanScreen, cleanEntityId, cleanSummary, safeBrowserPage)
        if (full.toByteArray(StandardCharsets.UTF_8).size <= AlphaContextContract.MAX_SNAPSHOT_BYTES) {
            return full
        }
        if (safeBrowserPage != null) {
            val reducedText = AlphaContextContract.sanitizeMultilineText(safeBrowserPage.text, 1_500).first
            val shrunk = encodeSnapshotJson(
                cleanScreen,
                cleanEntityId,
                cleanSummary,
                safeBrowserPage.copy(text = reducedText, truncated = true),
            )
            if (shrunk.toByteArray(StandardCharsets.UTF_8).size <= AlphaContextContract.MAX_SNAPSHOT_BYTES) {
                return shrunk
            }
            val withoutPage = encodeSnapshotJson(cleanScreen, cleanEntityId, cleanSummary, null)
            if (withoutPage.toByteArray(StandardCharsets.UTF_8).size <= AlphaContextContract.MAX_SNAPSHOT_BYTES) {
                return withoutPage
            }
        }
        return """{"source":"native","screen":"${BinderJsonCodec.escape(cleanScreen)}"}"""
    }

    private fun sanitizeBrowserPage(page: BrowserPageContext?): BrowserPageContext? {
        if (page == null) return null
        val safeUrl = AlphaContextContract.publishableHttpUrl(page.url) ?: return null
        val safeTabId = AlphaContextContract.sanitizeSummary(page.tabId, 128).ifEmpty { "tab" }
        val safeRevision = AlphaContextContract.sanitizeSummary(page.revision, 32).ifEmpty { "1" }
        val safeTitle = AlphaContextContract.sanitizeSummary(
            page.title,
            AlphaContextContract.MAX_BROWSER_PAGE_TITLE_CHARS,
        )
        val (safeText, didCut) = AlphaContextContract.sanitizeMultilineText(
            page.text,
            AlphaContextContract.MAX_BROWSER_PAGE_TEXT_CHARS,
        )
        return BrowserPageContext(
            tabId = safeTabId,
            revision = safeRevision,
            url = safeUrl,
            title = safeTitle,
            text = safeText,
            truncated = page.truncated || didCut,
            capturedAtMs = page.capturedAtMs.coerceAtLeast(0L),
        )
    }

    private fun encodeSnapshotJson(
        cleanScreen: String,
        cleanEntityId: String?,
        cleanSummary: String,
        safeBrowserPage: BrowserPageContext?,
    ): String {
        return buildString {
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
            if (safeBrowserPage != null) {
                append(""","browserPage":{"tabId":"""")
                append(BinderJsonCodec.escape(safeBrowserPage.tabId))
                append("""","revision":"""")
                append(BinderJsonCodec.escape(safeBrowserPage.revision))
                append("""","url":"""")
                append(BinderJsonCodec.escape(safeBrowserPage.url))
                append("""","title":"""")
                append(BinderJsonCodec.escape(safeBrowserPage.title))
                append("""","text":"""")
                append(BinderJsonCodec.escape(safeBrowserPage.text))
                append("""","truncated":""")
                append(if (safeBrowserPage.truncated) "true" else "false")
                append(""","capturedAt":""")
                append(safeBrowserPage.capturedAtMs)
                append('}')
            }
            append('}')
        }
    }
}

interface ContextRegistryChannel {
    val registerOnConnect: Boolean get() = false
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
    private val browserVisitNanos: Long? = null,
) : ContextRegistryChannel {
    override val registerOnConnect: Boolean get() = browserVisitNanos != null
    private var browserSource: IAlphaBrowserPageSource? = null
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
        if (registerOnConnect && !AlphaCrossAppIntents.hasTrustedCore(appContext)) return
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
        if (browserSource != null) {
            clearBrowser(release = true)
            browserSource = null
        }
        onConnectedCallback = null
        onDisconnectedCallback = null
        if (bound.compareAndSet(true, false)) {
            runCatching { appContext.unbindService(connection) }
        }
        remote = null
    }

    override fun registerClient(clientToken: IBinder): Boolean {
        val binder = remote ?: return false
        val visit = browserVisitNanos
        if (visit != null) {
            browserSource = null
            val source = clientToken as? IAlphaBrowserPageSource ?: return false
            val accepted = runCatching {
                IAlphaContextRegistry.Stub.asInterface(binder).registerBrowserVisit(source, visit)
            }.getOrDefault(false)
            if (accepted) browserSource = source
            return accepted
        }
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
        if (browserVisitNanos != null) {
            val source = browserSource ?: return false
            if (view != "browser") return false
            return runCatching {
                IAlphaContextRegistry.Stub.asInterface(binder)
                    .publishBrowserContext(source, route, snapshotJson, sensitive, leaseMs)
            }.getOrDefault(false)
        }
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

    private fun clearBrowser(release: Boolean): Boolean {
        val binder = remote ?: return false
        val source = browserSource ?: return false
        return runCatching {
            IAlphaContextRegistry.Stub.asInterface(binder).clearBrowserContext(source, release)
        }.getOrDefault(false)
    }

    override fun clearContext(view: String): Boolean {
        if (browserVisitNanos != null) return view == "browser" && clearBrowser(release = false)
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
    private var clearPending = false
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
        synchronized(lock) {
            if (!foreground && lastDelivered == null && pending == null) return
            foreground = false
            pending = null
            lastDelivered = null
            clearPending = true
        }
        dispatch { flushPendingLocked() }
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
        val clear = synchronized(lock) { clearPending.also { clearPending = false } }
        if (!channel.isConnected) return
        if (clear) runCatching { channel.clearContext(view) }
        val needsRegister = synchronized(lock) {
            if (!connectionWanted || (!foreground && !channel.registerOnConnect)) return
            !clientRegistered
        }
        if (needsRegister) {
            val token = clientToken
            if (token != null && runCatching { channel.registerClient(token) }.getOrDefault(false)) {
                synchronized(lock) { clientRegistered = true }
            } else if (channel.registerOnConnect) {
                return
            }
        }
        val next = synchronized(lock) {
            if (clearPending || !foreground || !connectionWanted) return
            val candidate = pending ?: return
            if (candidate == lastDelivered) return
            lastDelivered = null
            candidate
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
                if (!clearPending && foreground && pending == next) {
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
