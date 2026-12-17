package ai.alphacompute.nativeapp.maps

import ai.alphacompute.ipc.PfdStreams
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

/**
 * Memory-only LRU tile cache for Cloud/Google raster tiles.
 * - Never writes to disk.
 * - Caps retained memory at [maxBytes] (32 MiB default), evicting least-recently-drawn tiles first.
 * - Honors Cloud `max-age`, capped at [MapsCloudContract.TILE_KEEP_LIMIT_SECONDS] (86400s).
 * - Tiles with `maxAgeSeconds <= 0` are held only while in the visible viewport and cleared immediately on stop/leave/account change.
 */
internal class CloudTileMemoryCache<V : Any>(
    val maxBytes: Int = 32 * 1024 * 1024,
    private val sizeOf: (V) -> Int,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private class KeptEntry<V : Any>(
        val value: V,
        val sizeBytes: Int,
        val expiresAtMs: Long,
    )

    private class EphemeralEntry<V : Any>(
        val value: V,
        val sizeBytes: Int,
    )

    private val kept = LinkedHashMap<TileCoord, KeptEntry<V>>(64, 0.75f, true)
    private val ephemeral = HashMap<TileCoord, EphemeralEntry<V>>()
    private var keptBytes = 0
    private var ephemeralBytes = 0

    @Synchronized
    fun get(coord: TileCoord): V? {
        val now = nowMs()
        val entry = kept[coord]
        if (entry != null) {
            if (now < entry.expiresAtMs) return entry.value
            kept.remove(coord)
            keptBytes -= entry.sizeBytes
        }
        return ephemeral[coord]?.value
    }

    @Synchronized
    fun put(coord: TileCoord, value: V, maxAgeSeconds: Int, takenAtMs: Long = nowMs()) {
        val bytes = sizeOf(value).coerceAtLeast(1)
        if (bytes > maxBytes) return
        removeLocked(coord)
        evictExpiredLocked(takenAtMs)
        if (maxAgeSeconds > 0) {
            val clampedSeconds = maxAgeSeconds.coerceAtMost(MapsCloudContract.TILE_KEEP_LIMIT_SECONDS)
            val expiresAt = takenAtMs + clampedSeconds * 1_000L
            kept[coord] = KeptEntry(value, bytes, expiresAt)
            keptBytes += bytes
        } else {
            ephemeral[coord] = EphemeralEntry(value, bytes)
            ephemeralBytes += bytes
        }
        trimLocked()
    }

    @Synchronized
    fun retainVisible(visible: Set<TileCoord>) {
        if (ephemeral.isEmpty()) return
        val iterator = ephemeral.entries.iterator()
        while (iterator.hasNext()) {
            val next = iterator.next()
            if (next.key !in visible) {
                ephemeralBytes -= next.value.sizeBytes
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun clearEphemeral() {
        ephemeral.clear()
        ephemeralBytes = 0
    }

    @Synchronized
    fun clear() {
        kept.clear()
        ephemeral.clear()
        keptBytes = 0
        ephemeralBytes = 0
    }

    @Synchronized
    fun totalBytes(): Int = keptBytes + ephemeralBytes

    @Synchronized
    fun keptCount(): Int = kept.size

    @Synchronized
    fun ephemeralCount(): Int = ephemeral.size

    private fun removeLocked(coord: TileCoord) {
        kept.remove(coord)?.let { keptBytes -= it.sizeBytes }
        ephemeral.remove(coord)?.let { ephemeralBytes -= it.sizeBytes }
    }

    private fun evictExpiredLocked(now: Long) {
        val iterator = kept.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now >= entry.value.expiresAtMs) {
                keptBytes -= entry.value.sizeBytes
                iterator.remove()
            }
        }
    }

    private fun trimLocked() {
        while (keptBytes + ephemeralBytes > maxBytes && kept.isNotEmpty()) {
            val eldest = kept.entries.iterator().next()
            keptBytes -= eldest.value.sizeBytes
            kept.remove(eldest.key)
        }
        while (keptBytes + ephemeralBytes > maxBytes && ephemeral.isNotEmpty()) {
            val eldest = ephemeral.entries.iterator().next()
            ephemeralBytes -= eldest.value.sizeBytes
            ephemeral.remove(eldest.key)
        }
    }
}

/** Tracks only the visible misses. Day and night share the same unfiltered source tile. */
internal class VisibleTileRequests<T : Any>(
    private val scope: CoroutineScope,
    private val load: suspend (TileCacheKey) -> T?,
    private val retryDelayMs: Long,
    private val publish: (TileCoord, T) -> Unit,
) {
    constructor(
        scope: CoroutineScope,
        load: suspend (TileCacheKey) -> T?,
        publish: (TileCoord, T) -> Unit,
    ) : this(scope, load, 10_000L, publish)
    private val pending = mutableMapOf<TileCoord, Job>()
    private var active = false

    fun start() { active = true }

    fun stop() {
        active = false
        val old = pending.values.toList()
        pending.clear()
        old.forEach { it.cancel() }
    }

    fun show(missing: Map<TileCoord, TileCacheKey>) {
        if (!active) return
        pending.keys.filterNot(missing::containsKey).forEach { pending.remove(it)?.cancel() }
        for ((coord, key) in missing) {
            if (coord in pending) continue
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    repeat(2) {
                        val tile = try {
                            load(key)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        ensureActive()
                        if (tile != null) {
                            publish(coord, tile)
                            return@launch
                        }
                        delay(retryDelayMs)
                    }
                } finally {
                    if (pending[coord] === coroutineContext[Job]) pending.remove(coord)
                }
            }
            pending[coord] = job
            job.start()
        }
    }
}

internal class TileDownload(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    suspend fun fetch(key: TileCacheKey, fallback: Boolean): ByteArray? {
        currentCoroutineContext().ensureActive()
        val url = if (fallback) key.style.buildFallbackUrl(key.coord) else key.style.buildPrimaryUrl(key.coord)
        var connection: HttpURLConnection? = null
        return try {
            connection = open(URL(url))
            connection.requestMethod = "GET"
            connection.connectTimeout = 5_000
            connection.readTimeout = 7_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", AndroidMapsTileLoader.USER_AGENT)
            connection.setRequestProperty("Accept", "image/png")
            if (connection.responseCode != 200 || connection.contentLengthLong > MAX_BYTES) return null
            currentCoroutineContext().ensureActive()
            connection.inputStream.use { PfdStreams.readBounded(it, MAX_BYTES) }.takeIf { it.isNotEmpty() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024

        fun sampleSize(mime: String?, width: Int, height: Int): Int? = when {
            mime != "image/png" || width != height -> null
            width == 256 -> 1
            width == 512 -> 2
            else -> null
        }

        fun cloudSampleSize(mime: String?, width: Int, height: Int): Int? = when {
            mime !in setOf("image/png", "image/jpeg", "image/webp") || width != height -> null
            width == 256 -> 1
            width == 512 -> 2
            else -> null
        }
    }
}

class AndroidMapsTileLoader(
    context: Context,
    private val maxDiskBytes: Long = 32L * 1024L * 1024L,
    memoryCacheBytes: Int = 16 * 1024 * 1024,
    private val fetchCloudTile: (suspend (TileCoord) -> CloudTileAnswer?)? = null,
    cloudMemoryCacheBytes: Int = 32 * 1024 * 1024,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val diskDir = File(context.applicationContext.cacheDir, "alpha_maps_tiles_osm").apply {
        mkdirs()
    }
    private val unscopedDiskDir = File(context.applicationContext.cacheDir, "alpha_maps_tiles")
    private val memoryCache = object : LruCache<TileCoord, Bitmap>(memoryCacheBytes) {
        override fun sizeOf(key: TileCoord, value: Bitmap): Int = value.allocationByteCount
    }
    private val cloudCache = CloudTileMemoryCache<Bitmap>(
        maxBytes = cloudMemoryCacheBytes,
        sizeOf = { it.allocationByteCount },
        nowMs = nowMs,
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val workers = Dispatchers.IO.limitedParallelism(4)
    private val download = TileDownload()
    private val requests = VisibleTileRequests(scope, ::loadFromDiskOrNetwork, ::publish)
    private val cloudRequests = VisibleTileRequests(scope, ::loadCloudTileInMemoryOnly, 2_000L, ::publishCloud)
    @Volatile private var started = false

    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    init {
        scope.launch(workers) {
            runCatching {
                if (unscopedDiskDir.exists()) unscopedDiskDir.deleteRecursively()
                val stale = System.currentTimeMillis() - 24L * 60 * 60 * 1000
                diskDir.listFiles()?.forEach {
                    if (it.extension == "tmp" && it.lastModified() < stale) it.delete()
                }
            }
        }
    }

    fun start() {
        started = true
        requests.start()
        cloudRequests.start()
        _revision.value++
    }

    fun stop() {
        started = false
        requests.stop()
        cloudRequests.stop()
        cloudCache.clearEphemeral()
    }

    fun clearCloudTiles() {
        cloudRequests.stop()
        cloudCache.clear()
        if (started) cloudRequests.start()
        _revision.value++
    }

    fun peekBitmap(key: TileCacheKey): Bitmap? = memoryCache.get(key.coord)

    fun peekCloudBitmap(coord: TileCoord): Bitmap? = cloudCache.get(coord)

    fun requestVisible(missing: Map<TileCoord, TileCacheKey>) = requests.show(missing)

    fun requestVisibleCloud(missing: Set<TileCoord>, visible: Set<TileCoord>) {
        cloudCache.retainVisible(visible)
        cloudRequests.show(missing.associateWith { TileCacheKey(MapTileStyle.LIGHT, it) })
    }

    private fun publish(coord: TileCoord, bitmap: Bitmap) {
        memoryCache.put(coord, bitmap)
        _revision.value++
    }

    private fun publishCloud(coord: TileCoord, loaded: Pair<Bitmap, Int>) {
        cloudCache.put(coord, loaded.first, loaded.second, nowMs())
        _revision.value++
    }

    fun close() {
        stop()
        scope.cancel()
        memoryCache.evictAll()
        cloudCache.clear()
    }

    // spec/app/maps/connection.md: Cloud/Google tiles are strictly memory-only and NEVER touch diskDir.
    private suspend fun loadCloudTileInMemoryOnly(key: TileCacheKey): Pair<Bitmap, Int>? = withContext(workers) {
        val fetcher = fetchCloudTile ?: return@withContext null
        val answer = fetcher(key.coord) ?: return@withContext null
        if (answer.bytes.size !in 1..TileDownload.MAX_BYTES) return@withContext null
        ensureActive()
        val bitmap = decodeTile(answer.bytes, cloud = true) ?: return@withContext null
        ensureActive()
        bitmap to answer.maxAgeSeconds
    }

    private suspend fun loadFromDiskOrNetwork(key: TileCacheKey): Bitmap? = withContext(workers) {
        val file = File(diskDir, key.fileName())
        if (file.isFile) {
            val cached = try {
                if (file.length() !in 1L..TileDownload.MAX_BYTES.toLong()) null else {
                    val bytes = file.inputStream().use { PfdStreams.readBounded(it, TileDownload.MAX_BYTES) }
                    decodeTile(bytes)
                }
            } catch (_: Exception) {
                null
            }
            if (cached != null) {
                file.setLastModified(System.currentTimeMillis())
                return@withContext cached
            }
            file.delete()
        }

        for (fallback in listOf(false, true)) {
            val bytes = download.fetch(key, fallback) ?: continue
            ensureActive()
            val bitmap = decodeTile(bytes) ?: continue
            ensureActive()
            runCatching {
                val staging = File.createTempFile("tile", ".tmp", diskDir)
                try {
                    staging.writeBytes(bytes)
                    if (staging.renameTo(file)) trimDiskCacheIfNeeded()
                } finally {
                    staging.delete()
                }
            }
            return@withContext bitmap
        }
        null
    }

    private fun decodeTile(bytes: ByteArray, cloud: Boolean = false): Bitmap? {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            options.inSampleSize = (if (cloud) {
                TileDownload.cloudSampleSize(options.outMimeType, options.outWidth, options.outHeight)
            } else {
                TileDownload.sampleSize(options.outMimeType, options.outWidth, options.outHeight)
            }) ?: return null
            options.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun trimDiskCacheIfNeeded() {
        val files = diskDir.listFiles()?.filter { it.isFile && it.extension == "png" } ?: return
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
    }
}
