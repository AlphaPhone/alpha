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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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

internal class InboxSenderAvatarResolver<T : Any>(
    private val contactFetcher: ContactPhotoFetcher<T>,
    private val brandFetcher: BrandIconFetcher<T>,
    private val maxContactEntries: Int = DEFAULT_CONTACT_CACHE_ENTRIES,
    private val maxBrandEntries: Int = DEFAULT_BRAND_CACHE_ENTRIES,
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
            val contactImage = resolveContactPhoto(email)
            if (contactImage != null) {
                return LoadedSenderAvatar(contactImage, SenderAvatarSourceKind.CONTACT_PHOTO)
            }
        }
        if (!allowRemoteLogos) return null
        val corporateDomain = InboxSenderAvatarPalette.corporateBrandDomain(rawFrom) ?: return null
        val candidates = InboxSenderAvatarPalette.brandIconCandidateUrls(rawFrom)
        if (candidates.isEmpty()) return null
        val brandImage = resolveBrandLogo(corporateDomain, candidates) ?: return null
        return LoadedSenderAvatar(brandImage, SenderAvatarSourceKind.BRAND_LOGO)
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

    private suspend fun resolveContactPhoto(email: String): T? {
        val startedGeneration: Int
        val deferred: CompletableDeferred<T?>
        var owner = false
        synchronized(lock) {
            when (val cached = contactCache[email]) {
                is CacheEntry.Hit -> return cached.value
                is CacheEntry.Miss -> return null
                null -> Unit
            }
            val existing = inFlightContacts[email]
            if (existing != null) {
                deferred = existing
                startedGeneration = contactGeneration.get()
            } else {
                deferred = CompletableDeferred()
                inFlightContacts[email] = deferred
                startedGeneration = contactGeneration.get()
                owner = true
            }
        }
        if (!owner) {
            return deferred.await()
        }
        val result = runCatching { contactFetcher.loadByEmail(email) }.getOrNull()
        synchronized(lock) {
            inFlightContacts.remove(email)
            if (contactGeneration.get() == startedGeneration) {
                contactCache[email] = if (result != null) CacheEntry.Hit(result) else CacheEntry.Miss
            }
        }
        deferred.complete(result)
        return result
    }

    private suspend fun resolveBrandLogo(domain: String, candidateUrls: List<String>): T? {
        val startedGeneration: Int
        val deferred: CompletableDeferred<T?>
        var owner = false
        synchronized(lock) {
            when (val cached = brandCache[domain]) {
                is CacheEntry.Hit -> return cached.value
                is CacheEntry.Miss -> return null
                null -> Unit
            }
            val existing = inFlightBrands[domain]
            if (existing != null) {
                deferred = existing
                startedGeneration = brandGeneration.get()
            } else {
                deferred = CompletableDeferred()
                inFlightBrands[domain] = deferred
                startedGeneration = brandGeneration.get()
                owner = true
            }
        }
        if (!owner) {
            return deferred.await()
        }
        var found: T? = null
        for (url in candidateUrls) {
            if (brandGeneration.get() != startedGeneration) break
            val loaded = runCatching { brandFetcher.loadUrl(url) }.getOrNull()
            if (loaded != null) {
                found = loaded
                break
            }
        }
        val validForCurrentGeneration = synchronized(lock) {
            inFlightBrands.remove(domain)
            val stillValid = brandGeneration.get() == startedGeneration
            if (stillValid) {
                brandCache[domain] = if (found != null) CacheEntry.Hit(found) else CacheEntry.Miss
            }
            stillValid
        }
        val emitted = if (validForCurrentGeneration) found else null
        deferred.complete(emitted)
        return emitted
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
            runCatching {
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
            }.getOrNull()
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
