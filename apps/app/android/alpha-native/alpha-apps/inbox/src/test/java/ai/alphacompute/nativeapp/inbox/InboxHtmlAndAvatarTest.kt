package ai.alphacompute.nativeapp.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

class InboxHtmlAndAvatarTest {

    @Test
    fun htmlSanitizerStripsScriptsEventHandlersFormsAndDangerousCss() {
        val raw = """
            <!doctype html>
            <html>
            <head><title>Promo</title><script>evilHead()</script></head>
            <body>
              <style>
                @import url("https://tracker.example.com/font.css");
                .hero { color: #e2e8f0; background: url("https://tracker.example.com/bg.png"); }
              </style>
              <div class="hero" onclick="steal()" style="padding:8px;background-image:url('https://evil.example/x.gif');position:fixed">
                <p>Hello <b>Alpha</b></p>
                <script>alert(1)</script>
                <iframe src="https://evil.example/frame"></iframe>
                <form action="https://evil.example/post"><input name="pw" /></form>
                <a href="javascript:alert(2)" onclick="bad()">Bad Link</a>
                <a href="https://alpha.example.com/read?id=1" target="_blank" onclick="track()">Read More</a>
              </div>
            </body>
            </html>
        """.trimIndent()

        val prepared = requireNotNull(
            InboxHtmlSanitizer.buildDocument(rawHtml = raw, loadRemoteImages = false, darkTheme = true),
        )
        val doc = prepared.documentHtml

        assertFalse(doc.contains("<script", ignoreCase = true))
        assertFalse(doc.contains("alert(1)"))
        assertFalse(doc.contains("<iframe", ignoreCase = true))
        assertFalse(doc.contains("<form", ignoreCase = true))
        assertFalse(doc.contains("<input", ignoreCase = true))
        assertFalse(doc.contains("onclick=", ignoreCase = true))
        assertFalse(doc.contains("javascript:", ignoreCase = true))
        assertFalse(doc.contains("@import", ignoreCase = true))
        assertFalse(doc.contains("tracker.example.com", ignoreCase = true))
        assertFalse(doc.contains("evil.example", ignoreCase = true))
        assertFalse(doc.contains("position:fixed", ignoreCase = true))
        assertTrue(doc.contains("Hello <b>Alpha</b>"))
        assertTrue(doc.contains("""href="https://alpha.example.com/read?id=1""""))
        assertTrue(doc.contains("""rel="noopener noreferrer""""))
        assertTrue(doc.contains("default-src &#39;none&#39;"))
    }

    @Test
    fun htmlSanitizerBlocksRemoteImagesByDefaultAndEnablesSafeHttpsWhenAllowed() {
        val inlinePng = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB"
        val raw = """
            <div>
              <p>Weekly flight update</p>
              <img src="$inlinePng" alt="Logo" />
              <img src="https://cdn.example.com/hero.jpg?w=600" alt="Hero Banner" width="600" />
              <img src="https://cdn.example.com/spacer.png" width="400" />
              <img src="https://tracker.example.com/open.gif" width="1" height="1" />
              <img src="http://insecure.example.com/a.jpg" alt="Insecure" />
              <img src="https://127.0.0.1/private.png" alt="Local" />
              <img src="https://192.168.1.5/lan.png" alt="Lan" />
            </div>
        """.trimIndent()

        val blocked = requireNotNull(
            InboxHtmlSanitizer.buildDocument(rawHtml = raw, loadRemoteImages = false, darkTheme = true),
        )
        assertEquals(2, blocked.remoteImageCount)
        assertEquals(1, blocked.inlineDataImageCount)
        assertTrue(blocked.documentHtml.contains("img-src data:;"))
        assertTrue(blocked.documentHtml.contains(inlinePng))
        assertFalse(blocked.documentHtml.contains("https://cdn.example.com/hero.jpg"))
        assertTrue(blocked.documentHtml.contains("[Image: Hero Banner]"))
        assertFalse(blocked.documentHtml.contains("tracker.example.com"))
        assertFalse(blocked.documentHtml.contains("insecure.example.com"))
        assertFalse(blocked.documentHtml.contains("127.0.0.1"))

        val allowed = requireNotNull(
            InboxHtmlSanitizer.buildDocument(rawHtml = raw, loadRemoteImages = true, darkTheme = true),
        )
        assertEquals(2, allowed.remoteImageCount)
        assertEquals(1, allowed.inlineDataImageCount)
        assertTrue(allowed.documentHtml.contains("img-src data: https:;"))
        assertTrue(allowed.documentHtml.contains("""src="https://cdn.example.com/hero.jpg?w=600""""))
        assertTrue(allowed.documentHtml.contains("""referrerpolicy="no-referrer""""))
        assertFalse(allowed.documentHtml.contains("tracker.example.com"))
        assertFalse(allowed.documentHtml.contains("insecure.example.com"))
        assertFalse(allowed.documentHtml.contains("127.0.0.1"))
        assertFalse(allowed.documentHtml.contains("192.168.1.5"))
    }

    @Test
    fun htmlSanitizerSelectsOledDarkOrSoftPaperSurfaceAndEnforcesSizeLimit() {
        val simpleEmail = "<p>Hey, are we still on for lunch at noon?</p>"
        val simplePrepared = requireNotNull(
            InboxHtmlSanitizer.buildDocument(simpleEmail, loadRemoteImages = false, darkTheme = true),
        )
        assertFalse(simplePrepared.usesLightPaperSurface)
        assertTrue(simplePrepared.documentHtml.contains("color:#F2F2F7"))

        val newsletter = """
            <table bgcolor="#ffffff" width="100%">
              <tr><td style="color:#222222;background-color:#ffffff"><p>Receipt #1042</p></td></tr>
            </table>
        """.trimIndent()
        val paperPrepared = requireNotNull(
            InboxHtmlSanitizer.buildDocument(newsletter, loadRemoteImages = true, darkTheme = true),
        )
        assertTrue(paperPrepared.usesLightPaperSurface)
        assertTrue(paperPrepared.documentHtml.contains("alpha-paper"))
        assertTrue(paperPrepared.documentHtml.contains("background:#F5F5F7"))

        val lightModePrepared = requireNotNull(
            InboxHtmlSanitizer.buildDocument(newsletter, loadRemoteImages = true, darkTheme = false),
        )
        assertFalse(lightModePrepared.usesLightPaperSurface)

        assertNull(InboxHtmlSanitizer.buildDocument("", loadRemoteImages = false, darkTheme = true))
        val oversized = "<p>" + "a".repeat(InboxHtmlSanitizer.MAX_HTML_BYTES + 16) + "</p>"
        assertNull(InboxHtmlSanitizer.buildDocument(oversized, loadRemoteImages = false, darkTheme = true))
    }

    @Test
    fun htmlSanitizerLinkValidatorAllowsSafeSchemesAndBlocksUnsafeOnes() {
        assertEquals(
            "https://example.com/path?a=1",
            InboxHtmlSanitizer.sanitizeLinkHref("https://example.com/path?a=1"),
        )
        assertEquals(
            "http://example.com",
            InboxHtmlSanitizer.sanitizeLinkHref("http://example.com"),
        )
        assertEquals(
            "mailto:team@example.com?subject=Hi",
            InboxHtmlSanitizer.sanitizeLinkHref("mailto:team@example.com?subject=Hi"),
        )
        assertNull(InboxHtmlSanitizer.sanitizeLinkHref("javascript:alert(1)"))
        assertNull(InboxHtmlSanitizer.sanitizeLinkHref("file:///etc/passwd"))
        assertNull(InboxHtmlSanitizer.sanitizeLinkHref("content://media/external/images/media/1"))
        assertNull(InboxHtmlSanitizer.sanitizeLinkHref("data:text/html,<script>x</script>"))
        assertNull(InboxHtmlSanitizer.sanitizeLinkHref("intent://scan/#Intent;end"))
    }

    @Test
    fun senderAvatarPaletteResolvesDeterministicMutedTonesAndInitials() {
        val stripeAlerts = InboxSenderAvatarPalette.resolve("Stripe <alerts@stripe.com>", "Stripe")
        val stripeBilling = InboxSenderAvatarPalette.resolve("Stripe Billing <billing@mail.stripe.com>", "Stripe Billing")
        assertEquals("stripe.com", stripeAlerts.seedKey)
        assertEquals("stripe.com", stripeBilling.seedKey)
        assertEquals("indigo", stripeAlerts.tone.id)
        assertEquals(stripeAlerts.tone, stripeBilling.tone)
        assertEquals("S", stripeAlerts.initials)
        assertEquals("SB", stripeBilling.initials)

        val alice = InboxSenderAvatarPalette.resolve("Alice Lin <alice@gmail.com>", "Alice Lin")
        val bob = InboxSenderAvatarPalette.resolve("Bob Chen <bob@gmail.com>", "Bob Chen")
        assertEquals("alice@gmail.com", alice.seedKey)
        assertEquals("bob@gmail.com", bob.seedKey)
        assertEquals("AL", alice.initials)
        assertEquals("BC", bob.initials)

        val first = InboxSenderAvatarPalette.resolve("support@acme-labs.io", "Acme Labs")
        val second = InboxSenderAvatarPalette.resolve("news@acme-labs.io", "Acme Labs")
        assertEquals(first.tone, second.tone)
        assertNotNull(first.tone.darkContainer)
        assertEquals("?", InboxSenderAvatarPalette.computeInitials("   "))
    }

    @Test
    fun jsonCodecParsesBothNestedAndFlatSingleMessagesPreservingBodyHtml() {
        val flatJson = """
            {
              "id": "m-42",
              "threadId": "t-42",
              "subject": "Welcome to Alpha",
              "from": "Alpha Team <hello@alphaphone.dev>",
              "to": ["you@gmail.example"],
              "snippet": "Welcome aboard",
              "receivedAt": "2026-12-10T10:00:00Z",
              "labels": ["INBOX"],
              "bodyText": "Welcome aboard",
              "bodyHtml": "<p>Welcome <strong>aboard</strong></p><img src=\"https://cdn.alphaphone.dev/hero.png\" alt=\"Welcome\" />",
              "attachments": []
            }
        """.trimIndent()
        val parsed = requireNotNull(InboxJsonCodec.parseSingleMessage(flatJson))
        assertEquals("m-42", parsed.summary.id)
        assertEquals("Welcome aboard", parsed.bodyText)
        assertTrue(parsed.bodyHtml.orEmpty().contains("https://cdn.alphaphone.dev/hero.png"))

        val wrappedThreadFallback = InboxJsonCodec.parseThreadMessages(
            """
                {
                  "message": {
                    "id": "m-43",
                    "threadId": "t-43",
                    "subject": "Receipt",
                    "from": "Stripe <billing@stripe.com>",
                    "to": ["you@gmail.example"],
                    "snippet": "Paid",
                    "receivedAt": "2026-12-10T11:00:00Z",
                    "labels": ["INBOX"]
                  },
                  "bodyText": "Paid",
                  "bodyHtml": "<p>Paid</p>",
                  "attachments": []
                }
            """.trimIndent(),
        )
        assertEquals(1, wrappedThreadFallback.size)
        assertEquals("m-43", wrappedThreadFallback.single().summary.id)
        assertEquals("<p>Paid</p>", wrappedThreadFallback.single().bodyHtml)
    }

    @Test
    fun htmlSanitizerKeepsStyleBlocksFromTheHead() {
        val raw = """
            <html><head><title>Promo</title><style>.hero { color: #123456; }</style></head>
            <body><div class="hero">Hello</div></body></html>
        """.trimIndent()

        val doc = requireNotNull(
            InboxHtmlSanitizer.buildDocument(rawHtml = raw, loadRemoteImages = false, darkTheme = false),
        ).documentHtml

        assertTrue(doc.contains("#123456"))
        assertFalse(doc.contains("Promo"))
    }

    @Test
    fun webViewImageFetchRefusesPrivatePeersPrivateRedirectsAndSvg() {
        val opened = mutableListOf<String>()
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val fetcher = InboxRemoteImageFetcher { url ->
            opened += url.toString()
            when (url.host) {
                "resolves-private.example.com" -> FakeImageConnection(url, connectToLoopback = true)
                "redirects.example.com" -> FakeImageConnection(url, code = 302, location = "https://10.0.0.5/pixel.png")
                "svg.example.com" -> FakeImageConnection(url, contentType = "image/svg+xml", body = "<svg/>".toByteArray())
                else -> FakeImageConnection(url, contentType = "image/png", body = png)
            }
        }

        assertNull(fetcher.fetch("https://resolves-private.example.com/a.png"))
        assertNull(fetcher.fetch("https://redirects.example.com/a.png"))
        assertNull(fetcher.fetch("https://svg.example.com/a.svg"))
        assertFalse(opened.any { it.contains("10.0.0.5") })

        val image = requireNotNull(fetcher.fetch("https://cdn.example.com/a.png"))
        assertEquals("image/png", image.mimeType)
        assertTrue(image.bytes.contentEquals(png))
    }

    private class FakeImageConnection(
        url: URL,
        private val code: Int = 200,
        private val location: String? = null,
        private val contentType: String? = null,
        private val body: ByteArray = ByteArray(0),
        private val connectToLoopback: Boolean = false,
    ) : HttpsURLConnection(url) {
        override fun getResponseCode(): Int {
            if (connectToLoopback) {
                ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                    sslSocketFactory.createSocket(Socket(server.inetAddress, server.localPort), url.host, 443, true)
                }
            }
            return code
        }
        override fun getHeaderField(name: String?): String? = if (name == "Location") location else null
        override fun getContentType(): String? = contentType
        override fun getContentLengthLong(): Long = body.size.toLong()
        override fun getInputStream(): InputStream = ByteArrayInputStream(body)
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy(): Boolean = false
        override fun getCipherSuite(): String = ""
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
    }
}
