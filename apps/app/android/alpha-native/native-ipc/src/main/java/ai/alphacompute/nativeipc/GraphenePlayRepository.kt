package ai.alphacompute.nativeipc

import ai.alphacompute.playbridge.SandboxedPlayPolicy
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses and cryptographically verifies GrapheneOS's public App Repository metadata
 * (`https://apps.grapheneos.org/metadata.1.0.sjson`) and selects device-compatible
 * multi-split APK plans strictly in GMS -> Play Store order.
 */
object GraphenePlayRepository {
    const val REPO_HOST = "apps.grapheneos.org"
    const val REPO_BASE_URL = "https://apps.grapheneos.org"
    const val METADATA_URL = "$REPO_BASE_URL/metadata.1.0.sjson"
    const val GRAPHENE_SIGNIFY_PUBLIC_KEY =
        "RWQtZwEu1br1lMh911L3yPOs97cQb9LOks/ALBbqGl21ul695ocWR/ir"
    const val MIN_METADATA_TIMESTAMP_EPOCH_SEC = 1_792_550_000L
    const val MAX_METADATA_BYTES = 4 * 1024 * 1024

    private const val SIGNIFY_PUBLIC_KEY_BYTES = 42
    private const val SIGNIFY_SIGNATURE_BYTES = 74
    private const val SIGNIFY_SIGNATURE_BASE64_LEN = 100
    private const val SIGNIFY_KEY_ID_START = 2
    private const val SIGNIFY_KEY_ID_END = 10

    private val ED25519_SPKI_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
    )

    private val ABI_QUALIFIER_BY_OS_NAME = mapOf(
        "armeabi-v7a" to "armeabi_v7a",
        "arm64-v8a" to "arm64_v8a",
        "x86" to "x86",
        "x86_64" to "x86_64",
    )

    private val KNOWN_ABI_QUALIFIERS = ABI_QUALIFIER_BY_OS_NAME.values.toSet()

    private val DENSITY_DPI_BY_QUALIFIER = mapOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640,
    )

    private val STAGED_PREFIX_BY_PACKAGE = mapOf(
        SandboxedPlayPolicy.PACKAGE_GMS to "gms",
        SandboxedPlayPolicy.PACKAGE_VENDING to "vending",
    )

    data class DeviceProfile(
        val sdkInt: Int,
        val primaryAbi: String,
        val supportedAbis: List<String> = listOf(primaryAbi),
        val densityDpi: Int = 420,
        val languageTags: Set<String> = setOf("en"),
        val gmsCompatVersionCode: Long = 1000L,
    )

    data class SplitDownloadSpec(
        val remoteFileName: String,
        val stagedFileName: String,
        val downloadUrl: String,
        val sha256: String,
        val sizeBytes: Long,
    )

    data class PackageDownloadSpec(
        val packageName: String,
        val versionCode: Long,
        val versionName: String,
        val allowedSigners: List<String>,
        val defaultSignerSha256: String,
        val splits: List<SplitDownloadSpec>,
    ) {
        val totalSizeBytes: Long
            get() = splits.sumOf { it.sizeBytes }
    }

    data class PlayDownloadPlan(
        val releaseTimestampEpochSec: Long,
        val packages: List<PackageDownloadSpec>,
    ) {
        val totalSizeBytes: Long
            get() = packages.sumOf { it.totalSizeBytes }

        val totalSplitCount: Int
            get() = packages.sumOf { it.splits.size }
    }

    class MetadataVerificationException(
        val failureCode: String,
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    /**
     * Verifies OpenBSD signify Ed25519 signature appended to `metadata.1.0.sjson`
     * and returns the verified UTF-8 JSON payload bytes.
     */
    fun verifySignifyMetadata(
        rawBytes: ByteArray,
        base64PublicKey: String = GRAPHENE_SIGNIFY_PUBLIC_KEY,
    ): ByteArray {
        val minLength = SIGNIFY_SIGNATURE_BASE64_LEN + 3
        if (rawBytes.size < minLength || rawBytes.size > MAX_METADATA_BYTES) {
            throw MetadataVerificationException(
                "INVALID_METADATA_SIZE",
                "GrapheneOS metadata payload size outside permitted bounds",
            )
        }
        val sigLineEnd = rawBytes.size - 1
        val sigLineStart = sigLineEnd - SIGNIFY_SIGNATURE_BASE64_LEN
        val jsonEnd = sigLineStart - 1
        if (rawBytes[sigLineEnd] != '\n'.code.toByte() || rawBytes[jsonEnd] != '\n'.code.toByte()) {
            throw MetadataVerificationException(
                "MALFORMED_SJSON",
                "GrapheneOS metadata does not match expected signed-JSON framing",
            )
        }
        val jsonBytes = rawBytes.copyOfRange(0, jsonEnd)
        val signatureBase64 = String(rawBytes, sigLineStart, SIGNIFY_SIGNATURE_BASE64_LEN, StandardCharsets.UTF_8)

        val decodedKey = try {
            Base64.getDecoder().decode(base64PublicKey.trim())
        } catch (badKey: IllegalArgumentException) {
            throw MetadataVerificationException("INVALID_PUBLIC_KEY", "Malformed signify public key", badKey)
        }
        if (decodedKey.size != SIGNIFY_PUBLIC_KEY_BYTES
            || decodedKey[0] != 'E'.code.toByte()
            || decodedKey[1] != 'd'.code.toByte()
        ) {
            throw MetadataVerificationException("INVALID_PUBLIC_KEY", "Unsupported signify public key format")
        }

        val decodedSig = try {
            Base64.getDecoder().decode(signatureBase64)
        } catch (badSig: IllegalArgumentException) {
            throw MetadataVerificationException("MALFORMED_SIGNATURE", "Malformed signify signature encoding", badSig)
        }
        if (decodedSig.size != SIGNIFY_SIGNATURE_BYTES
            || decodedSig[0] != 'E'.code.toByte()
            || decodedSig[1] != 'd'.code.toByte()
        ) {
            throw MetadataVerificationException("MALFORMED_SIGNATURE", "Unsupported signify signature format")
        }

        for (i in SIGNIFY_KEY_ID_START until SIGNIFY_KEY_ID_END) {
            if (decodedKey[i] != decodedSig[i]) {
                throw MetadataVerificationException("SIGNIFY_KEY_ID_MISMATCH", "Repository signing key ID mismatch")
            }
        }

        val rawPublicKey = decodedKey.copyOfRange(SIGNIFY_KEY_ID_END, SIGNIFY_PUBLIC_KEY_BYTES)
        val rawSignature = decodedSig.copyOfRange(SIGNIFY_KEY_ID_END, SIGNIFY_SIGNATURE_BYTES)
        val spki = ByteArray(ED25519_SPKI_PREFIX.size + rawPublicKey.size)
        System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.size)
        System.arraycopy(rawPublicKey, 0, spki, ED25519_SPKI_PREFIX.size, rawPublicKey.size)

        val verified = try {
            val publicKey = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki))
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(publicKey)
            verifier.update(jsonBytes)
            verifier.verify(rawSignature)
        } catch (cryptoError: GeneralSecurityException) {
            throw MetadataVerificationException(
                "SIGNATURE_VERIFICATION_ERROR",
                "Ed25519 verification failed: ${cryptoError.message}",
                cryptoError,
            )
        }
        if (!verified) {
            throw MetadataVerificationException(
                "METADATA_SIGNATURE_INVALID",
                "GrapheneOS repository Ed25519 signature check failed",
            )
        }
        return jsonBytes
    }

    /**
     * Parses verified GrapheneOS repository JSON and builds the strict GMS -> Play Store
     * multi-split download plan for [device].
     */
    fun parseAndSelectPlan(
        verifiedJsonBytes: ByteArray,
        device: DeviceProfile,
        minTimestampEpochSec: Long = MIN_METADATA_TIMESTAMP_EPOCH_SEC,
    ): PlayDownloadPlan {
        val root = try {
            JSONObject(String(verifiedJsonBytes, StandardCharsets.UTF_8))
        } catch (error: Exception) {
            throw MetadataVerificationException("MALFORMED_METADATA_JSON", "Repository JSON is malformed", error)
        }
        val timestamp = root.optLong("time", 0L)
        if (timestamp < minTimestampEpochSec) {
            throw MetadataVerificationException(
                "METADATA_ROLLBACK_DETECTED",
                "Repository metadata timestamp $timestamp is below floor $minTimestampEpochSec",
            )
        }
        val packagesObj = root.optJSONObject("packages")
            ?: throw MetadataVerificationException("MISSING_PACKAGES", "Repository metadata missing packages map")

        val selectedPackages = SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER.map { packageName ->
            val pkgJson = packagesObj.optJSONObject(packageName)
                ?: throw MetadataVerificationException(
                    "MISSING_PACKAGE",
                    "Repository metadata missing required package $packageName",
                )
            selectPackagePlan(packageName, pkgJson, device)
        }
        return PlayDownloadPlan(
            releaseTimestampEpochSec = timestamp,
            packages = selectedPackages,
        )
    }

    /** Returns true only for canonical HTTPS URLs pinned to `apps.grapheneos.org`. */
    fun isAllowedRepoUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = try {
            URI(url)
        } catch (_: Exception) {
            return false
        }
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (!REPO_HOST.equals(uri.host, ignoreCase = true)) return false
        if (uri.port != -1 && uri.port != 443) return false
        if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return false
        val path = uri.rawPath ?: return false
        if (path.contains("..") || path.contains("\\") || path.contains("//")) return false
        return path == "/metadata.1.0.sjson" || path.startsWith("/packages/")
    }

    private fun selectPackagePlan(
        packageName: String,
        pkgJson: JSONObject,
        device: DeviceProfile,
    ): PackageDownloadSpec {
        val signatures = readStringList(pkgJson.optJSONArray("signatures"))
            .map { it.trim().lowercase(Locale.ROOT) }
        if (signatures.isEmpty() || signatures.any { !SandboxedPlayPolicy.isOfficialGoogleSigner(it) }) {
            throw MetadataVerificationException(
                "UNTRUSTED_REPO_SIGNER",
                "Package $packageName declares unpinned signing certificate",
            )
        }

        if (!satisfiesStaticDeps(pkgJson, device)) {
            throw MetadataVerificationException(
                "INCOMPATIBLE_PACKAGE",
                "Package $packageName requires a different Android or GmsCompat version",
            )
        }

        val variantsObj = pkgJson.optJSONObject("variants")
            ?: throw MetadataVerificationException(
                "MISSING_VARIANTS",
                "Package $packageName has no variants in metadata",
            )
        val bestVariant = selectBestVariant(variantsObj, device)
            ?: throw MetadataVerificationException(
                "NO_COMPATIBLE_VARIANT",
                "No compatible stable variant of $packageName for SDK ${device.sdkInt} / ${device.primaryAbi}",
            )

        val versionCode = bestVariant.optLong("versionCode", 0L)
        if (versionCode <= 0L) {
            throw MetadataVerificationException("INVALID_VERSION", "Invalid versionCode for $packageName")
        }
        val versionName = bestVariant.optString("versionName", versionCode.toString())
        val minSdk = bestVariant.optInt("minSdk", 0)
        val splits = selectDeviceSplits(packageName, versionCode, bestVariant, device)
        val defaultSigner = resolveExpectedSigner(packageName, minSdk, signatures)

        return PackageDownloadSpec(
            packageName = packageName,
            versionCode = versionCode,
            versionName = versionName,
            allowedSigners = signatures,
            defaultSignerSha256 = defaultSigner,
            splits = splits,
        )
    }

    private fun selectBestVariant(
        variantsObj: JSONObject,
        device: DeviceProfile,
    ): JSONObject? {
        var best: JSONObject? = null
        var bestVersion = -1L
        var bestAbiMismatches = Int.MAX_VALUE

        val keys = variantsObj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val variant = variantsObj.optJSONObject(key) ?: continue
            val channel = variant.optString("channel", "stable")
            if (!"stable".equals(channel, ignoreCase = true)) continue

            val minSdk = variant.optInt("minSdk", 0)
            val maxSdk = variant.optInt("maxSdk", Int.MAX_VALUE)
            if (minSdk > device.sdkInt || maxSdk < device.sdkInt) continue

            val abis = readStringList(variant.optJSONArray("abis"))
            if (abis.isNotEmpty() && device.primaryAbi !in abis) continue

            if (!satisfiesStaticDeps(variant, device)) continue

            val versionCode = variant.optLong("versionCode", key.toLongOrNull() ?: 0L)
            if (versionCode <= 0L) continue

            val abiMismatches = if (abis.isEmpty()) {
                0
            } else {
                abis.count { it !in device.supportedAbis } + device.supportedAbis.count { it !in abis }
            }

            if (versionCode > bestVersion || (versionCode == bestVersion && abiMismatches < bestAbiMismatches)) {
                best = variant
                bestVersion = versionCode
                bestAbiMismatches = abiMismatches
            }
        }
        return best
    }

    private fun satisfiesStaticDeps(metadata: JSONObject, device: DeviceProfile): Boolean {
        if (!metadata.has("staticDeps")) return true
        val deps = metadata.optJSONArray("staticDeps") ?: return false
        for (index in 0 until deps.length()) {
            val dep = deps.opt(index) as? String ?: return false
            val tokens = dep.trim().split(Regex("\\s+"))
            if (tokens.size != 3) return false
            val actual = when (tokens[0]) {
                "android" -> device.sdkInt.toLong()
                SandboxedPlayPolicy.GMS_COMPAT_PACKAGE -> device.gmsCompatVersionCode
                else -> return false
            }
            val required = tokens[2].toLongOrNull()?.takeIf { it >= 0 } ?: return false
            if (actual <= 0) return false
            val accepted = when (tokens[1]) {
                ">=" -> actual >= required
                "==" -> actual == required
                "<" -> actual < required
                else -> false
            }
            if (!accepted) return false
        }
        return true
    }

    private fun selectDeviceSplits(
        packageName: String,
        versionCode: Long,
        variant: JSONObject,
        device: DeviceProfile,
    ): List<SplitDownloadSpec> {
        val apks = variant.optJSONArray("apks")
        val hashes = variant.optJSONArray("apkHashes")
        val sizes = variant.optJSONArray("apkSizes")
        if (apks == null || hashes == null || sizes == null
            || apks.length() == 0
            || apks.length() != hashes.length()
            || apks.length() != sizes.length()
        ) {
            throw MetadataVerificationException(
                "MALFORMED_VARIANT_APKS",
                "Variant $versionCode of $packageName has mismatched APK metadata arrays",
            )
        }

        val primaryAbiQualifier = ABI_QUALIFIER_BY_OS_NAME[device.primaryAbi]
            ?: device.primaryAbi.replace('-', '_')
        val normalizedLanguages = device.languageTags
            .mapNotNull { it.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_').ifBlank { null } }
            .toMutableSet()
        if (normalizedLanguages.isEmpty()) {
            normalizedLanguages.add("en")
        }

        val prefix = STAGED_PREFIX_BY_PACKAGE[packageName]
            ?: throw MetadataVerificationException("UNKNOWN_PACKAGE", "Unsupported package: $packageName")

        val unconditional = mutableListOf<SplitDownloadSpec>()
        val abiSplits = mutableListOf<SplitDownloadSpec>()
        val languageSplits = mutableListOf<SplitDownloadSpec>()
        val englishFallbackSplits = mutableListOf<SplitDownloadSpec>()
        val densityBuckets = sortedMapOf<Int, MutableList<SplitDownloadSpec>>()

        for (i in 0 until apks.length()) {
            val remoteName = apks.optString(i, "")
            val sha256 = hashes.optString(i, "").trim().lowercase(Locale.ROOT)
            val sizeBytes = sizes.optLong(i, -1L)
            if (!SandboxedPlayPolicy.isSafeApkFileName(remoteName) || sizeBytes <= 0L) {
                throw MetadataVerificationException(
                    "INVALID_SPLIT_METADATA",
                    "Unsafe split metadata in $packageName: $remoteName",
                )
            }
            val stagedName = "${prefix}__$remoteName"
            if (!SandboxedPlayPolicy.isSafeApkFileName(stagedName)) {
                throw MetadataVerificationException("UNSAFE_FILENAME", "Unsafe staged filename: $stagedName")
            }
            val downloadUrl = "$REPO_BASE_URL/packages/$packageName/$versionCode/$remoteName"
            if (!isAllowedRepoUrl(downloadUrl)) {
                throw MetadataVerificationException("UNSAFE_DOWNLOAD_URL", "Refused download URL: $downloadUrl")
            }
            val spec = SplitDownloadSpec(
                remoteFileName = remoteName,
                stagedFileName = stagedName,
                downloadUrl = downloadUrl,
                sha256 = sha256,
                sizeBytes = sizeBytes,
            )

            val configIdx = remoteName.lastIndexOf("config.")
            if (configIdx < 0) {
                unconditional.add(spec)
            } else {
                val qualifier = remoteName.substring(configIdx + "config.".length, remoteName.length - ".apk".length)
                when {
                    qualifier.endsWith("dpi") -> {
                        val dpi = DENSITY_DPI_BY_QUALIFIER[qualifier] ?: 0
                        if (dpi > 0) {
                            densityBuckets.getOrPut(dpi) { mutableListOf() }.add(spec)
                        }
                    }
                    qualifier in KNOWN_ABI_QUALIFIERS -> {
                        if (qualifier == primaryAbiQualifier) {
                            abiSplits.add(spec)
                        }
                    }
                    else -> {
                        val normalizedQualifier = qualifier.lowercase(Locale.ROOT)
                        if (normalizedQualifier in normalizedLanguages) {
                            languageSplits.add(spec)
                        }
                        if (normalizedQualifier == "en") {
                            englishFallbackSplits.add(spec)
                        }
                    }
                }
            }
        }

        val ordered = mutableListOf<SplitDownloadSpec>()
        val baseApk = unconditional.firstOrNull { it.remoteFileName == "base.apk" }
            ?: throw MetadataVerificationException("MISSING_BASE_APK", "Variant $versionCode of $packageName lacks base.apk")
        ordered.add(baseApk)
        ordered.addAll(unconditional.filter { it.remoteFileName != "base.apk" })
        ordered.addAll(abiSplits)
        if (languageSplits.isNotEmpty()) {
            ordered.addAll(languageSplits)
        } else {
            ordered.addAll(englishFallbackSplits)
        }
        if (densityBuckets.isNotEmpty()) {
            val chosenDpi = densityBuckets.keys.firstOrNull { it >= device.densityDpi } ?: densityBuckets.keys.last()
            ordered.addAll(densityBuckets[chosenDpi].orEmpty())
        }

        if (ordered.size > SandboxedPlayPolicy.MAX_SPLITS_PER_PACKAGE) {
            throw MetadataVerificationException(
                "TOO_MANY_SPLITS",
                "Selected ${ordered.size} splits for $packageName (max ${SandboxedPlayPolicy.MAX_SPLITS_PER_PACKAGE})",
            )
        }
        var cumulative = 0L
        for (split in ordered) {
            if (cumulative > SandboxedPlayPolicy.MAX_PACKAGE_TOTAL_BYTES - split.sizeBytes) {
                throw MetadataVerificationException(
                    "PACKAGE_SIZE_EXCEEDED",
                    "Cumulative size for $packageName exceeds permitted limit",
                )
            }
            cumulative += split.sizeBytes
        }
        return ordered
    }

    private fun resolveExpectedSigner(
        packageName: String,
        minSdk: Int,
        allowedSigners: List<String>,
    ): String {
        if (packageName == SandboxedPlayPolicy.PACKAGE_GMS
            && minSdk >= 35
            && SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256 in allowedSigners
        ) {
            return SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256
        }
        return allowedSigners.first()
    }

    private fun readStringList(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            val value = array.optString(i, "")
            if (value.isNotBlank()) out.add(value)
        }
        return out
    }
}
