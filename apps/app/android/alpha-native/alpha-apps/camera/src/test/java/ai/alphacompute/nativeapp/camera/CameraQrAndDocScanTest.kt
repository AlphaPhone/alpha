package ai.alphacompute.nativeapp.camera

import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraQrAndDocScanTest {
    @Test
    fun qrDecoderRoundTripsRealQrCodeAndBarcodeFromLumaPlane() {
        val decoder = QrBarcodeDecoder()
        val qrMatrix = MultiFormatWriter().encode(
            "https://alphacompute.ai/next",
            BarcodeFormat.QR_CODE,
            240,
            240,
        )
        val qrLuma = ByteArray(qrMatrix.width * qrMatrix.height) { idx ->
            val x = idx % qrMatrix.width
            val y = idx / qrMatrix.width
            if (qrMatrix.get(x, y)) 16.toByte() else 240.toByte()
        }
        val decodedQr = decoder.decodeLumaPlane(qrLuma, qrMatrix.width, qrMatrix.height)
        assertNotNull(decodedQr)
        assertEquals("https://alphacompute.ai/next", decodedQr!!.text)
        assertEquals("QR_CODE", decodedQr.format)

        val code128Matrix = MultiFormatWriter().encode(
            "ALPHA-2026-SCAN",
            BarcodeFormat.CODE_128,
            320,
            120,
        )
        val barLuma = ByteArray(code128Matrix.width * code128Matrix.height) { idx ->
            val x = idx % code128Matrix.width
            val y = idx / code128Matrix.width
            if (code128Matrix.get(x, y)) 10.toByte() else 245.toByte()
        }
        val decodedBar = decoder.decodeLumaPlane(barLuma, code128Matrix.width, code128Matrix.height)
        assertNotNull(decodedBar)
        assertEquals("ALPHA-2026-SCAN", decodedBar!!.text)
        assertEquals("CODE_128", decodedBar.format)
    }

    @Test
    fun payloadParserClassifiesUrlSignalWifiContactAndRejectsUnsafeSchemes() {
        val url = QrPayloadParser.parse("https://alphacompute.ai/docs?ref=qr")
        assertNotNull(url)
        assertEquals(DetectedCodeKind.URL, url!!.kind)
        assertEquals("alphacompute.ai", url.title)
        assertEquals("Open in Browser", url.primaryActionLabel)

        val unsafe = QrPayloadParser.parse("javascript:alert(1)")
        assertNotNull(unsafe)
        assertEquals(DetectedCodeKind.TEXT, unsafe!!.kind)
        assertEquals("Copy text", unsafe.primaryActionLabel)

        val signal = QrPayloadParser.parse("sgnl://chat?phone=%2B14155550142")
        assertNotNull(signal)
        assertEquals(DetectedCodeKind.SIGNAL_LINK, signal!!.kind)
        assertEquals("Open in Signal", signal.primaryActionLabel)

        val wifi = QrPayloadParser.parse("WIFI:T:WPA;S:Alpha\\;Lab;P:pass\\:word\\\\1;H:true;;")
        assertNotNull(wifi)
        assertEquals(DetectedCodeKind.WIFI, wifi!!.kind)
        assertEquals("Alpha;Lab", wifi.wifi?.ssid)
        assertEquals("pass:word\\1", wifi.wifi?.password)
        assertEquals("WPA", wifi.wifi?.security)
        assertTrue(wifi.wifi?.hidden == true)

        val phone = QrPayloadParser.parse("tel:+14155550199")
        assertEquals(DetectedCodeKind.PHONE, phone?.kind)
        val email = QrPayloadParser.parse("mailto:team@alphacompute.ai")
        assertEquals(DetectedCodeKind.EMAIL, email?.kind)
        val sms = QrPayloadParser.parse("smsto:+14155550199:Hello")
        assertEquals(DetectedCodeKind.SMS, sms?.kind)
        val geo = QrPayloadParser.parse("geo:37.7749,-122.4194")
        assertEquals(DetectedCodeKind.GEO, geo?.kind)
        val ean = QrPayloadParser.parse("0123456789012", format = "EAN_13")
        assertEquals(DetectedCodeKind.BARCODE, ean?.kind)
    }

    @Test
    fun documentCropEstimatorDetectsBrightSheetOnDarkDeskAndFallsBackOnUniformFrame() {
        val width = 100
        val height = 100
        val sheetLuma = ByteArray(width * height) { idx ->
            val x = idx % width
            val y = idx / width
            val inside = x in 15..84 && y in 12..87
            if (inside) 235.toByte() else 25.toByte()
        }
        val detected = DocumentCropEstimator.estimateFromLuma(sheetLuma, width, height)
        assertTrue(detected.left in 0.10f..0.18f)
        assertTrue(detected.top in 0.08f..0.15f)
        assertTrue(detected.right in 0.82f..0.90f)
        assertTrue(detected.bottom in 0.85f..0.93f)

        val uniform = ByteArray(width * height) { 128.toByte() }
        val fallback = DocumentCropEstimator.estimateFromLuma(uniform, width, height)
        assertEquals(DocumentCropEstimator.DEFAULT_FRAME, fallback)

        val pdfName = DocumentPdfExporter.createScanPdfDisplayName(1_700_000_000_000L)
        assertTrue(pdfName.startsWith("SCAN_"))
        assertTrue(pdfName.endsWith(".pdf"))
    }

    // spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"
    @Test
    fun scanDecodeBoundsFullSizePagesAndThumbnailsWithoutUpscalingOrHalvingNearTheLimit() {
        val pdf = DocumentPdfExporter
        assertEquals(2048 to 1536, pdf.pageDimensions(4032, 3024))
        assertEquals(1536 to 2048, pdf.pageDimensions(3024, 4032))
        assertEquals(2048 to 2047, pdf.pageDimensions(2049, 2048))
        assertEquals(2048 to 1536, pdf.pageDimensions(8064, 6048, 8192))
        assertEquals(120 to 160, pdf.pageDimensions(3024, 4032, 160))
        assertEquals(72 to 108, pdf.pageDimensions(72, 108, 160))
        assertTrue(runCatching { pdf.pageDimensions(800, 1200, 0) }.isFailure)
    }

    @Test
    fun partialScansAreNeverPublishedAndRefusedPublicationsDoNotConsumePages() {
        var publishes = 0
        var removes = 0
        fun publish(written: Boolean, result: Int): Boolean = DocumentPdfExporter.publishPageSet(
            written, publish = { publishes++; result }, removePartial = { removes++ },
        )
        assertFalse(publish(false, 1))
        assertEquals(0, publishes)
        assertFalse(publish(true, 0))
        assertFalse(publish(true, 2))
        assertFalse(DocumentPdfExporter.publishPageSet(true, { error("Permission revoked") }, { removes++ }))
        assertTrue(publish(true, 1))
        assertEquals(4, removes)
    }

    @Test
    fun scanModeLifecycleIntentAndAgentOpenWorkCleanly() {
        val store = CameraStore()
        store.updatePermissions(hasCamera = true, hasAudio = true)

        val parsedIntent = CameraIntentParser.parse(CameraIntentParser.ACTION_SCAN_DOCUMENT)
        assertEquals(CameraLaunchMode.DOCUMENT_SCAN, parsedIntent.launchMode)
        assertEquals(CameraMode.SCAN, parsedIntent.initialMode)
        assertEquals(CameraLens.BACK, parsedIntent.preferredLens)

        store.applyLaunchIntent(parsedIntent)
        assertTrue(store.uiState.value.isModeLocked)
        assertEquals(DocumentFilterMode.ENHANCED, store.uiState.value.documentFilter)
        assertEquals(DocumentFilterMode.BLACK_AND_WHITE, store.cycleDocumentFilter())
        assertEquals(DocumentFilterMode.ORIGINAL, store.cycleDocumentFilter())
        assertEquals(DocumentFilterMode.ENHANCED, store.cycleDocumentFilter())

        store.addScannedPage(ScannedDocPage("p1", "/tmp/p1.jpg", DocumentFilterMode.ENHANCED, 100L))
        store.addScannedPage(ScannedDocPage("p2", "/tmp/p2.jpg", DocumentFilterMode.BLACK_AND_WHITE, 200L))
        assertEquals(2, store.uiState.value.scannedPages.size)
        assertNotNull(store.removeScannedPage("p1"))
        assertEquals(1, store.uiState.value.scannedPages.size)

        store.markPhotoCaptureStarted()
        assertFalse(store.markPdfSavingStarted())
        store.markPhotoCaptureFailed("Capture failed")
        assertTrue(store.markPdfSavingStarted())
        assertFalse(store.markPdfSavingStarted())
        assertTrue(store.uiState.value.isSavingPdf)
        assertTrue(store.clearScannedPages().isEmpty())
        assertNull(store.removeScannedPage("p2"))
        store.markPdfSaveFailed("Storage unavailable")
        assertEquals("Storage unavailable", store.uiState.value.errorMessage)
        assertNull(store.uiState.value.statusMessage)
        assertEquals("p2", store.uiState.value.scannedPages.single().id)
        assertTrue(store.markPdfSavingStarted())
        store.markPdfSaved("content://media/external/downloads/42")
        assertFalse(store.uiState.value.isSavingPdf)
        assertTrue(store.uiState.value.scannedPages.isEmpty())
        store.clearLastSavedPdfUri()
        assertEquals("content://media/external/downloads/42", store.uiState.value.lastSavedPdfUri)
        assertNull(CameraContextBuilder.fromState(store.uiState.value).focusedEntityId)

        val standalone = CameraStore()
        standalone.updatePermissions(hasCamera = true, hasAudio = true)
        val agentOpen = VerifiedAgentOpen(
            uri = "alpha://camera/scan",
            claimId = "scan-1",
            ticket = 1,
            nonce = "n1",
            payload = null,
        )
        assertTrue(CameraAgentOpenHandler.apply(standalone, agentOpen))
        assertEquals(CameraMode.SCAN, standalone.uiState.value.mode)
        val ctx = CameraContextBuilder.fromState(standalone.uiState.value)
        assertEquals("scan", ctx.screen)
        assertEquals("0", ctx.metadata["scannedPages"])
    }

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    @Test
    fun rotationRetainsScannedPagesWithoutRevivingCameraAccessOrSecureContent() {
        val page = ScannedDocPage("p1", "/tmp/p1.jpg", DocumentFilterMode.ENHANCED)
        val state = CameraUiState(
            mode = CameraMode.SCAN,
            hasCameraPermission = true,
            hasAudioPermission = true,
            isCapturingPhoto = true,
            detectedCode = QrPayloadParser.parse("private text"),
            secureSessionMediaUris = listOf("private"),
            scannedPages = listOf(page),
        )
        val original = CameraStore(state)
        val restored = requireNotNull(original.retainScans(processingPage = false))
        original.markPhotoCaptureFailed("late callback")
        assertEquals(CameraUiState(mode = CameraMode.SCAN, scannedPages = listOf(page)), restored.uiState.value)
        for (mode in listOf(CameraLaunchMode.STILL_IMAGE_SECURE, CameraLaunchMode.IMAGE_CAPTURE, CameraLaunchMode.VIDEO_CAPTURE)) {
            assertNull(CameraStore(state.copy(launchMode = mode)).retainScans(processingPage = false))
        }
    }

    @Test
    fun scanProcessingAndPublicationContinueExactlyOnceAcrossRecreation() {
        val store = CameraStore(CameraUiState(mode = CameraMode.SCAN, launchMode = CameraLaunchMode.DOCUMENT_SCAN))
        store.markPhotoCaptureStarted()
        val processing = requireNotNull(store.retainScans(processingPage = true))
        assertTrue(processing.uiState.value.isCapturingPhoto)
        store.addScannedPage(ScannedDocPage("p1", "/tmp/p1.jpg", DocumentFilterMode.ENHANCED))
        assertTrue(processing.markPdfSavingStarted())
        val publishing = requireNotNull(processing.retainScans(processingPage = false))
        assertFalse(publishing.markPdfSavingStarted())
        processing.markPdfSaved("content://media/external/downloads/42")
        assertEquals("content://media/external/downloads/42", publishing.uiState.value.lastSavedPdfUri)
        assertTrue(publishing.uiState.value.scannedPages.isEmpty())
        assertEquals(CameraLaunchMode.DOCUMENT_SCAN, publishing.uiState.value.launchMode)
    }

    @Test
    fun pairingInstructionsKeepSignalTokensOutOfTheScannedValueAndCopyAction() {
        val code = requireNotNull(QrPayloadParser.parse("SGNL://LinkDevice/?uuid=abc&pub_key=xyz"))
        assertTrue(code.isSignalPairing)
        assertTrue(code.requiresOwner)
        assertEquals("sgnl://linkdevice", code.rawValue)
        assertEquals("Got it", code.primaryActionLabel)
        assertTrue(code.subtitle.contains("primary phone"))
    }

    @Test
    fun privateCodeValuesStayOffTheAgentContextAndClipboardActionsRequireTheOwner() {
        val store = CameraStore()
        store.updatePermissions(hasCamera = true, hasAudio = true)
        for (raw in listOf("WIFI:T:WPA;S:Hidden;P:secret;;", "sgnl://linkdevice?uuid=secret", "secret 125419")) {
            val code = requireNotNull(QrPayloadParser.parse(raw))
            store.onCodeDetected(code)
            val state = store.uiState.value
            val snapshot = CameraContextBuilder.fromState(state)
            assertTrue(snapshot.sensitive)
            assertFalse(snapshot.summary.contains(code.title))
            val frames = CameraPreviewFrames()
            val ready = state.copy(isCameraReady = true)
            frames.rendered(CameraPreviewVisit(), ready, Any(), true, setOf("Video", code.primaryActionLabel), true)
            assertNull(frames.current(ready))
        }
    }

    @Test
    fun screenActionsWithholdDetectedQrAndDocumentScanControls() {
        val store = CameraStore()
        store.updatePermissions(hasCamera = true, hasAudio = true)
        store.updateHardwareCapabilities(true, true, true, 1f, 2f, 1f)
        val frames = CameraPreviewFrames()
        val visit = CameraPreviewVisit()
        val preview = Any()
        val actions = ScreenActions<String, CameraPreviewFrame> { store.cameraScreenSurface(it, frames) }
        fun offer(): ScreenActions.Offer? {
            frames.rendered(visit, store.uiState.value, preview, true, setOf("Video", "Open in Browser", "Save PDF"), true)
            return actions.offer("caller", frames.current(store.uiState.value))
        }
        assertNotNull(offer())
        val viewfinder = CameraContextBuilder.fromState(store.uiState.value)
        store.markPhotoCaptured("content://media/external/images/media/99")
        store.onCodeDetected(QrPayloadParser.parse("https://alphacompute.ai", detectedAtMs = 1_000L)!!)
        assertNotNull(store.uiState.value.detectedCode)
        assertEquals(viewfinder, CameraContextBuilder.fromState(store.uiState.value))
        assertNull(offer())
        store.clearExpiredDetectedCode(nowMs = 10_000L, ttlMs = 8_000L)
        assertNull(store.uiState.value.detectedCode)
        assertNotNull(offer())
        fun shownAfter(raw: String, atMs: Long): String? {
            store.onCodeDetected(QrPayloadParser.parse(raw, detectedAtMs = atMs)!!)
            return store.uiState.value.detectedCode?.rawValue
        }
        assertEquals("https://alphacompute.ai", shownAfter("https://alphacompute.ai", 20_000L))
        store.dismissDetectedCode(nowMs = 20_100L)
        assertNull(shownAfter("https://alphacompute.ai", 20_300L))
        assertNull(shownAfter("https://alphacompute.ai", 25_200L))
        assertEquals("tel:+14155550199", shownAfter("tel:+14155550199", 25_500L))
        store.dismissDetectedCode(nowMs = 25_600L)
        assertEquals("https://alphacompute.ai", shownAfter("https://alphacompute.ai", 31_000L))
        store.clearDetectedCode()
        assertEquals("https://alphacompute.ai", shownAfter("https://alphacompute.ai", 31_300L))
        store.setCountdown(10)
        store.dismissDetectedCode(nowMs = 37_000L)
        assertNull(shownAfter("https://alphacompute.ai", 37_300L))
        assertNull(shownAfter("tel:+14155550199", 37_600L))
        assertNull(shownAfter("https://alphacompute.ai", 41_000L))
        store.setCountdown(null)
        assertNull(shownAfter("https://alphacompute.ai", 43_000L))
        assertEquals("tel:+14155550199", shownAfter("tel:+14155550199", 43_300L))
        store.clearDetectedCode()
        assertTrue(store.selectMode(CameraMode.SCAN))
        store.addScannedPage(ScannedDocPage("p1", "/tmp/p1.jpg", DocumentFilterMode.ENHANCED, 100L))
        assertNull(offer())
    }
}
