package ai.alphacompute.nativeapp.chatkit

import ai.alphacompute.nativeapp.common.ui.ContactMonogramAvatar
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Retry a missing photo on resume until this row has a value, even if its cache entry is later evicted. */
suspend fun <T : Any> loadAvatarUntilReady(
    lifecycle: Lifecycle,
    current: () -> T?,
    peek: () -> T?,
    load: suspend () -> T?,
    onLoaded: (T) -> Unit,
) {
    if (current() != null) return
    peek()?.let {
        onLoaded(it)
        return
    }
    coroutineScope {
        launch {
            val retries = this
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (current() == null) {
                    val value = peek() ?: load() ?: return@repeatOnLifecycle
                    currentCoroutineContext().ensureActive()
                    if (current() == null) onLoaded(value)
                }
                retries.cancel()
            }
        }
    }
}

class CancellationSafeImageCache<T : Any>(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Long = 8L * 1024 * 1024,
    private val sizeOf: (T) -> Long = { image ->
        if (image is ImageBitmap) image.width.toLong() * image.height * 4L else 1L
    },
) {
    private sealed interface CacheEntry<out T : Any> {
        data class Hit<T : Any>(val value: T, val bytes: Long) : CacheEntry<T>
        data object Miss : CacheEntry<Nothing>
    }

    private val lock = Any()
    private val generation = AtomicInteger()

    private val cache = LinkedHashMap<String, CacheEntry<T>>(64, 0.75f, true)
    private var usedBytes = 0L

    private val inFlight = HashMap<String, CompletableDeferred<T?>>()

    fun peek(key: String): T? = synchronized(lock) {
        (cache[key] as? CacheEntry.Hit<T>)?.value
    }

    fun isKnownMiss(key: String): Boolean = synchronized(lock) {
        cache[key] === CacheEntry.Miss
    }

    private fun storeLocked(key: String, value: T?) {
        val bytes = value?.let(sizeOf)?.coerceAtLeast(1L) ?: 0L
        if (bytes > maxBytes) return
        val iterator = cache.values.iterator()
        while (iterator.hasNext() && (cache.size >= maxEntries.coerceAtLeast(1) || usedBytes > maxBytes - bytes)) {
            usedBytes -= (iterator.next() as? CacheEntry.Hit<T>)?.bytes ?: 0L
            iterator.remove()
        }
        cache[key] = if (value == null) CacheEntry.Miss else CacheEntry.Hit(value, bytes)
        usedBytes += bytes
    }

    fun clear() {
        val pending = synchronized(lock) {
            generation.incrementAndGet()
            cache.clear()
            usedBytes = 0L
            inFlight.values.toList().also { inFlight.clear() }
        }
        pending.forEach { it.complete(null) }
    }

    suspend fun getOrLoad(key: String, rememberMiss: Boolean = true, loader: suspend () -> T?): T? {
        val startedGeneration = generation.get()
        while (true) {
            val deferred: CompletableDeferred<T?>
            var owner = false
            synchronized(lock) {
                if (generation.get() != startedGeneration) return null
                when (val cached = cache[key]) {
                    is CacheEntry.Hit -> return cached.value
                    is CacheEntry.Miss -> return null
                    null -> Unit
                }
                val existing = inFlight[key]
                if (existing != null) {
                    deferred = existing
                } else {
                    deferred = CompletableDeferred()
                    inFlight[key] = deferred
                    owner = true
                }
            }
            if (!owner) {
                try {
                    return deferred.await().takeIf { startedGeneration == generation.get() }
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            var completedNormally = false
            var result: T? = null
            try {
                result = loader()
                completedNormally = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                result = null
                completedNormally = true
            } finally {
                if (completedNormally) {
                    val emitted = synchronized(lock) {
                        inFlight.remove(key, deferred)
                        val stillValid = generation.get() == startedGeneration
                        if (stillValid && (result != null || rememberMiss)) storeLocked(key, result)
                        if (stillValid) result else null
                    }
                    deferred.complete(emitted)
                } else {
                    synchronized(lock) {
                        inFlight.remove(key, deferred)
                    }
                    deferred.cancel()
                }
            }
            return if (generation.get() == startedGeneration) result else null
        }
    }

    companion object {
        private const val DEFAULT_MAX_ENTRIES = 160
    }
}

class SafeHttpsImageFetcher(
    private val open: (URL) -> HttpsURLConnection = { url -> url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection },
) {
    private val publicPeerSockets = PublicPeerSocketFactory(HttpsURLConnection.getDefaultSSLSocketFactory())

    fun fetch(initialUrl: String): ByteArray? {
        var currentUrl = initialUrl.trim()
        for (hop in 0..MAX_REDIRECTS) {
            if (!isSafeHttpsImageUrl(currentUrl)) return null
            val uri = parseUriOrNull(currentUrl) ?: return null
            val conn = try {
                open(URL(currentUrl))
            } catch (_: Exception) {
                return null
            }
            try {
                conn.sslSocketFactory = publicPeerSockets
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,image/gif,*/*;q=0.5")
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    if (hop >= MAX_REDIRECTS) return null
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty()) return null
                    currentUrl = try {
                        uri.resolve(location).toString()
                    } catch (_: Exception) {
                        return null
                    }
                    continue
                }
                if (code !in 200..299) return null
                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (!isAllowedRasterMime(contentType)) return null
                val declaredLen = conn.contentLengthLong
                if (declaredLen > MAX_IMAGE_BYTES) return null
                return conn.inputStream.use { stream -> readBounded(stream, MAX_IMAGE_BYTES) }
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private inner class PublicPeerSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            delegate.createSocket(requirePublicPeer(socket), host, port, autoClose)
        override fun createSocket(host: String, port: Int): Socket = requirePublicPeer(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            requirePublicPeer(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = requirePublicPeer(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            requirePublicPeer(delegate.createSocket(address, port, localAddress, localPort))
    }

    private fun requirePublicPeer(socket: Socket): Socket {
        val peer = socket.inetAddress
        if (peer != null && isPublicAddress(peer)) return socket
        socket.close()
        throw IOException("Remote image host is not a public address")
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    companion object {
        const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        private const val TIMEOUT_MS = 6_000
        private const val MAX_REDIRECTS = 3
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ipv4Regex = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
        private val numericHostRegex = Regex("^(?:\\d+|0x[0-9a-f]+)$")

        fun isSafeHttpsImageUrl(rawUrl: String?): Boolean {
            val trimmed = rawUrl?.trim().orEmpty()
            if (trimmed.isEmpty() || trimmed.length > 2_048) return false
            if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return false
            val uri = parseUriOrNull(trimmed) ?: return false
            if (!"https".equals(uri.scheme, ignoreCase = true)) return false
            if (!uri.rawUserInfo.isNullOrEmpty() || !uri.userInfo.isNullOrEmpty()) return false
            val port = uri.port
            if (port != -1 && port != 443) return false
            val rawHost = uri.host?.trim().orEmpty()
            if (rawHost.isEmpty()) return false
            val host = rawHost.trimStart('[').trimEnd(']').trimEnd('.').lowercase(Locale.ROOT)
            if (host.isEmpty() || isBlockedHost(host)) return false
            return true
        }

        internal fun isBlockedHost(host: String): Boolean {
            if (host == "localhost" || host == "ip6-localhost" || host == "ip6-loopback") return true
            if (host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".home.arpa")) {
                return true
            }
            if (host.contains(':')) {
                return isBlockedIpv6Literal(host)
            }
            val ipv4Match = ipv4Regex.matchEntire(host)
            if (ipv4Match != null) {
                val octets = (1..4).map { idx -> ipv4Match.groupValues[idx].toIntOrNull() ?: return true }
                if (octets.any { it !in 0..255 }) return true
                val o0 = octets[0]
                val o1 = octets[1]
                return o0 == 0 ||
                    o0 == 10 ||
                    o0 == 127 ||
                    (o0 == 100 && o1 in 64..127) ||
                    (o0 == 169 && o1 == 254) ||
                    (o0 == 172 && o1 in 16..31) ||
                    (o0 == 192 && o1 == 168) ||
                    o0 >= 224
            }
            if (numericHostRegex.matches(host)) return true
            if (!host.contains('.')) return true
            return false
        }

        internal fun isPublicAddress(addr: InetAddress): Boolean =
            !(
                addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isMulticastAddress ||
                    isCarrierGradeNat(addr.address) ||
                    isUniqueLocalIpv6(addr.address)
                )

        internal fun isAllowedRasterMime(contentType: String): Boolean {
            if (!contentType.startsWith("image/")) return false
            if (contentType == "image/svg+xml") return false
            return true
        }

        private fun isBlockedIpv6Literal(host: String): Boolean {
            val compact = host.lowercase(Locale.ROOT)
            if (compact == "::" || compact == "::1" || compact.startsWith("0:0:0:0:0:0:0:")) return true
            if (compact.startsWith("fe8") || compact.startsWith("fe9") || compact.startsWith("fea") || compact.startsWith("feb")) return true
            if (compact.startsWith("fc") || compact.startsWith("fd") || compact.startsWith("ff")) return true
            if (compact.contains("::ffff:")) return true
            return false
        }

        private fun isCarrierGradeNat(bytes: ByteArray): Boolean {
            if (bytes.size != 4) return false
            val o0 = bytes[0].toInt() and 0xFF
            val o1 = bytes[1].toInt() and 0xFF
            return o0 == 100 && o1 in 64..127
        }

        private fun isUniqueLocalIpv6(bytes: ByteArray): Boolean {
            if (bytes.size != 16) return false
            return (bytes[0].toInt() and 0xFE) == 0xFC
        }

        private fun parseUriOrNull(raw: String): URI? = try {
            URI(raw)
        } catch (_: Exception) {
            null
        }
    }
}

fun decodeBoundedImageBitmap(
    bytes: ByteArray,
    maxDimensionPx: Int,
    minDimensionPx: Int = 1,
    preserveAlpha: Boolean = true,
): ImageBitmap? {
    if (bytes.isEmpty() || maxDimensionPx < 1 || minDimensionPx !in 1..maxDimensionPx) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    } catch (_: Exception) {
        return null
    }
    if (bounds.outWidth < minDimensionPx || bounds.outHeight < minDimensionPx) return null
    var sample = 1
    while (bounds.outWidth / sample > maxDimensionPx || bounds.outHeight / sample > maxDimensionPx) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = if (preserveAlpha) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
    }
    val decoded = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    } catch (_: Exception) {
        return null
    }
    return decoded?.asImageBitmap()
}

@Composable
fun CircularAvatarImage(
    name: String,
    avatarBitmap: ImageBitmap?,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    if (avatarBitmap != null) {
        Image(
            bitmap = avatarBitmap,
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(CircleShape),
        )
    } else {
        ContactMonogramAvatar(name = name, size = size, modifier = modifier)
    }
}
