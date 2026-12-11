package ai.alphacompute.nativeapp.common.ui

import ai.alphacompute.nativeui.theme.LocalAlphaDarkTheme
import android.Manifest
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
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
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

data class ContactAvatarTone(
    val id: String,
    val darkContainer: Color,
    val darkForeground: Color,
    val lightContainer: Color,
    val lightForeground: Color,
)

object ContactAvatarFallbackPalette {
    val tones: List<ContactAvatarTone> = listOf(
        ContactAvatarTone(
            id = "slate-blue",
            darkContainer = Color(0xFF1A2538),
            darkForeground = Color(0xFF9AC0FF),
            lightContainer = Color(0xFFE6EEFA),
            lightForeground = Color(0xFF1E478A),
        ),
        ContactAvatarTone(
            id = "indigo",
            darkContainer = Color(0xFF211F3B),
            darkForeground = Color(0xFFB3B8FF),
            lightContainer = Color(0xFFECEBFF),
            lightForeground = Color(0xFF373493),
        ),
        ContactAvatarTone(
            id = "teal",
            darkContainer = Color(0xFF132A2E),
            darkForeground = Color(0xFF7FD5DF),
            lightContainer = Color(0xFFE2F3F5),
            lightForeground = Color(0xFF115E67),
        ),
        ContactAvatarTone(
            id = "sage",
            darkContainer = Color(0xFF172B21),
            darkForeground = Color(0xFF8CD7AE),
            lightContainer = Color(0xFFE5F4EC),
            lightForeground = Color(0xFF1A603B),
        ),
        ContactAvatarTone(
            id = "amber",
            darkContainer = Color(0xFF2F2516),
            darkForeground = Color(0xFFF2C47A),
            lightContainer = Color(0xFFFAF0DF),
            lightForeground = Color(0xFF835512),
        ),
        ContactAvatarTone(
            id = "terracotta",
            darkContainer = Color(0xFF321E1D),
            darkForeground = Color(0xFFF3A79C),
            lightContainer = Color(0xFFFAE8E6),
            lightForeground = Color(0xFF8D3228),
        ),
        ContactAvatarTone(
            id = "plum",
            darkContainer = Color(0xFF2B1D31),
            darkForeground = Color(0xFFDEA9F0),
            lightContainer = Color(0xFFF4E8F8),
            lightForeground = Color(0xFF6B2A82),
        ),
        ContactAvatarTone(
            id = "graphite",
            darkContainer = Color(0xFF22252C),
            darkForeground = Color(0xFFD5D9E2),
            lightContainer = Color(0xFFECEEF2),
            lightForeground = Color(0xFF3B4252),
        ),
    )

    fun toneFor(
        name: String,
        contactId: Long? = null,
        phoneNumber: String? = null,
    ): ContactAvatarTone {
        val seed = ContactPhotoLookupKeys.fallbackToneSeed(
            name = name,
            contactId = contactId,
            phoneNumber = phoneNumber,
        )
        val hash = stableHash(seed)
        return tones[Math.floorMod(hash, tones.size)]
    }

    private fun stableHash(input: String): Int {
        var h = 0x811C9DC5.toInt()
        for (ch in input) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return h
    }
}

object ContactPhotoLookupKeys {
    fun canonicalPhoneKey(phoneNumber: String?): String? {
        val trimmed = phoneNumber?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val digits = trimmed.filter(Char::isDigit)
        if (digits.length < 3) return null
        return when {
            digits.length >= 10 -> digits.takeLast(10)
            digits.length >= 7 -> digits.takeLast(7)
            else -> digits
        }
    }

    fun canonicalCacheKey(query: ContactPhotoQuery): String? {
        val resTag = if (query.preferHighRes) "hi" else "lo"
        val id = query.contactId?.takeIf { it > 0L }
        if (id != null) {
            return "id:$id:$resTag"
        }
        val preferredUri = orderedDirectUris(query).firstOrNull()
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

    fun fallbackToneSeed(
        name: String,
        contactId: Long? = null,
        phoneNumber: String? = null,
    ): String {
        val phoneKey = canonicalPhoneKey(phoneNumber)
        if (phoneKey != null) return "phone:$phoneKey"
        val validId = contactId?.takeIf { it > 0L }
        if (validId != null) return "id:$validId"
        return name.trim().lowercase(Locale.ROOT).ifEmpty { "unknown" }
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
) {
    private sealed interface CacheEntry<out T : Any> {
        data class Hit<T : Any>(val value: T) : CacheEntry<T>
        data object Miss : CacheEntry<Nothing>
    }

    private val lock = Any()
    private val generation = AtomicInteger()
    private val _cacheEpoch = MutableStateFlow(0)
    val cacheEpoch: StateFlow<Int> = _cacheEpoch.asStateFlow()

    private val cache = object : LinkedHashMap<String, CacheEntry<T>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<T>>?): Boolean =
            size > maxEntries
    }

    private val inFlight = HashMap<String, CompletableDeferred<T?>>()

    fun peek(query: ContactPhotoQuery): T? {
        val key = ContactPhotoLookupKeys.canonicalCacheKey(query) ?: return null
        synchronized(lock) {
            return (cache[key] as? CacheEntry.Hit)?.value
        }
    }

    suspend fun resolve(query: ContactPhotoQuery): T? {
        val key = ContactPhotoLookupKeys.canonicalCacheKey(query) ?: return null
        if (!hasReadContactsPermission()) return null

        while (true) {
            val startedGeneration: Int
            val deferred: CompletableDeferred<T?>
            var owner = false
            synchronized(lock) {
                when (val cached = cache[key]) {
                    is CacheEntry.Hit -> return cached.value
                    is CacheEntry.Miss -> return null
                    null -> Unit
                }
                val existing = inFlight[key]
                if (existing != null) {
                    deferred = existing
                    startedGeneration = generation.get()
                } else {
                    deferred = CompletableDeferred()
                    inFlight[key] = deferred
                    startedGeneration = generation.get()
                    owner = true
                }
            }
            if (!owner) {
                try {
                    return deferred.await()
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
                    canCacheResult = result != null || hasReadContactsPermission()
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
                        val stillValid = generation.get() == startedGeneration
                        if (stillValid && canCacheResult) {
                            cache[key] = if (result != null) CacheEntry.Hit(result) else CacheEntry.Miss
                        }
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

    fun clearMisses() {
        var removedAny = false
        synchronized(lock) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().value is CacheEntry.Miss) {
                    iterator.remove()
                    removedAny = true
                }
            }
            generation.incrementAndGet()
        }
        if (removedAny || !hasReadContactsPermission()) {
            _cacheEpoch.value = _cacheEpoch.value + 1
        }
    }

    fun clearAll() {
        synchronized(lock) {
            generation.incrementAndGet()
            cache.clear()
        }
        _cacheEpoch.value = _cacheEpoch.value + 1
    }

    companion object {
        private const val DEFAULT_CACHE_ENTRIES = 192
    }
}

class AlphaContactPhotoLoader(
    context: Context,
) {
    private val appContext = context.applicationContext

    private val resolver = ContactPhotoResolver<Bitmap>(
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
        return withContext(Dispatchers.IO) {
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
                    decodeFromContactId(directId, query.preferHighRes, maxDim)?.let { return@withContext it }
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
            if (!cursor.moveToFirst()) return@use null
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
        val bytes = try {
            appContext.contentResolver.openInputStream(Uri.parse(uriText))?.use { stream ->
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
    var loadedBitmap by remember(photoLoader, query) { mutableStateOf(cachedNow) }

    LaunchedEffect(photoLoader, query, epoch) {
        if (photoLoader == null) {
            loadedBitmap = null
            return@LaunchedEffect
        }
        if (cachedNow != null && loadedBitmap == null) {
            loadedBitmap = cachedNow
        }
        val resolved = photoLoader.load(query)
        loadedBitmap = if (resolved != null || !query.preferHighRes) {
            resolved
        } else {
            photoLoader.peek(query.copy(preferHighRes = false))
        }
    }

    val tone = remember(name, contactId, phoneNumber) {
        ContactAvatarFallbackPalette.toneFor(
            name = name,
            contactId = contactId,
            phoneNumber = phoneNumber,
        )
    }
    val container = if (darkTheme) tone.darkContainer else tone.lightContainer
    val foreground = if (darkTheme) tone.darkForeground else tone.lightForeground
    val activeBitmap = loadedBitmap

    if (activeBitmap != null) {
        val ringColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.55f else 0.45f)
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(container)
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
        return
    }

    val initials = computeMonogramInitials(name)
    val fontSize = when {
        size >= 68.dp -> 26.sp
        size >= 56.dp -> 20.sp
        size >= 44.dp -> 15.sp
        else -> 13.sp
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(container)
            .border(0.75.dp, foreground.copy(alpha = if (darkTheme) 0.18f else 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = foreground,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
