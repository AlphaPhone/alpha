package ai.alphacompute.nativeipc

import ai.alphacompute.playbridge.AlphaPlayBridge
import ai.alphacompute.playbridge.SandboxedPlayPolicy
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SandboxedPlayDownloaderTest {
    private val keyId = byteArrayOf(0x2d, 0x67, 0x01, 0x2e, 0x55, 0x11, 0x22, 0x33)

    private fun generateSignifyFixture(jsonText: String): Pair<String, ByteArray> {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val spki = kp.public.encoded
        val rawPub = spki.copyOfRange(spki.size - 32, spki.size)
        val pubPayload = ByteArray(42)
        pubPayload[0] = 'E'.code.toByte()
        pubPayload[1] = 'd'.code.toByte()
        System.arraycopy(keyId, 0, pubPayload, 2, 8)
        System.arraycopy(rawPub, 0, pubPayload, 10, 32)
        val pubB64 = Base64.getEncoder().encodeToString(pubPayload)

        val jsonBytes = jsonText.toByteArray(StandardCharsets.UTF_8)
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(kp.private)
        signer.update(jsonBytes)
        val rawSig = signer.sign()
        val sigPayload = ByteArray(74)
        sigPayload[0] = 'E'.code.toByte()
        sigPayload[1] = 'd'.code.toByte()
        System.arraycopy(keyId, 0, sigPayload, 2, 8)
        System.arraycopy(rawSig, 0, sigPayload, 10, 64)
        val sigLine = Base64.getEncoder().encodeToString(sigPayload)

        val combined = (jsonText + "\n" + sigLine + "\n").toByteArray(StandardCharsets.UTF_8)
        return pubB64 to combined
    }

    private fun sampleMetadataJson(
        payloads: Map<String, ByteArray>,
        timestamp: Long = 1_796_837_189L,
    ): String {
        fun splitVariant(
            versionCode: Long,
            versionName: String,
            minSdk: Int,
            abis: List<String>?,
            staticDeps: List<String>?,
            pkg: String,
            apkNames: List<String>,
        ): JSONObject {
            val names = JSONArray()
            val hashes = JSONArray()
            val sizes = JSONArray()
            for (name in apkNames) {
                val url = "${GraphenePlayRepository.REPO_BASE_URL}/packages/$pkg/$versionCode/$name"
                val bytes = payloads.getValue(url)
                names.put(name)
                hashes.put(SandboxedPlayPolicy.sha256Hex(bytes))
                sizes.put(bytes.size)
            }
            val obj = JSONObject()
                .put("versionCode", versionCode)
                .put("versionName", versionName)
                .put("minSdk", minSdk)
                .put("channel", "stable")
                .put("apks", names)
                .put("apkHashes", hashes)
                .put("apkSizes", sizes)
            if (abis != null) obj.put("abis", JSONArray(abis))
            if (staticDeps != null) obj.put("staticDeps", JSONArray(staticDeps))
            return obj
        }

        val gmsVariants = JSONObject()
            .put(
                "263234035",
                splitVariant(
                    versionCode = 263234035L,
                    versionName = "26.32.34",
                    minSdk = 35,
                    abis = listOf("arm64-v8a", "armeabi-v7a"),
                    staticDeps = null,
                    pkg = SandboxedPlayPolicy.PACKAGE_GMS,
                    apkNames = listOf(
                        "base.apk",
                        "split_DynamiteLoader_installtime.apk",
                        "split_config.en.apk",
                        "split_config.fr.apk",
                        "split_config.xhdpi.apk",
                        "split_config.xxhdpi.apk",
                    ),
                ),
            )
            .put(
                "264032035",
                splitVariant(
                    versionCode = 264032035L,
                    versionName = "26.40.32",
                    minSdk = 35,
                    abis = listOf("arm64-v8a", "armeabi-v7a"),
                    staticDeps = listOf("app.grapheneos.gmscompat >= 1011"),
                    pkg = SandboxedPlayPolicy.PACKAGE_GMS,
                    apkNames = listOf("base.apk"),
                ),
            )
        val vendingVariants = JSONObject().put(
            "85312740",
            splitVariant(
                versionCode = 85312740L,
                versionName = "53.1.27",
                minSdk = 34,
                abis = listOf("arm64-v8a"),
                staticDeps = null,
                pkg = SandboxedPlayPolicy.PACKAGE_VENDING,
                apkNames = listOf(
                    "base.apk",
                    "split_config.arm64_v8a.apk",
                    "split_config.x86_64.apk",
                    "split_config.en.apk",
                    "split_config.de.apk",
                    "split_phonesky_data_loader.apk",
                    "split_phonesky_data_loader.config.arm64_v8a.apk",
                ),
            ),
        )
        val packages = JSONObject()
            .put(
                SandboxedPlayPolicy.PACKAGE_GMS,
                JSONObject()
                    .put(
                        "signatures",
                        JSONArray(
                            listOf(
                                SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256,
                                SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256,
                            ),
                        ),
                    )
                    .put("staticDeps", JSONArray(listOf("app.grapheneos.gmscompat >= 1000")))
                    .put("variants", gmsVariants),
            )
            .put(
                SandboxedPlayPolicy.PACKAGE_VENDING,
                JSONObject()
                    .put("signatures", JSONArray(listOf(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256)))
                    .put("variants", vendingVariants),
            )
        return JSONObject()
            .put("time", timestamp)
            .put("packages", packages)
            .toString()
    }

    private fun defaultPayloads(): MutableMap<String, ByteArray> {
        fun u(pkg: String, vc: Long, name: String) = "${GraphenePlayRepository.REPO_BASE_URL}/packages/$pkg/$vc/$name"
        return mutableMapOf(
            u(SandboxedPlayPolicy.PACKAGE_GMS, 263234035L, "base.apk") to "gms-base-payload".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_GMS, 263234035L, "split_DynamiteLoader_installtime.apk") to "gms-dynamite".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_GMS, 263234035L, "split_config.en.apk") to "gms-en".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_GMS, 263234035L, "split_config.fr.apk") to "gms-fr".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_GMS, 263234035L, "split_config.xhdpi.apk") to "gms-xhdpi".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_GMS, 263234035L, "split_config.xxhdpi.apk") to "gms-xxhdpi".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_GMS, 264032035L, "base.apk") to "gms-new-base".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "base.apk") to "vending-base-payload".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "split_config.arm64_v8a.apk") to "vending-arm64".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "split_config.x86_64.apk") to "vending-x86_64".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "split_config.en.apk") to "vending-en".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "split_config.de.apk") to "vending-de".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "split_phonesky_data_loader.apk") to "vending-dl".toByteArray(),
            u(SandboxedPlayPolicy.PACKAGE_VENDING, 85312740L, "split_phonesky_data_loader.config.arm64_v8a.apk") to "vending-dl-arm64".toByteArray(),
        )
    }

    private fun fakeTransport(
        metadataBytes: ByteArray,
        payloads: Map<String, ByteArray>,
    ): SandboxedPlayDownloader.PlayHttpTransport = object : SandboxedPlayDownloader.PlayHttpTransport {
        override fun fetchBytes(url: String, maxBytes: Int): ByteArray {
            if (!GraphenePlayRepository.isAllowedRepoUrl(url)) throw IOException("blocked $url")
            if (url != GraphenePlayRepository.METADATA_URL) throw IOException("404 $url")
            return metadataBytes
        }

        override fun downloadToFile(
            url: String,
            destination: Path,
            expectedBytes: Long,
            onChunk: (bytesRead: Int) -> Unit,
        ): SandboxedPlayDownloader.DownloadedFileFacts {
            if (!GraphenePlayRepository.isAllowedRepoUrl(url)) throw IOException("blocked $url")
            val bytes = payloads[url] ?: throw IOException("404 $url")
            Files.write(destination, bytes)
            onChunk(bytes.size)
            return SandboxedPlayDownloader.DownloadedFileFacts(
                bytesWritten = bytes.size.toLong(),
                sha256Hex = SandboxedPlayPolicy.sha256Hex(bytes),
            )
        }
    }

    private val officialSigner: (Path) -> String? = { SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256 }

    private val pixelProfile = GraphenePlayRepository.DeviceProfile(
        sdkInt = 36,
        primaryAbi = "arm64-v8a",
        densityDpi = 420,
        languageTags = setOf("en"),
        gmsCompatVersionCode = 1000L,
    )

    private fun <T> withStaging(block: (Path) -> T): T {
        val staging = Files.createTempDirectory("alpha-play-dl-test-")
        try {
            return block(staging)
        } finally {
            Files.walk(staging).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
            }
        }
    }

    private fun expectFailure(code: String, action: () -> Unit) {
        try {
            action()
            fail("expected $code")
        } catch (expected: SandboxedPlayDownloader.DownloadFailureException) {
            assertEquals(code, expected.failureCode)
        }
    }

    @Test
    fun refusesToStageWhenNoSingleOfficialSignerCanBeRead() = withStaging { staging ->
        val payloads = defaultPayloads()
        val (pubB64, signedBytes) = generateSignifyFixture(sampleMetadataJson(payloads))
        val downloader = SandboxedPlayDownloader(
            stagingDir = staging.resolve("staged"),
            deviceProfileProvider = { pixelProfile },
            httpTransport = fakeTransport(signedBytes, payloads),
            apkSignerInspector = { null },
            signifyPublicKey = pubB64,
        )
        expectFailure("SIGNING_CERT_MISMATCH") { downloader.fetchAndStage() }
        assertEquals(0L, Files.list(staging.resolve("staged")).use { it.count() })
    }

    @Test
    fun refusesMetadataOlderThanTheLastVerifiedRelease() = withStaging { staging ->
        val payloads = defaultPayloads()
        val floorFile = staging.resolve("metadata-time")
        fun downloaderFor(timestamp: Long): SandboxedPlayDownloader {
            val (pubB64, signedBytes) = generateSignifyFixture(sampleMetadataJson(payloads, timestamp))
            return SandboxedPlayDownloader(
                stagingDir = staging.resolve("staged"),
                deviceProfileProvider = { pixelProfile },
                httpTransport = fakeTransport(signedBytes, payloads),
                apkSignerInspector = officialSigner,
                signifyPublicKey = pubB64,
                metadataFloorFile = floorFile,
            )
        }
        downloaderFor(1_796_837_189L).fetchAndStage().cleanup()
        expectFailure("METADATA_ROLLBACK_DETECTED") { downloaderFor(1_795_000_000L).fetchAndStage() }
        downloaderFor(1_796_837_189L).fetchAndStage().cleanup()
    }

    @Test
    fun verifySignifyMetadataRejectsTamperingAndEnforcesHttpsAllowlist() {
        assertTrue(GraphenePlayRepository.isAllowedRepoUrl("https://apps.grapheneos.org/metadata.1.0.sjson"))
        assertTrue(GraphenePlayRepository.isAllowedRepoUrl("https://apps.grapheneos.org/packages/com.google.android.gms/264032035/base.apk"))
        assertFalse(GraphenePlayRepository.isAllowedRepoUrl("http://apps.grapheneos.org/metadata.1.0.sjson"))
        assertFalse(GraphenePlayRepository.isAllowedRepoUrl("https://evil.example.com/metadata.1.0.sjson"))
        assertFalse(GraphenePlayRepository.isAllowedRepoUrl("https://apps.grapheneos.org/packages/../etc/passwd"))
        assertFalse(GraphenePlayRepository.isAllowedRepoUrl("https://apps.grapheneos.org/packages/a?x=1"))

        val payloads = defaultPayloads()
        val jsonText = sampleMetadataJson(payloads)
        val (pubB64, signedBytes) = generateSignifyFixture(jsonText)

        val verified = GraphenePlayRepository.verifySignifyMetadata(signedBytes, pubB64)
        assertEquals(jsonText, String(verified, StandardCharsets.UTF_8))

        val tampered = signedBytes.clone()
        tampered[2] = (tampered[2].toInt() xor 0x01).toByte()
        try {
            GraphenePlayRepository.verifySignifyMetadata(tampered, pubB64)
            fail("expected tampered metadata rejection")
        } catch (expected: GraphenePlayRepository.MetadataVerificationException) {
            assertEquals("METADATA_SIGNATURE_INVALID", expected.failureCode)
        }

        val rollbackJson = sampleMetadataJson(payloads, timestamp = 1_700_000_000L)
        val (rbPub, rbSigned) = generateSignifyFixture(rollbackJson)
        val rbVerified = GraphenePlayRepository.verifySignifyMetadata(rbSigned, rbPub)
        try {
            GraphenePlayRepository.parseAndSelectPlan(
                rbVerified,
                GraphenePlayRepository.DeviceProfile(sdkInt = 36, primaryAbi = "arm64-v8a"),
            )
            fail("expected metadata rollback rejection")
        } catch (expected: GraphenePlayRepository.MetadataVerificationException) {
            assertEquals("METADATA_ROLLBACK_DETECTED", expected.failureCode)
        }
    }

    @Test
    fun selectsExactDeviceSplitsAndRespectsGmsCompatVersionDependency() {
        val payloads = defaultPayloads()
        val (pubB64, signedBytes) = generateSignifyFixture(sampleMetadataJson(payloads))
        val verified = GraphenePlayRepository.verifySignifyMetadata(signedBytes, pubB64)

        val pixel10a = GraphenePlayRepository.DeviceProfile(
            sdkInt = 36,
            primaryAbi = "arm64-v8a",
            supportedAbis = listOf("arm64-v8a"),
            densityDpi = 420,
            languageTags = setOf("en"),
            gmsCompatVersionCode = 1000L,
        )
        val plan = GraphenePlayRepository.parseAndSelectPlan(verified, pixel10a)
        assertEquals(SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER, plan.packages.map { it.packageName })
        assertEquals(263234035L, plan.packages[0].versionCode)
        assertEquals(
            listOf("base.apk", "split_DynamiteLoader_installtime.apk", "split_config.en.apk", "split_config.xxhdpi.apk"),
            plan.packages[0].splits.map { it.remoteFileName },
        )
        assertEquals(
            listOf(
                "base.apk",
                "split_phonesky_data_loader.apk",
                "split_config.arm64_v8a.apk",
                "split_phonesky_data_loader.config.arm64_v8a.apk",
                "split_config.en.apk",
            ),
            plan.packages[1].splits.map { it.remoteFileName },
        )
        assertEquals(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256, plan.packages[0].defaultSignerSha256)

        val newerCompat = pixel10a.copy(gmsCompatVersionCode = 1011L)
        val newerPlan = GraphenePlayRepository.parseAndSelectPlan(verified, newerCompat)
        assertEquals(264032035L, newerPlan.packages[0].versionCode)
    }

    @Test
    fun android17ChecksPackageAndVariantRequirementsBeforeDownload() {
        val root = JSONObject(sampleMetadataJson(defaultPayloads()))
        val packages = root.getJSONObject("packages")
        val gsfEntry = JSONObject()
            .put("staticDeps", JSONArray(listOf("app.grapheneos.gmscompat >= 1000", "android < 35")))
        packages.put("com.google.android.gsf", gsfEntry)
        val gms = packages.getJSONObject(SandboxedPlayPolicy.PACKAGE_GMS)
        val device = pixelProfile.copy(sdkInt = 37, gmsCompatVersionCode = 1011L)
        fun select() = GraphenePlayRepository.parseAndSelectPlan(root.toString().toByteArray(), device)

        val plan = select()
        assertEquals(listOf("com.google.android.gms", "com.android.vending"), plan.packages.map { it.packageName })
        gms.getJSONObject("variants").getJSONObject("264032035")
            .put("staticDeps", JSONArray(listOf("android < 35")))
        assertEquals(263234035L, select().packages.first().versionCode)

        for (requirement in listOf(
            gsfEntry.getJSONArray("staticDeps"),
            JSONArray(listOf("app.grapheneos.gmscompat >= 1012")),
            JSONArray(listOf("android >= invalid")),
            JSONArray(listOf("other.runtime >= 1")),
            JSONArray(listOf("android")),
            "android < 35",
        )) {
            gms.put("staticDeps", requirement)
            try {
                select()
                fail("incompatible package requirement accepted: $requirement")
            } catch (error: GraphenePlayRepository.MetadataVerificationException) {
                assertEquals("INCOMPATIBLE_PACKAGE", error.failureCode)
            }
        }
    }

    @Test
    fun downloadsVerifiesMultiSplitsCleansUpOnSuccessAndFailureAndDrivesAlphaOsClient() = runTest {
        val payloads = defaultPayloads()
        val (pubB64, signedBytes) = generateSignifyFixture(sampleMetadataJson(payloads))
        val staging = Files.createTempDirectory("alpha-play-dl-test-")
        try {
            val deviceProfile = GraphenePlayRepository.DeviceProfile(
                sdkInt = 36,
                primaryAbi = "arm64-v8a",
                densityDpi = 420,
                languageTags = setOf("en"),
                gmsCompatVersionCode = 1000L,
            )
            val progressPhases = mutableListOf<PlayInstallPhase>()
            val downloader = SandboxedPlayDownloader(
                stagingDir = staging,
                deviceProfileProvider = { deviceProfile },
                httpTransport = fakeTransport(signedBytes, payloads),
                apkSignerInspector = officialSigner,
                signifyPublicKey = pubB64,
            )
            val staged = downloader.fetchAndStage { progressPhases.add(it.phase) }
            assertTrue(progressPhases.contains(PlayInstallPhase.DOWNLOADING))
            assertTrue(progressPhases.contains(PlayInstallPhase.VERIFYING))
            val parsedManifest = AlphaPlayBridge.parseManifest(staged.manifestJson)
            assertTrue(AlphaPlayBridge.verifyStagedArtifacts(staging, parsedManifest).ok())
            assertEquals(4, parsedManifest.entries()[0].effectiveSplits().size)
            assertEquals(5, parsedManifest.entries()[1].effectiveSplits().size)

            staged.cleanup()
            assertEquals(0L, Files.list(staging).use { it.count() })

            val corruptedPayloads = HashMap(payloads)
            val gmsEnUrl = "${GraphenePlayRepository.REPO_BASE_URL}/packages/${SandboxedPlayPolicy.PACKAGE_GMS}/263234035/split_config.en.apk"
            corruptedPayloads[gmsEnUrl] = "tamper".toByteArray()
            val badDownloader = SandboxedPlayDownloader(
                stagingDir = staging,
                deviceProfileProvider = { deviceProfile },
                httpTransport = fakeTransport(signedBytes, corruptedPayloads),
                apkSignerInspector = officialSigner,
                signifyPublicKey = pubB64,
            )
            try {
                badDownloader.fetchAndStage()
                fail("expected tampered split download rejection")
            } catch (expected: SandboxedPlayDownloader.DownloadFailureException) {
                assertEquals("APK_DIGEST_MISMATCH", expected.failureCode)
            }
            assertEquals(0L, Files.list(staging).use { it.count() })

            val installed = mutableMapOf<String, SandboxedPlayPolicy.PackageInspection>()
            var auditUnavailable = false
            var removal = "pending"
            var attempts = 0
            val installedOrder = mutableListOf<String>()
            val splitCountsByPkg = mutableMapOf<String, Int>()
            val bridge = AlphaPlayBridge(
                object : AlphaPlayBridge.PackageInspector {
                    override fun isGmsCompatPresent(): Boolean {
                        if (auditUnavailable) throw IllegalStateException("Package service unavailable")
                        return true
                    }
                    override fun isInstallerServicePresent(): Boolean = true
                    override fun inspect(packageName: String): SandboxedPlayPolicy.PackageInspection =
                        installed[packageName] ?: SandboxedPlayPolicy.PackageInspection.absent(packageName)
                },
                object : AlphaPlayBridge.InstallerGateway {
                    override fun verifyRelease(manifest: SandboxedPlayPolicy.InstallManifestSpec): SandboxedPlayPolicy.ValidationOutcome =
                        AlphaPlayBridge.verifyStagedArtifacts(staging, manifest)

                    override fun installPackage(entry: SandboxedPlayPolicy.ManifestPackageSpec): SandboxedPlayPolicy.ValidationOutcome {
                        val check = AlphaPlayBridge.verifyStagedApkFile(staging, entry)
                        if (!check.ok()) return check
                        installedOrder.add(entry.packageName())
                        splitCountsByPkg[entry.packageName()] = entry.effectiveSplits().size
                        installed[entry.packageName()] = SandboxedPlayPolicy.PackageInspection(
                            entry.packageName(),
                            true,
                            entry.versionCode(),
                            "/data/app/~~play/${entry.packageName()}/base.apk",
                            false,
                            false,
                            false,
                            false,
                            listOf(entry.signerSha256()),
                        )
                        return SandboxedPlayPolicy.ValidationOutcome.pass()
                    }

                    override fun uninstallPackage(packageName: String): SandboxedPlayPolicy.ValidationOutcome {
                        attempts++
                        when (removal) {
                            "pending" -> return SandboxedPlayPolicy.ValidationOutcome.fail(
                                "UNINSTALL_PENDING", "Confirm removal in Android",
                            )
                            "denied" -> return SandboxedPlayPolicy.ValidationOutcome.fail("DENIED", "Removal denied")
                            "lost" -> {
                                auditUnavailable = true
                                throw IllegalStateException("Lost installer")
                            }
                        }
                        installed.remove(packageName)
                        return SandboxedPlayPolicy.ValidationOutcome.pass()
                    }
                },
            )
            val testDispatcher = StandardTestDispatcher(testScheduler)
            val client = AlphaOsClient(
                playBridge = bridge,
                playDownloader = downloader,
                dispatcher = testDispatcher,
                ioDispatcher = testDispatcher,
                playStepDelayMs = 1L,
            )
            val refreshed = client.refreshSandboxedPlay()
            advanceUntilIdle()
            assertTrue(refreshed.await()?.installerServiceReady == true)

            client.startSandboxedPlayInstall()
            assertTrue(client.state.value.sandboxedPlay.isBusy)
            client.startSandboxedPlayInstall()
            client.uninstallSandboxedPlay()
            advanceUntilIdle()

            assertEquals(SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER, installedOrder)
            assertEquals(mapOf(
                SandboxedPlayPolicy.PACKAGE_GMS to 4,
                SandboxedPlayPolicy.PACKAGE_VENDING to 5,
            ), splitCountsByPkg)
            assertEquals(PlayInstallPhase.INSTALLED, client.state.value.sandboxedPlay.phase)
            assertEquals(0, client.state.value.sandboxedPlay.privilegedGrantCount)
            assertEquals("/data/app", client.state.value.sandboxedPlay.installPartition)
            assertEquals(0L, Files.list(staging).use { it.count() })
            client.uninstallSandboxedPlay()
            assertEquals(PlayInstallPhase.UNINSTALLING, client.state.value.sandboxedPlay.phase)
            client.uninstallSandboxedPlay()
            advanceUntilIdle()
            assertEquals(1, attempts)
            assertEquals(PlayInstallPhase.INSTALLED, client.state.value.sandboxedPlay.phase)
            installed.remove(SandboxedPlayPolicy.PACKAGE_VENDING)
            client.refreshSandboxedPlay()
            advanceUntilIdle()
            assertTrue(client.state.value.sandboxedPlay.hasInstalledComponents)
            assertFalse(client.state.value.sandboxedPlay.isFullyInstalled)

            removal = "denied"
            client.uninstallSandboxedPlay()
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.FAILED, client.state.value.sandboxedPlay.phase)
            assertEquals("Removal denied", client.state.value.sandboxedPlay.failureMessage)
            removal = "lost"
            client.uninstallSandboxedPlay()
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.FAILED, client.state.value.sandboxedPlay.phase)
            assertFalse(client.state.value.sandboxedPlay.supportsChanges)
            auditUnavailable = false
            client.refreshSandboxedPlay()
            advanceUntilIdle()
            removal = "success"
            client.uninstallSandboxedPlay()
            advanceUntilIdle()
            assertEquals(PlayInstallPhase.IDLE, client.state.value.sandboxedPlay.phase)
            assertFalse(client.state.value.sandboxedPlay.hasInstalledComponents)
            client.close()
        } finally {
            Files.walk(staging).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
            }
        }
    }
}
