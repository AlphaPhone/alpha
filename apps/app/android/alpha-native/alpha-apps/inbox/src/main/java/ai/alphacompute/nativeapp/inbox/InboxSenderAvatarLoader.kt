package ai.alphacompute.nativeapp.inbox

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

enum class SenderAvatarSourceKind {
    CONTACT_PHOTO,
    BRAND_LOGO,
}

data class LoadedSenderAvatar<T : Any>(
    val image: T,
    val kind: SenderAvatarSourceKind,
)

fun interface ContactPhotoFetcher<T : Any> {
    suspend fun loadByEmail(normalizedEmail: String): T?
}

fun interface BrandIconFetcher<T : Any> {
    suspend fun loadUrl(httpsUrl: String): T?
}

internal sealed interface BrandFetchOutcome<out T : Any> {
    data class Hit<T : Any>(val value: T) : BrandFetchOutcome<T>
    data object PermanentMiss : BrandFetchOutcome<Nothing>
    data object TransientFailure : BrandFetchOutcome<Nothing>
}

internal fun interface BrandIconOutcomeFetcher<T : Any> {
    suspend fun loadUrlOutcome(httpsUrl: String): BrandFetchOutcome<T>
}

internal class InboxSenderAvatarResolver<T : Any>(
    private val contactFetcher: ContactPhotoFetcher<T>,
    private val brandFetcher: BrandIconFetcher<T>,
    private val brandImageValidator: (T) -> Boolean = { true },
    private val maxContactEntries: Int = DEFAULT_CONTACT_CACHE_ENTRIES,
    private val maxBrandEntries: Int = DEFAULT_BRAND_CACHE_ENTRIES,
    private val brandOutcomeFetcher: BrandIconOutcomeFetcher<T>? = null,
    private val parallelCandidates: Boolean = false,
) {
    private sealed interface CacheEntry<out T : Any> {
        data class Hit<T : Any>(val value: T) : CacheEntry<T>
        data object Miss : CacheEntry<Nothing>
    }

    private val lock = Any()
    private val contactGeneration = AtomicInteger()
    private val brandGeneration = AtomicInteger()

    private val contactCache = object : LinkedHashMap<String, CacheEntry<T>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<T>>?): Boolean =
            size > maxContactEntries
    }

    private val brandCache = object : LinkedHashMap<String, CacheEntry<T>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<T>>?): Boolean =
            size > maxBrandEntries
    }

    private val inFlightContacts = HashMap<String, CompletableDeferred<T?>>()
    private val inFlightBrands = HashMap<String, CompletableDeferred<T?>>()

    fun peek(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<T>? {
        val email = MailTextUtils.extractEmailAddress(rawFrom)?.lowercase(Locale.ROOT)
        val corporateDomain = if (allowRemoteLogos) InboxSenderAvatarPalette.corporateBrandDomain(rawFrom) else null
        synchronized(lock) {
            if (email != null) {
                val entry = contactCache[email]
                if (entry is CacheEntry.Hit) {
                    return LoadedSenderAvatar(entry.value, SenderAvatarSourceKind.CONTACT_PHOTO)
                }
            }
            if (allowRemoteLogos && corporateDomain != null) {
                val entry = brandCache[corporateDomain]
                if (entry is CacheEntry.Hit) {
                    return LoadedSenderAvatar(entry.value, SenderAvatarSourceKind.BRAND_LOGO)
                }
            }
        }
        return null
    }

    suspend fun resolve(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<T>? {
        val email = MailTextUtils.extractEmailAddress(rawFrom)?.lowercase(Locale.ROOT)
        if (email != null) {
            val contactImage = resolveCached(
                key = email,
                cache = contactCache,
                inFlight = inFlightContacts,
                generation = contactGeneration,
            ) {
                val loaded = contactFetcher.loadByEmail(email)
                if (loaded != null) BrandFetchOutcome.Hit(loaded) else BrandFetchOutcome.PermanentMiss
            }
            if (contactImage != null) {
                return LoadedSenderAvatar(contactImage, SenderAvatarSourceKind.CONTACT_PHOTO)
            }
        }
        if (!allowRemoteLogos) return null
        val corporateDomain = InboxSenderAvatarPalette.corporateBrandDomain(rawFrom) ?: return null
        val candidates = InboxSenderAvatarPalette.brandIconCandidateUrls(rawFrom)
        if (candidates.isEmpty()) return null
        val brandImage = resolveCached(
            key = corporateDomain,
            cache = brandCache,
            inFlight = inFlightBrands,
            generation = brandGeneration,
        ) { startedGeneration ->
            fetchBrandCandidates(candidates, startedGeneration)
        } ?: return null
        return LoadedSenderAvatar(brandImage, SenderAvatarSourceKind.BRAND_LOGO)
    }

    private suspend fun fetchBrandCandidates(
        candidates: List<String>,
        startedGeneration: Int,
    ): BrandFetchOutcome<T> {
        if (!parallelCandidates || candidates.size <= 1) {
            var sawTransient = false
            for (url in candidates) {
                if (brandGeneration.get() != startedGeneration) {
                    return BrandFetchOutcome.TransientFailure
                }
                when (val outcome = fetchSingleBrandCandidate(url)) {
                    is BrandFetchOutcome.Hit -> return outcome
                    BrandFetchOutcome.PermanentMiss -> Unit
                    BrandFetchOutcome.TransientFailure -> sawTransient = true
                }
            }
            return if (sawTransient) BrandFetchOutcome.TransientFailure else BrandFetchOutcome.PermanentMiss
        }
        return coroutineScope {
            val deferreds = candidates.map { url ->
                async {
                    if (brandGeneration.get() != startedGeneration) {
                        BrandFetchOutcome.TransientFailure
                    } else {
                        fetchSingleBrandCandidate(url)
                    }
                }
            }
            var sawTransient = false
            try {
                for (index in deferreds.indices) {
                    if (brandGeneration.get() != startedGeneration) {
                        for (rest in index until deferreds.size) {
                            deferreds[rest].cancel()
                        }
                        return@coroutineScope BrandFetchOutcome.TransientFailure
                    }
                    when (val outcome = deferreds[index].await()) {
                        is BrandFetchOutcome.Hit -> {
                            for (rest in (index + 1) until deferreds.size) {
                                deferreds[rest].cancel()
                            }
                            return@coroutineScope outcome
                        }
                        BrandFetchOutcome.PermanentMiss -> Unit
                        BrandFetchOutcome.TransientFailure -> sawTransient = true
                    }
                }
                if (sawTransient) BrandFetchOutcome.TransientFailure else BrandFetchOutcome.PermanentMiss
            } catch (ce: CancellationException) {
                for (deferred in deferreds) {
                    deferred.cancel()
                }
                throw ce
            }
        }
    }

    private suspend fun fetchSingleBrandCandidate(url: String): BrandFetchOutcome<T> = try {
        val rawOutcome = brandOutcomeFetcher?.loadUrlOutcome(url)
            ?: brandFetcher.loadUrl(url)?.let { BrandFetchOutcome.Hit(it) }
            ?: BrandFetchOutcome.PermanentMiss
        when (rawOutcome) {
            is BrandFetchOutcome.Hit -> {
                if (brandImageValidator(rawOutcome.value)) {
                    rawOutcome
                } else {
                    BrandFetchOutcome.PermanentMiss
                }
            }
            BrandFetchOutcome.PermanentMiss -> BrandFetchOutcome.PermanentMiss
            BrandFetchOutcome.TransientFailure -> BrandFetchOutcome.TransientFailure
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        BrandFetchOutcome.PermanentMiss
    }

    fun clearRemoteCache() {
        synchronized(lock) {
            brandGeneration.incrementAndGet()
            brandCache.clear()
        }
    }

    fun clearAll() {
        synchronized(lock) {
            contactGeneration.incrementAndGet()
            brandGeneration.incrementAndGet()
            contactCache.clear()
            brandCache.clear()
        }
    }

    private suspend fun resolveCached(
        key: String,
        cache: MutableMap<String, CacheEntry<T>>,
        inFlight: MutableMap<String, CompletableDeferred<T?>>,
        generation: AtomicInteger,
        loader: suspend (startedGeneration: Int) -> BrandFetchOutcome<T>,
    ): T? {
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
            var outcome: BrandFetchOutcome<T> = BrandFetchOutcome.PermanentMiss
            try {
                outcome = loader(startedGeneration)
                completedNormally = true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                outcome = BrandFetchOutcome.PermanentMiss
                completedNormally = true
            } finally {
                if (completedNormally) {
                    val emitted = synchronized(lock) {
                        inFlight.remove(key, deferred)
                        val stillValid = generation.get() == startedGeneration
                        if (stillValid) {
                            when (val current = outcome) {
                                is BrandFetchOutcome.Hit -> cache[key] = CacheEntry.Hit(current.value)
                                BrandFetchOutcome.PermanentMiss -> cache[key] = CacheEntry.Miss
                                BrandFetchOutcome.TransientFailure -> Unit
                            }
                        }
                        if (stillValid) (outcome as? BrandFetchOutcome.Hit)?.value else null
                    }
                    deferred.complete(emitted)
                } else {
                    synchronized(lock) {
                        inFlight.remove(key, deferred)
                    }
                    deferred.cancel()
                }
            }
            return if (generation.get() == startedGeneration) (outcome as? BrandFetchOutcome.Hit)?.value else null
        }
    }

    companion object {
        private const val DEFAULT_CONTACT_CACHE_ENTRIES = 192
        private const val DEFAULT_BRAND_CACHE_ENTRIES = 128
    }
}

internal class InboxSenderAvatarLoader(
    context: Context,
    private val remoteImageLoader: InboxRemoteImageLoader,
) {
    private val appContext = context.applicationContext

    private val resolver = InboxSenderAvatarResolver<Bitmap>(
        contactFetcher = ContactPhotoFetcher { email -> loadLocalContactPhoto(email) },
        brandFetcher = BrandIconFetcher { url -> remoteImageLoader.loadAvatarBitmap(url) },
        brandOutcomeFetcher = BrandIconOutcomeFetcher { url ->
            when (val outcome = remoteImageLoader.loadAvatarBitmapOutcome(url)) {
                is InboxAvatarLoadOutcome.Hit -> BrandFetchOutcome.Hit(outcome.bitmap)
                InboxAvatarLoadOutcome.PermanentMiss -> BrandFetchOutcome.PermanentMiss
                InboxAvatarLoadOutcome.TransientFailure -> BrandFetchOutcome.TransientFailure
            }
        },
        parallelCandidates = true,
    )

    fun peek(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<Bitmap>? =
        resolver.peek(rawFrom, allowRemoteLogos)

    suspend fun load(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<Bitmap>? =
        resolver.resolve(rawFrom, allowRemoteLogos)

    fun clearRemoteCache() {
        resolver.clearRemoteCache()
    }

    fun clearAll() {
        resolver.clearAll()
    }

    private suspend fun loadLocalContactPhoto(normalizedEmail: String): Bitmap? {
        if (!hasReadContactsPermission()) return null
        return withContext(Dispatchers.IO) {
            if (!hasReadContactsPermission()) return@withContext null
            try {
                val filterUri = Uri.withAppendedPath(
                    ContactsContract.CommonDataKinds.Email.CONTENT_FILTER_URI,
                    Uri.encode(normalizedEmail),
                )
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Email.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                )
                appContext.contentResolver.query(filterUri, projection, null, null, null)?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val thumbUriText = cursor.getString(0)?.takeIf { it.isNotBlank() }
                    if (thumbUriText != null) {
                        val thumbBytes = appContext.contentResolver.openInputStream(Uri.parse(thumbUriText))
                            ?.use { stream -> readBoundedContactStream(stream) }
                        if (thumbBytes != null) {
                            remoteImageLoader.decodeAvatarBitmap(thumbBytes)?.let { return@use it }
                        }
                    }
                    val contactId = cursor.getLong(1)
                    if (contactId > 0L) {
                        val contactUri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
                        val photoBytes = ContactsContract.Contacts.openContactPhotoInputStream(
                            appContext.contentResolver,
                            contactUri,
                            false,
                        )?.use { stream -> readBoundedContactStream(stream) }
                        if (photoBytes != null) {
                            return@use remoteImageLoader.decodeAvatarBitmap(photoBytes)
                        }
                    }
                    null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: SecurityException) {
                null
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun hasReadContactsPermission(): Boolean =
        runCatching {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    private fun readBoundedContactStream(stream: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4_096)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > MAX_CONTACT_PHOTO_BYTES) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val MAX_CONTACT_PHOTO_BYTES = 1024 * 1024
    }
}
