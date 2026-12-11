package ai.alphacompute.nativeapp.wallet

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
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
        val transport = ResilientAlphaAgentTransport(probe = broker)
        val api = BinderWalletApiClient(probe = broker, transport = transport)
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
    fun pkpassParserExtractsBoardingPassAndTransitAndLegacyBarcode() {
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

    @Test
    fun barcodeEncodersGenerateVectorsForAllSupportedFormatsAndRejectInvalidInput() {
        val qr = WalletPassBarcodes.encode(PassBarcodeFormat.QR, "ALPHA-PASS-9912")
        assertNotNull(qr)
        assertTrue(qr!!.isSquare)
        assertTrue(qr.rects.isNotEmpty())

        val code128 = WalletPassBarcodes.encode(PassBarcodeFormat.CODE128, "MEMBER-4412")
        assertNotNull(code128)
        assertFalse(code128!!.isSquare)
        assertTrue(code128.width > 100f)
        assertTrue(code128.rects.isNotEmpty())
        assertNull(WalletPassBarcodes.encode(PassBarcodeFormat.CODE128, "bad\nline"))

        val pdf417 = WalletPassBarcodes.encode(PassBarcodeFormat.PDF417, "M1CARSON/NUBS SFO NRT")
        assertNotNull(pdf417)
        assertFalse(pdf417!!.isSquare)
        assertTrue(pdf417.rects.isNotEmpty())

        val aztec = WalletPassBarcodes.encode(PassBarcodeFormat.AZTEC, "TICKET-ROW-A-SEAT-1")
        assertNotNull(aztec)
        assertTrue(aztec!!.isSquare)
        assertTrue(aztec.rects.isNotEmpty())

        val eanCheck = WalletPassBarcodes.computeEan13CheckDigit("400638133393")
        assertEquals(1, eanCheck)
        val ean13Valid = WalletPassBarcodes.encode(PassBarcodeFormat.EAN13, "4006381333931")
        assertNotNull(ean13Valid)
        assertEquals(113f, ean13Valid!!.width, 0.01f)
        assertNotNull(WalletPassBarcodes.encode(PassBarcodeFormat.EAN13, "400638133393"))
        assertNull(WalletPassBarcodes.encode(PassBarcodeFormat.EAN13, "4006381333939"))
        assertNull(WalletPassBarcodes.encode(PassBarcodeFormat.EAN13, "not-digits"))
        assertNull(WalletPassBarcodes.encode(PassBarcodeFormat.NONE, "anything"))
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
            assertTrue(repo.load().isEmpty())

            val taintedJson = """
                [
                  {"id":"dup","kind":"LoyaltyCard","title":"Cafe","barcodeFormat":"Code128","barcodeValue":"CAFE-1","pinned":true,"archived":true},
                  {"id":"dup","kind":"LoyaltyCard","title":"Duplicate","barcodeFormat":"NoBarcode"},
                  {"id":"pan","kind":"LoyaltyCard","title":"Bad","barcodeFormat":"Code128","barcodeValue":"${"4111" + "1111" + "1111" + "1111"}"},
                  {"id":"badbank","kind":"BankLink","title":"BadBank","bankUrl":"http://insecure.example.com"}
                ]
            """.trimIndent()
            val sanitized = WalletPassJsonCodec.decodePasses(taintedJson)
            assertEquals(1, sanitized.size)
            assertEquals("dup", sanitized[0].id)
            assertTrue(sanitized[0].archived)
            assertFalse(sanitized[0].pinned)
        } finally {
            dir.deleteRecursively()
        }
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
}
