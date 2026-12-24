package ai.alphacompute.nativeapp.chatkit

import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.TransportMode
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatKitTest {

    private class FakeProbe(
        private var connected: Boolean = true,
        private val statusJson: String? = """{"model":"Gemma 4 E2B"}""",
        private val handler: (BrokerRequestFrame) -> BrokerResponseFrame?,
    ) : BinderBrokerProbe {
        override val ownerSession = MutableStateFlow(ResidentSession.read(
            """{"state":"running","epoch":42,"ownerScope":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}""",
        ))
        val requests = mutableListOf<BrokerRequestFrame>()

        override val isConnected: Boolean
            get() = connected

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            if (!connected) return false
            onConnected(statusJson)
            return true
        }

        override fun unbind() {
            connected = false
        }

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame? {
            requests.add(frame)
            return handler(frame)
        }
    }

    @Test
    fun jsonParserHandlesNestedObjectsArraysNumbersAndEscapes() {
        val raw = """
            {
              "title": "Line 1\nLine \"2\" \\ \u0041",
              "count": 42,
              "epoch": 1764750000123,
              "ok": true,
              "empty": null,
              "nested": { "flag": false, "items": ["a", "b"] }
            }
        """.trimIndent()
        val obj = requireNotNull(JsonParser.parseObjectOrNull(raw))
        assertEquals("Line 1\nLine \"2\" \\ A", obj.stringOrNull("title"))
        assertEquals(42, obj.intOrNull("count"))
        assertEquals(1764750000123L, obj.longOrNull("epoch"))
        assertEquals(true, obj.boolOrNull("ok"))
        assertNull(obj.stringOrNull("empty"))
        val nested = requireNotNull(obj.objectOrNull("nested"))
        assertEquals(false, nested.boolOrNull("flag"))
        assertEquals(listOf("a", "b"), nested.arrayOrNull("items")?.strings())
        assertNull(JsonParser.parseOrNull("{invalid"))
    }

    @Test
    fun jsonWriterRoundTripsStructuredPayloads() {
        val serialized = JsonWriter.obj {
            put("chat", "user:42")
            put("text", "Hello\n\"Alpha\"")
            put("replyTo", 7)
            put("silent", false)
            putArray("tags") {
                add(JsonString("one"))
                add(JsonString("two"))
            }
        }
        val parsed = requireNotNull(JsonParser.parseObjectOrNull(serialized))
        assertEquals("user:42", parsed.stringOrNull("chat"))
        assertEquals("Hello\n\"Alpha\"", parsed.stringOrNull("text"))
        assertEquals(7, parsed.intOrNull("replyTo"))
        assertEquals(false, parsed.boolOrNull("silent"))
        assertEquals(listOf("one", "two"), parsed.arrayOrNull("tags")?.strings())
    }

    @Test
    fun urlQueryCodecEncodesDecodesAndBuildsPaths() {
        val built = UrlQueryCodec.buildPathWithQuery(
            "/api/signal/account/search",
            listOf("query" to "hello world+1", "chat" to "aci:abc/123", "unused" to null),
        )
        assertEquals(
            "/api/signal/account/search?query=hello%20world%2B1&chat=aci%3Aabc%2F123",
            built,
        )
        val parsed = UrlQueryCodec.parseQueryParams("domain=alpha_dev&text=See+you+at+7%3A30")
        assertEquals("alpha_dev", parsed["domain"])
        assertEquals("See you at 7:30", parsed["text"])
        assertEquals("Hi café 👍", UrlQueryCodec.parseQueryParams("text=Hi%20café+👍")["text"])
    }

    @Test
    fun delayedDraftCannotCrossSessionsAndCancellationPropagates() = runTest {
        lateinit var probe: FakeProbe
        probe = FakeProbe { frame ->
            if (frame.path == "/cancel") throw CancellationException()
            probe.ownerSession.value = null
            BrokerResponseFrame(frame.callId, 200, """{"draft":"private"}""")
        }
        val client = BinderResidentAgentClient(probe, "test")
        client.connect()
        try {
            client.get("/cancel")
            error("Cancellation was ignored")
        } catch (_: CancellationException) {
            // Expected when the conversation closes.
        }
        assertTrue(client.post("/draft") is AgentHttpResult.Unreachable)
        assertTrue(client.get("/draft") is AgentHttpResult.Unreachable)
        assertEquals(2, probe.requests.size)
        val headers = requireNotNull(JsonParser.parseObjectOrNull(probe.requests.last().headersJson))
        assertEquals("42", headers.stringOrNull("X-Alpha-Owner-Epoch"))
        assertEquals("a".repeat(64), headers.stringOrNull("X-Alpha-Owner-Scope"))
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    fun draftTransportRejectsEveryDisclosedCredentialBeforeSendingAnyBinderFrame() = runTest {
        val probe = FakeProbe { error("No sensitive body should cross Binder") }
        val client = BinderResidentAgentClient(probe, "guard-test")
        client.connect()
        val ordinary = List(5) { ReplyDraftTurn("in", 10L + it, "How are you?") }
        for (secret in listOf(
            "Your login code is 482-910",
            "Verification code 482 910",
            "Your verification code is A1B2C3",
            "Your Apple ID code is A1B2C3",
            "48 29 10 is your WhatsApp code",
            "Verification code 48-29-10",
            "Use promo code 2026 for 20% off. Code 482-910",
            "Verification code: 482910. Your tracking code is 2026.",
            "sgnl://link\u200Bdevice?uuid=example",
            "Your recovery phrase is private",
            "Use OTP １２３４５６",
            "sgnl://linkdevice?uuid=example&pub_key=example",
            "SGNL://TRANSFER?token=example",
            "tg://login?token=example",
        )) {
            val turns = listOf(ReplyDraftTurn("out", 1L, secret)) + ordinary
            assertTrue(client.requestReplyDraft("Person", turns) is ReplyDraftResult.Failed)
            assertTrue(client.requestReplyDraft(secret, ordinary) is ReplyDraftResult.Failed)
        }
        assertTrue(probe.requests.isEmpty())
        assertEquals("Code ******", OtpRedactionGuard.redactCodes("Code 482-910"))
        assertFalse(OtpRedactionGuard.redactCodes("Verification code A1B2C3").contains("A1B2C3"))
        assertFalse(OtpRedactionGuard.containsCredential("Your tracking code is A1B2C3"))
        assertFalse(OtpRedactionGuard.containsCredential("See you 3:00pm on Friday."))
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    fun financialParticipantsAndTurnsNeverReachTheReplyTransport() = runTest {
        val probe = FakeProbe { error("No private body should cross Binder") }
        val client = BinderResidentAgentClient(probe, "guard-test")
        client.connect()
        val ordinary = listOf(ReplyDraftTurn("in", 10L, "How are you?"))
        for (alert in listOf("Payment received", "Charged $84.13", "Transfer of $1980", "Deposit received: $75", "Balance: -$14.20")) {
            assertTrue(OtpRedactionGuard.looksLikeSensitiveThread("work", listOf(alert)))
            assertEquals("******", OtpRedactionGuard.redactCodes(alert))
            val turns = listOf(ReplyDraftTurn("out", 1L, alert)) + ordinary
            assertTrue(client.requestReplyDraft("Person", turns) is ReplyDraftResult.Failed)
            assertTrue(client.requestReplyDraft(alert, ordinary) is ReplyDraftResult.Failed)
        }
        assertTrue(probe.requests.isEmpty())
        assertFalse(OtpRedactionGuard.looksLikeSensitiveThread("work", listOf("Spent 45 minutes writing")))
    }

    @Test
    fun binderClientCallsReplyDraftAndMapsErrors() = runTest {
        val probe = FakeProbe { frame ->
            when (frame.path) {
                BinderResidentAgentClient.PATH_REPLY_DRAFT -> BrokerResponseFrame(
                    callId = frame.callId,
                    status = 200,
                    bodyJson = """{"draft":"Sounds good, see you at 7."}""",
                )
                "/api/fail" -> BrokerResponseFrame(
                    callId = frame.callId,
                    status = 409,
                    bodyJson = """{"error":{"code":"STALE_PROPOSAL","message":"Proposal expired."}}""",
                )
                else -> null
            }
        }
        val client = BinderResidentAgentClient(probe, "test")
        client.connect()
        assertEquals(TransportMode.BINDER_LIVE, client.connectionState.value.mode)

        val drafted = client.requestReplyDraft(
            participant = "Alex",
            messages = listOf(
                ReplyDraftTurn("in", 1700000001000L, "Dinner at 7?"),
                ReplyDraftTurn("out", 1700000000000L, "Hey"),
            ),
        )
        assertEquals(ReplyDraftResult.Drafted("Sounds good, see you at 7."), drafted)
        val body = requireNotNull(JsonParser.parseObjectOrNull(probe.requests.first().bodyJson))
        assertEquals("Alex", body.stringOrNull("participant"))
        val sentTurns = requireNotNull(body.arrayOrNull("messages")).objects()
        assertEquals(2, sentTurns.size)
        assertEquals("out", sentTurns[0].stringOrNull("direction"))
        assertEquals("in", sentTurns[1].stringOrNull("direction"))

        for (message in listOf("Use promo code 2026 for 20% off", "Your tracking code is 482910", "Spent 45 minutes writing")) {
            val reply = client.requestReplyDraft("Alex", listOf(ReplyDraftTurn("in", 1700000001000L, message)))
            assertEquals(ReplyDraftResult.Drafted("Sounds good, see you at 7."), reply)
        }

        val err = client.get("/api/fail")
        assertTrue(err is AgentHttpResult.HttpError)
        err as AgentHttpResult.HttpError
        assertEquals(409, err.status)
        assertEquals("STALE_PROPOSAL", err.code)
        assertEquals("Proposal expired.", err.message)

        client.disconnect()
        assertTrue(client.get("/api/any") is AgentHttpResult.Unreachable)
    }

    @Test
    fun qrCodeEncoderProducesValidSpecMatricesForSignalAndTelegramUris() {
        val signalUri = "sgnl://linkdevice?uuid=6b9e2d4f-8a14-4d9c-9f22-1c2d3e4f5a6b&pub_key=BQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQU%3D"
        val signalMatrix = QrCodeEncoder.encode(signalUri)
        assertTrue(signalMatrix.version in 5..10)
        assertEquals(signalMatrix.version * 4 + 17, signalMatrix.size)
        assertTrue(signalMatrix[0, 0])
        assertTrue(signalMatrix[3, 3])
        assertFalse(signalMatrix[1, 1])
        assertTrue(signalMatrix[signalMatrix.size - 1, 0])
        assertTrue(signalMatrix[0, signalMatrix.size - 1])
        assertTrue(signalMatrix[8, signalMatrix.size - 8])
        for (i in 8 until signalMatrix.size - 8) {
            assertEquals(i % 2 == 0, signalMatrix[6, i])
            assertEquals(i % 2 == 0, signalMatrix[i, 6])
        }

        val telegramUri = "tg://login?token=AQIDBAUGBwgJCgsMDQ4PEA"
        val telegramMatrix = QrCodeEncoder.encode(telegramUri)
        assertTrue(telegramMatrix.version in 2..5)
        assertTrue(telegramMatrix.darkModuleCount() > 50)

        val longUri = "sgnl://linkdevice?uuid=12345678-1234-4234-8234-1234567890ab&pub_key=" + "A".repeat(180)
        val v7Plus = QrCodeEncoder.encode(longUri)
        assertTrue(v7Plus.version >= 7)
        val expectedVersionBits = QrCodeEncoder.computeVersionBits(v7Plus.version)
        for (i in 0 until 18) {
            val expectedDark = ((expectedVersionBits ushr i) and 1) != 0
            val a = v7Plus.size - 11 + (i % 3)
            val b = i / 3
            assertEquals(expectedDark, v7Plus[a, b])
            assertEquals(expectedDark, v7Plus[b, a])
        }

        val divisor = QrCodeEncoder.reedSolomonComputeDivisor(10)
        val sampleData = ByteArray(16) { (it * 13 + 7).toByte() }
        val remainder = QrCodeEncoder.reedSolomonComputeRemainder(sampleData, divisor)
        val codeword = sampleData + remainder
        val check = QrCodeEncoder.reedSolomonComputeRemainder(codeword, divisor)
        assertTrue(check.all { it == 0.toByte() })
    }

    @Test
    fun otpGuardAndTimeFormatterWorkDeterministically() {
        assertTrue(OtpRedactionGuard.containsCredential("Your login code is 492817"))
        assertFalse(OtpRedactionGuard.containsCredential("Dinner at 7:30 works"))
        assertTrue(OtpRedactionGuard.looksLikeSensitiveThread("user:777000", emptyList()))
        assertEquals("Code ****** ready", OtpRedactionGuard.redactCodes("Code 918273 ready"))

        val nowMs = 1_764_750_000_000L
        assertEquals("Now", ChatTimeFormatter.formatListTimestamp(nowMs - 15_000L, nowMs, ZoneOffset.UTC))
        assertEquals("Yesterday", ChatTimeFormatter.formatListTimestamp(nowMs - 86_400_000L, nowMs, ZoneOffset.UTC))
        assertEquals("Today", ChatTimeFormatter.formatDateGroup(nowMs, nowMs, ZoneOffset.UTC))
    }
}
