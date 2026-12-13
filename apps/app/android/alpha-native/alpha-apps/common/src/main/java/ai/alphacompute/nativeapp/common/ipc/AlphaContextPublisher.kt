package ai.alphacompute.nativeapp.common.ipc

import ai.alphacompute.ipc.IAlphaBrowserPageSource
import ai.alphacompute.ipc.IAlphaContextRegistry
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Binder IPC contract matching `ai.alphacompute.ipc.IAlphaContextRegistry` and
 * `AlphaIpcContract` byte-for-byte.
 */
object AlphaContextContract {
    const val CORE_PACKAGE: String = AlphaBinderContract.CORE_PACKAGE
    const val ACTION_CONTEXT_REGISTRY: String = "ai.alphacompute.ipc.ACTION_CONTEXT_REGISTRY"

    const val MAX_SNAPSHOT_BYTES: Int = 32_768
    const val MAX_BROWSER_PAGE_URL_CHARS: Int = 2_048
    const val MAX_BROWSER_PAGE_TITLE_CHARS: Int = 300
    const val MAX_BROWSER_PAGE_TEXT_CHARS: Int = 6_000
    const val MIN_LEASE_MS: Long = 1_000L
    const val DEFAULT_LEASE_MS: Long = 120_000L
    const val MAX_LEASE_MS: Long = 300_000L

    private val SELECTED_OBJECT_KIND_PATTERN = Regex("^[a-z][a-z0-9-]{0,63}$")
    private val SELECTED_OBJECT_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._:@=+-]{0,511}$")
    private val SELECTED_OBJECT_TOKEN_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._:@=+-]{0,127}$")

    fun sanitizeSelectedObject(candidate: SelectedObjectContext?): SelectedObjectContext? {
        if (candidate == null) return null
        val kind = candidate.kind.trim()
        val id = candidate.id.trim()
        if (!SELECTED_OBJECT_KIND_PATTERN.matches(kind) || !SELECTED_OBJECT_ID_PATTERN.matches(id)) {
            return null
        }
        fun cleanToken(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            return trimmed.takeIf { it.isNotEmpty() && SELECTED_OBJECT_TOKEN_PATTERN.matches(it) }
        }
        return SelectedObjectContext(
            kind = kind,
            id = id,
            revision = cleanToken(candidate.revision),
            accountId = cleanToken(candidate.accountId),
            sourceRevision = cleanToken(candidate.sourceRevision),
            occurrenceId = cleanToken(candidate.occurrenceId),
        )
    }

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

data class SelectedObjectContext(
    val kind: String,
    val id: String,
    val revision: String? = null,
    val accountId: String? = null,
    val sourceRevision: String? = null,
    val occurrenceId: String? = null,
)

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
    val selectedObject: SelectedObjectContext? = null,
) {
    fun toBoundedSnapshotJson(): String {
        val cleanScreen = AlphaContextContract.sanitizeSummary(screen, 48)
        val cleanSummary = AlphaContextContract.sanitizeSummary(summary, 140)
        val cleanEntityId = focusedEntityId
            ?.let { AlphaContextContract.sanitizeSummary(it, 128) }
            ?.takeIf { it.isNotEmpty() }

        val safeBrowserPage = if (sensitive) null else sanitizeBrowserPage(browserPage)
        val safeSelectedObject = if (sensitive) null else AlphaContextContract.sanitizeSelectedObject(selectedObject)

        val full = encodeSnapshotJson(cleanScreen, cleanEntityId, cleanSummary, safeBrowserPage, safeSelectedObject)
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
                safeSelectedObject,
            )
            if (shrunk.toByteArray(StandardCharsets.UTF_8).size <= AlphaContextContract.MAX_SNAPSHOT_BYTES) {
                return shrunk
            }
            val withoutPage = encodeSnapshotJson(cleanScreen, cleanEntityId, cleanSummary, null, safeSelectedObject)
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
        safeSelectedObject: SelectedObjectContext?,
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
            if (safeSelectedObject != null) {
                append(""","selectedObject":{"kind":"""")
                append(BinderJsonCodec.escape(safeSelectedObject.kind))
                append("""","id":"""")
                append(BinderJsonCodec.escape(safeSelectedObject.id))
                append('"')
                if (safeSelectedObject.revision != null) {
                    append(""","revision":"""")
                    append(BinderJsonCodec.escape(safeSelectedObject.revision))
                    append('"')
                }
                if (safeSelectedObject.accountId != null) {
                    append(""","accountId":"""")
                    append(BinderJsonCodec.escape(safeSelectedObject.accountId))
                    append('"')
                }
                if (safeSelectedObject.sourceRevision != null) {
                    append(""","sourceRevision":"""")
                    append(BinderJsonCodec.escape(safeSelectedObject.sourceRevision))
                    append('"')
                }
                if (safeSelectedObject.occurrenceId != null) {
                    append(""","occurrenceId":"""")
                    append(BinderJsonCodec.escape(safeSelectedObject.occurrenceId))
                    append('"')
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
    fun connect(onConnected: () -> Unit, onDisconnected: (Boolean) -> Unit)
    fun disconnect()
    fun registerClient(clientToken: IBinder): Boolean
    fun publishContext(
        view: String,
        route: String,
        snapshotJson: String,
        sensitive: Boolean,
        leaseMs: Long,
        topSinceNanos: Long,
    ): Boolean
    fun clearContext(view: String, release: Boolean): Boolean
}

class AndroidBinderContextRegistryChannel(
    context: Context,
    private val browserVisitNanos: Long? = null,
) : ContextRegistryChannel {
    override val registerOnConnect: Boolean get() = browserVisitNanos != null
    private var browserSource: IAlphaBrowserPageSource? = null
    private var client: IBinder? = null
    private var reportedVisit = 0L
    private val appContext: Context = context.applicationContext
    private val bindingLock = Any()
    private var binding: ServiceConnection? = null
    @Volatile
    private var remote: IBinder? = null

    override val isConnected: Boolean
        get() = remote != null

    override fun connect(onConnected: () -> Unit, onDisconnected: (Boolean) -> Unit) {
        if (!AlphaCrossAppIntents.hasTrustedCore(appContext)) return
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                synchronized(bindingLock) {
                    if (binding !== this) return
                    remote = service
                }
                if (service != null) onConnected()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                synchronized(bindingLock) {
                    if (binding !== this) return
                    remote = null
                }
                onDisconnected(false)
            }

            override fun onBindingDied(name: ComponentName?) = endBinding(true)
            override fun onNullBinding(name: ComponentName?) = endBinding(false)

            private fun endBinding(retry: Boolean) {
                if (releaseBinding(this)) onDisconnected(retry)
            }
        }
        synchronized(bindingLock) {
            if (binding != null) return
            binding = connection
        }
        val intent = Intent(AlphaContextContract.ACTION_CONTEXT_REGISTRY).apply {
            setPackage(AlphaContextContract.CORE_PACKAGE)
        }
        val ok = runCatching {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!ok) releaseBinding(connection)
    }

    private fun releaseBinding(connection: ServiceConnection): Boolean {
        synchronized(bindingLock) {
            if (binding !== connection) return false
            binding = null
            remote = null
        }
        runCatching { appContext.unbindService(connection) }
        return true
    }

    override fun disconnect() {
        if (browserSource != null) {
            clearBrowser(release = true)
            browserSource = null
        }
        synchronized(bindingLock) { binding }?.let { releaseBinding(it) }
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
        client = clientToken
        return true
    }

    override fun publishContext(
        view: String,
        route: String,
        snapshotJson: String,
        sensitive: Boolean,
        leaseMs: Long,
        topSinceNanos: Long,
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
        val token = client ?: return false
        if (topSinceNanos <= 0L) return false
        val accepted = runCatching {
            IAlphaContextRegistry.Stub.asInterface(binder)
                .publishForegroundContext(token, topSinceNanos, view, route, snapshotJson, sensitive, leaseMs)
        }.getOrDefault(false)
        if (accepted) reportedVisit = topSinceNanos
        return accepted
    }

    private fun clearBrowser(release: Boolean): Boolean {
        val binder = remote ?: return false
        val source = browserSource ?: return false
        return runCatching {
            IAlphaContextRegistry.Stub.asInterface(binder).clearBrowserContext(source, release)
        }.getOrDefault(false)
    }

    override fun clearContext(view: String, release: Boolean): Boolean {
        if (browserVisitNanos != null) return view == "browser" && clearBrowser(release = false)
        val binder = remote ?: return false
        val token = client ?: return false
        if (reportedVisit <= 0L) return false
        val cleared = runCatching {
            IAlphaContextRegistry.Stub.asInterface(binder).clearForegroundContext(token, reportedVisit, release)
        }.getOrDefault(false)
        if (release && cleared) reportedVisit = 0L
        return cleared
    }
}

internal class ContextWriteQueue(serial: Executor) : Executor by serial {
    var writer: Any? = null
    fun mayClear(candidate: Any) = writer == null || writer === candidate
}

/**
 * Lifecycle-aware, fail-safe publisher that binds `IAlphaContextRegistry`, registers a Binder
 * death-link token, publishes bounded foreground context on resume/state changes, and clears
 * context immediately on pause/stop.
 */
class AlphaContextPublisher(
    private val view: String,
    private val channel: ContextRegistryChannel,
    private val executor: Executor = if (channel.registerOnConnect) newWorker() else processQueue,
    private val clientTokenProvider: () -> IBinder? = { runCatching { Binder() }.getOrNull() },
) {
    private enum class Clear { WITHDRAW, RELEASE }

    private data class EncodedSnapshot(
        val topSinceNanos: Long,
        val view: String,
        val route: String,
        val snapshotJson: String,
        val sensitive: Boolean,
        val leaseMs: Long,
    )

    private val lock = Any()
    private val writer = Any()
    private val clientToken: IBinder? by lazy { clientTokenProvider() }
    private var connectionWanted = false
    private var foreground = false
    private var clientRegistered = false
    private var pending: EncodedSnapshot? = null
    private var clearPending: Clear? = null
    private var lastDelivered: EncodedSnapshot? = null

    fun connect() {
        synchronized(lock) {
            connectionWanted = true
        }
        dispatch { connectIfWanted() }
    }

    private fun connectIfWanted() {
        if (!synchronized(lock) { connectionWanted }) return
        channel.connect(
            onConnected = { dispatch { flushPendingLocked() } },
            onDisconnected = { retry ->
                dispatch {
                    synchronized(lock) {
                        clientRegistered = false
                        lastDelivered = null
                    }
                    if (retry) connectIfWanted()
                }
            },
        )
        flushPendingLocked()
    }

    fun publish(snapshot: ForegroundContextSnapshot, topSinceNanos: Long = 0L) {
        val targetView = snapshot.view.ifBlank { view }
        val encoded = EncodedSnapshot(
            topSinceNanos = topSinceNanos,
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

    fun clear(release: Boolean = false) {
        synchronized(lock) {
            if (!foreground && !release) return
            foreground = false
            pending = null
            lastDelivered = null
            clearPending = if (release) Clear.RELEASE else clearPending ?: Clear.WITHDRAW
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
        val clear = synchronized(lock) {
            if (clearPending != null && !channel.registerOnConnect) clientRegistered = false
            clearPending.also { clearPending = null }
        }
        if (!channel.isConnected) return
        val queue = executor as? ContextWriteQueue
        if (clear != null && queue?.mayClear(writer) != false) {
            if (runCatching { channel.clearContext(view, clear == Clear.RELEASE) }.getOrDefault(false)) queue?.writer = null
        }
        val needsRegister = synchronized(lock) {
            if (!connectionWanted || (!foreground && !channel.registerOnConnect)) return
            !clientRegistered
        }
        if (needsRegister) {
            val token = clientToken
            if (token != null && runCatching { channel.registerClient(token) }.getOrDefault(false)) {
                synchronized(lock) { clientRegistered = true }
            } else if (channel.registerOnConnect || token != null) {
                return
            }
        }
        val next = synchronized(lock) {
            if (clearPending != null || !foreground || !connectionWanted) return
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
                topSinceNanos = next.topSinceNanos,
            )
        }.getOrDefault(false)
        if (ok) {
            queue?.writer = writer
            synchronized(lock) {
                if (clearPending == null && foreground && pending == next) {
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

        private val processQueue = ContextWriteQueue(newWorker())

        private fun newWorker(): ExecutorService = ThreadPoolExecutor(
            0, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
        ) { runnable -> Thread(runnable, "AlphaNativeContext").apply { isDaemon = true } }
    }
}
