package ai.alphacompute.nativeapp.inbox

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal sealed interface InboxAvatarLoadOutcome {
    data class Hit(val bitmap: Bitmap) : InboxAvatarLoadOutcome
    data object PermanentMiss : InboxAvatarLoadOutcome
    data object TransientFailure : InboxAvatarLoadOutcome
}

internal sealed interface InboxRemoteImageFetchResult {
    data class Success(val bytes: ByteArray) : InboxRemoteImageFetchResult
    data object PermanentMiss : InboxRemoteImageFetchResult
    data object TransientFailure : InboxRemoteImageFetchResult
    data object RetryOnNextLoad : InboxRemoteImageFetchResult
}

internal fun Exception.isTemporaryImageFailure(): Boolean =
    this is SocketTimeoutException || this is SocketException || this is UnknownHostException || this is EOFException

private fun Exception.fetchFailure(): InboxRemoteImageFetchResult = when {
    this is SocketTimeoutException -> InboxRemoteImageFetchResult.TransientFailure
    isTemporaryImageFailure() -> InboxRemoteImageFetchResult.RetryOnNextLoad
    else -> InboxRemoteImageFetchResult.PermanentMiss
}

internal fun inlineImageKey(base64Payload: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(base64Payload.toByteArray())
    return "data:" + java.util.Base64.getEncoder().encodeToString(digest)
}

internal class InboxRemoteImageLoader(
    maxCacheKilobytes: Int = DEFAULT_CACHE_KB,
    private val fetcher: InboxRemoteImageFetcher = InboxRemoteImageFetcher(),
) {
    private val cache = object : LruCache<String, Bitmap>(maxCacheKilobytes.coerceAtLeast(1_024)) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1_024).coerceAtLeast(1)
    }

    private val generation = AtomicInteger()

    suspend fun loadBitmap(url: String): Bitmap? {
        val started = generation.get()
        if (!MailRemoteImageParser.isSafeHttpsImageUrl(url)) return null
        return withContext(Dispatchers.IO) {
            fun current() = isActive && generation.get() == started
            if (!current()) return@withContext null
            cache.get(url)?.let { return@withContext it.takeIf { current() } }
            val response = fetcher.fetchResult(url, current = ::current)
            val bytes = (response as? InboxRemoteImageFetchResult.Success)?.bytes ?: return@withContext null
            if (!current()) return@withContext null
            val bitmap = decodeBoundedBitmap(bytes, MAX_DIMENSION_PX) ?: return@withContext null
            synchronized(cache) {
                if (generation.get() != started) return@withContext null
                cache.put(url, bitmap)
            }
            bitmap
        }?.takeIf { generation.get() == started }
    }

    suspend fun decodeBase64Bitmap(base64Payload: String): Bitmap? {
        val started = generation.get()
        if (base64Payload.isBlank() || base64Payload.length > MAX_INLINE_BYTES * 2) return null
        return withContext(Dispatchers.IO) {
            val cacheKey = inlineImageKey(base64Payload)
            if (generation.get() != started) return@withContext null
            cache.get(cacheKey)?.let { return@withContext it }
            val bytes = runCatching { Base64.decode(base64Payload, Base64.DEFAULT) }.getOrNull()
                ?.takeIf { it.isNotEmpty() && it.size <= MAX_INLINE_BYTES }
                ?: return@withContext null
            val bitmap = decodeBoundedBitmap(bytes, MAX_DIMENSION_PX) ?: return@withContext null
            synchronized(cache) {
                if (generation.get() != started) return@withContext null
                cache.put(cacheKey, bitmap)
            }
            bitmap
        }?.takeIf { generation.get() == started }
    }

    suspend fun loadAvatarBitmapOutcome(
        url: String,
        maxDimensionPx: Int = AVATAR_MAX_DIMENSION_PX,
        minDimensionPx: Int = AVATAR_MIN_DIMENSION_PX,
    ): InboxAvatarLoadOutcome {
        val started = generation.get()
        if (!MailRemoteImageParser.isSafeHttpsImageUrl(url)) return InboxAvatarLoadOutcome.PermanentMiss
        val cacheKey = "avatar:$url"
        return withContext(Dispatchers.IO) {
            fun current() = isActive && generation.get() == started
            if (!current()) return@withContext InboxAvatarLoadOutcome.TransientFailure
            cache.get(cacheKey)?.let { return@withContext InboxAvatarLoadOutcome.Hit(it) }
            var fetchOutcome = fetcher.fetchResult(url, AVATAR_TIMEOUT_MS, ::current)
            if (fetchOutcome is InboxRemoteImageFetchResult.TransientFailure) {
                delay(AVATAR_RETRY_DELAY_MS)
                if (!current()) return@withContext InboxAvatarLoadOutcome.TransientFailure
                fetchOutcome = fetcher.fetchResult(url, AVATAR_TIMEOUT_MS, ::current)
            }
            if (!current()) return@withContext InboxAvatarLoadOutcome.TransientFailure
            val bytes = when (fetchOutcome) {
                is InboxRemoteImageFetchResult.Success -> fetchOutcome.bytes
                InboxRemoteImageFetchResult.PermanentMiss -> return@withContext InboxAvatarLoadOutcome.PermanentMiss
                InboxRemoteImageFetchResult.RetryOnNextLoad,
                InboxRemoteImageFetchResult.TransientFailure -> return@withContext InboxAvatarLoadOutcome.TransientFailure
            }
            val bitmap = decodeBoundedBitmap(
                bytes = bytes,
                maxDimensionPx = maxDimensionPx,
                preserveAlpha = true,
                minDimensionPx = minDimensionPx,
            ) ?: return@withContext InboxAvatarLoadOutcome.PermanentMiss
            if (!InboxBrandLogoValidator.isUsableBitmap(bitmap)) {
                bitmap.recycle()
                return@withContext InboxAvatarLoadOutcome.PermanentMiss
            }
            synchronized(cache) {
                if (generation.get() != started) {
                    bitmap.recycle()
                    return@withContext InboxAvatarLoadOutcome.TransientFailure
                }
                cache.put(cacheKey, bitmap)
            }
            InboxAvatarLoadOutcome.Hit(bitmap)
        }.takeIf { generation.get() == started } ?: InboxAvatarLoadOutcome.TransientFailure
    }

    internal fun decodeAvatarBitmap(
        bytes: ByteArray,
        maxDimensionPx: Int = AVATAR_MAX_DIMENSION_PX,
        minDimensionPx: Int = 1,
    ): Bitmap? = decodeBoundedBitmap(
        bytes = bytes,
        maxDimensionPx = maxDimensionPx,
        preserveAlpha = true,
        minDimensionPx = minDimensionPx,
    )

    fun retireRequests() {
        synchronized(cache) { generation.incrementAndGet() }
    }

    fun clear() {
        synchronized(cache) {
            generation.incrementAndGet()
            cache.evictAll()
        }
    }

    private fun decodeBoundedBitmap(
        bytes: ByteArray,
        maxDimensionPx: Int,
        preserveAlpha: Boolean = false,
        minDimensionPx: Int = 1,
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < minDimensionPx || bounds.outHeight < minDimensionPx) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDimensionPx || bounds.outHeight / sample > maxDimensionPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (preserveAlpha) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    companion object {
        private const val DEFAULT_CACHE_KB = 12 * 1024
        private const val MAX_DIMENSION_PX = 1_080
        private const val AVATAR_MAX_DIMENSION_PX = 192
        private const val AVATAR_MIN_DIMENSION_PX = InboxBrandLogoValidator.MIN_DIMENSION_PX
        private const val AVATAR_TIMEOUT_MS = 4_000
        private const val AVATAR_RETRY_DELAY_MS = 250L
        private const val MAX_INLINE_BYTES = 4 * 1024 * 1024
    }
}

/** Fetches one https image over a public peer only, re-checking each redirect, raster types only, at most 4 MiB, with no proxy. */
internal class InboxRemoteImageFetcher(
    private val open: (URL) -> HttpsURLConnection = { url -> url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection },
) {
    fun fetchResult(
        initialUrl: String,
        timeoutMs: Int = TIMEOUT_MS,
        current: () -> Boolean = { true },
    ): InboxRemoteImageFetchResult {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!current()) return InboxRemoteImageFetchResult.RetryOnNextLoad
            if (!MailRemoteImageParser.isSafeHttpsImageUrl(currentUrl)) {
                return InboxRemoteImageFetchResult.PermanentMiss
            }
            val uri = try {
                URI(currentUrl)
            } catch (_: Exception) {
                return InboxRemoteImageFetchResult.PermanentMiss
            }
            val conn = try {
                open(URL(currentUrl))
            } catch (ce: CancellationException) {
                throw ce
            } catch (failure: Exception) {
                return failure.fetchFailure()
            }
            try {
                conn.sslSocketFactory = publicPeerSockets
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.requestMethod = "GET"
                conn.setRequestProperty(
                    "Accept",
                    "image/webp,image/png,image/jpeg,image/gif,image/x-icon,image/vnd.microsoft.icon,*/*;q=0.5",
                )
                if (!current()) return InboxRemoteImageFetchResult.RetryOnNextLoad
                val code = conn.responseCode
                if (code in REDIRECT_CODES) {
                    if (hop >= MAX_REDIRECTS) return InboxRemoteImageFetchResult.PermanentMiss
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty()) return InboxRemoteImageFetchResult.PermanentMiss
                    currentUrl = try {
                        uri.resolve(location).toString()
                    } catch (_: Exception) {
                        return InboxRemoteImageFetchResult.PermanentMiss
                    }
                    continue
                }
                if (code in TRANSIENT_HTTP_CODES) {
                    return InboxRemoteImageFetchResult.TransientFailure
                }
                if (code !in 200..299) {
                    return InboxRemoteImageFetchResult.PermanentMiss
                }
                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (!isAllowedRasterMime(contentType)) {
                    return InboxRemoteImageFetchResult.PermanentMiss
                }
                val declaredLen = conn.contentLengthLong
                if (declaredLen > MAX_IMAGE_BYTES) {
                    return InboxRemoteImageFetchResult.PermanentMiss
                }
                if (!current()) return InboxRemoteImageFetchResult.RetryOnNextLoad
                val bytes = conn.inputStream.use { stream -> readBounded(stream, MAX_IMAGE_BYTES, current) }
                if (!current()) return InboxRemoteImageFetchResult.RetryOnNextLoad
                if (bytes != null && declaredLen > bytes.size && conn.contentEncoding.isNullOrBlank()) {
                    return InboxRemoteImageFetchResult.RetryOnNextLoad
                }
                return if (bytes != null) {
                    InboxRemoteImageFetchResult.Success(bytes)
                } else {
                    InboxRemoteImageFetchResult.PermanentMiss
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (failure: Exception) {
                return failure.fetchFailure()
            } finally {
                conn.disconnect()
            }
        }
        return InboxRemoteImageFetchResult.PermanentMiss
    }

    private val publicPeerSockets = PublicPeerSocketFactory(HttpsURLConnection.getDefaultSSLSocketFactory())

    /** Refuses, before the TLS handshake, any connection whose peer is not a public address, whatever DNS answered. */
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

    private fun isPublicAddress(addr: InetAddress): Boolean =
        !(
            addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress ||
                isCarrierGradeNat(addr.address) ||
                isUniqueLocalIpv6(addr.address)
            )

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

    private fun readBounded(stream: InputStream, maxBytes: Int, current: () -> Boolean): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8_192)
        var total = 0
        while (current()) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val TIMEOUT_MS = 6_000
        private const val MAX_REDIRECTS = 3
        private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val TRANSIENT_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)

        internal fun isAllowedRasterMime(contentType: String): Boolean {
            if (!contentType.startsWith("image/")) return false
            if (contentType == "image/svg+xml") return false
            return true
        }
    }
}
