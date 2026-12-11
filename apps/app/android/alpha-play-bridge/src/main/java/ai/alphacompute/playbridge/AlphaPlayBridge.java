package ai.alphacompute.playbridge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Android bridge orchestrating Sandboxed Google Play status audits, fail-closed
 * GSF -> GMS -> Play Store verified installation, and user-app removal.
 */
public final class AlphaPlayBridge {
    /** Cross-process Binder interface descriptor matching {@code AlphaPlayInstallerService.BINDER_DESCRIPTOR}. */
    public static final String INSTALLER_BINDER_DESCRIPTOR =
        "ai.alphacompute.playinstaller.IAlphaPlayInstaller";

    /** Binder transaction code matching {@code AlphaPlayInstallerService.TRANSACTION_INSTALL_PACKAGE}. */
    public static final int TRANSACTION_INSTALL_PACKAGE = IBinder.FIRST_CALL_TRANSACTION;

    /** Binder transaction code matching {@code AlphaPlayInstallerService.TRANSACTION_INSTALL_PACKAGE_SPLITS}. */
    public static final int TRANSACTION_INSTALL_PACKAGE_SPLITS = IBinder.FIRST_CALL_TRANSACTION + 1;

    private static final String DEFAULT_STAGED_DIR = "sandboxed-play";
    private static final long BIND_TIMEOUT_MS = 10_000L;
    private static final long MAX_MANIFEST_BYTES = 256L * 1024L;
    private static final int HASH_BUFFER_BYTES = 8 * 1024;

    /** Port querying installed package metadata and AOSP GmsCompat readiness. */
    public interface PackageInspector {
        /** Returns true when {@code app.grapheneos.gmscompat} is installed as a system package. */
        boolean isGmsCompatPresent();

        /** Returns true when {@code ai.alphacompute.playinstaller} exposes the installer service action. */
        boolean isInstallerServicePresent();

        /** Inspects one package name, returning an absent record if not installed. */
        SandboxedPlayPolicy.PackageInspection inspect(String packageName);
    }

    /** Port delegating verified package commits and user-app uninstallation to Android / AlphaPlayInstaller. */
    public interface InstallerGateway {
        /** Loads the staged Sandboxed Google Play release manifest from local app storage, or returns {@code null} if absent. */
        default SandboxedPlayPolicy.InstallManifestSpec loadStagedManifest() {
            return null;
        }

        /** Verifies staged artifacts for the release manifest before any install session starts. */
        SandboxedPlayPolicy.ValidationOutcome verifyRelease(SandboxedPlayPolicy.InstallManifestSpec manifest);

        /** Installs one verified package strictly as an unprivileged {@code /data/app} user app. */
        SandboxedPlayPolicy.ValidationOutcome installPackage(SandboxedPlayPolicy.ManifestPackageSpec entry);

        /** Uninstalls one unprivileged {@code /data/app} Google package. */
        SandboxedPlayPolicy.ValidationOutcome uninstallPackage(String packageName);
    }

    /** Callback receiving deterministic install phase transitions. */
    public interface ProgressListener {
        /** Invoked whenever the active install phase advances or settles. */
        void onPhase(String phase, String packageName, String failureCode);
    }

    private final PackageInspector inspector;
    private final InstallerGateway gateway;
    private final AtomicBoolean operationInFlight = new AtomicBoolean(false);

    /** Constructs a bridge backed by live Android {@link PackageManager} and {@code AlphaPlayInstaller}. */
    public AlphaPlayBridge(Context context) {
        this(
            new AndroidPackageInspector(Objects.requireNonNull(context, "context").getApplicationContext()),
            new AndroidInstallerGateway(context.getApplicationContext())
        );
    }

    /** Returns the private app-local staging directory used by {@code AlphaPlayBridge}. */
    public static Path stagingDirectory(Context context) {
        Context appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        return appContext.getNoBackupFilesDir().toPath().resolve(DEFAULT_STAGED_DIR);
    }

    /** Constructs a bridge with explicit ports for deterministic JVM unit verification. */
    public AlphaPlayBridge(PackageInspector inspector, InstallerGateway gateway) {
        this.inspector = Objects.requireNonNull(inspector, "inspector");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    /** Audits current GmsCompat readiness, package installation status, and zero-priv-app isolation. */
    public SandboxedPlayPolicy.SandboxAudit audit() {
        return SandboxedPlayPolicy.auditSandbox(
            inspector.isGmsCompatPresent(),
            inspector.isInstallerServicePresent(),
            inspector.inspect(SandboxedPlayPolicy.PACKAGE_GSF),
            inspector.inspect(SandboxedPlayPolicy.PACKAGE_GMS),
            inspector.inspect(SandboxedPlayPolicy.PACKAGE_VENDING)
        );
    }

    /** Serializes the live sandbox audit into the JSON contract consumed by the Alpha app. */
    public JSONObject statusJson() throws JSONException {
        return serializeAudit(audit());
    }

    /**
     * Fails closed unless GmsCompat is ready, zero privileged Google grants exist, and the
     * supplied manifest passes cryptographic and ordering verification.
     */
    public JSONObject verifyRelease(JSONObject manifestJson) throws JSONException {
        SandboxedPlayPolicy.SandboxAudit current = audit();
        if (!current.gmsCompatReady()) {
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(
                    current.failureCode().isEmpty() ? "GMS_COMPAT_MISSING" : current.failureCode(),
                    current.failureMessage().isEmpty() ? "GmsCompat runtime unavailable" : current.failureMessage()
                ),
                current
            );
        }
        if (current.googlePrivAppGrants() > 0 || !current.sandboxedInDataApp() || !current.signersVerified()) {
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(
                    current.failureCode().isEmpty() ? "PRIVILEGED_GRANT_DETECTED" : current.failureCode(),
                    current.failureMessage().isEmpty() ? "Sandbox preconditions not met" : current.failureMessage()
                ),
                current
            );
        }
        SandboxedPlayPolicy.InstallManifestSpec manifest = resolveManifest(manifestJson);
        SandboxedPlayPolicy.ValidationOutcome manifestCheck = SandboxedPlayPolicy.validateManifest(manifest);
        if (!manifestCheck.ok()) {
            return serializeOutcome(manifestCheck, current);
        }
        SandboxedPlayPolicy.ValidationOutcome gatewayCheck = gateway.verifyRelease(manifest);
        return serializeOutcome(gatewayCheck, audit());
    }

    /**
     * Installs one package from a validated release manifest only if it is the exact next
     * package required in GSF -> GMS -> Play Store order and zero privileged grants exist.
     */
    public JSONObject installPackage(String packageName, JSONObject manifestJson) throws JSONException {
        if (!operationInFlight.compareAndSet(false, true)) {
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(
                    "OPERATION_IN_PROGRESS",
                    "Another Sandboxed Google Play operation is already running"
                ),
                audit()
            );
        }
        try {
            SandboxedPlayPolicy.SandboxAudit before = audit();
            if (!before.gmsCompatReady()
                || before.googlePrivAppGrants() > 0
                || !before.sandboxedInDataApp()
                || !before.signersVerified()) {
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(
                        before.failureCode().isEmpty() ? "SANDBOX_PRECONDITION_FAILED" : before.failureCode(),
                        before.failureMessage().isEmpty() ? "Sandbox preconditions not met" : before.failureMessage()
                    ),
                    before
                );
            }
            SandboxedPlayPolicy.InstallManifestSpec manifest = resolveManifest(manifestJson);
            SandboxedPlayPolicy.ValidationOutcome manifestCheck = SandboxedPlayPolicy.validateManifest(manifest);
            if (!manifestCheck.ok()) {
                return serializeOutcome(manifestCheck, before);
            }
            Set<String> alreadyInstalled = upToDatePackageSet(before, manifest);
            SandboxedPlayPolicy.ValidationOutcome orderCheck =
                SandboxedPlayPolicy.validateStepOrder(packageName, alreadyInstalled);
            if (!orderCheck.ok()) {
                return serializeOutcome(orderCheck, before);
            }
            SandboxedPlayPolicy.ManifestPackageSpec targetEntry = findEntry(manifest, packageName);
            if (targetEntry == null) {
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail("UNKNOWN_PACKAGE", "Package missing from manifest"),
                    before
                );
            }
            SandboxedPlayPolicy.ValidationOutcome commitOutcome = gateway.installPackage(targetEntry);
            SandboxedPlayPolicy.SandboxAudit after = audit();
            return serializeOutcome(checkInstallReceipt(commitOutcome, after, manifest, packageName), after);
        } finally {
            operationInFlight.set(false);
        }
    }

    /**
     * Executes the complete fail-closed 1-tap Sandboxed Google Play installation workflow:
     * {@code verifying -> installing_gsf -> installing_gms -> installing_store -> installed | failed}.
     */
    public JSONObject installSuite(JSONObject manifestJson, ProgressListener listener) throws JSONException {
        if (!operationInFlight.compareAndSet(false, true)) {
            notifyProgress(listener, "failed", "", "OPERATION_IN_PROGRESS");
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(
                    "OPERATION_IN_PROGRESS",
                    "Another Sandboxed Google Play operation is already running"
                ),
                audit()
            );
        }
        try {
            notifyProgress(listener, "verifying", "", "");
            SandboxedPlayPolicy.SandboxAudit before = audit();
            if (!before.gmsCompatReady()) {
                String code = before.failureCode().isEmpty() ? "GMS_COMPAT_MISSING" : before.failureCode();
                notifyProgress(listener, "failed", "", code);
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(code, before.failureMessage()),
                    before
                );
            }
            if (before.googlePrivAppGrants() > 0 || !before.sandboxedInDataApp() || !before.signersVerified()) {
                String code = before.failureCode().isEmpty() ? "PRIVILEGED_GRANT_DETECTED" : before.failureCode();
                String msg = before.failureMessage().isEmpty() ? "Sandbox preconditions not met" : before.failureMessage();
                notifyProgress(listener, "failed", "", code);
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(code, msg),
                    before
                );
            }
            SandboxedPlayPolicy.InstallManifestSpec manifest = resolveManifest(manifestJson);
            SandboxedPlayPolicy.ValidationOutcome manifestCheck = SandboxedPlayPolicy.validateManifest(manifest);
            if (!manifestCheck.ok()) {
                notifyProgress(listener, "failed", "", manifestCheck.failureCode());
                return serializeOutcome(manifestCheck, before);
            }
            SandboxedPlayPolicy.ValidationOutcome verified = gateway.verifyRelease(manifest);
            if (!verified.ok()) {
                notifyProgress(listener, "failed", "", verified.failureCode());
                return serializeOutcome(verified, before);
            }
            Set<String> completed = upToDatePackageSet(before, manifest);
            for (SandboxedPlayPolicy.ManifestPackageSpec entry : manifest.entries()) {
                if (completed.contains(entry.packageName())) {
                    continue;
                }
                SandboxedPlayPolicy.ValidationOutcome orderCheck =
                    SandboxedPlayPolicy.validateStepOrder(entry.packageName(), completed);
                if (!orderCheck.ok()) {
                    notifyProgress(listener, "failed", entry.packageName(), orderCheck.failureCode());
                    return serializeOutcome(orderCheck, audit());
                }
                notifyProgress(listener, phaseForPackage(entry.packageName()), entry.packageName(), "");
                SandboxedPlayPolicy.ValidationOutcome stepResult = gateway.installPackage(entry);
                SandboxedPlayPolicy.SandboxAudit stepAudit = audit();
                SandboxedPlayPolicy.ValidationOutcome receipt =
                    checkInstallReceipt(stepResult, stepAudit, manifest, entry.packageName());
                if (!receipt.ok()) {
                    notifyProgress(listener, "failed", entry.packageName(), receipt.failureCode());
                    return serializeOutcome(receipt, stepAudit);
                }
                completed = upToDatePackageSet(stepAudit, manifest);
            }
            SandboxedPlayPolicy.SandboxAudit finalAudit = audit();
            if (!"installed".equals(finalAudit.phase())
                || upToDatePackageSet(finalAudit, manifest).size() != manifest.entries().size()) {
                String code = finalAudit.failureCode().isEmpty() ? "POST_INSTALL_INCOMPLETE" : finalAudit.failureCode();
                notifyProgress(listener, "failed", "", code);
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(code, "Final sandbox audit did not confirm installed state"),
                    finalAudit
                );
            }
            notifyProgress(listener, "installed", "", "");
            return serializeOutcome(SandboxedPlayPolicy.ValidationOutcome.pass(), finalAudit);
        } finally {
            operationInFlight.set(false);
        }
    }

    private static SandboxedPlayPolicy.ValidationOutcome checkInstallReceipt(
        SandboxedPlayPolicy.ValidationOutcome result,
        SandboxedPlayPolicy.SandboxAudit after,
        SandboxedPlayPolicy.InstallManifestSpec manifest,
        String packageName
    ) {
        if (!result.ok()) return result;
        if (!after.failureCode().isEmpty()) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(after.failureCode(), after.failureMessage());
        }
        for (SandboxedPlayPolicy.ManifestPackageSpec entry : manifest.entries()) {
            SandboxedPlayPolicy.PackageInspection installed = inspectionFor(after, entry.packageName());
            if (installed == null || !installed.installed() || installed.versionCode() < entry.versionCode()) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "POST_INSTALL_INCOMPLETE", "Expected version not installed for " + entry.packageName()
                );
            }
            if (packageName.equals(entry.packageName())) {
                if (!SandboxedPlayPolicy.constantTimeHexEquals(entry.signerSha256(), installed.signerSha256s().get(0))) {
                    return SandboxedPlayPolicy.ValidationOutcome.fail(
                        "SIGNING_CERT_MISMATCH", "Installed certificate differs from the verified release"
                    );
                }
                return result;
            }
        }
        return SandboxedPlayPolicy.ValidationOutcome.fail("UNKNOWN_PACKAGE", "Package missing from manifest");
    }

    /** Removes verified Google packages in reverse order, pausing for each Android confirmation. */
    public JSONObject uninstallSuite() throws JSONException {
        if (!operationInFlight.compareAndSet(false, true)) {
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(
                    "OPERATION_IN_PROGRESS",
                    "Another Sandboxed Google Play operation is already running"
                ),
                audit()
            );
        }
        try {
            SandboxedPlayPolicy.SandboxAudit before = audit();
            if (before.googlePrivAppGrants() > 0) {
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(
                        "PRIVILEGED_GRANT_DETECTED",
                        "Refusing to remove privileged system Google packages"
                    ),
                    before
                );
            }
            if (!before.sandboxedInDataApp() || !before.signersVerified()) {
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(before.failureCode(), before.failureMessage()), before
                );
            }
            for (String pkg : SandboxedPlayPolicy.REQUIRED_UNINSTALL_ORDER) {
                SandboxedPlayPolicy.PackageInspection inspection = inspector.inspect(pkg);
                if (!inspection.installed()) {
                    continue;
                }
                if (!inspection.isSandboxedUserApp()) {
                    return serializeOutcome(
                        SandboxedPlayPolicy.ValidationOutcome.fail(
                            "PRIVILEGED_GRANT_DETECTED",
                            "Refusing to remove non-sandboxed package: " + pkg
                        ),
                        audit()
                    );
                }
                if (!inspection.hasOfficialGoogleSigner()) {
                    return serializeOutcome(
                        SandboxedPlayPolicy.ValidationOutcome.fail(
                            "SIGNING_CERT_MISMATCH", "Refusing to remove an unverified package: " + pkg
                        ),
                        audit()
                    );
                }
                SandboxedPlayPolicy.ValidationOutcome removed = gateway.uninstallPackage(pkg);
                if (!removed.ok()) {
                    return serializeOutcome(removed, audit());
                }
                if (inspector.inspect(pkg).installed()) {
                    return serializeOutcome(
                        SandboxedPlayPolicy.ValidationOutcome.fail(
                            "UNINSTALL_PENDING", "Android confirmation is pending for " + pkg
                        ),
                        audit()
                    );
                }
            }
            SandboxedPlayPolicy.SandboxAudit after = audit();
            return serializeOutcome(
                installedPackageSet(after).isEmpty() ? SandboxedPlayPolicy.ValidationOutcome.pass()
                    : SandboxedPlayPolicy.ValidationOutcome.fail(
                        "POST_UNINSTALL_INCOMPLETE", "Google Play components are still installed"
                    ),
                after
            );
        } finally {
            operationInFlight.set(false);
        }
    }

    /**
     * Resolves a staged APK filename inside {@code stagingDir}, failing closed on path traversal,
     * symlinks, or missing regular files.
     */
    public static Path resolveStagedApkPath(Path stagingDir, String apkFileName) {
        if (stagingDir == null || !SandboxedPlayPolicy.isSafeApkFileName(apkFileName)) {
            return null;
        }
        Path normalizedRoot = stagingDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalizedRoot) || Files.isSymbolicLink(normalizedRoot)) {
            return null;
        }
        Path candidate = normalizedRoot.resolve(apkFileName).normalize();
        if (!candidate.startsWith(normalizedRoot) || candidate.equals(normalizedRoot)) {
            return null;
        }
        if (!Files.isRegularFile(candidate) || Files.isSymbolicLink(candidate)) {
            return null;
        }
        try {
            Path realRoot = normalizedRoot.toRealPath();
            Path realCandidate = candidate.toRealPath();
            if (!realCandidate.startsWith(realRoot) || realCandidate.equals(realRoot)) {
                return null;
            }
            return candidate;
        } catch (IOException unreadable) {
            return null;
        }
    }

    /** Verifies every staged APK declared in {@code manifest} for path safety, exact size, and SHA-256 integrity. */
    public static SandboxedPlayPolicy.ValidationOutcome verifyStagedArtifacts(
        Path stagingDir,
        SandboxedPlayPolicy.InstallManifestSpec manifest
    ) {
        SandboxedPlayPolicy.ValidationOutcome manifestCheck = SandboxedPlayPolicy.validateManifest(manifest);
        if (!manifestCheck.ok()) {
            return manifestCheck;
        }
        for (SandboxedPlayPolicy.ManifestPackageSpec entry : manifest.entries()) {
            SandboxedPlayPolicy.ValidationOutcome entryCheck = verifyStagedApkFile(stagingDir, entry);
            if (!entryCheck.ok()) {
                return entryCheck;
            }
        }
        return SandboxedPlayPolicy.ValidationOutcome.pass();
    }

    /** Verifies every staged APK split declared in {@code entry} for path containment, exact size, and streaming SHA-256. */
    public static SandboxedPlayPolicy.ValidationOutcome verifyStagedApkFile(
        Path stagingDir,
        SandboxedPlayPolicy.ManifestPackageSpec entry
    ) {
        if (entry == null) {
            return SandboxedPlayPolicy.ValidationOutcome.fail("NULL_ENTRY", "Manifest entry is required");
        }
        List<SandboxedPlayPolicy.SplitApkSpec> splits = entry.effectiveSplits();
        if (splits.isEmpty() || splits.size() > SandboxedPlayPolicy.MAX_SPLITS_PER_PACKAGE) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "INVALID_SPLIT_COUNT",
                "Split count outside bounds for " + entry.packageName()
            );
        }
        for (SandboxedPlayPolicy.SplitApkSpec split : splits) {
            SandboxedPlayPolicy.ValidationOutcome splitOutcome = verifyStagedSplitFile(stagingDir, split);
            if (!splitOutcome.ok()) {
                return splitOutcome;
            }
        }
        return SandboxedPlayPolicy.ValidationOutcome.pass();
    }

    private static SandboxedPlayPolicy.ValidationOutcome verifyStagedSplitFile(
        Path stagingDir,
        SandboxedPlayPolicy.SplitApkSpec split
    ) {
        if (split == null) {
            return SandboxedPlayPolicy.ValidationOutcome.fail("NULL_SPLIT", "Split entry is required");
        }
        Path stagedApk = resolveStagedApkPath(stagingDir, split.apkFileName());
        if (stagedApk == null) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "STAGED_APK_MISSING",
                "Verified staged APK missing or unsafe: " + split.apkFileName()
            );
        }
        try {
            long actualSize = Files.size(stagedApk);
            if (actualSize != split.sizeBytes()) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "STAGED_APK_SIZE_MISMATCH",
                    "Staged APK size mismatch for " + split.apkFileName()
                );
            }
            String actualSha256 = sha256FileHex(stagedApk);
            if (!SandboxedPlayPolicy.constantTimeHexEquals(split.apkSha256(), actualSha256)) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "STAGED_APK_SHA256_MISMATCH",
                    "Staged APK SHA-256 mismatch for " + split.apkFileName()
                );
            }
            return SandboxedPlayPolicy.ValidationOutcome.pass();
        } catch (IOException unreadable) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "STAGED_APK_UNREADABLE",
                "Unable to verify staged APK " + split.apkFileName()
            );
        }
    }

    private static String sha256FileHex(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[HASH_BUFFER_BYTES];
            try (InputStream input = Files.newInputStream(file)) {
                int read;
                while ((read = input.read(buf)) > 0) {
                    digest.update(buf, 0, read);
                }
            }
            return SandboxedPlayPolicy.bytesToHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    /** Executes one cross-process Binder transaction carrying entry metadata and a read-only APK descriptor. */
    static SandboxedPlayPolicy.ValidationOutcome transactInstall(
        IBinder binder,
        SandboxedPlayPolicy.ManifestPackageSpec entry,
        ParcelFileDescriptor apkFd
    ) {
        if (binder == null || entry == null || apkFd == null) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "INSTALLER_INVALID_ARGS",
                "Binder, manifest entry, and APK descriptor are required"
            );
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTALLER_BINDER_DESCRIPTOR);
            data.writeString(entry.packageName());
            data.writeLong(entry.versionCode());
            data.writeString(entry.apkFileName());
            data.writeString(entry.apkSha256());
            data.writeString(entry.signerSha256());
            data.writeLong(entry.sizeBytes());
            data.writeInt(1);
            apkFd.writeToParcel(data, 0);
            if (!binder.transact(TRANSACTION_INSTALL_PACKAGE, data, reply, 0)) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_TRANSACT_FAILED",
                    "AlphaPlayInstaller rejected install transaction for " + entry.packageName()
                );
            }
            return readInstallReceipt(reply);
        } catch (RemoteException | RuntimeException error) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "INSTALLER_IPC_ERROR",
                error.getMessage() == null ? "Binder IPC failed" : error.getMessage()
            );
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    /** Executes one cross-process Binder transaction carrying multi-split metadata and read-only APK descriptors. */
    static SandboxedPlayPolicy.ValidationOutcome transactInstallSplits(
        IBinder binder,
        SandboxedPlayPolicy.ManifestPackageSpec entry,
        List<ParcelFileDescriptor> splitFds
    ) {
        if (binder == null || entry == null || splitFds == null) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "INSTALLER_INVALID_ARGS",
                "Binder, manifest entry, and split APK descriptors are required"
            );
        }
        List<SandboxedPlayPolicy.SplitApkSpec> splits = entry.effectiveSplits();
        if (splits.isEmpty()
            || splits.size() > SandboxedPlayPolicy.MAX_SPLITS_PER_PACKAGE
            || splits.size() != splitFds.size()) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "INSTALLER_INVALID_ARGS",
                "Split APK descriptor count mismatch for " + entry.packageName()
            );
        }
        for (ParcelFileDescriptor fd : splitFds) {
            if (fd == null) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_INVALID_ARGS",
                    "Null split APK descriptor for " + entry.packageName()
                );
            }
        }
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(INSTALLER_BINDER_DESCRIPTOR);
            data.writeString(entry.packageName());
            data.writeLong(entry.versionCode());
            data.writeString(entry.signerSha256());
            data.writeInt(splits.size());
            for (int index = 0; index < splits.size(); index++) {
                SandboxedPlayPolicy.SplitApkSpec split = splits.get(index);
                data.writeString(split.apkFileName());
                data.writeString(split.apkSha256());
                data.writeLong(split.sizeBytes());
                data.writeInt(1);
                splitFds.get(index).writeToParcel(data, 0);
            }
            if (!binder.transact(TRANSACTION_INSTALL_PACKAGE_SPLITS, data, reply, 0)) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_TRANSACT_FAILED",
                    "AlphaPlayInstaller rejected multi-split install transaction for " + entry.packageName()
                );
            }
            return readInstallReceipt(reply);
        } catch (RemoteException | RuntimeException error) {
            return SandboxedPlayPolicy.ValidationOutcome.fail(
                "INSTALLER_IPC_ERROR",
                error.getMessage() == null ? "Binder IPC failed" : error.getMessage()
            );
        } finally {
            reply.recycle();
            data.recycle();
        }
    }

    private static SandboxedPlayPolicy.ValidationOutcome readInstallReceipt(Parcel reply) {
        reply.readException();
        int status = reply.readInt();
        String failureCode = reply.readString();
        String message = reply.readString();
        if (status == 1 && "".equals(failureCode) && message != null && reply.dataAvail() == 0) {
            return SandboxedPlayPolicy.ValidationOutcome.pass();
        }
        return SandboxedPlayPolicy.ValidationOutcome.fail(
            failureCode == null || failureCode.isBlank() ? "INSTALLER_FAILED" : failureCode,
            message == null || message.isBlank() ? "AlphaPlayInstaller refused package" : message
        );
    }

    private SandboxedPlayPolicy.InstallManifestSpec resolveManifest(JSONObject raw) {
        if (raw != null && raw.length() > 0) {
            return parseManifest(raw);
        }
        return gateway.loadStagedManifest();
    }

    /** Parses a JSON release manifest into an immutable {@link SandboxedPlayPolicy.InstallManifestSpec}. */
    public static SandboxedPlayPolicy.InstallManifestSpec parseManifest(JSONObject raw) {
        if (raw == null) {
            return null;
        }
        int schemaVersion = raw.optInt("schemaVersion", 0);
        String channel = raw.optString("channel", "");
        long timestamp = raw.optLong("releaseTimestampEpochSec", 0L);
        JSONArray array = raw.optJSONArray("entries");
        List<SandboxedPlayPolicy.ManifestPackageSpec> entries = new ArrayList<>();
        if (array != null) {
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    entries.add(null);
                    continue;
                }
                List<SandboxedPlayPolicy.SplitApkSpec> splits = new ArrayList<>();
                JSONArray splitsJson = item.optJSONArray("splits");
                if (splitsJson != null) {
                    for (int s = 0; s < splitsJson.length(); s++) {
                        JSONObject splitObj = splitsJson.optJSONObject(s);
                        if (splitObj == null) {
                            splits.add(null);
                            continue;
                        }
                        splits.add(new SandboxedPlayPolicy.SplitApkSpec(
                            splitObj.optString("apkFileName", null),
                            splitObj.optString("apkSha256", null),
                            splitObj.optLong("sizeBytes", 0L)
                        ));
                    }
                }
                entries.add(new SandboxedPlayPolicy.ManifestPackageSpec(
                    item.optString("packageName", null),
                    item.optLong("versionCode", 0L),
                    item.optString("apkFileName", null),
                    item.optString("apkSha256", null),
                    item.optString("signerSha256", null),
                    item.optLong("sizeBytes", 0L),
                    splits
                ));
            }
        }
        return new SandboxedPlayPolicy.InstallManifestSpec(schemaVersion, channel, timestamp, entries);
    }

    private static Set<String> installedPackageSet(SandboxedPlayPolicy.SandboxAudit audit) {
        Set<String> set = new HashSet<>();
        if (audit.gsf().installed()) set.add(SandboxedPlayPolicy.PACKAGE_GSF);
        if (audit.gms().installed()) set.add(SandboxedPlayPolicy.PACKAGE_GMS);
        if (audit.store().installed()) set.add(SandboxedPlayPolicy.PACKAGE_VENDING);
        return set;
    }

    private static Set<String> upToDatePackageSet(
        SandboxedPlayPolicy.SandboxAudit audit,
        SandboxedPlayPolicy.InstallManifestSpec manifest
    ) {
        Set<String> set = new HashSet<>();
        for (SandboxedPlayPolicy.ManifestPackageSpec entry : manifest.entries()) {
            SandboxedPlayPolicy.PackageInspection inspection = inspectionFor(audit, entry.packageName());
            if (inspection != null && inspection.installed() && inspection.versionCode() >= entry.versionCode()) {
                set.add(entry.packageName());
            }
        }
        return set;
    }

    private static SandboxedPlayPolicy.PackageInspection inspectionFor(
        SandboxedPlayPolicy.SandboxAudit audit,
        String packageName
    ) {
        return switch (packageName) {
            case SandboxedPlayPolicy.PACKAGE_GSF -> audit.gsf();
            case SandboxedPlayPolicy.PACKAGE_GMS -> audit.gms();
            case SandboxedPlayPolicy.PACKAGE_VENDING -> audit.store();
            default -> null;
        };
    }

    private static SandboxedPlayPolicy.ManifestPackageSpec findEntry(
        SandboxedPlayPolicy.InstallManifestSpec manifest,
        String packageName
    ) {
        for (SandboxedPlayPolicy.ManifestPackageSpec entry : manifest.entries()) {
            if (packageName.equals(entry.packageName())) {
                return entry;
            }
        }
        return null;
    }

    private static String phaseForPackage(String packageName) {
        if (SandboxedPlayPolicy.PACKAGE_GSF.equals(packageName)) return "installing_gsf";
        if (SandboxedPlayPolicy.PACKAGE_GMS.equals(packageName)) return "installing_gms";
        return "installing_store";
    }

    private static void notifyProgress(ProgressListener listener, String phase, String pkg, String failureCode) {
        if (listener != null) {
            try {
                listener.onPhase(phase, pkg, failureCode);
            } catch (CancellationException cancelled) {
                throw cancelled;
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static JSONObject serializeOutcome(
        SandboxedPlayPolicy.ValidationOutcome outcome,
        SandboxedPlayPolicy.SandboxAudit audit
    ) throws JSONException {
        JSONObject payload = serializeAudit(audit);
        payload.put("ok", outcome.ok());
        if (!outcome.ok()) {
            payload.put("failureCode", outcome.failureCode());
            payload.put("failureMessage", outcome.message());
        }
        return payload;
    }

    private static JSONObject serializeAudit(SandboxedPlayPolicy.SandboxAudit audit) throws JSONException {
        JSONObject packages = new JSONObject()
            .put("gsf", serializePackage(audit.gsf()))
            .put("gms", serializePackage(audit.gms()))
            .put("store", serializePackage(audit.store()));
        return new JSONObject()
            .put("phase", audit.phase())
            .put("gmsCompatReady", audit.gmsCompatReady())
            .put("gmsCompatPresent", audit.gmsCompatPresent())
            .put("installerPresent", audit.installerPresent())
            .put("googlePrivAppGrants", audit.googlePrivAppGrants())
            .put("sandboxedInDataApp", audit.sandboxedInDataApp())
            .put("signersVerified", audit.signersVerified())
            .put("failureCode", audit.failureCode())
            .put("failureMessage", audit.failureMessage())
            .put("packages", packages);
    }

    private static JSONObject serializePackage(SandboxedPlayPolicy.PackageInspection pkg) throws JSONException {
        return new JSONObject()
            .put("packageName", pkg.packageName())
            .put("installed", pkg.installed())
            .put("versionCode", pkg.versionCode())
            .put("sandboxedInDataApp", pkg.isSandboxedUserApp())
            .put("zeroPrivAppGrants", pkg.privilegedGrantCount() == 0)
            .put("officialGoogleSigner", pkg.hasOfficialGoogleSigner());
    }

    private static final class AndroidPackageInspector implements PackageInspector {
        private final Context context;

        AndroidPackageInspector(Context context) {
            this.context = context;
        }

        static boolean isVerifiedPlatformInstallerService(PackageManager pm) {
            if (pm == null) {
                return false;
            }
            Intent intent = new Intent(SandboxedPlayPolicy.INSTALLER_ACTION)
                .setPackage(SandboxedPlayPolicy.INSTALLER_PACKAGE);
            ResolveInfo resolved = pm.resolveService(intent, PackageManager.MATCH_SYSTEM_ONLY);
            if (resolved == null || resolved.serviceInfo == null || !resolved.serviceInfo.enabled) {
                return false;
            }
            if (!SandboxedPlayPolicy.INSTALLER_PACKAGE.equals(resolved.serviceInfo.packageName)) {
                return false;
            }
            ApplicationInfo appInfo = resolved.serviceInfo.applicationInfo;
            if (appInfo == null || !appInfo.enabled) {
                return false;
            }
            boolean isSystem = (appInfo.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (!isSystem) {
                return false;
            }
            return pm.checkSignatures("android", SandboxedPlayPolicy.INSTALLER_PACKAGE) == PackageManager.SIGNATURE_MATCH;
        }

        @Override public boolean isGmsCompatPresent() {
            PackageManager pm = context.getPackageManager();
            try {
                PackageInfo info = pm.getPackageInfo(
                    SandboxedPlayPolicy.GMS_COMPAT_PACKAGE,
                    PackageManager.MATCH_SYSTEM_ONLY
                );
                if (info == null || info.applicationInfo == null || !info.applicationInfo.enabled) {
                    return false;
                }
                int flags = info.applicationInfo.flags;
                return (flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            } catch (PackageManager.NameNotFoundException missing) {
                return false;
            }
        }

        @Override public boolean isInstallerServicePresent() {
            return isVerifiedPlatformInstallerService(context.getPackageManager());
        }

        @Override public SandboxedPlayPolicy.PackageInspection inspect(String packageName) {
            PackageManager pm = context.getPackageManager();
            try {
                PackageInfo info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES);
                if (info == null || info.applicationInfo == null) {
                    return SandboxedPlayPolicy.PackageInspection.absent(packageName);
                }
                ApplicationInfo appInfo = info.applicationInfo;
                int flags = appInfo.flags;
                boolean isSystem = (flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                boolean isUpdatedSystem = (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                boolean isPrivileged = isSystem && appInfo.sourceDir != null
                    && (appInfo.sourceDir.contains("/priv-app/") || appInfo.sourceDir.startsWith("/system"));
                SigningInfo signingInfo = info.signingInfo;
                List<String> digests = new ArrayList<>();
                boolean multipleSigners = false;
                if (signingInfo != null) {
                    multipleSigners = signingInfo.hasMultipleSigners();
                    Signature[] signers = signingInfo.getApkContentsSigners();
                    if (signers != null) {
                        for (Signature sig : signers) {
                            if (sig != null) {
                                digests.add(SandboxedPlayPolicy.sha256Hex(sig.toByteArray()));
                            }
                        }
                    }
                }
                return new SandboxedPlayPolicy.PackageInspection(
                    packageName,
                    true,
                    info.getLongVersionCode(),
                    appInfo.sourceDir == null ? "" : appInfo.sourceDir,
                    isSystem,
                    isUpdatedSystem,
                    isPrivileged,
                    multipleSigners,
                    Collections.unmodifiableList(digests)
                );
            } catch (PackageManager.NameNotFoundException missing) {
                return SandboxedPlayPolicy.PackageInspection.absent(packageName);
            }
        }
    }

    private static final class AndroidInstallerGateway implements InstallerGateway {
        private static final String STAGED_MANIFEST_FILE = "release-manifest.json";
        private final Context context;

        AndroidInstallerGateway(Context context) {
            this.context = context;
        }

        private Path stagingDir() {
            return AlphaPlayBridge.stagingDirectory(context);
        }

        @Override public SandboxedPlayPolicy.InstallManifestSpec loadStagedManifest() {
            Path dir = stagingDir().toAbsolutePath().normalize();
            if (!Files.isDirectory(dir) || Files.isSymbolicLink(dir)) {
                return null;
            }
            Path manifestPath = dir.resolve(STAGED_MANIFEST_FILE).normalize();
            if (!manifestPath.startsWith(dir)
                || !Files.isRegularFile(manifestPath)
                || Files.isSymbolicLink(manifestPath)) {
                return null;
            }
            try {
                long size = Files.size(manifestPath);
                if (size <= 0L || size > MAX_MANIFEST_BYTES) {
                    return null;
                }
                String raw = new String(Files.readAllBytes(manifestPath), StandardCharsets.UTF_8);
                return parseManifest(new JSONObject(raw));
            } catch (IOException | JSONException unreadable) {
                return null;
            }
        }

        @Override public SandboxedPlayPolicy.ValidationOutcome verifyRelease(
            SandboxedPlayPolicy.InstallManifestSpec manifest
        ) {
            if (!AndroidPackageInspector.isVerifiedPlatformInstallerService(context.getPackageManager())) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_MISSING",
                    "Verified platform AlphaPlayInstaller service is not installed on this system image"
                );
            }
            return verifyStagedArtifacts(stagingDir(), manifest);
        }

        @Override public SandboxedPlayPolicy.ValidationOutcome installPackage(
            SandboxedPlayPolicy.ManifestPackageSpec entry
        ) {
            if (isMainThread()) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "MAIN_THREAD_BLOCKED",
                    "installPackage must run off the Android main thread"
                );
            }
            if (!AndroidPackageInspector.isVerifiedPlatformInstallerService(context.getPackageManager())) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_MISSING",
                    "Verified platform AlphaPlayInstaller service is not installed on this system image"
                );
            }
            Path dir = stagingDir();
            SandboxedPlayPolicy.ValidationOutcome artifactCheck = verifyStagedApkFile(dir, entry);
            if (!artifactCheck.ok()) {
                return artifactCheck;
            }
            List<SandboxedPlayPolicy.SplitApkSpec> splits = entry.effectiveSplits();
            List<Path> stagedPaths = new ArrayList<>(splits.size());
            for (SandboxedPlayPolicy.SplitApkSpec split : splits) {
                Path stagedApk = resolveStagedApkPath(dir, split.apkFileName());
                if (stagedApk == null) {
                    return SandboxedPlayPolicy.ValidationOutcome.fail(
                        "STAGED_APK_MISSING",
                        "Verified staged APK missing or unsafe: " + split.apkFileName()
                    );
                }
                stagedPaths.add(stagedApk);
            }
            Intent bindIntent = new Intent(SandboxedPlayPolicy.INSTALLER_ACTION)
                .setPackage(SandboxedPlayPolicy.INSTALLER_PACKAGE);
            CountDownLatch connected = new CountDownLatch(1);
            AtomicReference<IBinder> binderRef = new AtomicReference<>();
            ServiceConnection connection = new ServiceConnection() {
                @Override public void onServiceConnected(ComponentName name, IBinder service) {
                    binderRef.set(service);
                    connected.countDown();
                }

                @Override public void onServiceDisconnected(ComponentName name) {
                    binderRef.set(null);
                }

                @Override public void onBindingDied(ComponentName name) {
                    binderRef.set(null);
                    connected.countDown();
                }

                @Override public void onNullBinding(ComponentName name) {
                    binderRef.set(null);
                    connected.countDown();
                }
            };
            boolean bound = false;
            try {
                bound = context.bindService(bindIntent, connection, Context.BIND_AUTO_CREATE);
                if (!bound) {
                    return SandboxedPlayPolicy.ValidationOutcome.fail(
                        "INSTALLER_BIND_REFUSED",
                        "Unable to bind AlphaPlayInstaller service"
                    );
                }
                if (!connected.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    return SandboxedPlayPolicy.ValidationOutcome.fail(
                        "INSTALLER_BIND_TIMEOUT",
                        "Timed out binding AlphaPlayInstaller service"
                    );
                }
                IBinder binder = binderRef.get();
                if (binder == null) {
                    return SandboxedPlayPolicy.ValidationOutcome.fail(
                        "INSTALLER_DISCONNECTED",
                        "AlphaPlayInstaller disconnected before transaction"
                    );
                }
                if (stagedPaths.size() == 1) {
                    try (ParcelFileDescriptor apkFd = ParcelFileDescriptor.open(
                        stagedPaths.get(0).toFile(),
                        ParcelFileDescriptor.MODE_READ_ONLY
                    )) {
                        return transactInstall(binder, entry, apkFd);
                    }
                }
                List<ParcelFileDescriptor> splitFds = new ArrayList<>(stagedPaths.size());
                try {
                    for (Path splitPath : stagedPaths) {
                        splitFds.add(ParcelFileDescriptor.open(
                            splitPath.toFile(),
                            ParcelFileDescriptor.MODE_READ_ONLY
                        ));
                    }
                    return transactInstallSplits(binder, entry, splitFds);
                } finally {
                    for (ParcelFileDescriptor fd : splitFds) {
                        try {
                            fd.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_BIND_INTERRUPTED",
                    "Interrupted while binding AlphaPlayInstaller service"
                );
            } catch (IOException | RuntimeException error) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALL_DISPATCH_FAILED",
                    error.getMessage() == null ? "Install IPC failed" : error.getMessage()
                );
            } finally {
                if (bound) {
                    try {
                        context.unbindService(connection);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }

        private static boolean isMainThread() {
            Looper main = Looper.getMainLooper();
            return main != null && Looper.myLooper() == main;
        }

        @Override public SandboxedPlayPolicy.ValidationOutcome uninstallPackage(String packageName) {
            if (packageName == null || !SandboxedPlayPolicy.REQUIRED_UNINSTALL_ORDER.contains(packageName)) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "UNKNOWN_PACKAGE",
                    "Refusing to uninstall non-Play package: " + packageName
                );
            }
            try {
                Intent uninstall = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + packageName))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(uninstall);
                return SandboxedPlayPolicy.ValidationOutcome.pass();
            } catch (RuntimeException error) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "UNINSTALL_FAILED",
                    error.getMessage() == null ? "Uninstall failed" : error.getMessage()
                );
            }
        }
    }
}
