package ai.alphacompute.nativeapp.inbox

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxSenderAvatarLoaderTest {

    @Test
    fun corporateBrandDomainAndCandidateUrlsSkipPersonalDomainsAndPrivateHosts() {
        for (personal in listOf(
            "Alice <alice@gmail.com>",
            "bob@icloud.com",
            "carol@outlook.com",
            "dan@proton.me",
            "eve@yahoo.com",
            "frank@hey.com",
            "grace@fastmail.com",
        )) {
            assertNull(InboxSenderAvatarPalette.corporateBrandDomain(personal))
            assertTrue(InboxSenderAvatarPalette.brandIconCandidateUrls(personal).isEmpty())
        }

        for (blocked in listOf(
            "admin@localhost",
            "ops@127.0.0.1",
            "ops@10.0.0.5",
            "ops@192.168.1.2",
            "ops@printer.local",
            "ops@metadata.google.internal",
            "ops@co.uk",
            "ops@com.au",
        )) {
            assertNull(InboxSenderAvatarPalette.corporateBrandDomain(blocked))
            assertTrue(InboxSenderAvatarPalette.brandIconCandidateUrls(blocked).isEmpty())
        }

        assertEquals("stripe.com", InboxSenderAvatarPalette.corporateBrandDomain("Stripe <billing@mail.stripe.com>"))
        assertEquals("github.com", InboxSenderAvatarPalette.corporateBrandDomain("notifications@github.com"))
        assertEquals("bbc.co.uk", InboxSenderAvatarPalette.corporateBrandDomain("News <alerts@mail.bbc.co.uk>"))

        val urls = InboxSenderAvatarPalette.brandIconCandidateUrls("Stripe <billing@mail.stripe.com>")
        assertEquals(
            listOf(
                "https://stripe.com/apple-touch-icon.png",
                "https://stripe.com/favicon.png",
                "https://stripe.com/favicon.ico",
            ),
            urls,
        )
        assertTrue(urls.all { MailRemoteImageParser.isSafeHttpsImageUrl(it) })
    }

    @Test
    fun resolverPrioritizesLocalContactPhotoOverRemoteBrandLogo() = runTest {
        val contactCalls = mutableListOf<String>()
        val brandCalls = mutableListOf<String>()
        val resolver = InboxSenderAvatarResolver(
            contactFetcher = { email ->
                contactCalls += email
                if (email == "pat@stripe.com") "contact-photo-pat" else null
            },
            brandFetcher = { url ->
                brandCalls += url
                "remote-logo-$url"
            },
        )

        val resolved = requireNotNull(
            resolver.resolve("Pat <Pat@Stripe.com>", allowRemoteLogos = true),
        )
        assertEquals(SenderAvatarSourceKind.CONTACT_PHOTO, resolved.kind)
        assertEquals("contact-photo-pat", resolved.image)
        assertEquals(listOf("pat@stripe.com"), contactCalls)
        assertTrue(brandCalls.isEmpty())

        val peeked = requireNotNull(resolver.peek("Pat <pat@stripe.com>", allowRemoteLogos = false))
        assertEquals(SenderAvatarSourceKind.CONTACT_PHOTO, peeked.kind)
        assertEquals("contact-photo-pat", peeked.image)
    }

    @Test
    fun resolverRespectsImagesDisabledPrivacyGateWhileAllowingLocalContacts() = runTest {
        val brandCalls = mutableListOf<String>()
        val resolver = InboxSenderAvatarResolver(
            contactFetcher = { email ->
                if (email == "alice@gmail.com") "alice-contact-photo" else null
            },
            brandFetcher = { url ->
                brandCalls += url
                "brand-logo"
            },
        )

        val alice = requireNotNull(resolver.resolve("Alice <alice@gmail.com>", allowRemoteLogos = false))
        assertEquals(SenderAvatarSourceKind.CONTACT_PHOTO, alice.kind)
        assertTrue(brandCalls.isEmpty())

        assertNull(resolver.resolve("Stripe <alerts@stripe.com>", allowRemoteLogos = false))
        assertTrue(brandCalls.isEmpty())

        val stripeWhenEnabled = requireNotNull(
            resolver.resolve("Stripe <alerts@stripe.com>", allowRemoteLogos = true),
        )
        assertEquals(SenderAvatarSourceKind.BRAND_LOGO, stripeWhenEnabled.kind)
        assertEquals(listOf("https://stripe.com/apple-touch-icon.png"), brandCalls)

        assertNotNull(resolver.peek("Stripe <alerts@stripe.com>", allowRemoteLogos = true))
        assertNull(resolver.peek("Stripe <alerts@stripe.com>", allowRemoteLogos = false))
    }

    @Test
    fun resolverCachesHitsAndNegativeMissesDeduplicatesConcurrentRequestsAndClearsRemoteCache() = runTest {
        val brandCalls = mutableListOf<String>()
        val slackGate = CompletableDeferred<Unit>()
        val slackFetchCount = AtomicInteger()
        val resolver = InboxSenderAvatarResolver(
            contactFetcher = { email ->
                if (email == "friend@gmail.com") "friend-photo" else null
            },
            brandFetcher = { url ->
                brandCalls += url
                when (url) {
                    "https://linear.app/favicon.png" -> "linear-favicon"
                    "https://slack.com/apple-touch-icon.png" -> {
                        slackFetchCount.incrementAndGet()
                        slackGate.await()
                        "slack-icon"
                    }
                    else -> null
                }
            },
        )

        val linear = requireNotNull(resolver.resolve("Linear <updates@linear.app>", allowRemoteLogos = true))
        assertEquals(SenderAvatarSourceKind.BRAND_LOGO, linear.kind)
        assertEquals("linear-favicon", linear.image)
        assertEquals(
            listOf(
                "https://linear.app/apple-touch-icon.png",
                "https://linear.app/favicon.png",
            ),
            brandCalls,
        )

        val linearCached = requireNotNull(resolver.resolve("Linear <billing@mail.linear.app>", allowRemoteLogos = true))
        assertEquals("linear-favicon", linearCached.image)
        assertEquals(2, brandCalls.size)

        assertNull(resolver.resolve("NoIcon <hi@no-icon-corp.example>", allowRemoteLogos = true))
        assertEquals(5, brandCalls.size)
        assertNull(resolver.resolve("NoIcon <support@no-icon-corp.example>", allowRemoteLogos = true))
        assertEquals(5, brandCalls.size)

        val concurrentFirst = async { resolver.resolve("Slack <a@slack.com>", allowRemoteLogos = true) }
        val concurrentSecond = async { resolver.resolve("Slack <b@mail.slack.com>", allowRemoteLogos = true) }
        slackGate.complete(Unit)
        val results = awaitAll(concurrentFirst, concurrentSecond)
        assertEquals(1, slackFetchCount.get())
        assertEquals("slack-icon", results[0]?.image)
        assertEquals("slack-icon", results[1]?.image)

        val friend = requireNotNull(resolver.resolve("Friend <friend@gmail.com>", allowRemoteLogos = false))
        assertEquals(SenderAvatarSourceKind.CONTACT_PHOTO, friend.kind)

        resolver.clearRemoteCache()
        assertNull(resolver.peek("Linear <updates@linear.app>", allowRemoteLogos = true))
        assertNotNull(resolver.peek("Friend <friend@gmail.com>", allowRemoteLogos = false))

        resolver.clearAll()
        assertNull(resolver.peek("Friend <friend@gmail.com>", allowRemoteLogos = false))
    }

    @Test
    fun brandIconCandidatesPreserveFetcherSsrfRedirectAndSvgProtections() {
        val opened = mutableListOf<String>()
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val fetcher = InboxRemoteImageFetcher { url ->
            opened += url.toString()
            when (url.host) {
                "private-peer.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(url, connectToLoopback = true)
                "private-redirect.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(
                    url,
                    code = 302,
                    location = "https://127.0.0.1/apple-touch-icon.png",
                )
                "svg-logo.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(
                    url,
                    contentType = "image/svg+xml",
                    body = "<svg/>".toByteArray(),
                )
                else -> InboxHtmlAndAvatarTest.FakeImageConnection(url, contentType = "image/png", body = png)
            }
        }

        val loopbackUrl = InboxSenderAvatarPalette.brandIconCandidateUrls("hi@private-peer.example").first()
        val redirectUrl = InboxSenderAvatarPalette.brandIconCandidateUrls("hi@private-redirect.example").first()
        val svgUrl = InboxSenderAvatarPalette.brandIconCandidateUrls("hi@svg-logo.example").first()
        val safeUrl = InboxSenderAvatarPalette.brandIconCandidateUrls("hi@stripe.com").first()

        assertNull(fetcher.fetch(loopbackUrl))
        assertNull(fetcher.fetch(redirectUrl))
        assertNull(fetcher.fetch(svgUrl))
        assertFalse(opened.any { it.contains("127.0.0.1") })

        val fetched = requireNotNull(fetcher.fetch(safeUrl))
        assertTrue(fetched.contentEquals(png))
    }

    @Test
    fun cancellationMidFetchDoesNotPoisonCacheOrHangRetryOrSiblingWaiter() = runTest {
        val firstBrandStarted = CompletableDeferred<Unit>()
        val firstBrandGate = CompletableDeferred<Unit>()
        val brandAttempts = AtomicInteger()
        val firstContactStarted = CompletableDeferred<Unit>()
        val firstContactGate = CompletableDeferred<Unit>()
        val contactAttempts = AtomicInteger()

        val resolver = InboxSenderAvatarResolver(
            contactFetcher = { email ->
                if (email == "pat@gmail.com") {
                    val attempt = contactAttempts.incrementAndGet()
                    if (attempt == 1) {
                        firstContactStarted.complete(Unit)
                        firstContactGate.await()
                    }
                    "pat-photo"
                } else {
                    null
                }
            },
            brandFetcher = { url ->
                if (url == "https://figma.com/apple-touch-icon.png") {
                    val attempt = brandAttempts.incrementAndGet()
                    if (attempt == 1) {
                        firstBrandStarted.complete(Unit)
                        firstBrandGate.await()
                    }
                    "figma-logo"
                } else {
                    null
                }
            },
        )

        val cancelledContactJob = launch {
            resolver.resolve("Pat <pat@gmail.com>", allowRemoteLogos = false)
        }
        firstContactStarted.await()
        cancelledContactJob.cancel()
        cancelledContactJob.join()

        val retriedContact = requireNotNull(
            resolver.resolve("Pat <pat@gmail.com>", allowRemoteLogos = false),
        )
        assertEquals(SenderAvatarSourceKind.CONTACT_PHOTO, retriedContact.kind)
        assertEquals("pat-photo", retriedContact.image)
        assertEquals(2, contactAttempts.get())

        val cancelledBrandOwner = launch {
            resolver.resolve("Figma <team@figma.com>", allowRemoteLogos = true)
        }
        firstBrandStarted.await()
        val siblingWaiter = async {
            resolver.resolve("Figma <alerts@mail.figma.com>", allowRemoteLogos = true)
        }
        testScheduler.runCurrent()
        cancelledBrandOwner.cancel()
        cancelledBrandOwner.join()

        val siblingResult = requireNotNull(siblingWaiter.await())
        assertEquals(SenderAvatarSourceKind.BRAND_LOGO, siblingResult.kind)
        assertEquals("figma-logo", siblingResult.image)
        assertEquals(2, brandAttempts.get())

        val cachedBrand = requireNotNull(
            resolver.peek("Figma <team@figma.com>", allowRemoteLogos = true),
        )
        assertEquals("figma-logo", cachedBrand.image)
    }
}
