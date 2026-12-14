package ai.alphacompute.nativeapp.inbox

import java.io.EOFException
import java.net.ConnectException
import java.net.MalformedURLException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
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
    fun contactPicturesRequireOneExactEmailOwner() {
        val target = "river@example.invalid"
        val match = SenderPhotoRow(2L, "River@Example.Invalid", "picture")
        val partial = SenderPhotoRow(1L, "river@example.invalid.example", "different")
        assertNull(senderPhotoMatch(target, listOf(partial)))
        assertEquals(match, senderPhotoMatch(target, listOf(partial, match)))
        assertEquals(match, senderPhotoMatch(target, listOf(match.copy(thumbnail = null), match)))
        assertNull(senderPhotoMatch(target, listOf(match, match.copy(id = 3L))))
        assertNull(senderPhotoMatch(target, listOf(match.copy(id = 0L))))
    }

    @Test
    fun refreshingRechecksContactMissesAndRevokedAccessHidesCachedPictures() = runTest {
        var allowed = false
        var picture: String? = null
        val local = mutableListOf<String>()
        val resolver = InboxSenderAvatarResolver<String>(
            contactFetcher = { local += it; picture },
            brandFetcher = brandHits { error("No remote request expected") },
            canReadContacts = { allowed },
        )
        val sender = "River <river@example.invalid>"
        assertNull(resolver.resolve(sender, false))
        assertTrue(local.isEmpty())
        allowed = true
        assertNull(resolver.resolve(sender, false))
        picture = "first"
        resolver.refreshContacts()
        assertEquals("first", resolver.resolve(sender, false)?.image)
        allowed = false
        assertNull(resolver.peek(sender, false))
        assertNull(resolver.resolve(sender, false))
        allowed = true
        picture = "replacement"
        resolver.refreshContacts()
        assertEquals("replacement", resolver.resolve(sender, false)?.image)
        assertNull(resolver.resolve("$sender, Other <other@example.invalid>", true))
        assertEquals(List(3) { "river@example.invalid" }, local)
    }

    @Test
    fun revokingContactsDuringLookupCannotDisplayItsResult() = runTest {
        var allowed = true
        val resolver = InboxSenderAvatarResolver<String>(
            contactFetcher = { allowed = false; "retired" },
            brandFetcher = brandHits { error("No remote request expected") },
            canReadContacts = { allowed },
        )
        val sender = "sora@example.invalid"
        assertNull(resolver.resolve(sender, false))
        assertNull(resolver.peek(sender, false))
        resolver.refreshContacts()
        allowed = true
        assertNull(resolver.peek(sender, false))
    }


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
            brandFetcher = brandHits { url ->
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
            brandFetcher = brandHits { url ->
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
        assertEquals(InboxSenderAvatarPalette.brandIconCandidateUrls("alerts@stripe.com"), brandCalls)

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
            brandFetcher = brandHits { url ->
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
                "https://linear.app/favicon.ico",
            ),
            brandCalls,
        )

        val linearCached = requireNotNull(resolver.resolve("Linear <billing@mail.linear.app>", allowRemoteLogos = true))
        assertEquals("linear-favicon", linearCached.image)
        assertEquals(3, brandCalls.size)

        assertNull(resolver.resolve("NoIcon <hi@no-icon-corp.example>", allowRemoteLogos = true))
        assertEquals(6, brandCalls.size)
        assertNull(resolver.resolve("NoIcon <support@no-icon-corp.example>", allowRemoteLogos = true))
        assertEquals(6, brandCalls.size)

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

        assertEquals(InboxRemoteImageFetchResult.PermanentMiss, fetcher.fetchResult(loopbackUrl))
        assertEquals(InboxRemoteImageFetchResult.PermanentMiss, fetcher.fetchResult(redirectUrl))
        assertEquals(InboxRemoteImageFetchResult.PermanentMiss, fetcher.fetchResult(svgUrl))
        assertFalse(opened.any { it.contains("127.0.0.1") })

        val fetched = fetcher.fetchResult(safeUrl)
        assertTrue(fetched is InboxRemoteImageFetchResult.Success)
        assertTrue((fetched as InboxRemoteImageFetchResult.Success).bytes.contentEquals(png))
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
            brandFetcher = brandHits { url ->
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

    @Test
    fun brandLogoValidatorRejectsBlankTransparentWhiteUniformAndMalformedBitmaps() {
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(1) { 0xFF112233.toInt() }, 1, 1))
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(15 * 15) { 0xFF112233.toInt() }, 15, 15))
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(16 * 16) { 0x00000000 }, 16, 16))
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(32 * 32) { 0xFFFFFFFF.toInt() }, 32, 32))
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(32 * 32) { 0xFFF5F5F7.toInt() }, 32, 32))

        val whiteOnTransparent = IntArray(32 * 32) { 0x00000000 }
        for (y in 8 until 24) {
            for (x in 8 until 24) {
                whiteOnTransparent[y * 32 + x] = 0xFFFFFFFF.toInt()
            }
        }
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(whiteOnTransparent, 32, 32))

        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(32 * 32) { 0xFF4F46E5.toInt() }, 32, 32))

        val noisyFlatGray = IntArray(32 * 32) { index ->
            val v = 0x80 + (index % 5) - 2
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(noisyFlatGray, 32, 32))

        val singleSpeckOnWhite = IntArray(32 * 32) { 0xFFFFFFFF.toInt() }
        singleSpeckOnWhite[16 * 32 + 16] = 0xFF000000.toInt()
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(singleSpeckOnWhite, 32, 32))

        val banner = IntArray(96 * 16) { index ->
            if (index % 2 == 0) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()
        }
        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(banner, 96, 16))

        assertFalse(InboxBrandLogoValidator.hasVisibleLogoContent(IntArray(100), 32, 32))
    }

    @Test
    fun brandLogoValidatorAcceptsVisibleColoredDarkAndBadgedLogos() {
        val slackLikeMark = IntArray(32 * 32) { 0x00000000 }
        for (y in 8 until 24) {
            for (x in 8 until 15) {
                slackLikeMark[y * 32 + x] = 0xFF36C5F0.toInt()
            }
            for (x in 17 until 24) {
                slackLikeMark[y * 32 + x] = 0xFF2EB67D.toInt()
            }
        }
        assertTrue(InboxBrandLogoValidator.hasVisibleLogoContent(slackLikeMark, 32, 32))

        val darkMarkOnWhite = IntArray(32 * 32) { 0xFFFFFFFF.toInt() }
        for (y in 10 until 22) {
            for (x in 10 until 22) {
                darkMarkOnWhite[y * 32 + x] = 0xFF111111.toInt()
            }
        }
        assertTrue(InboxBrandLogoValidator.hasVisibleLogoContent(darkMarkOnWhite, 32, 32))

        val whiteGlyphOnIndigoBadge = IntArray(32 * 32) { 0xFF635BFF.toInt() }
        for (y in 12 until 20) {
            for (x in 12 until 20) {
                whiteGlyphOnIndigoBadge[y * 32 + x] = 0xFFFFFFFF.toInt()
            }
        }
        assertTrue(InboxBrandLogoValidator.hasVisibleLogoContent(whiteGlyphOnIndigoBadge, 32, 32))

        val coloredDiscOnTransparent = IntArray(32 * 32) { index ->
            val x = index % 32 - 15.5
            val y = index / 32 - 15.5
            if (x * x + y * y <= 12.0 * 12.0) 0xFFE01E5A.toInt() else 0x00000000
        }
        assertTrue(InboxBrandLogoValidator.hasVisibleLogoContent(coloredDiscOnTransparent, 32, 32))

        val hiResLineArt = IntArray(64 * 64) { 0x00000000 }
        for (i in 12 until 52) {
            for (d in -1..1) {
                hiResLineArt[i * 64 + (i + d)] = 0xFF111827.toInt()
                hiResLineArt[i * 64 + (63 - i + d)] = 0xFF111827.toInt()
            }
        }
        assertTrue(InboxBrandLogoValidator.hasVisibleLogoContent(hiResLineArt, 64, 64))

        val wideValidLogo = IntArray(48 * 16) { index ->
            val x = index % 48
            if (x in 16..31) 0xFF1D4ED8.toInt() else 0xFFFFFFFF.toInt()
        }
        assertTrue(InboxBrandLogoValidator.hasVisibleLogoContent(wideValidLogo, 48, 16))
    }

    @Test
    fun resolverSkipsBlankOrWhiteCandidateUrlsAndFallsBackToNextCandidateOrInitials() = runTest {
        data class SyntheticLogo(val label: String, val width: Int, val height: Int, val pixels: IntArray)

        val transparentBlank = SyntheticLogo("transparent", 16, 16, IntArray(16 * 16) { 0x00000000 })
        val solidWhite = SyntheticLogo("white", 32, 32, IntArray(32 * 32) { 0xFFFFFFFF.toInt() })
        val uniformFlat = SyntheticLogo("flat", 32, 32, IntArray(32 * 32) { 0xFF4F46E5.toInt() })
        val realLogoPixels = IntArray(32 * 32) { 0x00000000 }
        for (y in 8 until 24) {
            for (x in 8 until 24) {
                realLogoPixels[y * 32 + x] = 0xFFE01E5A.toInt()
            }
        }
        val realLogo = SyntheticLogo("real-favicon", 32, 32, realLogoPixels)

        val requested = mutableListOf<String>()
        val resolver = InboxSenderAvatarResolver<SyntheticLogo>(
            contactFetcher = { null },
            brandFetcher = brandHits { url ->
                requested += url
                when (url) {
                    "https://acme.example/apple-touch-icon.png" -> transparentBlank
                    "https://acme.example/favicon.png" -> solidWhite
                    "https://acme.example/favicon.ico" -> realLogo
                    "https://blank-only.example/apple-touch-icon.png" -> transparentBlank
                    "https://blank-only.example/favicon.png" -> solidWhite
                    "https://blank-only.example/favicon.ico" -> uniformFlat
                    else -> null
                }
            },
            brandImageValidator = { candidate ->
                InboxBrandLogoValidator.hasVisibleLogoContent(candidate.pixels, candidate.width, candidate.height)
            },
        )

        val acme = requireNotNull(resolver.resolve("Acme <news@mail.acme.example>", allowRemoteLogos = true))
        assertEquals(SenderAvatarSourceKind.BRAND_LOGO, acme.kind)
        assertEquals("real-favicon", acme.image.label)
        assertEquals(
            listOf(
                "https://acme.example/apple-touch-icon.png",
                "https://acme.example/favicon.png",
                "https://acme.example/favicon.ico",
            ),
            requested,
        )

        assertNull(resolver.resolve("Blank <no-reply@email.blank-only.example>", allowRemoteLogos = true))
        assertEquals(6, requested.size)
        assertNull(resolver.resolve("Blank <alerts@blank-only.example>", allowRemoteLogos = true))
        assertEquals(6, requested.size)
        assertNull(resolver.peek("Blank <no-reply@email.blank-only.example>", allowRemoteLogos = true))
    }

    @Test
    fun corporateBrandDomainCanonicalizesSubdomainsAndMarketingDomains() = runTest {
        for (slackSender in listOf(
            "Slack <no-reply@slack.com>",
            "Slack <alerts@e.slack.com>",
            "Slack <updates@a.b.mail.slack.com>",
            "Slack <feedback@slackhq.com>",
            "Slack <no-reply@email.slackhq.com>",
        )) {
            assertEquals("slack.com", InboxSenderAvatarPalette.corporateBrandDomain(slackSender))
            assertEquals(
                listOf(
                    "https://slack.com/apple-touch-icon.png",
                    "https://slack.com/favicon.png",
                    "https://slack.com/favicon.ico",
                ),
                InboxSenderAvatarPalette.brandIconCandidateUrls(slackSender),
            )
            val resolvedTone = InboxSenderAvatarPalette.resolve(slackSender, "Slack")
            assertEquals("slack.com", resolvedTone.seedKey)
            assertEquals("plum", resolvedTone.tone.id)
        }

        assertEquals("dropbox.com", InboxSenderAvatarPalette.corporateBrandDomain("Dropbox <no-reply@em.dropboxmail.com>"))
        assertEquals("facebook.com", InboxSenderAvatarPalette.corporateBrandDomain("Facebook <notify@facebookmail.com>"))
        assertEquals("notion.so", InboxSenderAvatarPalette.corporateBrandDomain("Notion <team@makenotion.com>"))
        assertEquals("discord.com", InboxSenderAvatarPalette.corporateBrandDomain("Discord <noreply@discordapp.com>"))

        for (rejected in listOf(
            "Alice <alice@googlemail.com>",
            "Bob <bob@sub.gmail.com>",
            "Bad <bad@.slack.com>",
            "Bad <bad@slack..com>",
        )) {
            assertNull(InboxSenderAvatarPalette.corporateBrandDomain(rejected))
            assertTrue(InboxSenderAvatarPalette.brandIconCandidateUrls(rejected).isEmpty())
        }

        val fetchedUrls = mutableListOf<String>()
        val resolver = InboxSenderAvatarResolver(
            contactFetcher = { null },
            brandFetcher = brandHits { url ->
                fetchedUrls += url
                if (url == "https://slack.com/favicon.ico") "slack-logo" else null
            },
        )

        val direct = requireNotNull(resolver.resolve("Slack <no-reply@slack.com>", allowRemoteLogos = true))
        val marketing = requireNotNull(resolver.resolve("Slack <feedback@email.slackhq.com>", allowRemoteLogos = true))
        val subdomain = requireNotNull(resolver.resolve("Slack <alerts@e.slack.com>", allowRemoteLogos = true))
        assertEquals("slack-logo", direct.image)
        assertEquals("slack-logo", marketing.image)
        assertEquals("slack-logo", subdomain.image)
        assertEquals(3, fetchedUrls.size)
    }

    @Test
    fun remoteImageFetcherClassifiesTransientErrorsSeparatelyFromPermanentAndSsrfMisses() {
        val ico = byteArrayOf(0x00, 0x00, 0x01, 0x00)
        val fetcher = InboxRemoteImageFetcher { url ->
            when (url.host) {
                "timeout.example" -> throw SocketTimeoutException("simulated timeout")
                "unknown-host.example" -> throw UnknownHostException(url.host)
                "bad-tls.example" -> throw SSLHandshakeException("simulated handshake failure")
                "unverified-peer.example" -> throw SSLPeerUnverifiedException("simulated unverified peer")
                "refused.example" -> throw ConnectException("simulated refusal")
                "reset.example" -> throw SocketException("simulated reset")
                "eof.example" -> throw EOFException("truncated")
                "malformed.example" -> throw MalformedURLException("simulated malformed URL")
                "overloaded.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(url, code = 503)
                "ratelimited.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(url, code = 429)
                "missing.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(url, code = 404)
                "private-peer.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(url, connectToLoopback = true)
                "svg.example" -> InboxHtmlAndAvatarTest.FakeImageConnection(
                    url,
                    contentType = "image/svg+xml",
                    body = "<svg/>".toByteArray(),
                )
                else -> InboxHtmlAndAvatarTest.FakeImageConnection(
                    url,
                    contentType = "image/vnd.microsoft.icon",
                    body = ico,
                )
            }
        }

        assertEquals(
            InboxRemoteImageFetchResult.TransientFailure,
            fetcher.fetchResult("https://timeout.example/favicon.ico"),
        )
        assertEquals(
            InboxRemoteImageFetchResult.TransientFailure,
            fetcher.fetchResult("https://overloaded.example/favicon.ico"),
        )
        assertEquals(
            InboxRemoteImageFetchResult.TransientFailure,
            fetcher.fetchResult("https://ratelimited.example/favicon.ico"),
        )
        for (host in listOf("unknown-host.example", "refused.example", "reset.example", "eof.example")) {
            assertEquals(
                host,
                InboxRemoteImageFetchResult.RetryOnNextLoad,
                fetcher.fetchResult("https://$host/favicon.ico"),
            )
        }
        for (host in listOf(
            "missing.example",
            "bad-tls.example",
            "unverified-peer.example",
            "malformed.example",
        )) {
            assertEquals(
                host,
                InboxRemoteImageFetchResult.PermanentMiss,
                fetcher.fetchResult("https://$host/favicon.ico"),
            )
        }
        assertEquals(
            InboxRemoteImageFetchResult.PermanentMiss,
            fetcher.fetchResult("https://private-peer.example/favicon.ico"),
        )
        assertEquals(
            InboxRemoteImageFetchResult.PermanentMiss,
            fetcher.fetchResult("https://svg.example/favicon.ico"),
        )
        val success = fetcher.fetchResult("https://slack.com/favicon.ico")
        assertTrue(success is InboxRemoteImageFetchResult.Success)
        assertTrue((success as InboxRemoteImageFetchResult.Success).bytes.contentEquals(ico))
    }

    @Test
    fun resolverDoesNotPoisonBrandCacheOnTransientFailureAndRecoversForSlackAndSlackHq() = runTest {
        val slackAttempts = AtomicInteger()
        val deadAttempts = AtomicInteger()
        val resolver = InboxSenderAvatarResolver<String>(
            contactFetcher = { null },
            brandFetcher = { url ->
                when (url) {
                    "https://slack.com/apple-touch-icon.png",
                    "https://slack.com/favicon.png",
                    -> BrandFetchOutcome.PermanentMiss
                    "https://slack.com/favicon.ico" -> {
                        if (slackAttempts.incrementAndGet() == 1) {
                            BrandFetchOutcome.TransientFailure
                        } else {
                            BrandFetchOutcome.Hit("slack-ico-logo")
                        }
                    }
                    else -> {
                        deadAttempts.incrementAndGet()
                        BrandFetchOutcome.PermanentMiss
                    }
                }
            },
        )

        assertNull(resolver.resolve("Slack <no-reply@slack.com>", allowRemoteLogos = true))
        assertEquals(1, slackAttempts.get())

        val recovered = requireNotNull(
            resolver.resolve("Slack <feedback@email.slackhq.com>", allowRemoteLogos = true),
        )
        assertEquals(SenderAvatarSourceKind.BRAND_LOGO, recovered.kind)
        assertEquals("slack-ico-logo", recovered.image)
        assertEquals(2, slackAttempts.get())

        val cachedSlack = requireNotNull(
            resolver.resolve("Slack <no-reply@slack.com>", allowRemoteLogos = true),
        )
        assertEquals("slack-ico-logo", cachedSlack.image)
        assertEquals(2, slackAttempts.get())

        assertNull(resolver.resolve("Dead <hi@dead-corp.example>", allowRemoteLogos = true))
        assertEquals(3, deadAttempts.get())
        assertNull(resolver.resolve("Dead <alerts@dead-corp.example>", allowRemoteLogos = true))
        assertEquals(3, deadAttempts.get())
    }

    @Test
    fun parallelBrandCandidateFetchPreservesPriorityAndRecoversWhenHigherPriorityTransientlyFails() = runTest {
        val appleTouchGate = CompletableDeferred<Unit>()
        val icoGate = CompletableDeferred<Unit>()
        val canceledLowPriority = AtomicInteger()
        val resolver = InboxSenderAvatarResolver<String>(
            contactFetcher = { null },
            brandFetcher = { url ->
                when (url) {
                    "https://slack.com/apple-touch-icon.png" -> BrandFetchOutcome.TransientFailure
                    "https://slack.com/favicon.png" -> BrandFetchOutcome.PermanentMiss
                    "https://slack.com/favicon.ico" -> BrandFetchOutcome.Hit("slack-favicon-ico")
                    "https://priority.example/apple-touch-icon.png" -> {
                        appleTouchGate.await()
                        BrandFetchOutcome.Hit("priority-apple-touch")
                    }
                    "https://priority.example/favicon.png" -> BrandFetchOutcome.PermanentMiss
                    "https://priority.example/favicon.ico" -> BrandFetchOutcome.Hit("priority-favicon-ico")
                    "https://fast.example/apple-touch-icon.png" -> BrandFetchOutcome.Hit("fast-apple-touch")
                    "https://fast.example/favicon.png",
                    "https://fast.example/favicon.ico",
                    -> {
                        try {
                            icoGate.await()
                            BrandFetchOutcome.Hit("slow-lower-priority")
                        } finally {
                            canceledLowPriority.incrementAndGet()
                        }
                    }
                    else -> BrandFetchOutcome.PermanentMiss
                }
            },
        )

        val slack = requireNotNull(resolver.resolve("Slack <feedback@email.slackhq.com>", allowRemoteLogos = true))
        assertEquals("slack-favicon-ico", slack.image)

        val priorityJob = async { resolver.resolve("Priority <team@priority.example>", allowRemoteLogos = true) }
        testScheduler.runCurrent()
        appleTouchGate.complete(Unit)
        val priority = requireNotNull(priorityJob.await())
        assertEquals("priority-apple-touch", priority.image)

        val fast = requireNotNull(resolver.resolve("Fast <team@fast.example>", allowRemoteLogos = true))
        assertEquals("fast-apple-touch", fast.image)
        assertEquals(2, canceledLowPriority.get())
    }

    @Test
    fun optOutWhileContactsArePendingPreventsNewBrandRequests() = runTest {
        val contactStarted = CompletableDeferred<Unit>()
        val contactResult = CompletableDeferred<String?>()
        val requests = mutableListOf<String>()
        val resolver = InboxSenderAvatarResolver(
            contactFetcher = {
                contactStarted.complete(Unit)
                contactResult.await()
            },
            brandFetcher = brandHits {
                requests += it
                "logo"
            },
        )
        val mail = "hello@slack.com"
        val avatar = async { resolver.resolve(mail, true) }
        contactStarted.await()
        resolver.clearRemoteCache()
        contactResult.complete(null)
        assertNull(avatar.await())
        assertTrue(requests.isEmpty())
        assertNull(resolver.peek(mail, true))
        assertEquals("logo", resolver.resolve(mail, true)?.image)
    }

    @Test
    fun clearDetachesBrandOwnerAndWaitersAndDoesNotPoisonTheNextVisit() = runTest {
        val started = CompletableDeferred<Unit>()
        val hold = CompletableDeferred<String>()
        var cancelled = 0
        var fresh = false
        val resolver = InboxSenderAvatarResolver<String>(
            contactFetcher = { null },
            brandFetcher = brandHits { url ->
                if (!url.endsWith("apple-touch-icon.png")) return@brandHits null
                if (fresh) return@brandHits "new"
                started.complete(Unit)
                try {
                    hold.await()
                } finally {
                    cancelled++
                }
            },
        )
        val mail = "hello@slack.com"
        val previous = async { resolver.resolve(mail, true) }
        started.await()
        val waiter = async { resolver.resolve("other@slack.com", true) }
        testScheduler.runCurrent()
        resolver.clearRemoteCache()
        fresh = true
        assertEquals("new", resolver.resolve(mail, true)?.image)
        assertEquals(1, cancelled)
        assertNull(previous.await())
        assertNull(waiter.await())
        assertEquals("new", resolver.peek(mail, true)?.image)
    }

    @Test
    fun accountSwitchRetiresContactsWithoutFallingBackToBrands() = runTest {
        val first = CompletableDeferred<Unit>()
        val wait = CompletableDeferred<String>()
        var attempts = 0
        var contactedBrand = false
        val resolver = InboxSenderAvatarResolver(
            contactFetcher = {
                attempts++
                if (attempts == 1) {
                    first.complete(Unit)
                    wait.await()
                } else "new contact"
            },
            brandFetcher = brandHits {
                contactedBrand = true
                "logo"
            },
        )
        val mail = "hello@slack.com"
        val old = async { resolver.resolve(mail, true) }
        first.await()
        val waiter = async { resolver.resolve(mail, true) }
        testScheduler.runCurrent()
        resolver.clearAll()
        assertEquals("new contact", resolver.resolve(mail, false)?.image)
        assertNull(old.await())
        assertNull(waiter.await())
        assertFalse(contactedBrand)
        assertEquals(2, attempts)
    }

    @Test
    fun staleRemoteImagePermissionStopsRedirectsAndFutureConnections() {
        val opened = mutableListOf<String>()
        val fetcher = InboxRemoteImageFetcher { url ->
            opened += url.host
            InboxHtmlAndAvatarTest.FakeImageConnection(
                url, code = 302, location = "https://next.example/next.png",
            )
        }
        val original = "https://first.example/logo.png"
        assertEquals(InboxRemoteImageFetchResult.RetryOnNextLoad, fetcher.fetchResult(original) { false })
        assertTrue(opened.isEmpty())
        var checks = 0
        val stale = fetcher.fetchResult(original) { ++checks <= 2 }
        assertEquals(InboxRemoteImageFetchResult.RetryOnNextLoad, stale)
        assertEquals(listOf("first.example"), opened)
    }

    @Test
    fun interruptedConnectionsAreRetriedOnNextVisitWithoutNegativeCaching() = runTest {
        var online = false
        val resolver = InboxSenderAvatarResolver<String>(
            contactFetcher = { null },
            brandFetcher = brandHits {
                if (!online) throw UnknownHostException()
                "restored"
            },
        )
        val mail = "hello@slack.com"
        assertNull(resolver.resolve(mail, true))
        online = true
        assertEquals("restored", resolver.resolve(mail, true)?.image)
    }

    @Test
    fun inlineRasterKeysDoNotConfuseEqualLengthJavaHashCollisions() {
        assertEquals("AaAa".hashCode(), "BBBB".hashCode())
        assertFalse(inlineImageKey("AaAa") == inlineImageKey("BBBB"))
        assertEquals(inlineImageKey("AaAa"), inlineImageKey("AaAa"))
    }

    private fun <T : Any> brandHits(load: suspend (String) -> T?) = BrandIconOutcomeFetcher<T> { url ->
        load(url)?.let { BrandFetchOutcome.Hit(it) } ?: BrandFetchOutcome.PermanentMiss
    }
}
