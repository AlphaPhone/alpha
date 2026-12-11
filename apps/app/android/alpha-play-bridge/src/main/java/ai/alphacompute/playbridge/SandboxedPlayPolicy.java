package ai.alphacompute.playbridge;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure JVM fail-closed policy verifier for Sandboxed Google Play matching
 * {@code apps/app/aosp/sandboxed-play/gmscompat-pin.json} and {@code PlayPackageVerifier}.
 */
public final class SandboxedPlayPolicy {
    /** Legacy official Google LLC APK signing certificate SHA-256 for GSF, GMS, and Play Store. */
    public static final String OFFICIAL_GOOGLE_SIGNER_SHA256 =
        "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83";

    /** Rotated official Google Inc. v3 APK signing certificate SHA-256 for GSF, GMS, and Play Store. */
    public static final String OFFICIAL_GOOGLE_SIGNER_V3_SHA256 =
        "7ce83c1b71f3d572fed04c8d40c5cb10ff75e6d87d9df6fbd53f0468c2905053";

    /** Rotated official Google Inc. v3 APK signing certificate SHA-256 for GMS Android 15+ builds. */
    public static final String OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256 =
        "5f2391277b1dbd489000467e4c2fa6af802430080457dce2f618992e9dfb5402";

    /** Closed pinned set of official Google signing certificate SHA-256 digests. */
    public static final List<String> OFFICIAL_GOOGLE_SIGNER_SHA256S = List.of(
        OFFICIAL_GOOGLE_SIGNER_SHA256,
        OFFICIAL_GOOGLE_SIGNER_V3_SHA256,
        OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256
    );

    /** Package ID for GrapheneOS GmsCompat runtime. */
    public static final String GMS_COMPAT_PACKAGE = "app.grapheneos.gmscompat";

    /** Package ID for Alpha's privileged unprivileged-session Play installer service. */
    public static final String INSTALLER_PACKAGE = "ai.alphacompute.playinstaller";

    /** Bound service action exposed by {@code AlphaPlayInstallerService}. */
    public static final String INSTALLER_ACTION =
        "ai.alphacompute.playinstaller.ACTION_INSTALL_SANDBOXED_PLAY";

    /** Package ID for Google Services Framework. */
    public static final String PACKAGE_GSF = "com.google.android.gsf";

    /** Package ID for Google Play Services. */
    public static final String PACKAGE_GMS = "com.google.android.gms";

    /** Package ID for Google Play Store. */
    public static final String PACKAGE_VENDING = "com.android.vending";

    /** Strict dependency-ordered install sequence. */
    public static final List<String> REQUIRED_INSTALL_ORDER = List.of(
        PACKAGE_GSF,
        PACKAGE_GMS,
        PACKAGE_VENDING
    );

    /** Strict reverse dependency order for removing sandboxed Google packages. */
    public static final List<String> REQUIRED_UNINSTALL_ORDER = List.of(
        PACKAGE_VENDING,
        PACKAGE_GMS,
        PACKAGE_GSF
    );

    /** Supported release manifest schema version. */
    public static final int SUPPORTED_SCHEMA_VERSION = 1;

    /** Maximum number of APK splits accepted in one multi-split package entry. */
    public static final int MAX_SPLITS_PER_PACKAGE = 32;

    /** Maximum cumulative size across all splits of one package entry. */
    public static final long MAX_PACKAGE_TOTAL_BYTES = 512L * 1024L * 1024L;

    private static final Pattern HEX_SHA256 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern SAFE_APK_FILENAME = Pattern.compile("^[A-Za-z0-9._-]+\\.apk$");
    private static final long MAX_SINGLE_APK_BYTES = 512L * 1024L * 1024L;

    private SandboxedPlayPolicy() {}

    /** Returns true only when {@code sha256Hex} matches one of the pinned official Google certificates. */
    public static boolean isOfficialGoogleSigner(String sha256Hex) {
        String normalized = normalizeHex(sha256Hex);
        if (!HEX_SHA256.matcher(normalized).matches()) {
            return false;
        }
        for (String pinned : OFFICIAL_GOOGLE_SIGNER_SHA256S) {
            if (constantTimeHexEquals(pinned, normalized)) {
                return true;
            }
        }
        return false;
    }

    /** Observed package facts for one Google Play component on the device. */
    public record PackageInspection(
        String packageName,
        boolean installed,
        long versionCode,
        String sourceDir,
        boolean systemApp,
        boolean updatedSystemApp,
        boolean privilegedApp,
        boolean hasMultipleSigners,
        List<String> signerSha256s
    ) {
        public PackageInspection {
            signerSha256s = signerSha256s == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(signerSha256s));
        }

        /** Returns a clean absent package snapshot. */
        public static PackageInspection absent(String packageName) {
            return new PackageInspection(
                packageName,
                false,
                0L,
                "",
                false,
                false,
                false,
                false,
                Collections.emptyList()
            );
        }

        /** Returns true when this package lives strictly inside {@code /data/app/} with zero system or privileged flags. */
        public boolean isSandboxedUserApp() {
            if (!installed) return true;
            return isSandboxedLocation(sourceDir) && !systemApp && !updatedSystemApp && !privilegedApp;
        }

        /** Returns true when this package carries a single signer matching Google's pinned release certificates. */
        public boolean hasOfficialGoogleSigner() {
            if (!installed) return true;
            if (hasMultipleSigners || signerSha256s == null || signerSha256s.size() != 1) {
                return false;
            }
            return isOfficialGoogleSigner(signerSha256s.get(0));
        }

        /** Returns 1 when installed with privileged or system grants, else 0. */
        public int privilegedGrantCount() {
            if (!installed) return 0;
            return (systemApp || updatedSystemApp || privilegedApp) ? 1 : 0;
        }
    }

    /** Aggregated sandbox audit across GmsCompat, AlphaPlayInstaller, and all three Google packages. */
    public record SandboxAudit(
        String phase,
        boolean gmsCompatReady,
        boolean gmsCompatPresent,
        boolean installerPresent,
        PackageInspection gsf,
        PackageInspection gms,
        PackageInspection store,
        int googlePrivAppGrants,
        boolean sandboxedInDataApp,
        boolean signersVerified,
        String failureCode,
        String failureMessage
    ) {}

    /** Single split APK descriptor belonging to a multi-split package manifest entry. */
    public record SplitApkSpec(
        String apkFileName,
        String apkSha256,
        long sizeBytes
    ) {}

    /** Single package descriptor inside a Sandboxed Google Play release manifest (single or multi-split). */
    public record ManifestPackageSpec(
        String packageName,
        long versionCode,
        String apkFileName,
        String apkSha256,
        String signerSha256,
        long sizeBytes,
        List<SplitApkSpec> splits
    ) {
        public ManifestPackageSpec {
            splits = splits == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(splits));
        }

        /** Backward-compatible single-APK constructor. */
        public ManifestPackageSpec(
            String packageName,
            long versionCode,
            String apkFileName,
            String apkSha256,
            String signerSha256,
            long sizeBytes
        ) {
            this(
                packageName,
                versionCode,
                apkFileName,
                apkSha256,
                signerSha256,
                sizeBytes,
                Collections.emptyList()
            );
        }

        /** Returns the effective split list, defaulting to the single primary APK when {@code splits} is empty. */
        public List<SplitApkSpec> effectiveSplits() {
            if (!splits.isEmpty()) {
                return splits;
            }
            return List.of(new SplitApkSpec(apkFileName, apkSha256, sizeBytes));
        }

        /** Returns true when this package entry carries multiple split APKs. */
        public boolean isMultiSplit() {
            return effectiveSplits().size() > 1;
        }
    }

    /** Release manifest describing the verified GSF, GMS, and Play Store APKs. */
    public record InstallManifestSpec(
        int schemaVersion,
        String channel,
        long releaseTimestampEpochSec,
        List<ManifestPackageSpec> entries
    ) {}

    /** Machine-readable verification outcome. */
    public record ValidationOutcome(boolean ok, String failureCode, String message) {
        /** Returns a passing outcome. */
        public static ValidationOutcome pass() {
            return new ValidationOutcome(true, "", "ok");
        }

        /** Returns a failing outcome with a stable code. */
        public static ValidationOutcome fail(String failureCode, String message) {
            return new ValidationOutcome(false, failureCode, message);
        }
    }

    /** Returns true only when {@code apkFileName} is a safe bare APK filename without traversal. */
    public static boolean isSafeApkFileName(String apkFileName) {
        return apkFileName != null
            && !apkFileName.contains("..")
            && SAFE_APK_FILENAME.matcher(apkFileName).matches();
    }

    /** Returns true only when {@code sourceDir} points into the unprivileged {@code /data/app/} partition. */
    public static boolean isSandboxedLocation(String sourceDir) {
        if (sourceDir == null
            || !sourceDir.startsWith("/data/app/")
            || sourceDir.length() <= "/data/app/".length()
            || sourceDir.contains("..")
            || sourceDir.contains("\\")) {
            return false;
        }
        for (int i = 0; i < sourceDir.length(); i++) {
            char ch = sourceDir.charAt(i);
            if (ch < 0x20 || ch == 0x7f) {
                return false;
            }
        }
        return true;
    }

    /** Computes a fail-closed sandbox audit across GmsCompat, installer, and all three Google packages. */
    public static SandboxAudit auditSandbox(
        boolean gmsCompatPresent,
        boolean installerPresent,
        PackageInspection gsf,
        PackageInspection gms,
        PackageInspection store
    ) {
        PackageInspection safeGsf = gsf == null ? PackageInspection.absent(PACKAGE_GSF) : gsf;
        PackageInspection safeGms = gms == null ? PackageInspection.absent(PACKAGE_GMS) : gms;
        PackageInspection safeStore = store == null ? PackageInspection.absent(PACKAGE_VENDING) : store;
        boolean gmsCompatReady = gmsCompatPresent && installerPresent;

        int privGrants = safeGsf.privilegedGrantCount()
            + safeGms.privilegedGrantCount()
            + safeStore.privilegedGrantCount();
        boolean allInDataApp = safeGsf.isSandboxedUserApp()
            && safeGms.isSandboxedUserApp()
            && safeStore.isSandboxedUserApp();
        boolean signersOk = safeGsf.hasOfficialGoogleSigner()
            && safeGms.hasOfficialGoogleSigner()
            && safeStore.hasOfficialGoogleSigner();

        if (privGrants > 0) {
            return new SandboxAudit(
                "failed",
                gmsCompatReady,
                gmsCompatPresent,
                installerPresent,
                safeGsf,
                safeGms,
                safeStore,
                privGrants,
                false,
                signersOk,
                "PRIVILEGED_GRANT_DETECTED",
                "Google packages must hold zero privileged or system grants"
            );
        }
        if (!allInDataApp) {
            return new SandboxAudit(
                "failed",
                gmsCompatReady,
                gmsCompatPresent,
                installerPresent,
                safeGsf,
                safeGms,
                safeStore,
                0,
                false,
                signersOk,
                "UNSANDBOXED_PARTITION",
                "Google packages must reside strictly inside /data/app"
            );
        }
        if (!signersOk) {
            return new SandboxAudit(
                "failed",
                gmsCompatReady,
                gmsCompatPresent,
                installerPresent,
                safeGsf,
                safeGms,
                safeStore,
                0,
                true,
                false,
                "SIGNING_CERT_MISMATCH",
                "Installed Google package does not match pinned official Google certificate"
            );
        }
        if ((safeGms.installed() && !safeGsf.installed()) || (safeStore.installed() && !safeGms.installed())) {
            return new SandboxAudit(
                "failed",
                gmsCompatReady,
                gmsCompatPresent,
                installerPresent,
                safeGsf,
                safeGms,
                safeStore,
                0,
                true,
                true,
                "INVALID_INSTALL_ORDER",
                "Installed Google Play components violate GSF -> GMS -> Play Store dependency order"
            );
        }
        if (gmsCompatReady && safeGsf.installed() && safeGms.installed() && safeStore.installed()) {
            return new SandboxAudit(
                "installed",
                true,
                gmsCompatPresent,
                installerPresent,
                safeGsf,
                safeGms,
                safeStore,
                0,
                true,
                true,
                "",
                ""
            );
        }
        String code = gmsCompatReady ? "" : (!gmsCompatPresent ? "GMS_COMPAT_MISSING" : "INSTALLER_MISSING");
        String msg = gmsCompatReady
            ? ""
            : (!gmsCompatPresent ? "GrapheneOS GmsCompat runtime is not present on this OS build" : "AlphaPlayInstaller system service is unavailable");
        return new SandboxAudit(
            "idle",
            gmsCompatReady,
            gmsCompatPresent,
            installerPresent,
            safeGsf,
            safeGms,
            safeStore,
            0,
            true,
            true,
            code,
            msg
        );
    }

    /** Validates a release manifest for schema, strict GSF -> GMS -> Play Store ordering, safe filenames, and Google signer pin. */
    public static ValidationOutcome validateManifest(InstallManifestSpec manifest) {
        if (manifest == null) {
            return ValidationOutcome.fail("NULL_MANIFEST", "Manifest is required");
        }
        if (manifest.schemaVersion() != SUPPORTED_SCHEMA_VERSION) {
            return ValidationOutcome.fail("UNSUPPORTED_SCHEMA", "Expected schemaVersion " + SUPPORTED_SCHEMA_VERSION);
        }
        if (manifest.channel() == null || manifest.channel().isBlank()) {
            return ValidationOutcome.fail("INVALID_CHANNEL", "Release channel must be non-empty");
        }
        if (manifest.releaseTimestampEpochSec() <= 0L) {
            return ValidationOutcome.fail("INVALID_TIMESTAMP", "Release timestamp must be positive");
        }
        List<ManifestPackageSpec> entries = manifest.entries();
        if (entries == null || entries.size() != REQUIRED_INSTALL_ORDER.size()) {
            return ValidationOutcome.fail("INVALID_ENTRY_COUNT", "Manifest must declare GSF, GMS, and Play Store");
        }
        List<String> declaredOrder = new ArrayList<>(entries.size());
        Set<String> seen = new HashSet<>();
        for (ManifestPackageSpec entry : entries) {
            if (entry == null || entry.packageName() == null) {
                return ValidationOutcome.fail("NULL_ENTRY", "Manifest contains a null entry");
            }
            if (!seen.add(entry.packageName())) {
                return ValidationOutcome.fail("DUPLICATE_PACKAGE", "Duplicate package entry: " + entry.packageName());
            }
            ValidationOutcome entryOutcome = validateEntry(entry);
            if (!entryOutcome.ok()) {
                return entryOutcome;
            }
            declaredOrder.add(entry.packageName());
        }
        if (!REQUIRED_INSTALL_ORDER.equals(declaredOrder)) {
            return ValidationOutcome.fail("INVALID_INSTALL_ORDER", "Install order must be GSF -> GMS -> Play Store");
        }
        return ValidationOutcome.pass();
    }

    /** Validates prerequisite ordering before staging one Google package. */
    public static ValidationOutcome validateStepOrder(String targetPackage, Set<String> alreadyInstalled) {
        if (targetPackage == null || !REQUIRED_INSTALL_ORDER.contains(targetPackage)) {
            return ValidationOutcome.fail("UNKNOWN_PACKAGE", "Unsupported package: " + targetPackage);
        }
        String expected = nextRequiredPackage(alreadyInstalled);
        if (!targetPackage.equals(expected)) {
            return ValidationOutcome.fail(
                "ORDER_INVARIANT_BROKEN",
                "Expected next package " + expected + ", got " + targetPackage
            );
        }
        return ValidationOutcome.pass();
    }

    /** Returns the next required package in GSF -> GMS -> Play Store order, or {@code null} when all three are present. */
    public static String nextRequiredPackage(Set<String> alreadyInstalled) {
        Set<String> installed = alreadyInstalled == null ? Collections.emptySet() : alreadyInstalled;
        for (String required : REQUIRED_INSTALL_ORDER) {
            if (!installed.contains(required)) {
                return required;
            }
        }
        return null;
    }

    /** Computes lowercase hexadecimal SHA-256 digest of raw bytes. */
    public static String sha256Hex(byte[] bytes) {
        if (bytes == null) {
            throw new IllegalArgumentException("bytes must not be null");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(bytes);
            return bytesToHex(hashed);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    static String bytesToHex(byte[] hashed) {
        StringBuilder out = new StringBuilder(hashed.length * 2);
        for (byte value : hashed) {
            out.append(Character.forDigit((value >> 4) & 0xf, 16));
            out.append(Character.forDigit(value & 0xf, 16));
        }
        return out.toString();
    }

    /** Constant-time equality comparison for lowercase/uppercase hex SHA-256 strings. */
    public static boolean constantTimeHexEquals(String expectedHex, String actualHex) {
        byte[] expected = hexToBytes(normalizeHex(expectedHex));
        byte[] actual = hexToBytes(normalizeHex(actualHex));
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected, actual);
    }

    private static ValidationOutcome validateEntry(ManifestPackageSpec entry) {
        if (!REQUIRED_INSTALL_ORDER.contains(entry.packageName())) {
            return ValidationOutcome.fail("UNKNOWN_PACKAGE", "Unknown package: " + entry.packageName());
        }
        if (entry.versionCode() <= 0L) {
            return ValidationOutcome.fail("INVALID_VERSION", "versionCode must be positive");
        }
        if (!isSafeApkFileName(entry.apkFileName())) {
            return ValidationOutcome.fail("UNSAFE_FILENAME", "Unsafe APK filename: " + entry.apkFileName());
        }
        if (entry.sizeBytes() <= 0L || entry.sizeBytes() > MAX_SINGLE_APK_BYTES) {
            return ValidationOutcome.fail("INVALID_SIZE", "APK size outside bounds");
        }
        if (!HEX_SHA256.matcher(normalizeHex(entry.apkSha256())).matches()) {
            return ValidationOutcome.fail("INVALID_APK_SHA256", "Malformed APK SHA-256");
        }
        if (!isOfficialGoogleSigner(entry.signerSha256())) {
            return ValidationOutcome.fail("UNTRUSTED_MANIFEST_SIGNER", "Manifest signer must match pinned Google certificate");
        }
        List<SplitApkSpec> splits = entry.effectiveSplits();
        if (splits.isEmpty() || splits.size() > MAX_SPLITS_PER_PACKAGE) {
            return ValidationOutcome.fail(
                "INVALID_SPLIT_COUNT",
                "Split count must be between 1 and " + MAX_SPLITS_PER_PACKAGE
            );
        }
        Set<String> seenNames = new HashSet<>();
        long cumulativeBytes = 0L;
        for (SplitApkSpec split : splits) {
            if (split == null) {
                return ValidationOutcome.fail("NULL_SPLIT", "Split entry is null");
            }
            if (!isSafeApkFileName(split.apkFileName())) {
                return ValidationOutcome.fail("UNSAFE_FILENAME", "Unsafe split APK filename: " + split.apkFileName());
            }
            if (!seenNames.add(split.apkFileName())) {
                return ValidationOutcome.fail("DUPLICATE_SPLIT_FILENAME", "Duplicate split filename: " + split.apkFileName());
            }
            if (split.sizeBytes() <= 0L || split.sizeBytes() > MAX_SINGLE_APK_BYTES) {
                return ValidationOutcome.fail("INVALID_SIZE", "Split APK size outside bounds");
            }
            if (cumulativeBytes > MAX_PACKAGE_TOTAL_BYTES - split.sizeBytes()) {
                return ValidationOutcome.fail("PACKAGE_SIZE_EXCEEDED", "Cumulative split size exceeds bounds");
            }
            cumulativeBytes += split.sizeBytes();
            if (!HEX_SHA256.matcher(normalizeHex(split.apkSha256())).matches()) {
                return ValidationOutcome.fail("INVALID_APK_SHA256", "Malformed split APK SHA-256");
            }
        }
        SplitApkSpec primary = splits.get(0);
        if (!entry.apkFileName().equals(primary.apkFileName())
            || entry.sizeBytes() != primary.sizeBytes()
            || !constantTimeHexEquals(entry.apkSha256(), primary.apkSha256())) {
            return ValidationOutcome.fail("PRIMARY_SPLIT_MISMATCH", "Primary APK and first split metadata disagree");
        }
        return ValidationOutcome.pass();
    }

    private static String normalizeHex(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private static byte[] hexToBytes(String hex) {
        if (hex == null || hex.length() != 64) {
            return null;
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
