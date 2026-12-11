package ai.alphacompute.nativeapp.common.ui

import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

data class ContactPhotoQuery(
    val contactId: Long? = null,
    val photoUri: String? = null,
    val photoThumbnailUri: String? = null,
    val phoneNumber: String? = null,
    val preferHighRes: Boolean = false,
)

object ContactPhotoLookupKeys {
    fun canonicalPhoneKey(phoneNumber: String?): String? {
        val trimmed = phoneNumber?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val digits = trimmed.filter(Char::isDigit)
        if (digits.length < 3) return null
        return when {
            trimmed.startsWith("+1") && digits.length == 11 -> digits.drop(1)
            trimmed.startsWith("+") -> "+$digits"
            else -> digits
        }
    }

    fun canonicalCacheKey(query: ContactPhotoQuery): String? {
        val resTag = if (query.preferHighRes) "hi" else "lo"
        val id = query.contactId?.takeIf { it > 0L }
        val preferredUri = orderedDirectUris(query).firstOrNull()
        if (id != null) {
            return listOfNotNull("id:$id", preferredUri, resTag).joinToString(":")
        }
        if (preferredUri != null) {
            return "uri:$preferredUri:$resTag"
        }
        val phoneKey = canonicalPhoneKey(query.phoneNumber)
        if (phoneKey != null) {
            return "phone:$phoneKey:$resTag"
        }
        return null
    }

    fun orderedDirectUris(query: ContactPhotoQuery): List<String> {
        val primary = if (query.preferHighRes) query.photoUri else query.photoThumbnailUri
        val secondary = if (query.preferHighRes) query.photoThumbnailUri else query.photoUri
        val result = ArrayList<String>(2)
        val first = primary?.trim()?.takeIf { it.isNotEmpty() }
        val second = secondary?.trim()?.takeIf { it.isNotEmpty() }
        if (first != null) result += first
        if (second != null && second != first) result += second
        return result
    }
}

object ContactPhotoBitmapDecoder {
    const val DEFAULT_THUMBNAIL_MAX_PX = 192
    const val DEFAULT_DETAIL_MAX_PX = 384
    const val MAX_PHOTO_BYTES = 2 * 1024 * 1024

    fun calculateInSampleSize(width: Int, height: Int, maxDimensionPx: Int): Int {
        if (width <= 0 || height <= 0 || maxDimensionPx <= 0) return 1
        var sample = 1
        while (width / sample > maxDimensionPx || height / sample > maxDimensionPx) {
            sample *= 2
        }
        return sample
    }

    fun readBoundedStream(stream: InputStream, maxBytes: Int = MAX_PHOTO_BYTES): ByteArray? {
        if (maxBytes <= 0) return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4_096)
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

    fun decodeBoundedBitmap(bytes: ByteArray, maxDimensionPx: Int): Bitmap? {
        if (bytes.isEmpty() || maxDimensionPx <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        } catch (_: Throwable) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        }
    }
}

fun interface ContactPhotoFetcher<T : Any> {
    suspend fun fetch(query: ContactPhotoQuery): T?
}

class ContactPhotoResolver<T : Any>(
    private val fetcher: ContactPhotoFetcher<T>,
    private val hasReadContactsPermission: () -> Boolean = { true },
    private val maxEntries: Int = DEFAULT_CACHE_ENTRIES,
    private val maxWeight: Int = Int.MAX_VALUE,
    private val weightOf: (T) -> Int = { 1 },
) {
    private sealed interface CacheEntry<out T : Any> {
        data class Hit<T : Any>(val value: T, val weight: Int) : CacheEntry<T>
        data object Miss : CacheEntry<Nothing>
    }

    private val lock = Any()
    private var weight = 0L
    private val _cacheEpoch = MutableStateFlow(0)
    val cacheEpoch: StateFlow<Int> = _cacheEpoch.asStateFlow()

    private val cache = LinkedHashMap<String, CacheEntry<T>>(64, 0.75f, true)
    private val inFlight = HashMap<String, CompletableDeferred<T?>>()

    private fun store(key: String, value: T?) {
        val entry = if (value == null) CacheEntry.Miss else CacheEntry.Hit(value, weightOf(value))
        if (entry is CacheEntry.Hit && entry.weight !in 0..maxWeight) return
        val replaced = cache.put(key, entry)
        if (replaced is CacheEntry.Hit) weight -= replaced.weight
        if (entry is CacheEntry.Hit) weight += entry.weight
        val oldest = cache.values.iterator()
        while ((cache.size > maxEntries || weight > maxWeight) && oldest.hasNext()) {
            val evicted = oldest.next()
            oldest.remove()
            if (evicted is CacheEntry.Hit) weight -= evicted.weight
        }
    }

    fun peek(query: ContactPhotoQuery): T? {
        if (!hasReadContactsPermission()) return null
        val key = ContactPhotoLookupKeys.canonicalCacheKey(query) ?: return null
        synchronized(lock) {
            return (cache[key] as? CacheEntry.Hit)?.value
        }
    }

    suspend fun resolve(query: ContactPhotoQuery): T? {
        val key = ContactPhotoLookupKeys.canonicalCacheKey(query) ?: return null
        val startedGeneration = cacheEpoch.value
        while (true) {
            if (!hasReadContactsPermission()) return null
            val deferred: CompletableDeferred<T?>
            var owner = false
            synchronized(lock) {
                if (cacheEpoch.value != startedGeneration) return null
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
                    return deferred.await()?.takeIf { cacheEpoch.value == startedGeneration && hasReadContactsPermission() }
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            var completedNormally = false
            var result: T? = null
            var canCacheResult = false
            try {
                if (hasReadContactsPermission()) {
                    result = fetcher.fetch(query)
                    canCacheResult = hasReadContactsPermission()
                }
                completedNormally = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: SecurityException) {
                result = null
                canCacheResult = false
                completedNormally = true
            } catch (_: Throwable) {
                result = null
                canCacheResult = false
                completedNormally = true
            } finally {
                if (completedNormally) {
                    val emitted = synchronized(lock) {
                        inFlight.remove(key, deferred)
                        if (cacheEpoch.value != startedGeneration || !canCacheResult) return@synchronized null
                        store(key, result)
                        result
                    }
                    deferred.complete(emitted)
                } else {
                    synchronized(lock) {
                        inFlight.remove(key, deferred)
                    }
                    deferred.cancel()
                }
            }
            return result?.takeIf { canCacheResult && cacheEpoch.value == startedGeneration && hasReadContactsPermission() }
        }
    }

    fun clearMisses() = invalidate(keepHits = hasReadContactsPermission())

    fun clearAll() = invalidate(keepHits = false)

    private fun invalidate(keepHits: Boolean) {
        synchronized(lock) {
            if (keepHits) {
                cache.entries.removeAll { it.value is CacheEntry.Miss }
            } else {
                cache.clear()
                weight = 0L
            }
            inFlight.clear()
            _cacheEpoch.value += 1
        }
    }

    companion object {
        private const val DEFAULT_CACHE_ENTRIES = 192
    }
}

class AlphaContactPhotoLoader(
    context: Context,
) {
    private val appContext = context.applicationContext

    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(3)
    private val resolver = ContactPhotoResolver<Bitmap>(
        maxWeight = 12 * 1024 * 1024,
        weightOf = { it.allocationByteCount },
        fetcher = ContactPhotoFetcher { query -> loadFromContactsProvider(query) },
        hasReadContactsPermission = ::hasReadContactsPermission,
    )

    val cacheEpoch: StateFlow<Int>
        get() = resolver.cacheEpoch

    fun peek(query: ContactPhotoQuery): Bitmap? = resolver.peek(query)

    suspend fun load(query: ContactPhotoQuery): Bitmap? = resolver.resolve(query)

    fun clearMisses() {
        resolver.clearMisses()
    }

    fun clearAll() {
        resolver.clearAll()
    }

    private fun hasReadContactsPermission(): Boolean {
        return try {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_CONTACTS,
            ) == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
    }

    private suspend fun loadFromContactsProvider(query: ContactPhotoQuery): Bitmap? {
        if (!hasReadContactsPermission()) return null
        return withContext(decodeDispatcher) {
            if (!hasReadContactsPermission()) return@withContext null
            val maxDim = if (query.preferHighRes) {
                ContactPhotoBitmapDecoder.DEFAULT_DETAIL_MAX_PX
            } else {
                ContactPhotoBitmapDecoder.DEFAULT_THUMBNAIL_MAX_PX
            }
            try {
                for (uriText in ContactPhotoLookupKeys.orderedDirectUris(query)) {
                    decodeFromContentUri(uriText, maxDim)?.let { return@withContext it }
                }
                val directId = query.contactId?.takeIf { it > 0L }
                if (directId != null) {
                    return@withContext decodeFromContactId(directId, query.preferHighRes, maxDim)
                }
                val rawPhone = query.phoneNumber?.trim().orEmpty()
                if (ContactPhotoLookupKeys.canonicalPhoneKey(rawPhone) != null) {
                    loadViaPhoneLookup(rawPhone, query.preferHighRes, maxDim)?.let { return@withContext it }
                }
                null
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: SecurityException) {
                null
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun loadViaPhoneLookup(
        phoneNumber: String,
        preferHighRes: Boolean,
        maxDim: Int,
    ): Bitmap? {
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber),
        )
        val projection = arrayOf(
            ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI,
            ContactsContract.PhoneLookup.PHOTO_URI,
            ContactsContract.PhoneLookup.CONTACT_ID,
        )
        return appContext.contentResolver.query(lookupUri, projection, null, null, null)?.use { cursor ->
            if (cursor.count != 1 || !cursor.moveToFirst()) return@use null
            val thumbIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI)
            val photoIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.PHOTO_URI)
            val idIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.CONTACT_ID)
            val thumbUri = if (thumbIdx >= 0) cursor.getString(thumbIdx) else null
            val photoUri = if (photoIdx >= 0) cursor.getString(photoIdx) else null
            val contactId = if (idIdx >= 0) cursor.getLong(idIdx) else 0L

            val lookupQuery = ContactPhotoQuery(
                contactId = contactId.takeIf { it > 0L },
                photoUri = photoUri,
                photoThumbnailUri = thumbUri,
                preferHighRes = preferHighRes,
            )
            for (uriText in ContactPhotoLookupKeys.orderedDirectUris(lookupQuery)) {
                decodeFromContentUri(uriText, maxDim)?.let { return@use it }
            }
            if (contactId > 0L) {
                decodeFromContactId(contactId, preferHighRes, maxDim)?.let { return@use it }
            }
            null
        }
    }

    private fun decodeFromContentUri(uriText: String, maxDim: Int): Bitmap? {
        val uri = Uri.parse(uriText)
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != ContactsContract.AUTHORITY) return null
        val bytes = try {
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                ContactPhotoBitmapDecoder.readBoundedStream(stream)
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        } ?: return null
        return ContactPhotoBitmapDecoder.decodeBoundedBitmap(bytes, maxDim)
    }

    private fun decodeFromContactId(
        contactId: Long,
        preferHighRes: Boolean,
        maxDim: Int,
    ): Bitmap? {
        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
        val bytes = try {
            ContactsContract.Contacts.openContactPhotoInputStream(
                appContext.contentResolver,
                contactUri,
                preferHighRes,
            )?.use { stream ->
                ContactPhotoBitmapDecoder.readBoundedStream(stream)
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        } ?: return null
        return ContactPhotoBitmapDecoder.decodeBoundedBitmap(bytes, maxDim)
    }
}

val LocalContactPhotoLoader = staticCompositionLocalOf<AlphaContactPhotoLoader?> { null }

@Composable
fun ContactPhotoAvatar(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    contactId: Long? = null,
    photoUri: String? = null,
    photoThumbnailUri: String? = null,
    phoneNumber: String? = null,
    preferHighRes: Boolean = false,
    photoLoader: AlphaContactPhotoLoader? = LocalContactPhotoLoader.current,
    darkTheme: Boolean = LocalAlphaDarkTheme.current ?: isSystemInDarkTheme(),
) {
    val query = remember(contactId, photoUri, photoThumbnailUri, phoneNumber, preferHighRes) {
        ContactPhotoQuery(
            contactId = contactId,
            photoUri = photoUri,
            photoThumbnailUri = photoThumbnailUri,
            phoneNumber = phoneNumber,
            preferHighRes = preferHighRes,
        )
    }
    val epoch = if (photoLoader != null) {
        photoLoader.cacheEpoch.collectAsState().value
    } else {
        0
    }
    val cachedNow = remember(photoLoader, query, epoch) {
        if (photoLoader == null) {
            null
        } else {
            photoLoader.peek(query) ?: if (query.preferHighRes) {
                photoLoader.peek(query.copy(preferHighRes = false))
            } else {
                null
            }
        }
    }
    var loadedBitmap by remember(photoLoader, query, epoch) { mutableStateOf(cachedNow) }

    LaunchedEffect(photoLoader, query, epoch) {
        if (photoLoader == null) {
            loadedBitmap = null
            return@LaunchedEffect
        }
        val resolved = photoLoader.load(query)
        if (photoLoader.cacheEpoch.value != epoch) return@LaunchedEffect
        loadedBitmap = if (resolved != null || !query.preferHighRes) {
            resolved
        } else {
            photoLoader.peek(query.copy(preferHighRes = false))
        }
    }

    val activeBitmap = loadedBitmap
    if (activeBitmap == null) {
        ContactMonogramAvatar(name = name, modifier = modifier, size = size, darkTheme = darkTheme)
        return
    }

    val ringColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.55f else 0.45f)
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(0.75.dp, ringColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = activeBitmap.asImageBitmap(),
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape),
        )
    }
}
