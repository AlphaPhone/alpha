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

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
    @Test
    fun richBodyParserPreservesDocumentOrderFormattingLinksAndStripsUnsafeTags() {
        val raw = """
            <!doctype html>
            <html>
            <head><title>Promo</title><script>evilHead()</script><style>.x{color:red}</style></head>
            <body>
              <h1>Launch Update</h1>
              <p>Hello <b>Alpha</b> and <em>friends</em> &amp; check <a href="https://alpha.example.com/read?id=1" onclick="track()">Release Notes</a>.</p>
              <script>alert(1)</script>
              <iframe src="https://evil.example/frame"></iframe>
              <form action="https://evil.example/post"><input name="pw" /></form>
              <p><a href="javascript:alert(2)">Unsafe Link</a></p>
              <ul>
                <li>First <code>fast</code> item</li>
                <li>Second item</li>
              </ul>
              <blockquote>Quoted reply line</blockquote>
              <hr />
              <p>Final sign-off</p>
            </body>
            </html>
        """.trimIndent()

        val parsed = requireNotNull(InboxRichBodyParser.parse(raw))
        val headings = parsed.blocks.filterIsInstance<MailRichBlock.Heading>()
        val paragraphs = parsed.blocks.filterIsInstance<MailRichBlock.Paragraph>()
        val bullets = parsed.blocks.filterIsInstance<MailRichBlock.Bullet>()
        val quotes = parsed.blocks.filterIsInstance<MailRichBlock.Quote>()
        val dividers = parsed.blocks.filterIsInstance<MailRichBlock.Divider>()

        assertEquals(1, headings.size)
        assertEquals(1, headings.single().level)
        assertEquals("Launch Update", headings.single().spans.joinToString("") { it.text })

        assertTrue(paragraphs.size >= 3)
        val firstPara = paragraphs.first()
        assertTrue(firstPara.spans.any { it.text.contains("Alpha") && it.bold })
        assertTrue(firstPara.spans.any { it.text.contains("friends") && it.italic })
        val linkSpan = firstPara.spans.firstOrNull { it.linkUrl == "https://alpha.example.com/read?id=1" }
        assertNotNull(linkSpan)
        assertEquals("Release Notes", linkSpan!!.text)

        val unsafePara = paragraphs.first { p -> p.spans.any { it.text.contains("Unsafe Link") } }
        assertTrue(unsafePara.spans.all { it.linkUrl == null })

        assertEquals(2, bullets.size)
        assertTrue(bullets.first().spans.any { it.text == "fast" && it.code })
        assertEquals(1, quotes.size)
        assertEquals("Quoted reply line", quotes.single().spans.joinToString("") { it.text })
        assertEquals(1, dividers.size)

        val allText = parsed.blocks.flatMap { block ->
            when (block) {
                is MailRichBlock.Heading -> block.spans.map { it.text }
                is MailRichBlock.Paragraph -> block.spans.map { it.text }
                is MailRichBlock.Bullet -> block.spans.map { it.text }
                is MailRichBlock.Quote -> block.spans.map { it.text }
                else -> emptyList()
            }
        }.joinToString(" ")
        assertFalse(allText.contains("alert(1)"))
        assertFalse(allText.contains("evilHead"))
    }

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
    @Test
    fun richBodyParserExtractsInlineDataAndSafeHttpsImagesInFlowAndDropsTrackers() {
        val inlineBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB"
        val raw = """
            <div>
              <p>Before image</p>
              <img src="data:image/png;base64,$inlineBase64" alt="Brand Logo" />
              <p>Middle text</p>
              <img src="https://cdn.example.com/hero.jpg?w=600" alt="Hero Banner" width="600" />
              <img src="https://cdn.example.com/hero.jpg?w=600" alt="Duplicate" width="600" />
              <img src="https://tracker.example.com/open.gif" width="1" height="1" />
              <img src="http://insecure.example.com/a.jpg" alt="Insecure" />
              <img src="https://127.0.0.1/private.png" alt="Local" />
              <img src="https://192.168.1.5/lan.png" alt="Lan" />
              <img src="https://cdn.example.com/hidden.gif" style="height:1px;" />
              <img src="https://cdn.example.com/logo.png" alt="Logo" style="border-width:0; line-height:1; min-height:0; display:block" />
              <p>After image</p>
            </div>
        """.trimIndent()

        val parsed = requireNotNull(InboxRichBodyParser.parse(raw))
        assertEquals(1, parsed.inlineDataImageCount)
        assertEquals(2, parsed.remoteImageCount)
        assertEquals(6, parsed.blocks.size)
        assertTrue(parsed.blocks[0] is MailRichBlock.Paragraph)
        val dataImg = parsed.blocks[1] as MailRichBlock.InlineImage
        val dataSrc = dataImg.source as MailImageSource.DataUri
        assertEquals("image/png", dataSrc.mimeType)
        assertEquals(inlineBase64, dataSrc.base64Payload)
        assertEquals("Brand Logo", dataImg.altText)

        assertTrue(parsed.blocks[2] is MailRichBlock.Paragraph)
        val remoteImg = parsed.blocks[3] as MailRichBlock.InlineImage
        val remoteSrc = remoteImg.source as MailImageSource.RemoteHttps
        assertEquals("https://cdn.example.com/hero.jpg?w=600", remoteSrc.url)
        assertEquals("Hero Banner", remoteImg.altText)
        val styledImg = parsed.blocks[4] as MailRichBlock.InlineImage
        assertEquals("https://cdn.example.com/logo.png", (styledImg.source as MailImageSource.RemoteHttps).url)
        assertTrue(parsed.blocks[5] is MailRichBlock.Paragraph)
    }

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
    @Test
    fun richBodyParserEnforcesSizeCapAndValidatesLinkSchemes() {
        assertNull(InboxRichBodyParser.parse(""))
        assertNull(InboxRichBodyParser.parse("   "))
        val oversized = "<p>" + "a".repeat(InboxRichBodyParser.MAX_HTML_BYTES + 16) + "</p>"
        assertNull(InboxRichBodyParser.parse(oversized))

        assertEquals(
            "https://example.com/path?a=1",
            InboxRichBodyParser.sanitizeLinkHref("https://example.com/path?a=1"),
        )
        assertNull(InboxRichBodyParser.sanitizeLinkHref("http://example.com"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("mailto:team@example.com?subject=Hi"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("https://user:secret@example.com/"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("https://bank.example@evil.example/"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("https:///no-host"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("javascript:alert(1)"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("file:///etc/passwd"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("content://media/external/images/media/1"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("data:text/html,<script>x</script>"))
        assertNull(InboxRichBodyParser.sanitizeLinkHref("intent://scan/#Intent;end"))

        assertTrue(InboxRichBodyParser.linkTextNamesOtherDestination("www.bank.example", "https://evil.example/login"))
        assertTrue(InboxRichBodyParser.linkTextNamesOtherDestination("Sign in at https://bank.example", "https://evil.example/"))
        assertFalse(InboxRichBodyParser.linkTextNamesOtherDestination("www.bank.example/login", "https://bank.example/login"))
        assertFalse(InboxRichBodyParser.linkTextNamesOtherDestination("Read the release notes", "https://evil.example/"))
    }

    // spec/app/inbox/message.md, "Story: Read a message"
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

    // spec/app/inbox/message.md, "Story: Read a message"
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

    // spec/app/inbox/message.md, "Story: Stay safe with what a message carries"
    @Test
    fun remoteImageFetchRefusesPrivatePeersPrivateRedirectsAndSvg() {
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

        for (url in listOf(
            "https://resolves-private.example.com/a.png",
            "https://redirects.example.com/a.png",
            "https://svg.example.com/a.svg",
        )) {
            assertEquals(InboxRemoteImageFetchResult.PermanentMiss, fetcher.fetchResult(url))
        }
        assertFalse(opened.any { it.contains("10.0.0.5") })

        val image = fetcher.fetchResult("https://cdn.example.com/a.png")
        assertTrue(image is InboxRemoteImageFetchResult.Success)
        assertTrue((image as InboxRemoteImageFetchResult.Success).bytes.contentEquals(png))
    }

    internal class FakeImageConnection(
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
