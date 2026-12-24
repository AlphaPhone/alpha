package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.EnumMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalletPassesTest {

    private class StubBroker : BinderBrokerProbe {
        override val isConnected: Boolean = false
        override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
        override fun unbind() = Unit
        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame =
            BrokerResponseFrame(frame.callId, 503, """{"error":"offline"}""")
    }

    private class StubBiometric : WalletBiometricAuthenticator {
        override fun isDeviceBiometricAvailable(): Boolean = false
        override suspend fun authenticate(title: String, subtitle: String): BiometricGateOutcome =
            BiometricGateOutcome.AUTHENTICATED
    }

    private fun newStore(
        repo: WalletPassRepository = InMemoryWalletPassRepository(),
        now: () -> Long = { 1_765_000_000_000L },
    ): WalletStore {
        val broker = StubBroker()
        val api = BinderWalletApiClient(probe = broker)
        return WalletStore(
            apiClient = api,
            biometricAuthenticator = StubBiometric(),
            nowMs = now,
            passRepository = repo,
        )
    }

    private fun buildZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun panAndCvvDetectionAndBankUrlValidationEnforceSecurityRules() {
        val visaTestPan = "4111" + " 1111 " + "1111" + " 1111"
        val mcTestPan = "5500" + "-0000-" + "0000-" + "0004"
        assertTrue(WalletPassSecurity.looksLikePaymentCardPan(visaTestPan))
        assertTrue(WalletPassSecurity.looksLikePaymentCardPan(mcTestPan))
        assertFalse(WalletPassSecurity.looksLikePaymentCardPan("4111 1111 1111 1112"))
        assertFalse(WalletPassSecurity.looksLikePaymentCardPan("MEMBER-99281726"))

        assertTrue(
            WalletPassSecurity.containsPaymentCardData(
                texts = listOf("Rewards"),
                fields = listOf(PassField("sec", "CVV", "428")),
            ),
        )
        assertFalse(
            WalletPassSecurity.containsPaymentCardData(
                texts = listOf("Blue Bottle"),
                fields = listOf(PassField("pts", "Points", "428")),
            ),
        )

        val validUrl = WalletPassSecurity.validateBankLinkUrl("app.mercury.com")
        assertTrue(validUrl is BankUrlValidation.Valid)
        assertEquals("https://app.mercury.com", (validUrl as BankUrlValidation.Valid).url)
        assertEquals("app.mercury.com", validUrl.host)

        assertTrue(WalletPassSecurity.validateBankLinkUrl("http://app.mercury.com") is BankUrlValidation.Invalid)
        assertTrue(WalletPassSecurity.validateBankLinkUrl("javascript:alert(1)") is BankUrlValidation.Invalid)
        assertTrue(WalletPassSecurity.validateBankLinkUrl("file:///etc/passwd") is BankUrlValidation.Invalid)
        assertTrue(WalletPassSecurity.validateBankLinkUrl("https://user:pass@bank.example.com") is BankUrlValidation.Invalid)
        assertTrue(WalletPassSecurity.validateBankLinkUrl("https://localhost") is BankUrlValidation.Invalid)

        assertEquals("#117ACA", WalletPassSecurity.sanitizeColor("rgb(17, 122, 202)"))
        assertEquals("#0F172A", WalletPassSecurity.sanitizeColor("#0F172A"))
        assertEquals("", WalletPassSecurity.sanitizeColor("expression(alert(1))"))
        assertEquals(0xFF117ACA.toInt(), WalletPassSecurity.parseColorArgb("rgb(17, 122, 202)"))
        assertEquals(0xFFAA5500.toInt(), WalletPassSecurity.parseColorArgb("#A50"))
    }

    @Test
    fun pkpassParserExtractsBoardingPassAndTransitAndSingleBarcode() {
        val passJson = """
            {
              "formatVersion": 1,
              "organizationName": "Alpha Air",
              "description": "Flight 402",
              "serialNumber": "AA-99102",
              "backgroundColor": "rgb(15, 23, 42)",
              "foregroundColor": "rgb(255, 255, 255)",
              "boardingPass": {
                "transitType": "PKTransitTypeAir",
                "headerFields": [{"key": "flight", "label": "Flight", "value": "AA402"}],
                "primaryFields": [
                  {"key": "origin", "label": "San Francisco", "value": "SFO"},
                  {"key": "dest", "label": "Tokyo", "value": "NRT"}
                ],
                "secondaryFields": [{"key": "gate", "label": "Gate", "value": "G12"}],
                "auxiliaryFields": [{"key": "seat", "label": "Seat", "value": "4A"}],
                "backFields": [{"key": "terms", "label": "Terms", "value": "Non-transferable"}]
              },
              "barcodes": [
                {
                  "message": "M1CARSON/NUBS E12345 SFONRT AA 0402",
                  "format": "PKBarcodeFormatPDF417",
                  "altText": "E12345"
                }
              ]
            }
        """.trimIndent()
        val archive = buildZip(listOf("pass.json" to passJson.toByteArray(StandardCharsets.UTF_8)))
        val result = WalletPkpassParser.parse(archive, id = "pk-1", addedAtMs = 1234L)
        assertTrue(result is PkpassParseResult.Ok)
        val record = (result as PkpassParseResult.Ok).record
        assertEquals(PassKind.BOARDING_PASS, record.kind)
        assertEquals("SFO to NRT", record.title)
        assertEquals("Alpha Air", record.organization)
        assertEquals("Alpha Air / Gate G12", record.subtitle)
        assertEquals(PassBarcodeFormat.PDF417, record.barcodeFormat)
        assertEquals("M1CARSON/NUBS E12345 SFONRT AA 0402", record.barcodeValue)
        assertEquals("E12345", record.altText)
        assertEquals("#0F172A", record.backgroundColor)
        assertEquals(1, record.headerFields.size)
        assertEquals(2, record.primaryFields.size)
        assertEquals(1, record.secondaryFields.size)
        assertEquals(1, record.auxiliaryFields.size)
        assertEquals(1, record.backFields.size)

        val transitJson = """
            {
              "organizationName": "Bay Transit",
              "description": "Clipper Pass",
              "boardingPass": {
                "transitType": "PKTransitTypeTrain",
                "primaryFields": [{"key": "pass", "label": "Zone", "value": "All Zones"}]
              },
              "barcode": {"message": "TRAIN-7712", "format": "PKBarcodeFormatAztec"}
            }
        """.trimIndent()
        val transitArchive = buildZip(listOf("pass.json" to transitJson.toByteArray(StandardCharsets.UTF_8)))
        val transitResult = WalletPkpassParser.parse(transitArchive, id = "pk-2", addedAtMs = 5678L)
        assertTrue(transitResult is PkpassParseResult.Ok)
        val transitRecord = (transitResult as PkpassParseResult.Ok).record
        assertEquals(PassKind.TRANSIT_PASS, transitRecord.kind)
        assertEquals(PassBarcodeFormat.AZTEC, transitRecord.barcodeFormat)
        assertEquals("TRAIN-7712", transitRecord.barcodeValue)
    }

    @Test
    fun pkpassParserRejectsZipSlipZipBombPanAndMalformedArchives() {
        val zipSlip = buildZip(
            listOf(
                "../escape.txt" to "bad".toByteArray(StandardCharsets.UTF_8),
                "pass.json" to """{"description":"Test"}""".toByteArray(StandardCharsets.UTF_8),
            ),
        )
        assertTrue(WalletPkpassParser.parse(zipSlip, "id-1", 1L) is PkpassParseResult.Invalid)

        val hugeZeros = ByteArray(WalletPkpassParser.MAX_TOTAL_UNCOMPRESSED_BYTES + 65_536)
        val zipBomb = buildZip(
            listOf(
                "pass.json" to """{"description":"Bomb"}""".toByteArray(StandardCharsets.UTF_8),
                "filler.bin" to hugeZeros,
            ),
        )
        assertTrue(zipBomb.size < WalletPkpassParser.MAX_ARCHIVE_BYTES)
        val bombResult = WalletPkpassParser.parse(zipBomb, "id-2", 1L)
        assertTrue(bombResult is PkpassParseResult.Invalid)

        val panPassJson = """
            {
              "organizationName": "BadCard",
              "description": "Credit",
              "storeCard": {},
              "barcodes": [{"message": "${"4111" + "1111" + "1111" + "1111"}", "format": "PKBarcodeFormatCode128"}]
            }
        """.trimIndent()
        val panArchive = buildZip(listOf("pass.json" to panPassJson.toByteArray(StandardCharsets.UTF_8)))
        assertTrue(WalletPkpassParser.parse(panArchive, "id-3", 1L) is PkpassParseResult.PanRejected)

        val missingPassJson = buildZip(listOf("manifest.json" to "{}".toByteArray(StandardCharsets.UTF_8)))
        assertTrue(WalletPkpassParser.parse(missingPassJson, "id-4", 1L) is PkpassParseResult.Invalid)

        assertTrue(WalletPkpassParser.parse("not-a-zip".toByteArray(), "id-5", 1L) is PkpassParseResult.Invalid)

        val tooManyEntries = (1..65).map { idx -> "file$idx.txt" to "a".toByteArray() }
        assertTrue(WalletPkpassParser.parse(buildZip(tooManyEntries), "id-6", 1L) is PkpassParseResult.Invalid)

        assertNull(WalletPkpassParser.readBoundedBytes(ByteArrayInputStream(ByteArray(128)), maxBytes = 64))
        assertEquals(32, WalletPkpassParser.readBoundedBytes(ByteArrayInputStream(ByteArray(32)), maxBytes = 64)?.size)
    }

    private fun decodeVectorRoundTrip(
        vector: BarcodeVector,
        expectedFormat: BarcodeFormat,
        scale: Int = 4,
    ): String {
        val marginPx = 16
        val imgW = ceil(vector.width * scale).toInt() + marginPx * 2
        val imgH = ceil(vector.height * scale).toInt() + marginPx * 2
        val pixels = IntArray(imgW * imgH) { -1 }
        for (rect in vector.rects) {
            val left = (marginPx + (rect.x * scale).toInt()).coerceIn(0, imgW)
            val right = (marginPx + ceil((rect.x + rect.w) * scale).toInt()).coerceIn(left, imgW)
            val top = (marginPx + (rect.y * scale).toInt()).coerceIn(0, imgH)
            val bottom = (marginPx + ceil((rect.y + rect.h) * scale).toInt()).coerceIn(top, imgH)
            for (y in top until bottom) {
                val rowOffset = y * imgW
                for (x in left until right) {
                    pixels[rowOffset + x] = 0xFF000000.toInt()
                }
            }
        }
        val source = RGBLuminanceSource(imgW, imgH, pixels)
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java).apply {
            put(DecodeHintType.POSSIBLE_FORMATS, listOf(expectedFormat))
            put(DecodeHintType.TRY_HARDER, true)
            put(DecodeHintType.CHARACTER_SET, "UTF-8")
        }
        val result = MultiFormatReader().decode(bitmap, hints)
        assertEquals(expectedFormat, result.barcodeFormat)
        return result.text
    }

    @Test
    fun barcodeEncodersRoundTripDecodeAccuratelyForAllSupportedFormatsAndRejectInvalidInput() {
        val qrPayload = "ALPHA-PASS-9912"
        val qr = requireNotNull(WalletPassBarcodes.encode(PassBarcodeFormat.QR, qrPayload))
        assertTrue(qr.isSquare)
        assertEquals(qrPayload, decodeVectorRoundTrip(qr, BarcodeFormat.QR_CODE))

        val longQrPayload = "M1CARSON/NUBS E12345 SFONRT AA 0402 180Y004A0012 147>5180OO6180BAA 2A0161234567890 1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val longQr = requireNotNull(WalletPassBarcodes.encode(PassBarcodeFormat.QR, longQrPayload))
        assertEquals(longQrPayload, decodeVectorRoundTrip(longQr, BarcodeFormat.QR_CODE))

        val code128Payload = "MEMBER-4412"
        val code128 = requireNotNull(WalletPassBarcodes.encode(PassBarcodeFormat.CODE128, code128Payload))
        assertFalse(code128.isSquare)
        assertEquals(code128Payload, decodeVectorRoundTrip(code128, BarcodeFormat.CODE_128))
        assertNull(WalletPassBarcodes.encode(PassBarcodeFormat.CODE128, "bad\nline"))

        val pdf417Payload = "M1CARSON/NUBS E12345 SFONRT AA 0402"
        val pdf417 = requireNotNull(WalletPassBarcodes.encode(PassBarcodeFormat.PDF417, pdf417Payload))
        assertFalse(pdf417.isSquare)
        assertEquals(pdf417Payload, decodeVectorRoundTrip(pdf417, BarcodeFormat.PDF_417, scale = 3))

        val aztecPayload = "TICKET-ROW-A-SEAT-1"
        val aztec = requireNotNull(WalletPassBarcodes.encode(PassBarcodeFormat.AZTEC, aztecPayload))
        assertTrue(aztec.isSquare)
        assertEquals(aztecPayload, decodeVectorRoundTrip(aztec, BarcodeFormat.AZTEC))
        assertNull(WalletPassBarcodes.encode(PassBarcodeFormat.NONE, "anything"))
    }

    @Test
    fun unknownPkpassBarcodeFormatMapsToNoneAndBankRoutingTargetsAlphaBrowser() {
        assertEquals(PassBarcodeFormat.NONE, PassBarcodeFormat.fromPkpassFormat("PKBarcodeFormatUnknown"))
        assertEquals(PassBarcodeFormat.NONE, PassBarcodeFormat.fromPkpassFormat(""))
        assertEquals(PassBarcodeFormat.NONE, PassBarcodeFormat.fromPkpassFormat(null))
        assertEquals(PassBarcodeFormat.QR, PassBarcodeFormat.fromPkpassFormat("PKBarcodeFormatQR"))

        val unknownBarcodeJson = """
            {
              "organizationName": "Metro",
              "description": "Single Barcode Pass",
              "generic": {},
              "barcodes": [{"message": "RAW-991", "format": "PKBarcodeFormatUnsupported"}]
            }
        """.trimIndent()
        val archive = buildZip(listOf("pass.json" to unknownBarcodeJson.toByteArray(StandardCharsets.UTF_8)))
        val parsed = WalletPkpassParser.parse(archive, "pk-unknown", 99L)
        assertTrue(parsed is PkpassParseResult.Ok)
        val record = (parsed as PkpassParseResult.Ok).record
        assertEquals(PassBarcodeFormat.NONE, record.barcodeFormat)
        assertFalse(record.hasBarcode)

        val resolved = requireNotNull(WalletBankLinkRouting.resolve("app.mercury.com"))
        assertEquals("https://app.mercury.com", resolved.url)
        assertEquals("app.mercury.com", resolved.host)
        assertEquals(WalletBankLinkRouting.ALPHA_BROWSER_PACKAGE, resolved.preferredBrowserPackage)
        assertNull(WalletBankLinkRouting.resolve("http://app.mercury.com"))
        assertNull(WalletBankLinkRouting.resolve("javascript:alert(1)"))
    }

    @Test
    fun fileRepositoryLimitRejectsOversizedSavePreservesExistingFileAndSurfacesStoreError() = runTest {
        val dir = Files.createTempDirectory("wallet-passes-limit-test").toFile()
        try {
            val file = File(dir, "passes.json")
            val repo = FileWalletPassRepository(file = file, maxStoreFileBytes = 700)
            val store = newStore(repo = repo)

            val first = store.addManualPass(
                ManualPassDraft(
                    kind = PassKind.LOYALTY_CARD,
                    title = "Blue Bottle",
                    organization = "Blue Bottle",
                    barcodeFormat = PassBarcodeFormat.CODE128,
                    barcodeValue = "BB-1001",
                ),
            )
            assertTrue(first is PassSaveResult.Saved)
            assertEquals(1, store.uiState.value.passes.size)
            val originalContent = file.readText(StandardCharsets.UTF_8)
            assertTrue(originalContent.contains("Blue Bottle"))

            val oversized = store.addManualPass(
                ManualPassDraft(
                    kind = PassKind.EVENT_TICKET,
                    title = "Conference Pass",
                    notes = "A".repeat(480),
                ),
            )
            assertTrue(oversized is PassSaveResult.Rejected)
            assertEquals(1, store.uiState.value.passes.size)
            assertNotNull(store.uiState.value.passErrorMessage)
            assertEquals(originalContent, file.readText(StandardCharsets.UTF_8))
            assertFalse(File(dir, "passes.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unreadablePassStoreIsNeverOverwrittenByALaterAdd() = runTest {
        val dir = Files.createTempDirectory("wallet-passes-corrupt-test").toFile()
        try {
            val file = File(dir, "passes.json")
            val corrupt = """[{"id":"keep","kind":"LoyaltyCard","title":"Cafe","barcodeFormat":"Code128","barcodeValue":"CAFE-1"},{"id":"keep","kind":"LoyaltyCard","title":"Dup"}]"""
            file.writeText(corrupt, StandardCharsets.UTF_8)
            val store = newStore(repo = FileWalletPassRepository(file))

            store.loadPasses()
            assertEquals(WalletStore.PASS_STORE_UNREADABLE_MESSAGE, store.uiState.value.passErrorMessage)

            val added = store.addManualPass(
                ManualPassDraft(
                    kind = PassKind.LOYALTY_CARD,
                    title = "Blue Bottle",
                    barcodeFormat = PassBarcodeFormat.CODE128,
                    barcodeValue = "BB-1001",
                ),
            )
            assertEquals(PassSaveResult.Rejected(WalletStore.PASS_STORE_UNREADABLE_MESSAGE), added)
            assertTrue(store.uiState.value.passes.isEmpty())
            assertEquals(corrupt, file.readText(StandardCharsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    // spec/app/wallet/passes.md, "Story: Add or import a pass while rejecting raw payment card numbers"
    @Test
    fun displayTextCutAtItsLimitIsSavedAndReadBack() = runTest {
        val dir = Files.createTempDirectory("wallet-passes-limit-test").toFile()
        try {
            val file = File(dir, "passes.json")
            val store = newStore(repo = FileWalletPassRepository(file))
            val raw = """{"organizationName":"${"o".repeat(99)} hall","logoText":"${"t".repeat(119)}🎟","serialNumber":"${"s".repeat(79)} end",""" +
                """"eventTicket":{"secondaryFields":[{"key":"loc","value":"${"v".repeat(200)}"}]},""" +
                """"barcode":{"format":"PKBarcodeFormatQR","message":"T-1","altText":"${"a".repeat(119)} end"}}"""
            assertTrue(store.importPkpass(buildZip(listOf("pass.json" to raw.toByteArray()))) is PassSaveResult.Saved)
            assertTrue(store.addBankLink("b".repeat(120), "https://app.mercury.com") is PassSaveResult.Saved)
            assertTrue(store.addManualPass(ManualPassDraft(title = "m".repeat(119) + "🎟")) is PassSaveResult.Saved)
            val saved = FileWalletPassRepository(file).load()
            assertEquals(store.uiState.value.passes, saved)
            assertEquals(listOf("t".repeat(119), "b".repeat(120), "m".repeat(119)), saved.map { it.title })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jsonCodecAndFileRepositoryPersistSafelyAndSanitizeCorruptEntries() = runTest {
        val dir = Files.createTempDirectory("wallet-passes-test").toFile()
        try {
            val file = File(dir, "passes.json")
            val repo = FileWalletPassRepository(file)
            val pass = WalletPassRecord(
                id = "p-1",
                kind = PassKind.EVENT_TICKET,
                title = "Keynote \"Live\"\nHall A",
                organization = "Alpha Conf",
                subtitle = "Row A / Seat 1",
                barcodeFormat = PassBarcodeFormat.QR,
                barcodeValue = "TICKET-2026-A1",
                backgroundColor = "#112233",
                primaryFields = listOf(PassField("seat", "Seat", "A1")),
                notes = "Doors open at 09:00",
                pinned = true,
                archived = false,
                addedAtMs = 1_765_000_000_000L,
            )
            val bank = WalletPassRecord(
                id = "b-1",
                kind = PassKind.BANK_LINK,
                title = "Mercury",
                organization = "Mercury",
                subtitle = "app.mercury.com",
                bankUrl = "https://app.mercury.com",
                addedAtMs = 1_765_000_000_100L,
            )
            repo.save(listOf(pass, bank))
            val reloaded = repo.load()
            assertEquals(2, reloaded.size)
            assertEquals(pass, reloaded[0])
            assertEquals(bank, reloaded[1])

            file.writeText("{not valid json")
            assertTrue(runCatching { repo.load() }.exceptionOrNull() is PassStoreUnreadableException)

            val taintedJson = """
                [
                  {"id":"dup","kind":"LoyaltyCard","title":"Cafe","barcodeFormat":"Code128","barcodeValue":"CAFE-1","pinned":true,"archived":true},
                  {"id":"dup","kind":"LoyaltyCard","title":"Duplicate","barcodeFormat":"NoBarcode"},
                  {"id":"pan","kind":"LoyaltyCard","title":"Bad","barcodeFormat":"Code128","barcodeValue":"${"4111" + "1111" + "1111" + "1111"}"},
                  {"id":"badbank","kind":"BankLink","title":"BadBank","bankUrl":"http://insecure.example.com"}
                ]
            """.trimIndent()
            assertNull(WalletPassJsonCodec.decodePasses(taintedJson))
            val archivedPinned = WalletPassJsonCodec.decodePasses(
                """[{"id":"cafe","kind":"LoyaltyCard","title":"Cafe","barcodeFormat":"Code128","barcodeValue":"CAFE-1","pinned":true,"archived":true}]""",
            )!!.single()
            assertTrue(archivedPinned.archived)
            assertFalse(archivedPinned.pinned)
        } finally {
            dir.deleteRecursively()
        }
    }

    private class GatedWalletPassRepository(initial: List<WalletPassRecord>) : WalletPassRepository {
        val loadGate = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        var stored: List<WalletPassRecord> = initial

        override suspend fun load(): List<WalletPassRecord> {
            loadGate.await()
            return stored
        }

        override suspend fun save(passes: List<WalletPassRecord>) {
            saveGate.await()
            stored = passes
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun walletStoreKeepsStoredPassesWhenMutationsRaceTheFirstLoadAndEachOther() = runTest {
        val existing = listOf(
            WalletPassRecord(id = "pass-a", kind = PassKind.MEMBERSHIP_CARD, title = "Library card", addedAtMs = 1L),
            WalletPassRecord(id = "pass-b", kind = PassKind.MEMBERSHIP_CARD, title = "Gym", addedAtMs = 2L),
        )
        val repo = GatedWalletPassRepository(existing)
        val store = newStore(repo = repo)

        launch { store.loadPasses() }
        val added = async { store.addManualPass(ManualPassDraft(kind = PassKind.MEMBERSHIP_CARD, title = "Museum")) }
        launch { store.togglePinPass("pass-a") }
        launch { store.deletePass("pass-b") }
        runCurrent()
        assertTrue(store.uiState.value.passes.isEmpty())

        repo.loadGate.complete(Unit)
        repo.saveGate.complete(Unit)
        val saved = added.await()
        runCurrent()

        assertTrue(saved is PassSaveResult.Saved)
        val expected = listOf("pass-a" to true, (saved as PassSaveResult.Saved).pass.id to false)
        assertEquals(expected, store.uiState.value.passes.map { it.id to it.pinned })
        assertEquals(expected, repo.stored.map { it.id to it.pinned })
    }

    @Test
    fun walletStoreManagesFullPassesLifecycleBrightnessPrivacyAndAgentOpen() = runTest {
        val repo = InMemoryWalletPassRepository()
        val store = newStore(repo = repo)

        store.openAddPassSheet(AddPassMode.MANUAL)
        assertEquals(WalletSectionTab.PASSES, store.uiState.value.activeTab)
        assertEquals(WalletSheet.ADD_PASS, store.uiState.value.activeSheet)
        assertTrue(WalletContextBuilder.fromState(store.uiState.value).sensitive)

        val panAttempt = store.addManualPass(
            ManualPassDraft(
                kind = PassKind.LOYALTY_CARD,
                title = "Card",
                barcodeFormat = PassBarcodeFormat.CODE128,
                barcodeValue = "4111" + "1111" + "1111" + "1111",
            ),
        )
        assertTrue(panAttempt is PassSaveResult.Rejected && panAttempt.isPanRejection)
        assertTrue(store.uiState.value.passes.isEmpty())

        val added = store.addManualPass(
            ManualPassDraft(
                kind = PassKind.LOYALTY_CARD,
                title = "Blue Bottle",
                organization = "Blue Bottle Coffee",
                subtitle = "Member 4412",
                barcodeFormat = PassBarcodeFormat.CODE128,
                barcodeValue = "BB-4412-99",
                detailLabel = "Points",
                detailValue = "2,450",
            ),
        )
        assertTrue(added is PassSaveResult.Saved)
        val passId = (added as PassSaveResult.Saved).pass.id
        assertEquals(1, store.uiState.value.passes.size)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        assertEquals(1, repo.load().size)

        store.selectPass(passId)
        assertEquals(WalletSheet.PASS_DETAIL, store.uiState.value.activeSheet)
        assertTrue(store.uiState.value.passBrightnessBoosted)
        val detailContext = WalletContextBuilder.fromState(store.uiState.value)
        assertTrue(detailContext.sensitive)
        assertEquals("/wallet/pass-detail", detailContext.route)

        store.togglePassBrightness()
        assertFalse(store.uiState.value.passBrightnessBoosted)
        store.togglePassBrightness()
        assertTrue(store.uiState.value.passBrightnessBoosted)

        store.togglePinPass(passId)
        assertTrue(store.uiState.value.selectedPass!!.pinned)

        store.toggleArchivePass(passId)
        assertTrue(store.uiState.value.selectedPass!!.archived)
        assertFalse(store.uiState.value.selectedPass!!.pinned)

        store.selectTab(WalletSectionTab.CRYPTO)
        assertEquals(WalletSectionTab.CRYPTO, store.uiState.value.activeTab)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        assertFalse(store.uiState.value.passBrightnessBoosted)

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val verified = VerifiedAgentOpen(
            uri = "alpha://wallet/passes",
            claimId = "w-pass-1",
            ticket = 1,
            nonce = "n-pass-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err ->
                replies.add(switched to err)
            },
        )
        assertTrue(WalletAgentOpenHandler.apply(store, verified))
        assertEquals(WalletSectionTab.PASSES, store.uiState.value.activeTab)
        assertEquals(true to null, replies.single())

        val bankRes = store.addBankLink("Mercury", "https://app.mercury.com", "#3b4252")
        assertTrue(bankRes is PassSaveResult.Saved)
        val bankId = (bankRes as PassSaveResult.Saved).pass.id
        store.selectPass(bankId)
        assertFalse(store.uiState.value.passBrightnessBoosted)

        store.deletePass(bankId)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        assertNull(store.uiState.value.selectedPass)
        assertEquals(1, store.uiState.value.passes.size)
        assertEquals(1, repo.load().size)

        val secondStore = newStore(repo = repo)
        secondStore.loadPasses()
        assertEquals(1, secondStore.uiState.value.passes.size)
        assertEquals(passId, secondStore.uiState.value.passes.single().id)
    }

    @Test
    fun passKindAndBarcodeFormatMatchSpecEnumsAndMapAlternatePkpassStyles() {
        assertEquals(
            setOf("BoardingPass", "EventTicket", "LoyaltyCard", "MembershipCard", "TransitPass", "BankLink"),
            PassKind.entries.map { it.wireName }.toSet(),
        )
        assertEquals(6, PassKind.entries.size)
        assertEquals(
            setOf(
                PassKind.BOARDING_PASS,
                PassKind.EVENT_TICKET,
                PassKind.LOYALTY_CARD,
                PassKind.MEMBERSHIP_CARD,
                PassKind.TRANSIT_PASS,
            ),
            PassKind.manualKinds.toSet(),
        )
        assertNull(PassKind.fromWire("Coupon"))
        assertNull(PassKind.fromWire("Generic"))

        assertEquals(
            setOf("NoBarcode", "Qr", "Pdf417", "Aztec", "Code128"),
            PassBarcodeFormat.entries.map { it.wireName }.toSet(),
        )
        assertEquals(5, PassBarcodeFormat.entries.size)
        assertEquals(PassBarcodeFormat.entries.toSet(), PassBarcodeFormat.selectableFormats.toSet())
        assertNull(PassBarcodeFormat.fromWire("Ean13"))

        val couponJson = """
            {
              "organizationName": "Roastery",
              "description": "Free Espresso",
              "coupon": {
                "primaryFields": [{"key": "offer", "label": "Offer", "value": "100% Off"}]
              }
            }
        """.trimIndent()
        val couponParsed = WalletPkpassParser.parse(
            buildZip(listOf("pass.json" to couponJson.toByteArray(StandardCharsets.UTF_8))),
            id = "pk-coupon",
            addedAtMs = 10L,
        )
        assertTrue(couponParsed is PkpassParseResult.Ok)
        assertEquals(PassKind.LOYALTY_CARD, (couponParsed as PkpassParseResult.Ok).record.kind)

        val genericJson = """
            {
              "organizationName": "City Library",
              "description": "Member Card",
              "generic": {}
            }
        """.trimIndent()
        val genericParsed = WalletPkpassParser.parse(
            buildZip(listOf("pass.json" to genericJson.toByteArray(StandardCharsets.UTF_8))),
            id = "pk-generic",
            addedAtMs = 11L,
        )
        assertTrue(genericParsed is PkpassParseResult.Ok)
        assertEquals(PassKind.MEMBERSHIP_CARD, (genericParsed as PkpassParseResult.Ok).record.kind)

        val emptyBarcode = WalletPassJsonCodec.decodePasses(
            """[{"id":"old-1","kind":"LoyaltyCard","title":"Market","barcodeFormat":"Ean13","barcodeValue":"4006381333931"}]""",
        )!!.single()
        assertEquals(PassBarcodeFormat.NONE, emptyBarcode.barcodeFormat)
        assertFalse(emptyBarcode.hasBarcode)
    }

    @Test
    fun selectPassEnforcesPassesTabAndNonDuplicateSelectionGuards() = runTest {
        val repo = InMemoryWalletPassRepository()
        val store = newStore(repo = repo)

        val saved = store.addManualPass(
            ManualPassDraft(
                kind = PassKind.EVENT_TICKET,
                title = "Keynote Pass",
                barcodeFormat = PassBarcodeFormat.QR,
                barcodeValue = "KEYNOTE-01",
            ),
        )
        assertTrue(saved is PassSaveResult.Saved)
        val passId = (saved as PassSaveResult.Saved).pass.id

        store.selectTab(WalletSectionTab.CRYPTO)
        assertEquals(WalletSectionTab.CRYPTO, store.uiState.value.activeTab)

        store.selectPass(passId)
        assertEquals(WalletSectionTab.CRYPTO, store.uiState.value.activeTab)
        assertNull(store.uiState.value.selectedPassId)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
        assertFalse(store.uiState.value.passBrightnessBoosted)

        store.selectTab(WalletSectionTab.PASSES)
        store.selectPass(passId)
        assertEquals(passId, store.uiState.value.selectedPassId)
        assertEquals(WalletSheet.PASS_DETAIL, store.uiState.value.activeSheet)
        assertTrue(store.uiState.value.passBrightnessBoosted)

        store.togglePassBrightness()
        val shown = store.uiState.value
        val writes = mutableListOf<String>()
        store.copyShown(shown, "OTHER", { true }) { writes.add(it) }
        store.copyShown(shown, "KEYNOTE-01", { true }) { writes.add(it) }
        assertEquals(listOf("KEYNOTE-01"), writes)
        assertFalse(store.uiState.value.passBrightnessBoosted)
        assertEquals(WalletCopy.COPIED, store.uiState.value.copyStatus)

        store.selectPass(passId)
        assertEquals(passId, store.uiState.value.selectedPassId)
        assertEquals(WalletSheet.PASS_DETAIL, store.uiState.value.activeSheet)
        assertFalse(store.uiState.value.passBrightnessBoosted)
        assertEquals(WalletCopy.COPIED, store.uiState.value.copyStatus)

        store.selectPass("non-existent-id")
        assertEquals(passId, store.uiState.value.selectedPassId)
        assertFalse(store.uiState.value.passBrightnessBoosted)
        store.hideReceive()
        assertEquals(WalletSheet.PASS_DETAIL, store.uiState.value.activeSheet)
        store.copyShown(store.uiState.value, "KEYNOTE-01", { true }) { false }
        assertEquals(WalletCopy.FAILED, store.uiState.value.copyStatus)
        store.closeSheet()
        store.selectPass(passId)
        store.copyShown(shown, "KEYNOTE-01", { true }) { writes.add(it) }
        assertEquals(listOf("KEYNOTE-01"), writes)
        assertEquals(WalletCopy.READY, store.uiState.value.copyStatus)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun importPkpassResetsImportingFlagOnCancellationDuringPersist() = runTest {
        val passJson = """
            {
              "organizationName": "Alpha Rail",
              "description": "Commuter Pass",
              "boardingPass": {
                "transitType": "PKTransitTypeTrain"
              },
              "barcodes": [{"message": "RAIL-42", "format": "PKBarcodeFormatQR"}]
            }
        """.trimIndent()
        val archive = buildZip(listOf("pass.json" to passJson.toByteArray(StandardCharsets.UTF_8)))

        val gatedRepo = GatedWalletPassRepository(emptyList())
        gatedRepo.loadGate.complete(Unit)
        val store = newStore(repo = gatedRepo)

        val importJob = launch { store.importPkpass(archive) }
        runCurrent()
        assertTrue(store.uiState.value.isImportingPass)

        importJob.cancelAndJoin()
        assertFalse(store.uiState.value.isImportingPass)
        assertTrue(store.uiState.value.passes.isEmpty())

        val throwingRepo = object : WalletPassRepository {
            override suspend fun load(): List<WalletPassRecord> = emptyList()
            override suspend fun save(passes: List<WalletPassRecord>) {
                throw CancellationException("persist cancelled")
            }
        }
        val throwingStore = newStore(repo = throwingRepo)
        var caughtCancellation = false
        try {
            throwingStore.importPkpass(archive)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
        assertFalse(throwingStore.uiState.value.isImportingPass)
        assertTrue(throwingStore.uiState.value.passes.isEmpty())
    }

    private fun session(digit: Char, epoch: Long = 5L) = requireNotNull(
        ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"${digit.toString().repeat(64)}"}"""),
    )

    @Test
    fun pickerResultIsOneUseAndRequiresSameOwnerBindingAndVisit() {
        val owner = session('a')
        val picker = PassPicker()
        assertTrue(picker.begin(owner, 1L))
        assertFalse(picker.begin(session('b'), 1L))
        assertNull(picker.take(session('b'), 1L))
        assertTrue(picker.begin(owner, 1L))
        assertNull(picker.take(session('a'), 1L))
        assertTrue(picker.begin(owner, 1L))
        assertNull(picker.take(owner, 2L))
        assertTrue(picker.begin(owner, 2L))
        assertEquals(2L, picker.take(owner, 2L))
        assertNull(picker.take(owner, 2L))
    }

    @Test
    fun changedOwnerCannotCommitOrSeeOldPassesAndReturningOwnerRecoversThem() = runTest {
        val dir = Files.createTempDirectory("wallet-owners").toFile()
        try {
            val unscopedFile = File(dir, "wallet_passes_v1.json").apply { writeText("unassigned") }
            val original = session('a')
            val active = MutableStateFlow<ResidentSession?>(original)
            val first = FileWalletPassRepository.forOwner(dir, original, active)
            val saved = WalletPassRecord("pass-a", PassKind.LOYALTY_CARD, "Club A")
            first.save(listOf(saved))
            val replacement = session('b')
            active.value = replacement
            val second = FileWalletPassRepository.forOwner(dir, replacement, active)
            assertTrue(second.load().isEmpty())
            assertTrue(runCatching { first.save(emptyList()) }.isFailure)
            assertTrue(runCatching { first.load() }.isFailure)
            second.save(listOf(saved.copy(id = "pass-b", title = "Club B")))
            active.value = null
            assertTrue(runCatching { second.load() }.isFailure)
            val renewed = session('a', epoch = 6L)
            active.value = renewed
            assertTrue(runCatching { first.save(emptyList()) }.isFailure)
            assertEquals(listOf(saved), FileWalletPassRepository.forOwner(dir, renewed, active).load())
            assertEquals("unassigned", unscopedFile.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun staleWindowAndCorruptionCannotReplaceNewerDiskSnapshot() = runTest {
        val dir = Files.createTempDirectory("wallet-stale").toFile()
        try {
            val file = File(dir, "passes.json")
            val first = newStore(FileWalletPassRepository(file))
            val second = newStore(FileWalletPassRepository(file))
            first.loadPasses()
            second.loadPasses()
            assertTrue(first.addManualPass(ManualPassDraft(title = "First")) is PassSaveResult.Saved)
            val secondDraft = ManualPassDraft(title = "Second")
            assertTrue(second.addManualPass(secondDraft) is PassSaveResult.Rejected)
            assertEquals("First", second.uiState.value.passes.single().title)
            assertTrue(second.addManualPass(secondDraft) is PassSaveResult.Saved)
            assertEquals(listOf("First", "Second"), FileWalletPassRepository(file).load().map { it.title })
            file.writeText("[]x")
            assertTrue(second.addManualPass(ManualPassDraft(title = "Later")) is PassSaveResult.Rejected)
            assertEquals("[]x", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun changedOwnershipDuringWritePreservesPriorBytes() = runTest {
        val dir = Files.createTempDirectory("wallet-late-owner").toFile()
        try {
            val file = File(dir, "passes.json")
            val record = WalletPassRecord("pass-a", PassKind.LOYALTY_CARD, "Club A")
            FileWalletPassRepository(file).save(listOf(record))
            var remaining = 2
            val repo = FileWalletPassRepository(file, ownerCurrent = { remaining-- > 0 })
            repo.load()
            assertTrue(runCatching { repo.save(emptyList()) }.isFailure)
            assertEquals(listOf(record), FileWalletPassRepository(file).load())
            assertFalse(File(dir, "passes.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun manualDraftAndPortalSurviveRotationAndCannotBeDiscardedByAgentRoute() = runTest {
        val store = newStore()
        store.openAddPassSheet()
        val editor = PassEditor(ManualPassDraft(title = "Travel", notes = "seat A"), "Local", "bank.example.com")
        store.updatePassEditor { editor }
        store.selectAddPassMode(AddPassMode.BANK)
        val visit = store.passVisit
        store.detachCrypto()
        store.refresh()
        assertEquals(visit, store.passVisit)
        assertEquals(editor, store.uiState.value.passEditor)
        assertEquals(AddPassMode.BANK, store.uiState.value.addPassMode)
        val handoff = VerifiedAgentOpen("alpha://wallet/passes", "claim", 1, null, null) { _, _, _, _ -> }
        assertFalse(WalletAgentOpenHandler.apply(store, handoff))
        assertEquals(editor, store.uiState.value.passEditor)
        store.closeSheet()
        store.openAddPassSheet()
        assertEquals(PassEditor(), store.uiState.value.passEditor)
        assertTrue(newStore().uiState.value.passEditor == PassEditor())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun duplicateAndDelayedSavesCannotCloseNextEditor() = runTest {
        val repo = GatedWalletPassRepository(emptyList())
        repo.loadGate.complete(Unit)
        val store = newStore(repo)
        store.openAddPassSheet()
        val visit = store.passVisit
        val save = launch {
            store.submitPass(visit, AddPassMode.MANUAL) { store.addManualPass(ManualPassDraft(title = "First")) }
        }
        runCurrent()
        assertTrue(store.uiState.value.isSavingPass)
        store.submitPass(visit, AddPassMode.MANUAL) { error("duplicate submission") }
        store.closeSheet()
        store.openAddPassSheet()
        store.submitPass(visit, AddPassMode.MANUAL) { error("old click replayed") }
        repo.saveGate.complete(Unit)
        save.join()
        assertEquals("First", repo.stored.single().title)
        assertFalse(store.uiState.value.isSavingPass)
        assertEquals(WalletSheet.ADD_PASS, store.uiState.value.activeSheet)
    }

    @Test
    fun importsRejectMalformedJsonAmbiguousStylesDirectoryDataAndOversizeCode() {
        fun parse(json: String) = WalletPkpassParser.parse(buildZip(listOf("pass.json" to json.toByteArray())), "i", 1L)
        assertTrue(parse("{}") is PkpassParseResult.Invalid)
        assertTrue(parse("""{"generic":{},"storeCard":{}}""") is PkpassParseResult.Invalid)
        assertTrue(parse("""{"generic":{},"generic":{}}""") is PkpassParseResult.Invalid)
        val code = "X".repeat(WalletPassSecurity.MAX_BARCODE_LENGTH + 1)
        val raw = """{"generic":{},"barcode":{"format":"PKBarcodeFormatQR","message":"$code"}}"""
        assertTrue(parse(raw) is PkpassParseResult.Invalid)
        val directoryData = buildZip(
            listOf("pass.json" to """{"generic":{}}""".toByteArray(), "assets/" to ByteArray(4096)),
        )
        assertTrue(WalletPkpassParser.parse(directoryData, "i", 1L) is PkpassParseResult.Invalid)
        val corrupt = """{"generic":{},"description":"x"}""".toByteArray().apply {
            this[indexOf('x'.code.toByte())] = 0xff.toByte()
        }
        assertTrue(WalletPkpassParser.parse(buildZip(listOf("pass.json" to corrupt)), "i", 1L) is PkpassParseResult.Invalid)
    }

    @Test
    fun importedBarcodePreservesSpaceAndPrefersSupportedFormatAndDismissedVisitDoesNothing() = runTest {
        val payload = "  A 123   "
        val raw = """{"generic":{},"barcodes":[{"message":"unknown"},{"format":"PKBarcodeFormatQR","message":"$payload"}]}"""
        val zip = buildZip(listOf("pass.json" to raw.toByteArray()))
        val store = newStore()
        store.openAddPassSheet(AddPassMode.IMPORT)
        val visit = store.passVisit
        store.closeSheet()
        assertTrue(store.importPkpass(zip, visit) is PassSaveResult.Rejected)
        assertTrue(store.uiState.value.passes.isEmpty())
        val result = store.importPkpass(zip) as PassSaveResult.Saved
        val json = WalletPassJsonCodec.encodePasses(listOf(result.pass))
        val record = requireNotNull(WalletPassJsonCodec.decodePasses(json)).single()
        assertEquals(PassBarcodeFormat.QR, record.barcodeFormat)
        assertEquals(payload, record.barcodeValue)
    }

    @Test
    fun rejectsCardDataInFieldsAndNonPublicOrObscuredBankUrls() = runTest {
        val digits = "4111" + "1111" + "1111" + "1111"
        val store = newStore()
        for (note in listOf("CVV: 123", "cvc2 = 987", "security code 1234", "４１１１  １１１１-１１１１–１１１１", "$digits 123")) {
            val result = store.addManualPass(ManualPassDraft(title = "Card", notes = note))
            assertTrue(result is PassSaveResult.Rejected && result.isPanRejection)
        }
        val record = WalletPassRecord("ticket", PassKind.EVENT_TICKET, "Event")
        assertTrue(WalletPassSecurity.containsPaymentCardData(record.copy(relevantDate = digits)))
        assertTrue(WalletPassSecurity.containsPaymentCardData(record.copy(backFields = listOf(PassField(digits, "", "ok")))))
        for (url in listOf(
            "https://127.0.0.1", "https://bank.local", "https://@bank.example.com",
            "https://bank.example.com?cvv=%31%32%33", "https://bank.example.com:99999",
            "https://bank.example.com/%0a", "https://bank.example.com/%34" + digits.drop(1),
        )) assertNull(WalletBankLinkRouting.resolve(url))
        assertTrue(store.uiState.value.passes.isEmpty())
    }

    @Test
    fun directActionsProtectPassDataAndOnlyModifyBlankManualFields() = runTest {
        val store = newStore()
        val frames = WalletScreenFrames()
        val actions = ScreenActions<Any, WalletScreenFrame> { frames.surface(store, it) }
        val caller = Any()
        val visible = setOf("Crypto", "Passes & Cards", "Add pass", "Close pass", "Close add pass", "Event ticket", "Pass title", "Issuer", "Subtitle")
        fun current() = frames.capture(store.uiState.value, visible)
        fun offer() = actions.offer(caller, current())
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press): Boolean? {
            val target = requireNotNull(offer()).targets.single { it.label == label }
            return actions.perform(caller, current(), target.id, input)
        }
        store.selectTab(WalletSectionTab.PASSES)
        val tabs = setOf("Crypto", "Passes & Cards")
        val clipped = requireNotNull(actions.offer(caller, frames.capture(store.uiState.value, tabs)))
        assertEquals("Crypto", clipped.targets.single().label)
        val opening = async(start = CoroutineStart.UNDISPATCHED) { act("Add pass") }
        assertFalse(opening.isCompleted)
        assertTrue(requireNotNull(offer()).targets.any { it.label == "Close add pass" })
        assertEquals(true, opening.await())
        assertEquals(true, act("Event ticket"))
        assertFalse(requireNotNull(offer()).targets.any { it.label == "Close add pass" })
        assertEquals(false, act("Pass title", ScreenInput.Fill("CVV 122")))
        assertEquals(true, act("Pass title", ScreenInput.Fill("Evening show")))
        val labels = requireNotNull(offer()).targets.map { it.label }
        assertEquals(listOf("Issuer", "Subtitle"), labels)
        store.updatePassEditor { it.copy(manual = it.manual.copy(barcodeValue = "private")) }
        assertNull(offer())
        val pass = (store.addManualPass(store.uiState.value.passEditor.manual) as PassSaveResult.Saved).pass
        store.selectPass(pass.id)
        val close = requireNotNull(offer()).targets.single()
        assertEquals("Close pass", close.label)
        store.closeSheet()
        store.selectPass(pass.id)
        assertEquals(false, actions.perform(caller, current(), close.id, ScreenInput.Press))
        assertEquals(true, act("Close pass"))
        assertFalse(store.uiState.value.passBrightnessBoosted)
        assertEquals(WalletSheet.NONE, store.uiState.value.activeSheet)
    }
}
