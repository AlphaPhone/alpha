package ai.alphacompute.nativeapp.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal object BrowserFaviconCodec {
    const val FAVICON_URL_EXTRACTION_SCRIPT: String = """
        (()=>{
          const links=[...document.querySelectorAll('link[rel]')];
          const pick=(rels)=>{
            for(const rel of rels){
              const found=links.find(l=>(l.getAttribute('rel')||'').toLowerCase().split(/\s+/).includes(rel)&&l.href&&!l.href.toLowerCase().endsWith('.svg'));
              if(found&&found.href)return found.href;
            }
            return '';
          };
          const url=pick(['apple-touch-icon','apple-touch-icon-precomposed','icon','shortcut']);
          return url||(location.origin+'/favicon.ico');
        })()
    """

    fun parseExtractedFaviconUrl(rawJsResult: String?): String? {
        val trimmed = rawJsResult?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "null" || trimmed == "undefined") return null
        val unquoted = if (trimmed.startsWith('"') && trimmed.endsWith('"') && trimmed.length >= 2) {
            trimmed.substring(1, trimmed.length - 1)
                .replace("\\/", "/")
                .replace("\\\"", "\"")
        } else {
            trimmed
        }
        return BrowserUrlEngine.sanitizeWebUrl(unquoted)
    }

    fun candidateUrlsForHost(rawHostOrUrl: String, discoveredUrl: String? = null): List<String> {
        val host = normalizeHost(rawHostOrUrl) ?: return emptyList()
        val out = LinkedHashSet<String>()
        val cleanDiscovered = BrowserUrlEngine.sanitizeWebUrl(discoveredUrl)
        if (cleanDiscovered != null && !cleanDiscovered.lowercase(Locale.ROOT).endsWith(".svg")) {
            out += cleanDiscovered
        }
        out += "https://$host/apple-touch-icon.png"
        out += "https://$host/favicon.ico"
        return out.toList()
    }

    fun normalizeHost(rawHostOrUrl: String?): String? {
        val trimmed = rawHostOrUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val candidate = if (trimmed.contains("://")) {
            BrowserUrlEngine.displayHost(trimmed)
        } else {
            trimmed.removePrefix("www.")
        }
        val lower = candidate.lowercase(Locale.ROOT)
        if (lower.isEmpty() || lower.any { it.isWhitespace() || it == '/' || it == '@' || it == '\\' }) {
            return null
        }
        return lower
    }
}

internal class BrowserFaviconCache(
    context: Context,
) {
    private val cacheDir = File(context.cacheDir, "browser_favicons").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val attempted = ConcurrentHashMap.newKeySet<String>()

    private val _faviconsByHost = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val faviconsByHost: StateFlow<Map<String, Bitmap>> = _faviconsByHost.asStateFlow()

    @Volatile private var generation = 0L

    @Synchronized
    fun clear(): Boolean {
        generation++
        inFlight.clear()
        attempted.clear()
        _faviconsByHost.value = emptyMap()
        return runCatching {
            cacheDir.listFiles()?.map { it.delete() }?.all { it } ?: !cacheDir.exists()
        }.getOrDefault(false)
    }

    @Synchronized
    fun recordBitmap(rawHostOrUrl: String, bitmap: Bitmap?, request: Long = generation) {
        if (request != generation) return
        if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return
        val host = BrowserFaviconCodec.normalizeHost(rawHostOrUrl) ?: return
        val scaled = scaleFavicon(bitmap)
        _faviconsByHost.update { current -> current + (host to scaled) }
        scope.launch {
            runCatching {
                val target = cacheFileForHost(host)
                val tmp = File.createTempFile("favicon", ".tmp", cacheDir)
                tmp.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                synchronized(this@BrowserFaviconCache) {
                    if (request != generation || !tmp.renameTo(target)) tmp.delete()
                }
            }
        }
    }

    fun ensureFavicon(rawHostOrUrl: String, discoveredUrl: String? = null) {
        val host = BrowserFaviconCodec.normalizeHost(rawHostOrUrl) ?: return
        if (_faviconsByHost.value.containsKey(host)) return
        val request = generation
        val attemptKey = "$request|$host|${discoveredUrl.orEmpty()}"
        if (discoveredUrl == null && attempted.contains(host)) return
        if (!inFlight.add(attemptKey)) return

        scope.launch {
            try {
                loadFromDisk(host)?.let { cached ->
                    synchronized(this@BrowserFaviconCache) {
                        if (request == generation) _faviconsByHost.update { current -> current + (host to cached) }
                    }
                    return@launch
                }
                val candidates = BrowserFaviconCodec.candidateUrlsForHost(host, discoveredUrl)
                for (candidate in candidates) {
                    val fetched = fetchBitmap(candidate) ?: continue
                    recordBitmap(host, fetched, request)
                    return@launch
                }
                if (request == generation) attempted.add(host)
            } finally {
                inFlight.remove(attemptKey)
            }
        }
    }

    fun close() {
        scope.cancel()
    }

    private fun loadFromDisk(host: String): Bitmap? {
        val file = cacheFileForHost(host)
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    private fun fetchBitmap(rawUrl: String): Bitmap? {
        var currentUrl = rawUrl
        repeat(MAX_REDIRECTS) {
            val safe = BrowserUrlEngine.sanitizeWebUrl(currentUrl) ?: return null
            val conn = (URL(safe).openConnection() as? HttpURLConnection) ?: return null
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.setRequestProperty("User-Agent", BrowserUrlEngine.MOBILE_FALLBACK_USER_AGENT)
                conn.setRequestProperty("Accept", "image/png,image/webp,image/x-icon,image/*;q=0.8")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    currentUrl = runCatching { URI(safe).resolve(location).toASCIIString() }.getOrNull() ?: return null
                    return@repeat
                }
                if (code !in 200..299) return null
                val contentType = conn.contentType.orEmpty().lowercase(Locale.ROOT)
                if (contentType.contains("svg") || contentType.contains("html") || contentType.contains("text/")) {
                    return null
                }
                val bytes = readBounded(conn.inputStream, MAX_ICON_BYTES) ?: return null
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            } catch (_: Throwable) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun readBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4_096)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }

    private fun scaleFavicon(bitmap: Bitmap): Bitmap {
        val maxDim = 96
        if (bitmap.width <= maxDim && bitmap.height <= maxDim) return bitmap
        val scale = maxDim.toFloat() / maxOf(bitmap.width, bitmap.height).toFloat()
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun cacheFileForHost(host: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(host.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir, "$digest.png")
    }

    companion object {
        private const val TIMEOUT_MS = 4_000
        private const val MAX_ICON_BYTES = 262_144
        private const val MAX_REDIRECTS = 3
    }
}
