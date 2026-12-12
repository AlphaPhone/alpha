package ai.alphacompute.nativeapp.common.ui

import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AlphaContactPhotoLoaderTest {

    @Test
    fun lookupKeysNormalizePhonesPrioritizeResolutionAndBuildStableFallbackTones() {
        assertEquals("4155550142", ContactPhotoLookupKeys.canonicalPhoneKey("+1 (415) 555-0142"))
        assertEquals("4155550142", ContactPhotoLookupKeys.canonicalPhoneKey("415-555-0142"))
        assertEquals("88421", ContactPhotoLookupKeys.canonicalPhoneKey("88421"))
        assertNotEquals(
            ContactPhotoLookupKeys.canonicalPhoneKey("+44 4155550142"),
            ContactPhotoLookupKeys.canonicalPhoneKey("+1 4155550142"),
        )
        assertNotEquals(
            ContactPhotoLookupKeys.canonicalPhoneKey("114155555"),
            ContactPhotoLookupKeys.canonicalPhoneKey("224155555"),
        )
        assertNotEquals(ContactPhotoLookupKeys.canonicalPhoneKey("+441234567890"),
            ContactPhotoLookupKeys.canonicalPhoneKey("441234567890"))
        assertNull(ContactPhotoLookupKeys.canonicalPhoneKey("user:4155550142"))
        assertNull(ContactPhotoLookupKeys.canonicalPhoneKey("12"))
        assertNull(ContactPhotoLookupKeys.canonicalPhoneKey("   "))

        val phoneQueryA = ContactPhotoQuery(phoneNumber = "+14155550142")
        val phoneQueryB = ContactPhotoQuery(phoneNumber = "(415) 555-0142")
        val phoneQueryHi = ContactPhotoQuery(phoneNumber = "(415) 555-0142", preferHighRes = true)
        assertEquals("phone:4155550142:lo", ContactPhotoLookupKeys.canonicalCacheKey(phoneQueryA))
        assertEquals(
            ContactPhotoLookupKeys.canonicalCacheKey(phoneQueryA),
            ContactPhotoLookupKeys.canonicalCacheKey(phoneQueryB),
        )
        assertEquals("phone:4155550142:hi", ContactPhotoLookupKeys.canonicalCacheKey(phoneQueryHi))

        val idQuery = ContactPhotoQuery(contactId = 42L, phoneNumber = "+14155550142")
        assertEquals("id:42:lo", ContactPhotoLookupKeys.canonicalCacheKey(idQuery))
        assertEquals("id:42:hi", ContactPhotoLookupKeys.canonicalCacheKey(idQuery.copy(preferHighRes = true)))
        assertEquals(
            "id:42:content://com.android.contacts/display_photo/7:hi",
            ContactPhotoLookupKeys.canonicalCacheKey(
                idQuery.copy(photoUri = "content://com.android.contacts/display_photo/7", preferHighRes = true),
            ),
        )
        assertNull(ContactPhotoLookupKeys.canonicalCacheKey(ContactPhotoQuery(contactId = 0L, phoneNumber = "")))

        val lowResUris = ContactPhotoLookupKeys.orderedDirectUris(
            ContactPhotoQuery(
                photoUri = "content://com.android.contacts/contacts/42/photo",
                photoThumbnailUri = "content://com.android.contacts/contacts/42/thumb",
                preferHighRes = false,
            ),
        )
        assertEquals(
            listOf(
                "content://com.android.contacts/contacts/42/thumb",
                "content://com.android.contacts/contacts/42/photo",
            ),
            lowResUris,
        )

        val highResUris = ContactPhotoLookupKeys.orderedDirectUris(
            ContactPhotoQuery(
                photoUri = "content://com.android.contacts/contacts/42/photo",
                photoThumbnailUri = "content://com.android.contacts/contacts/42/thumb",
                preferHighRes = true,
            ),
        )
        assertEquals(
            listOf(
                "content://com.android.contacts/contacts/42/photo",
                "content://com.android.contacts/contacts/42/thumb",
            ),
            highResUris,
        )
    }

    @Test
    fun bitmapDecoderCalculatesPowerOfTwoSampleSizeAndBoundsStreamBytes() {
        assertEquals(1, ContactPhotoBitmapDecoder.calculateInSampleSize(128, 128, 192))
        assertEquals(1, ContactPhotoBitmapDecoder.calculateInSampleSize(192, 192, 192))
        assertEquals(2, ContactPhotoBitmapDecoder.calculateInSampleSize(384, 384, 192))
        assertEquals(4, ContactPhotoBitmapDecoder.calculateInSampleSize(768, 512, 192))
        assertEquals(8, ContactPhotoBitmapDecoder.calculateInSampleSize(2400, 1800, 384))
        assertEquals(1, ContactPhotoBitmapDecoder.calculateInSampleSize(0, 100, 192))
        assertEquals(1, ContactPhotoBitmapDecoder.calculateInSampleSize(100, 100, 0))

        val valid = byteArrayOf(1, 2, 3, 4, 5)
        assertArrayEquals(
            valid,
            ContactPhotoBitmapDecoder.readBoundedStream(ByteArrayInputStream(valid), maxBytes = 16),
        )
        assertNull(
            ContactPhotoBitmapDecoder.readBoundedStream(ByteArrayInputStream(ByteArray(0)), maxBytes = 16),
        )
        assertNull(
            ContactPhotoBitmapDecoder.readBoundedStream(ByteArrayInputStream(ByteArray(32)), maxBytes = 16),
        )
    }

    @Test
    fun resolverCachesHitsAndMissesEvictsLruAndDeduplicatesConcurrentFetches() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fetchCountByPhone = HashMap<String, AtomicInteger>()
        val resolver = ContactPhotoResolver<String>(
            fetcher = { query ->
                val key = ContactPhotoLookupKeys.canonicalCacheKey(query).orEmpty()
                val counter = synchronized(fetchCountByPhone) {
                    fetchCountByPhone.getOrPut(key) { AtomicInteger() }
                }
                counter.incrementAndGet()
                when (key) {
                    "phone:4155550101:lo" -> {
                        gate.await()
                        "photo-maya"
                    }
                    "phone:4155550102:lo" -> "photo-sam"
                    "phone:4155550103:lo" -> "photo-elena"
                    else -> null
                }
            },
            maxEntries = 2,
        )

        val first = async { resolver.resolve(ContactPhotoQuery(phoneNumber = "+14155550101")) }
        val second = async { resolver.resolve(ContactPhotoQuery(phoneNumber = "(415) 555-0101")) }
        gate.complete(Unit)
        val joined = awaitAll(first, second)
        assertEquals(listOf("photo-maya", "photo-maya"), joined)
        assertEquals(1, fetchCountByPhone["phone:4155550101:lo"]?.get())
        assertEquals("photo-maya", resolver.peek(ContactPhotoQuery(phoneNumber = "415-555-0101")))

        assertNull(resolver.resolve(ContactPhotoQuery(phoneNumber = "4155550199")))
        assertNull(resolver.resolve(ContactPhotoQuery(phoneNumber = "+1 (415) 555-0199")))
        assertEquals(1, fetchCountByPhone["phone:4155550199:lo"]?.get())

        assertEquals("photo-maya", resolver.resolve(ContactPhotoQuery(phoneNumber = "4155550101")))
        assertEquals("photo-sam", resolver.resolve(ContactPhotoQuery(phoneNumber = "4155550102")))
        assertEquals("photo-maya", resolver.peek(ContactPhotoQuery(phoneNumber = "4155550101")))
        assertEquals("photo-sam", resolver.peek(ContactPhotoQuery(phoneNumber = "4155550102")))

        assertEquals("photo-elena", resolver.resolve(ContactPhotoQuery(phoneNumber = "4155550103")))
        assertNull(resolver.peek(ContactPhotoQuery(phoneNumber = "4155550101")))
        assertEquals("photo-sam", resolver.peek(ContactPhotoQuery(phoneNumber = "4155550102")))
        assertEquals("photo-elena", resolver.peek(ContactPhotoQuery(phoneNumber = "4155550103")))
    }

    @Test
    fun resolverEvictsByDecodedWeightAndSkipsOutsizedEntries() = runTest {
        val resolver = ContactPhotoResolver<String>(
            fetcher = { "x".repeat(it.contactId!!.toInt()) },
            maxWeight = 5,
            weightOf = { it.length },
        )
        val three = ContactPhotoQuery(contactId = 3L)
        val four = ContactPhotoQuery(contactId = 4L)
        val six = ContactPhotoQuery(contactId = 6L)
        resolver.resolve(three)
        resolver.resolve(four)
        assertNull(resolver.peek(three))
        assertEquals("xxxx", resolver.peek(four))
        assertEquals("xxxxxx", resolver.resolve(six))
        assertNull(resolver.peek(six))
        assertEquals("xxxx", resolver.peek(four))
    }

    @Test
    fun permissionLossRejectsCachedHitsAndDelayedResultsForEveryWaiter() = runTest {
        val permission = AtomicBoolean(true)
        val gate = CompletableDeferred<Unit>()
        val resolver = ContactPhotoResolver<String>(
            fetcher = {
                if (it.contactId == 2L) gate.await()
                "private"
            },
            hasReadContactsPermission = { permission.get() },
        )
        val cached = ContactPhotoQuery(contactId = 1L)
        val slow = ContactPhotoQuery(contactId = 2L)
        assertEquals("private", resolver.resolve(cached))
        val owner = async { resolver.resolve(slow) }
        val waiter = async { resolver.resolve(slow) }
        testScheduler.runCurrent()
        permission.set(false)
        gate.complete(Unit)
        assertNull(owner.await())
        assertNull(waiter.await())
        assertNull(resolver.peek(cached))
        resolver.clearMisses()
        permission.set(true)
        assertNull(resolver.peek(cached))
        assertNull(resolver.peek(slow))
    }

    @Test
    fun invalidationDoesNotAttachNewReadersToOldGenerationFetches() = runTest {
        val oldRequest = CompletableDeferred<Unit>()
        var requests = 0
        val resolver = ContactPhotoResolver<String>(
            fetcher = {
                if (++requests == 1) {
                    oldRequest.await()
                    "old"
                } else "fresh"
            },
        )
        val query = ContactPhotoQuery(contactId = 12L)
        val old = async { resolver.resolve(query) }
        testScheduler.runCurrent()
        resolver.clearAll()
        assertEquals("fresh", resolver.resolve(query))
        oldRequest.complete(Unit)
        assertNull(old.await())
        assertEquals("fresh", resolver.peek(query))
    }

    @Test
    fun cancellationMidFetchDoesNotPoisonCacheOrHangSiblingWaiter() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val resolver = ContactPhotoResolver<String>(
            fetcher = {
                if (attempts.incrementAndGet() == 1) {
                    started.complete(Unit)
                    gate.await()
                }
                "photo-recovered"
            },
        )

        val owner = launch {
            resolver.resolve(ContactPhotoQuery(contactId = 99L))
        }
        started.await()
        val waiter = async {
            resolver.resolve(ContactPhotoQuery(contactId = 99L))
        }
        testScheduler.runCurrent()
        owner.cancel()
        owner.join()

        val recovered = requireNotNull(waiter.await())
        assertEquals("photo-recovered", recovered)
        assertEquals(2, attempts.get())
        assertEquals("photo-recovered", resolver.peek(ContactPhotoQuery(contactId = 99L)))
    }

    @Test
    fun permissionDeniedAndSecurityExceptionNeverCacheNegativeMissAndClearMissesPreservesHits() = runTest {
        val permitted = AtomicBoolean(false)
        val throwSecurity = AtomicBoolean(false)
        val fetchCalls = AtomicInteger()
        val resolver = ContactPhotoResolver<String>(
            fetcher = { query ->
                fetchCalls.incrementAndGet()
                if (throwSecurity.get()) throw SecurityException("READ_CONTACTS revoked")
                when (query.contactId) {
                    1L -> "photo-one"
                    2L -> null
                    else -> null
                }
            },
            hasReadContactsPermission = { permitted.get() },
        )

        assertNull(resolver.resolve(ContactPhotoQuery(contactId = 1L)))
        assertEquals(0, fetchCalls.get())

        permitted.set(true)
        throwSecurity.set(true)
        assertNull(resolver.resolve(ContactPhotoQuery(contactId = 1L)))
        assertEquals(1, fetchCalls.get())

        throwSecurity.set(false)
        assertEquals("photo-one", resolver.resolve(ContactPhotoQuery(contactId = 1L)))
        assertEquals(2, fetchCalls.get())

        assertNull(resolver.resolve(ContactPhotoQuery(contactId = 2L)))
        assertEquals(3, fetchCalls.get())
        assertNull(resolver.resolve(ContactPhotoQuery(contactId = 2L)))
        assertEquals(3, fetchCalls.get())

        val epochBeforeClearMisses = resolver.cacheEpoch.value
        resolver.clearMisses()
        assertNotEquals(epochBeforeClearMisses, resolver.cacheEpoch.value)
        assertNotNull(resolver.peek(ContactPhotoQuery(contactId = 1L)))
        assertNull(resolver.resolve(ContactPhotoQuery(contactId = 2L)))
        assertEquals(4, fetchCalls.get())

        val epochWithNoMisses = resolver.cacheEpoch.value
        resolver.clearMisses()
        assertNotEquals(epochWithNoMisses, resolver.cacheEpoch.value)

        val epochBeforeClearAll = resolver.cacheEpoch.value
        resolver.clearAll()
        assertNotEquals(epochBeforeClearAll, resolver.cacheEpoch.value)
        assertNull(resolver.peek(ContactPhotoQuery(contactId = 1L)))
    }
}
