package ai.alphacompute.nativeapp.inbox

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class InboxRemoteImageLoader(
    maxCacheKilobytes: Int = DEFAULT_CACHE_KB,
) {
    private val cache = object : LruCache<String, Bitmap>(maxCacheKilobytes.coerceAtLeast(1_024)) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1_024).coerceAtLeast(1)
    }

    suspend fun loadBitmap(url: String): Bitmap? {
        if (!MailRemoteImageParser.isSafeHttpsImageUrl(url)) return null
        cache.get(url)?.let { return it }
        return withContext(Dispatchers.IO) {
            cache.get(url)?.let { return@withContext it }
            val bytes = fetchSafeHttpsImageBytes(url) ?: return@withContext null
            val bitmap = decodeBoundedBitmap(bytes, MAX_DIMENSION_PX) ?: return@withContext null
            cache.put(url, bitmap)
            bitmap
        }
    }

    fun clear() {
        cache.evictAll()
    }

    private fun fetchSafeHttpsImageBytes(initialUrl: String): ByteArray? {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!MailRemoteImageParser.isSafeHttpsImageUrl(currentUrl)) return null
            val uri = runCatching { URI(currentUrl) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            if (!isPublicResolvedHost(host)) return null

            val conn = runCatching { URL(currentUrl).openConnection() as HttpURLConnection }.getOrNull() ?: return null
            try {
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
                    currentUrl = runCatching { uri.resolve(location).toString() }.getOrNull() ?: return null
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

    private fun isPublicResolvedHost(host: String): Boolean = runCatching {
        val addresses = InetAddress.getAllByName(host)
        addresses.isNotEmpty() && addresses.none { addr ->
            addr.isAnyLocalAddress ||
                addr.isLoopbackAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress ||
                isCarrierGradeNat(addr.address) ||
                isUniqueLocalIpv6(addr.address)
        }
    }.getOrDefault(false)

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

    private fun decodeBoundedBitmap(bytes: ByteArray, maxDimensionPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDimensionPx || bounds.outHeight / sample > maxDimensionPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) }.getOrNull()
    }

    companion object {
        private const val DEFAULT_CACHE_KB = 12 * 1024
        private const val TIMEOUT_MS = 6_000
        private const val MAX_REDIRECTS = 3
        private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
        private const val MAX_DIMENSION_PX = 1_080
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

        internal fun isAllowedRasterMime(contentType: String): Boolean {
            if (!contentType.startsWith("image/")) return false
            if (contentType == "image/svg+xml") return false
            return true
        }
    }
}
