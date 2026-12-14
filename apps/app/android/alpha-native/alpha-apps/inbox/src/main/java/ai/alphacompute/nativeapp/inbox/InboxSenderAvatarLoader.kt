package ai.alphacompute.nativeapp.inbox

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.ContactsContract
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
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

internal sealed interface BrandFetchOutcome<out T : Any> {
    data class Hit<T : Any>(val value: T) : BrandFetchOutcome<T>
    data object PermanentMiss : BrandFetchOutcome<Nothing>
    data object TransientFailure : BrandFetchOutcome<Nothing>
}

internal fun interface BrandIconOutcomeFetcher<T : Any> {
    suspend fun loadUrlOutcome(httpsUrl: String): BrandFetchOutcome<T>
}

internal data class SenderPhotoRow(val id: Long, val address: String?, val thumbnail: String?)

internal fun senderPhotoMatch(email: String, rows: List<SenderPhotoRow>): SenderPhotoRow? {
    val matches = rows.filter { it.address?.trim()?.lowercase(Locale.ROOT) == email }
    val first = matches.firstOrNull() ?: return null
    if (first.id <= 0 || matches.any { it.id != first.id }) return null
    return matches.firstOrNull { !it.thumbnail.isNullOrBlank() } ?: first
}

private fun senderPhotoAddress(raw: String): String? {
    if (raw.count { it == '@' } != 1 || raw.any { it.isISOControl() }) return null
    val address = MailTextUtils.extractEmailAddress(raw)?.lowercase(Locale.ROOT) ?: return null
    return address.takeIf { MailTextUtils.extractEmailAddress(it) == it }
}

internal class InboxSenderAvatarResolver<T : Any>(
    private val contactFetcher: ContactPhotoFetcher<T>,
    private val brandFetcher: BrandIconOutcomeFetcher<T>,
    private val brandImageValidator: (T) -> Boolean = { true },
    private val maxContactEntries: Int = DEFAULT_CONTACT_CACHE_ENTRIES,
    private val maxBrandEntries: Int = DEFAULT_BRAND_CACHE_ENTRIES,
    private val canReadContacts: () -> Boolean = { true },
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

    private val inFlightContacts = HashMap<String, Deferred<BrandFetchOutcome<T>>>()
    private val inFlightBrands = HashMap<String, Deferred<BrandFetchOutcome<T>>>()

    fun peek(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<T>? {
        val email = senderPhotoAddress(rawFrom) ?: return null
        val corporateDomain = if (allowRemoteLogos) InboxSenderAvatarPalette.corporateBrandDomain(rawFrom) else null
        val local = canReadContacts()
        synchronized(lock) {
            if (local) {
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
        val (contacts, brands) = synchronized(lock) { contactGeneration.get() to brandGeneration.get() }
        val email = senderPhotoAddress(rawFrom) ?: return null
        if (canReadContacts()) {
            val contactImage = resolveCached(
                key = email,
                cache = contactCache,
                inFlight = inFlightContacts,
                generation = contactGeneration,
                started = contacts,
            ) {
                val loaded = contactFetcher.loadByEmail(email)
                if (loaded != null) BrandFetchOutcome.Hit(loaded) else BrandFetchOutcome.PermanentMiss
            }
            if (contactGeneration.get() != contacts || !canReadContacts()) return null
            if (contactImage != null) {
                return LoadedSenderAvatar(contactImage, SenderAvatarSourceKind.CONTACT_PHOTO)
            }
        }
        if (!allowRemoteLogos || brands != brandGeneration.get()) return null
        val corporateDomain = InboxSenderAvatarPalette.corporateBrandDomain(rawFrom) ?: return null
        val candidates = InboxSenderAvatarPalette.brandIconCandidateUrls(rawFrom)
        if (candidates.isEmpty()) return null
        val brandImage = resolveCached(
            key = corporateDomain,
            cache = brandCache,
            inFlight = inFlightBrands,
            generation = brandGeneration,
            started = brands,
        ) { fetchBrandCandidates(candidates, brands) } ?: return null
        if (brandGeneration.get() != brands) return null
        return LoadedSenderAvatar(brandImage, SenderAvatarSourceKind.BRAND_LOGO)
    }

    private suspend fun fetchBrandCandidates(
        candidates: List<String>,
        startedGeneration: Int,
    ): BrandFetchOutcome<T> {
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
        when (val rawOutcome = brandFetcher.loadUrlOutcome(url)) {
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
    } catch (failure: Exception) {
        if (failure.isTemporaryImageFailure()) BrandFetchOutcome.TransientFailure else BrandFetchOutcome.PermanentMiss
    }

    fun refreshContacts() {
        val previous = synchronized(lock) {
            contactGeneration.incrementAndGet()
            contactCache.clear()
            inFlightContacts.values.toList().also { inFlightContacts.clear() }
        }
        previous.forEach { it.cancel() }
    }

    fun clearRemoteCache() = clear(includeContacts = false)

    fun clearAll() = clear(includeContacts = true)

    private fun clear(includeContacts: Boolean) {
        val pending = synchronized(lock) {
            brandGeneration.incrementAndGet()
            brandCache.clear()
            val requests = inFlightBrands.values.toMutableList()
            inFlightBrands.clear()
            if (includeContacts) {
                contactGeneration.incrementAndGet()
                contactCache.clear()
                requests.addAll(inFlightContacts.values)
                inFlightContacts.clear()
            }
            requests
        }
        pending.forEach { it.cancel() }
    }

    private suspend fun resolveCached(
        key: String,
        cache: MutableMap<String, CacheEntry<T>>,
        inFlight: MutableMap<String, Deferred<BrandFetchOutcome<T>>>,
        generation: AtomicInteger,
        started: Int,
        loader: suspend () -> BrandFetchOutcome<T>,
    ): T? = coroutineScope {
        while (generation.get() == started) {
            currentCoroutineContext().ensureActive()
            var owner = false
            val pending = synchronized(lock) {
                if (generation.get() != started) return@coroutineScope null
                when (val cached = cache[key]) {
                    is CacheEntry.Hit -> return@coroutineScope cached.value
                    is CacheEntry.Miss -> return@coroutineScope null
                    null -> Unit
                }
                inFlight.getOrPut(key) {
                    owner = true
                    async(start = CoroutineStart.LAZY) {
                        try {
                            loader()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            BrandFetchOutcome.TransientFailure
                        }
                    }
                }
            }
            val outcome = try {
                pending.await()
            } catch (cancelled: CancellationException) {
                if (owner || pending.isCancelled) synchronized(lock) { inFlight.remove(key, pending) }
                currentCoroutineContext().ensureActive()
                if (owner && generation.get() == started) throw cancelled
                continue
            }

            synchronized(lock) {
                if (generation.get() != started) return@coroutineScope null
                if (inFlight.remove(key, pending)) {
                    when (outcome) {
                        is BrandFetchOutcome.Hit -> cache[key] = CacheEntry.Hit(outcome.value)
                        BrandFetchOutcome.PermanentMiss -> cache[key] = CacheEntry.Miss
                        BrandFetchOutcome.TransientFailure -> Unit
                    }
                }
                return@coroutineScope (outcome as? BrandFetchOutcome.Hit)?.value
            }
        }
        null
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
        canReadContacts = ::hasReadContactsPermission,
        brandFetcher = BrandIconOutcomeFetcher { url ->
            when (val outcome = remoteImageLoader.loadAvatarBitmapOutcome(url)) {
                is InboxAvatarLoadOutcome.Hit -> BrandFetchOutcome.Hit(outcome.bitmap)
                InboxAvatarLoadOutcome.PermanentMiss -> BrandFetchOutcome.PermanentMiss
                InboxAvatarLoadOutcome.TransientFailure -> BrandFetchOutcome.TransientFailure
            }
        },
    )

    private val revision = mutableIntStateOf(0)
    val contactRevision: Int get() = revision.intValue

    fun refreshContacts() {
        resolver.refreshContacts()
        revision.intValue++
    }

    fun peek(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<Bitmap>? =
        resolver.peek(rawFrom, allowRemoteLogos)

    suspend fun load(rawFrom: String, allowRemoteLogos: Boolean): LoadedSenderAvatar<Bitmap>? =
        resolver.resolve(rawFrom, allowRemoteLogos)

    fun clearRemoteCache() {
        resolver.clearRemoteCache()
    }

    fun clearAll() {
        resolver.clearAll()
        revision.intValue++
    }

    private suspend fun loadLocalContactPhoto(normalizedEmail: String): Bitmap? {
        if (!hasReadContactsPermission()) return null
        return withContext(Dispatchers.IO) {
            if (!hasReadContactsPermission()) return@withContext null
            try {
                val lookup = Uri.withAppendedPath(
                    ContactsContract.CommonDataKinds.Email.CONTENT_LOOKUP_URI,
                    Uri.encode(normalizedEmail),
                )
                val projection = arrayOf(
                    ContactsContract.CommonDataKinds.Email.PHOTO_THUMBNAIL_URI,
                    ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                    ContactsContract.CommonDataKinds.Email.ADDRESS,
                )
                appContext.contentResolver.query(lookup, projection, null, null, null)?.use { cursor ->
                    if (cursor.count !in 1..32) return@use null
                    val rows = mutableListOf<SenderPhotoRow>()
                    while (cursor.moveToNext()) {
                        rows += SenderPhotoRow(cursor.getLong(1), cursor.getString(2), cursor.getString(0))
                    }
                    val match = senderPhotoMatch(normalizedEmail, rows) ?: return@use null
                    if (!hasReadContactsPermission()) return@use null
                    val thumbUriText = match.thumbnail?.takeIf { it.isNotBlank() }
                    if (thumbUriText != null) {
                        val thumbBytes = appContext.contentResolver.openInputStream(thumbUriText.toUri())
                            ?.use { stream -> readBoundedContactStream(stream) }
                        if (thumbBytes != null) {
                            remoteImageLoader.decodeAvatarBitmap(thumbBytes)?.let { return@use it }
                        }
                    }
                    val contactId = match.id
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
