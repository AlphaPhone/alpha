package ai.alphacompute.nativeapp.maps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MapTileStyle(
    val id: String,
    val primaryUrlTemplate: String,
    val fallbackUrlTemplate: String,
    val attribution: String,
    val applyDarkOledFilter: Boolean,
) {
    DARK(
        id = "dark",
        primaryUrlTemplate = "https://tile.openstreetmap.org/{z}/{x}/{y}.png",
        fallbackUrlTemplate = "https://tile.openstreetmap.de/{z}/{x}/{y}.png",
        attribution = "OpenStreetMap",
        applyDarkOledFilter = true,
    ),
    LIGHT(
        id = "light",
        primaryUrlTemplate = "https://tile.openstreetmap.org/{z}/{x}/{y}.png",
        fallbackUrlTemplate = "https://tile.openstreetmap.de/{z}/{x}/{y}.png",
        attribution = "OpenStreetMap",
        applyDarkOledFilter = false,
    ),
    ;

    fun buildPrimaryUrl(coord: TileCoord): String =
        primaryUrlTemplate
            .replace("{z}", coord.z.toString())
            .replace("{x}", coord.x.toString())
            .replace("{y}", coord.y.toString())

    fun buildFallbackUrl(coord: TileCoord): String =
        fallbackUrlTemplate
            .replace("{z}", coord.z.toString())
            .replace("{x}", coord.x.toString())
            .replace("{y}", coord.y.toString())
}

object MapTileColorFilter {
    val DARK_OLED_MATRIX: FloatArray = floatArrayOf(
        0.1661f, -0.9867f, -0.0994f, 0f, 238.6f,
        -0.3035f, -0.5439f, -0.1026f, 0f, 247.25f,
        -0.3387f, -1.1369f, 0.4155f, 0f, 280.3f,
        0f, 0f, 0f, 1f, 0f,
    )

    fun applyRgb(matrix: FloatArray, r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        require(matrix.size == 20) { "Color matrix must contain 20 values" }
        val nr = (matrix[0] * r + matrix[1] * g + matrix[2] * b + matrix[4]).coerceIn(0f, 255f)
        val ng = (matrix[5] * r + matrix[6] * g + matrix[7] * b + matrix[9]).coerceIn(0f, 255f)
        val nb = (matrix[10] * r + matrix[11] * g + matrix[12] * b + matrix[14]).coerceIn(0f, 255f)
        return Triple(nr, ng, nb)
    }
}

data class TileCacheKey(
    val style: MapTileStyle,
    val coord: TileCoord,
) {
    fun fileName(): String = "osm_${coord.z}_${coord.x}_${coord.y}.png"
}

class BoundedByteLruCache(
    val maxBytes: Int,
) {
    private val map = LinkedHashMap<TileCacheKey, ByteArray>(64, 0.75f, true)
    private var currentBytes = 0

    @Synchronized
    fun get(key: TileCacheKey): ByteArray? = map[key]

    @Synchronized
    fun put(key: TileCacheKey, bytes: ByteArray) {
        if (bytes.size > maxBytes) return
        val previous = map.remove(key)
        if (previous != null) {
            currentBytes -= previous.size
        }
        map[key] = bytes
        currentBytes += bytes.size
        while (currentBytes > maxBytes && map.isNotEmpty()) {
            val eldest = map.entries.iterator().next()
            currentBytes -= eldest.value.size
            map.remove(eldest.key)
        }
    }

    @Synchronized
    fun sizeBytes(): Int = currentBytes

    @Synchronized
    fun entryCount(): Int = map.size

    @Synchronized
    fun clear() {
        map.clear()
        currentBytes = 0
    }
}

class AndroidMapsTileLoader(
    context: Context,
    private val maxDiskBytes: Long = 32L * 1024L * 1024L,
    memoryCacheBytes: Int = 16 * 1024 * 1024,
) {
    private val diskDir = File(context.applicationContext.cacheDir, "alpha_maps_tiles_osm").apply {
        mkdirs()
    }
    private val legacyDiskDir = File(context.applicationContext.cacheDir, "alpha_maps_tiles")
    private val memoryCache = object : LruCache<TileCacheKey, Bitmap>(memoryCacheBytes) {
        override fun sizeOf(key: TileCacheKey, value: Bitmap): Int = value.allocationByteCount
    }
    private val inFlight = ConcurrentHashMap.newKeySet<TileCacheKey>()
    private val failedUntilMs = ConcurrentHashMap<TileCacheKey, Long>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    init {
        scope.launch {
            runCatching {
                if (legacyDiskDir.exists()) {
                    legacyDiskDir.deleteRecursively()
                }
            }
        }
    }

    fun peekBitmap(key: TileCacheKey): Bitmap? = memoryCache.get(key)

    fun requestTile(key: TileCacheKey) {
        if (memoryCache.get(key) != null) return
        val now = System.currentTimeMillis()
        val retryAfter = failedUntilMs[key]
        if (retryAfter != null && now < retryAfter) return
        if (!inFlight.add(key)) return

        scope.launch {
            try {
                val bitmap = loadFromDiskOrNetwork(key)
                if (bitmap != null) {
                    memoryCache.put(key, bitmap)
                    failedUntilMs.remove(key)
                    _revision.value = _revision.value + 1L
                } else {
                    failedUntilMs[key] = System.currentTimeMillis() + 10_000L
                }
            } finally {
                inFlight.remove(key)
            }
        }
    }

    fun close() {
        scope.cancel()
        memoryCache.evictAll()
    }

    private suspend fun loadFromDiskOrNetwork(key: TileCacheKey): Bitmap? = withContext(Dispatchers.IO) {
        val diskFile = File(diskDir, key.fileName())
        if (diskFile.isFile && diskFile.length() > 0L) {
            val cached = runCatching {
                diskFile.setLastModified(System.currentTimeMillis())
                BitmapFactory.decodeFile(diskFile.absolutePath)
            }.getOrNull()
            if (cached != null) return@withContext cached
        }

        val bytes = fetchBytes(key.style.buildPrimaryUrl(key.coord))
            ?: fetchBytes(key.style.buildFallbackUrl(key.coord))
            ?: return@withContext null

        val decoded = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull() ?: return@withContext null

        runCatching {
            diskFile.writeBytes(bytes)
            trimDiskCacheIfNeeded()
        }
        decoded
    }

    private fun fetchBytes(rawUrl: String): ByteArray? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 7_000
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "image/png,image/*;q=0.8")
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input -> input.readBytes() }
                .takeIf { it.isNotEmpty() && it.size <= MAX_SINGLE_TILE_BYTES }
        } catch (_: Throwable) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun trimDiskCacheIfNeeded() {
        val files = diskDir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxDiskBytes) return
        val sortedOldestFirst = files.sortedBy { it.lastModified() }
        for (file in sortedOldestFirst) {
            if (total <= (maxDiskBytes * 3L) / 4L) break
            val len = file.length()
            if (file.delete()) {
                total -= len
            }
        }
    }

    companion object {
        const val USER_AGENT = "AlphaMaps/1.0 (+https://alphacompute.ai)"
        private const val MAX_SINGLE_TILE_BYTES = 2 * 1024 * 1024
    }
}
