package ai.alphacompute.nativeipc

import ai.alphacompute.playbridge.AlphaPlayBridge
import ai.alphacompute.playbridge.SandboxedPlayPolicy
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import org.json.JSONArray
import org.json.JSONObject

/**
 * Downloads, cryptographically verifies (OpenBSD signify Ed25519 + streaming SHA-256 +
 * official Google signing certificate pin), and stages Sandboxed Google Play multi-split APKs
 * from `https://apps.grapheneos.org` for [AlphaPlayBridge] installation.
 */
class SandboxedPlayDownloader(
    private val stagingDir: Path,
    private val deviceProfileProvider: () -> GraphenePlayRepository.DeviceProfile,
    private val httpTransport: PlayHttpTransport = HttpsPlayTransport(),
    private val apkSignerInspector: (Path) -> String? = { null },
    private val signifyPublicKey: String = GraphenePlayRepository.GRAPHENE_SIGNIFY_PUBLIC_KEY,
    private val minTimestampEpochSec: Long = GraphenePlayRepository.MIN_METADATA_TIMESTAMP_EPOCH_SEC,
    private val metadataFloorFile: Path? = null,
) {
    interface PlayHttpTransport {
        fun fetchBytes(url: String, maxBytes: Int): ByteArray

        fun downloadToFile(
            url: String,
            destination: Path,
            expectedBytes: Long,
            onChunk: (bytesRead: Int) -> Unit,
        ): DownloadedFileFacts
    }

    data class DownloadedFileFacts(
        val bytesWritten: Long,
        val sha256Hex: String,
    )

    data class DownloadProgress(
        val phase: PlayInstallPhase,
        val activePackage: String?,
        val completedSplits: Int,
        val totalSplits: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val detail: String,
    ) {
        val fraction: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class StagedPlayRelease(
        val manifestJson: JSONObject,
        val stagingDir: Path,
        val stagedFiles: List<Path>,
        val manifestFile: Path,
    ) {
        fun cleanup() {
            for (file in stagedFiles) {
                runCatching { Files.deleteIfExists(file) }
            }
            runCatching { Files.deleteIfExists(manifestFile) }
        }
    }

    class DownloadFailureException(
        val failureCode: String,
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    /**
     * Fetches and signify-verifies GrapheneOS metadata, downloads every device-compatible split APK
     * strictly over HTTPS, verifies exact byte length, SHA-256, and official Google signer, and
     * stages `release-manifest.json` + verified split APKs into [stagingDir].
     *
     * On any verification or I/O error, every partial temp file is deleted before throwing.
     */
    fun fetchAndStage(
        onProgress: (DownloadProgress) -> Unit = {},
    ): StagedPlayRelease {
        onProgress(
            DownloadProgress(
                phase = PlayInstallPhase.VERIFYING,
                activePackage = null,
                completedSplits = 0,
                totalSplits = 0,
                downloadedBytes = 0L,
                totalBytes = 0L,
                detail = "Verifying GrapheneOS repository signature...",
            ),
        )
        val rawMetadata = try {
            httpTransport.fetchBytes(
                GraphenePlayRepository.METADATA_URL,
                GraphenePlayRepository.MAX_METADATA_BYTES,
            )
        } catch (error: IOException) {
            throw DownloadFailureException(
                "METADATA_FETCH_FAILED",
                "Unable to download GrapheneOS metadata: ${error.message ?: "network error"}",
                error,
            )
        }
        val timestampFloor = maxOf(minTimestampEpochSec, readSavedMetadataTimestamp())
        val plan = try {
            val verifiedJson = GraphenePlayRepository.verifySignifyMetadata(rawMetadata, signifyPublicKey)
            GraphenePlayRepository.parseAndSelectPlan(
                verifiedJsonBytes = verifiedJson,
                device = deviceProfileProvider(),
                minTimestampEpochSec = timestampFloor,
            )
        } catch (verifyError: GraphenePlayRepository.MetadataVerificationException) {
            throw DownloadFailureException(
                verifyError.failureCode,
                verifyError.message ?: "Repository verification failed",
                verifyError,
            )
        }
        if (plan.releaseTimestampEpochSec > timestampFloor) {
            saveMetadataTimestamp(plan.releaseTimestampEpochSec)
        }

        val normalizedDir = stagingDir.toAbsolutePath().normalize()
        try {
            Files.createDirectories(normalizedDir)
        } catch (ioError: IOException) {
            throw DownloadFailureException(
                "STAGING_DIR_FAILED",
                "Unable to prepare staging directory: ${ioError.message}",
                ioError,
            )
        }
        if (Files.isSymbolicLink(normalizedDir)) {
            throw DownloadFailureException("STAGING_DIR_UNSAFE", "Staging directory must not be a symlink")
        }

        val usableBytes = try {
            Files.getFileStore(normalizedDir).usableSpace
        } catch (ioError: IOException) {
            throw DownloadFailureException(
                "STAGING_DIR_FAILED",
                "Unable to read free space of staging directory: ${ioError.message}",
                ioError,
            )
        }
        if (usableBytes < plan.totalSizeBytes) {
            throw DownloadFailureException(
                "INSUFFICIENT_STORAGE",
                "Not enough free storage: ${formatMegabytes(plan.totalSizeBytes)} needed, ${formatMegabytes(usableBytes)} available",
            )
        }

        val stagedFiles = mutableListOf<Path>()
        val manifestFile = normalizedDir.resolve("release-manifest.json").normalize()
        val totalSplits = plan.totalSplitCount
        val totalBytes = plan.totalSizeBytes
        var completedSplits = 0
        var completedBytes = 0L

        try {
            val entriesJson = JSONArray()
            for (pkg in plan.packages) {
                val splitsJson = JSONArray()
                var basePath: Path? = null
                for (split in pkg.splits) {
                    val targetPath = normalizedDir.resolve(split.stagedFileName).normalize()
                    val tempPath = normalizedDir.resolve("${split.stagedFileName}.tmp").normalize()
                    if (!targetPath.startsWith(normalizedDir) || !tempPath.startsWith(normalizedDir)) {
                        throw DownloadFailureException("PATH_ESCAPE", "Staged split escapes staging directory")
                    }
                    stagedFiles.add(tempPath)
                    var splitReadBytes = 0L
                    var lastEmittedBytes = 0L
                    val label = displayNameForPackage(pkg.packageName)
                    onProgress(
                        DownloadProgress(
                            phase = PlayInstallPhase.DOWNLOADING,
                            activePackage = pkg.packageName,
                            completedSplits = completedSplits,
                            totalSplits = totalSplits,
                            downloadedBytes = completedBytes,
                            totalBytes = totalBytes,
                            detail = "Downloading $label (${completedSplits + 1}/$totalSplits)...",
                        ),
                    )
                    val facts = try {
                        httpTransport.downloadToFile(
                            url = split.downloadUrl,
                            destination = tempPath,
                            expectedBytes = split.sizeBytes,
                        ) { chunkBytes ->
                            splitReadBytes += chunkBytes
                            if (splitReadBytes - lastEmittedBytes >= PROGRESS_STEP_BYTES) {
                                lastEmittedBytes = splitReadBytes
                                onProgress(
                                    DownloadProgress(
                                        phase = PlayInstallPhase.DOWNLOADING,
                                        activePackage = pkg.packageName,
                                        completedSplits = completedSplits,
                                        totalSplits = totalSplits,
                                        downloadedBytes = completedBytes + splitReadBytes,
                                        totalBytes = totalBytes,
                                        detail = "Downloading $label (${formatMegabytes(completedBytes + splitReadBytes)} / ${formatMegabytes(totalBytes)})",
                                    ),
                                )
                            }
                        }
                    } catch (ioError: IOException) {
                        throw DownloadFailureException(
                            "APK_DOWNLOAD_FAILED",
                            "Failed downloading ${split.remoteFileName}: ${ioError.message ?: "network error"}",
                            ioError,
                        )
                    }

                    if (facts.bytesWritten != split.sizeBytes) {
                        throw DownloadFailureException(
                            "APK_SIZE_MISMATCH",
                            "Size mismatch for ${split.remoteFileName}: expected ${split.sizeBytes}, got ${facts.bytesWritten}",
                        )
                    }
                    if (!SandboxedPlayPolicy.constantTimeHexEquals(split.sha256, facts.sha256Hex)) {
                        throw DownloadFailureException(
                            "APK_DIGEST_MISMATCH",
                            "SHA-256 verification failed for ${split.remoteFileName}",
                        )
                    }
                    Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
                    stagedFiles.remove(tempPath)
                    stagedFiles.add(targetPath)
                    if (basePath == null) {
                        basePath = targetPath
                    }
                    completedSplits += 1
                    completedBytes += split.sizeBytes
                    splitsJson.put(
                        JSONObject()
                            .put("apkFileName", split.stagedFileName)
                            .put("apkSha256", split.sha256)
                            .put("sizeBytes", split.sizeBytes),
                    )
                }

                onProgress(
                    DownloadProgress(
                        phase = PlayInstallPhase.VERIFYING,
                        activePackage = pkg.packageName,
                        completedSplits = completedSplits,
                        totalSplits = totalSplits,
                        downloadedBytes = completedBytes,
                        totalBytes = totalBytes,
                        detail = "Verifying Google signature for ${displayNameForPackage(pkg.packageName)}...",
                    ),
                )

                val resolvedSigner = resolveVerifiedSigner(pkg, basePath)
                val primarySplit = pkg.splits.first()
                entriesJson.put(
                    JSONObject()
                        .put("packageName", pkg.packageName)
                        .put("versionCode", pkg.versionCode)
                        .put("apkFileName", primarySplit.stagedFileName)
                        .put("apkSha256", primarySplit.sha256)
                        .put("signerSha256", resolvedSigner)
                        .put("sizeBytes", primarySplit.sizeBytes)
                        .put("splits", splitsJson),
                )
            }

            val manifestJson = JSONObject()
                .put("schemaVersion", SandboxedPlayPolicy.SUPPORTED_SCHEMA_VERSION)
                .put("channel", "stable")
                .put("releaseTimestampEpochSec", plan.releaseTimestampEpochSec)
                .put("entries", entriesJson)

            val parsed = AlphaPlayBridge.parseManifest(manifestJson)
            val policyCheck = SandboxedPlayPolicy.validateManifest(parsed)
            if (!policyCheck.ok()) {
                throw DownloadFailureException(policyCheck.failureCode(), policyCheck.message())
            }
            val artifactCheck = AlphaPlayBridge.verifyStagedArtifacts(normalizedDir, parsed)
            if (!artifactCheck.ok()) {
                throw DownloadFailureException(artifactCheck.failureCode(), artifactCheck.message())
            }
            Files.write(manifestFile, manifestJson.toString().toByteArray(StandardCharsets.UTF_8))
            return StagedPlayRelease(
                manifestJson = manifestJson,
                stagingDir = normalizedDir,
                stagedFiles = stagedFiles.toList(),
                manifestFile = manifestFile,
            )
        } catch (error: Throwable) {
            for (file in stagedFiles) {
                runCatching { Files.deleteIfExists(file) }
            }
            runCatching { Files.deleteIfExists(manifestFile) }
            throw error
        }
    }

    private fun readSavedMetadataTimestamp(): Long {
        val file = metadataFloorFile ?: return 0L
        if (!Files.isRegularFile(file)) return 0L
        return try {
            String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim().toLong()
        } catch (error: Exception) {
            throw DownloadFailureException(
                "METADATA_FLOOR_UNREADABLE",
                "Unable to read the saved repository timestamp: ${error.message}",
                error,
            )
        }
    }

    private fun saveMetadataTimestamp(timestampEpochSec: Long) {
        val file = metadataFloorFile ?: return
        try {
            file.parent?.let { Files.createDirectories(it) }
            val temp = file.resolveSibling("${file.fileName}.tmp")
            Files.write(temp, timestampEpochSec.toString().toByteArray(StandardCharsets.UTF_8))
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (ioError: IOException) {
            throw DownloadFailureException(
                "METADATA_FLOOR_WRITE_FAILED",
                "Unable to save the repository timestamp: ${ioError.message}",
                ioError,
            )
        }
    }

    private fun resolveVerifiedSigner(
        pkg: GraphenePlayRepository.PackageDownloadSpec,
        baseApkPath: Path?,
    ): String {
        val observed = baseApkPath?.let { runCatching { apkSignerInspector(it) }.getOrNull() }
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
        val matchesRepo = observed != null &&
            pkg.allowedSigners.any { SandboxedPlayPolicy.constantTimeHexEquals(it, observed) }
        if (observed == null || !matchesRepo || !SandboxedPlayPolicy.isOfficialGoogleSigner(observed)) {
            throw DownloadFailureException(
                "SIGNING_CERT_MISMATCH",
                "Downloaded APK signer for ${pkg.packageName} does not match pinned official Google certificate",
            )
        }
        return observed
    }

    class HttpsPlayTransport(
        private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
        private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    ) : PlayHttpTransport {
        override fun fetchBytes(url: String, maxBytes: Int): ByteArray {
            if (!GraphenePlayRepository.isAllowedRepoUrl(url)) {
                throw IOException("Refused non-allowlisted URL: $url")
            }
            val conn = openSecureConnection(url)
            try {
                val status = conn.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    throw IOException("HTTP $status fetching repository metadata")
                }
                val contentLength = conn.contentLengthLong
                if (contentLength > maxBytes.toLong()) {
                    throw IOException("Metadata payload exceeds $maxBytes bytes")
                }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(STREAM_BUFFER_BYTES)
                var total = 0
                conn.inputStream.use { input ->
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            throw IOException("Metadata stream exceeded $maxBytes bytes")
                        }
                        out.write(buf, 0, read)
                    }
                }
                return out.toByteArray()
            } finally {
                conn.disconnect()
            }
        }

        override fun downloadToFile(
            url: String,
            destination: Path,
            expectedBytes: Long,
            onChunk: (bytesRead: Int) -> Unit,
        ): DownloadedFileFacts {
            if (!GraphenePlayRepository.isAllowedRepoUrl(url)) {
                throw IOException("Refused non-allowlisted download URL: $url")
            }
            val conn = openSecureConnection(url)
            try {
                val status = conn.responseCode
                if (status != HttpURLConnection.HTTP_OK) {
                    throw IOException("HTTP $status downloading APK")
                }
                val contentLength = conn.contentLengthLong
                if (contentLength >= 0L && contentLength != expectedBytes) {
                    throw IOException("Content-Length $contentLength != expected $expectedBytes")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(STREAM_BUFFER_BYTES)
                var total = 0L
                conn.inputStream.use { input ->
                    Files.newOutputStream(destination).use { output ->
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            total += read
                            if (total > expectedBytes) {
                                throw IOException("Download exceeded expected $expectedBytes bytes")
                            }
                            digest.update(buf, 0, read)
                            output.write(buf, 0, read)
                            onChunk(read)
                        }
                    }
                }
                return DownloadedFileFacts(
                    bytesWritten = total,
                    sha256Hex = toHex(digest.digest()),
                )
            } finally {
                conn.disconnect()
            }
        }

        private fun openSecureConnection(url: String): HttpsURLConnection {
            val connection = URL(url).openConnection()
            if (connection !is HttpsURLConnection) {
                throw IOException("HTTPS is strictly required for Sandboxed Google Play downloads")
            }
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "GET"
            connection.useCaches = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            return connection
        }
    }

    companion object {
        private const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        private const val DEFAULT_READ_TIMEOUT_MS = 60_000
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 256L * 1024L
        private const val METADATA_FLOOR_FILE_NAME = "sandboxed-play-metadata-time"

        fun forAndroid(context: Context): SandboxedPlayDownloader {
            val appContext = context.applicationContext
            return SandboxedPlayDownloader(
                stagingDir = AlphaPlayBridge.stagingDirectory(appContext),
                deviceProfileProvider = { buildAndroidDeviceProfile(appContext) },
                httpTransport = HttpsPlayTransport(),
                apkSignerInspector = { apkPath -> readApkSingleSignerSha256(appContext, apkPath) },
                metadataFloorFile = appContext.noBackupFilesDir.toPath().resolve(METADATA_FLOOR_FILE_NAME),
            )
        }

        private fun buildAndroidDeviceProfile(context: Context): GraphenePlayRepository.DeviceProfile {
            val supportedAbis = Build.SUPPORTED_ABIS?.toList()?.filter { it.isNotBlank() }.orEmpty()
                .ifEmpty { listOf("arm64-v8a") }
            val resourcesConfig = context.resources?.configuration
            val densityDpi = resourcesConfig?.densityDpi?.takeIf { it > 0 } ?: 420
            val locales = mutableSetOf<String>()
            val localeList = resourcesConfig?.locales
            if (localeList != null) {
                for (i in 0 until localeList.size()) {
                    val lang = localeList.get(i)?.language?.lowercase(Locale.ROOT)
                    if (!lang.isNullOrBlank()) locales.add(lang)
                }
            }
            if (locales.isEmpty()) {
                locales.add("en")
            }
            val gmsCompatVersion = runCatching {
                val info = context.packageManager.getPackageInfo(
                    SandboxedPlayPolicy.GMS_COMPAT_PACKAGE,
                    PackageManager.MATCH_SYSTEM_ONLY,
                )
                info?.longVersionCode ?: 1000L
            }.getOrDefault(1000L)
            return GraphenePlayRepository.DeviceProfile(
                sdkInt = Build.VERSION.SDK_INT,
                primaryAbi = supportedAbis.first(),
                supportedAbis = supportedAbis,
                densityDpi = densityDpi,
                languageTags = locales,
                gmsCompatVersionCode = gmsCompatVersion,
            )
        }

        private fun readApkSingleSignerSha256(context: Context, apkPath: Path): String? {
            val pm = context.packageManager ?: return null
            val info = pm.getPackageArchiveInfo(
                apkPath.toAbsolutePath().toString(),
                PackageManager.GET_SIGNING_CERTIFICATES,
            ) ?: return null
            val signingInfo = info.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) return null
            val signers = signingInfo.apkContentsSigners ?: return null
            if (signers.size != 1 || signers[0] == null) return null
            return SandboxedPlayPolicy.sha256Hex(signers[0].toByteArray())
        }

        private fun displayNameForPackage(packageName: String): String = when (packageName) {
            SandboxedPlayPolicy.PACKAGE_GSF -> "Google Services Framework"
            SandboxedPlayPolicy.PACKAGE_GMS -> "Google Play Services"
            SandboxedPlayPolicy.PACKAGE_VENDING -> "Google Play Store"
            else -> packageName
        }

        private fun formatMegabytes(bytes: Long): String {
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }

        private fun toHex(bytes: ByteArray): String {
            val out = StringBuilder(bytes.size * 2)
            for (value in bytes) {
                val unsigned = value.toInt() and 0xff
                out.append(Character.forDigit(unsigned ushr 4, 16))
                out.append(Character.forDigit(unsigned and 0x0f, 16))
            }
            return out.toString()
        }
    }
}
