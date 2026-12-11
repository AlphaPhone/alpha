package ai.alphacompute.nativeapp.signal

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.ContactsContract
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

object SignalContactPhotoPolicy {
    const val DEFAULT_MAX_CACHE_ENTRIES = 96
    const val PHOTO_MAX_EDGE_PX = 192
    private const val MIN_PHONE_DIGITS = 3
    private const val MAX_PHONE_CHARS = 24
    private const val MAX_PHOTO_STREAM_BYTES = 2 * 1024 * 1024

    fun normalizeLookupPhone(rawNumber: String?): String? {
        val trimmed = rawNumber?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val cleaned = buildString {
            for (ch in trimmed) {
                when {
                    ch == '+' && isEmpty() -> append('+')
                    ch in '0'..'9' -> append(ch)
                }
            }
        }
        val digits = cleaned.count { it in '0'..'9' }
        if (digits < MIN_PHONE_DIGITS || cleaned.length > MAX_PHONE_CHARS) return null
        return cleaned
    }

    fun computeSampleSize(width: Int, height: Int, maxEdgePx: Int = PHOTO_MAX_EDGE_PX): Int {
        if (width <= 0 || height <= 0 || maxEdgePx <= 0) return 1
        var sample = 1
        val target = maxEdgePx.coerceAtLeast(48)
        while ((width / (sample * 2)) >= target && (height / (sample * 2)) >= target) {
            sample *= 2
        }
        return sample
    }

    internal const val STREAM_BYTE_LIMIT = MAX_PHOTO_STREAM_BYTES
}

internal sealed interface ContactPhotoLookupResult {
    data class Found(val bitmap: ImageBitmap) : ContactPhotoLookupResult
    data object NotFound : ContactPhotoLookupResult
    data object Unavailable : ContactPhotoLookupResult
}

class SignalContactPhotoLoader internal constructor(
    private val maxEntries: Int = SignalContactPhotoPolicy.DEFAULT_MAX_CACHE_ENTRIES,
    private val lookup: suspend (String) -> ContactPhotoLookupResult,
) {
    constructor(context: Context) : this(
        maxEntries = SignalContactPhotoPolicy.DEFAULT_MAX_CACHE_ENTRIES,
        lookup = AndroidSignalContactPhotoLookup(context.applicationContext)::resolve,
    )

    private sealed interface CacheEntry {
        data class Hit(val bitmap: ImageBitmap) : CacheEntry
        data object Miss : CacheEntry
    }

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, CacheEntry>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean =
            size > maxEntries
    }
    private val inFlight = LinkedHashMap<String, CompletableDeferred<ImageBitmap?>>()

    fun peek(rawNumber: String?): ImageBitmap? {
        val key = SignalContactPhotoPolicy.normalizeLookupPhone(rawNumber) ?: return null
        synchronized(lock) {
            return (cache[key] as? CacheEntry.Hit)?.bitmap
        }
    }

    suspend fun load(rawNumber: String?): ImageBitmap? {
        val key = SignalContactPhotoPolicy.normalizeLookupPhone(rawNumber) ?: return null
        val existing: CompletableDeferred<ImageBitmap?>?
        val created: CompletableDeferred<ImageBitmap?>?
        synchronized(lock) {
            when (val cached = cache[key]) {
                is CacheEntry.Hit -> return cached.bitmap
                CacheEntry.Miss -> return null
                null -> Unit
            }
            val pending = inFlight[key]
            if (pending != null) {
                existing = pending
                created = null
            } else {
                val fresh = CompletableDeferred<ImageBitmap?>()
                inFlight[key] = fresh
                existing = null
                created = fresh
            }
        }
        if (existing != null) {
            return try {
                existing.await()
            } catch (ce: CancellationException) {
                currentCoroutineContext().ensureActive()
                load(rawNumber)
            }
        }
        val deferred = created!!
        return try {
            val result = lookup(key)
            val bitmap = (result as? ContactPhotoLookupResult.Found)?.bitmap
            synchronized(lock) {
                inFlight.remove(key)
                when (result) {
                    is ContactPhotoLookupResult.Found -> cache[key] = CacheEntry.Hit(result.bitmap)
                    ContactPhotoLookupResult.NotFound -> cache[key] = CacheEntry.Miss
                    ContactPhotoLookupResult.Unavailable -> Unit
                }
            }
            deferred.complete(bitmap)
            bitmap
        } catch (ce: CancellationException) {
            synchronized(lock) {
                inFlight.remove(key)
            }
            deferred.cancel(ce)
            throw ce
        } catch (_: Throwable) {
            synchronized(lock) {
                inFlight.remove(key)
            }
            deferred.complete(null)
            null
        }
    }

    fun clear() {
        synchronized(lock) {
            cache.clear()
            inFlight.values.forEach { it.cancel() }
            inFlight.clear()
        }
    }
}

private class AndroidSignalContactPhotoLookup(
    private val appContext: Context,
) {
    suspend fun resolve(normalizedPhone: String): ContactPhotoLookupResult = withContext(Dispatchers.IO) {
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return@withContext ContactPhotoLookupResult.Unavailable

        val resolver = appContext.contentResolver
        val lookupUri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(normalizedPhone),
        )
        val contactId = try {
            resolver.query(
                lookupUri,
                arrayOf(ContactsContract.PhoneLookup._ID),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            return@withContext ContactPhotoLookupResult.Unavailable
        } catch (_: Throwable) {
            return@withContext ContactPhotoLookupResult.Unavailable
        } ?: return@withContext ContactPhotoLookupResult.NotFound

        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
        val bytes = try {
            ContactsContract.Contacts.openContactPhotoInputStream(resolver, contactUri, false)?.use { stream ->
                readBoundedBytes(stream, SignalContactPhotoPolicy.STREAM_BYTE_LIMIT)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SecurityException) {
            return@withContext ContactPhotoLookupResult.Unavailable
        } catch (_: Throwable) {
            return@withContext ContactPhotoLookupResult.NotFound
        } ?: return@withContext ContactPhotoLookupResult.NotFound

        val bitmap = decodeBoundedPhoto(bytes) ?: return@withContext ContactPhotoLookupResult.NotFound
        ContactPhotoLookupResult.Found(bitmap)
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray? {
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

    private fun decodeBoundedPhoto(bytes: ByteArray): ImageBitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = SignalContactPhotoPolicy.computeSampleSize(
            width = bounds.outWidth,
            height = bounds.outHeight,
            maxEdgePx = SignalContactPhotoPolicy.PHOTO_MAX_EDGE_PX,
        )
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )?.asImageBitmap()
    }
}
