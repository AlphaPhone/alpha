package ai.alphacompute.playinstaller;

import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Privileged installer service that stages user-requested Sandboxed Google Play
 * packages strictly in GSF -> GMS -> Play Store order as unprivileged /data/app
 * user applications via PackageInstaller.Session after cryptographic verification.
 */
public final class AlphaPlayInstallerService extends Service {
    /** Broadcast action delivered back to this package upon PackageInstaller commit. */
    public static final String ACTION_INSTALL_COMMIT_RESULT =
            "ai.alphacompute.playinstaller.ACTION_INSTALL_COMMIT_RESULT";

    /** Authorized Alpha Core requester package name. */
    public static final String ALPHA_PACKAGE = "ai.alphacompute.alphaphone";

    /** Authorized native Alpha OS Settings requester package name. */
    public static final String ALPHA_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";

    /** SHA-256 certificate digest of Alpha's canonical release signer. */
    static final byte[] ALPHA_SIGNER_SHA256 = new byte[] {
        (byte) 0xed, (byte) 0xbf, (byte) 0xca, (byte) 0xcb,
        (byte) 0x1d, (byte) 0xa6, (byte) 0x89, (byte) 0x00,
        (byte) 0x8b, (byte) 0xf4, (byte) 0xe7, (byte) 0xd6,
        (byte) 0x75, (byte) 0x17, (byte) 0x6c, (byte) 0x30,
        (byte) 0x2d, (byte) 0xec, (byte) 0xf8, (byte) 0x31,
        (byte) 0x61, (byte) 0xa8, (byte) 0x77, (byte) 0xeb,
        (byte) 0x8b, (byte) 0x1d, (byte) 0xe4, (byte) 0xff,
        (byte) 0xae, (byte) 0x04, (byte) 0x45, (byte) 0xed,
    };

    /**
     * SHA-256 certificate digest of the development signer permitted exclusively on
     * {@code userdebug}/{@code eng} builds ({@code Build.IS_DEBUGGABLE}).
     */
    static final String ALPHA_DEBUG_SIGNER_HEX =
            "227ddd0bf51116a69fb6f8f8ceb32ee2df9ed086471bceec4f9a26f48f31d5d5";

    /** Cross-process Binder interface descriptor for verified Alpha install transactions. */
    public static final String BINDER_DESCRIPTOR =
            "ai.alphacompute.playinstaller.IAlphaPlayInstaller";

    /** Binder transaction code for single-package verified APK installation via ParcelFileDescriptor. */
    public static final int TRANSACTION_INSTALL_PACKAGE = IBinder.FIRST_CALL_TRANSACTION;

    /** Binder transaction code for multi-split verified APK installation via ParcelFileDescriptors. */
    public static final int TRANSACTION_INSTALL_PACKAGE_SPLITS = IBinder.FIRST_CALL_TRANSACTION + 1;

    private static final int COPY_BUFFER_BYTES = 64 * 1024;
    private static final long MAX_IPC_APK_BYTES = 512L * 1024L * 1024L;
    private static final long COMMIT_TIMEOUT_MS = 120_000L;

    private final AtomicBoolean committing = new AtomicBoolean();
    private final LocalBinder localBinder = new LocalBinder();

    /** Service binder handling both local callers and cross-process AlphaPlayBridge IPC. */
    public final class LocalBinder extends Binder {
        /** Returns the hosting installer service after verifying caller identity. */
        public AlphaPlayInstallerService getVerifiedService() {
            enforceAlphaCaller();
            return AlphaPlayInstallerService.this;
        }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code == TRANSACTION_INSTALL_PACKAGE) {
                data.enforceInterface(BINDER_DESCRIPTOR);
                enforceAlphaCaller();
                final String packageName = data.readString();
                final long versionCode = data.readLong();
                final String apkFileName = data.readString();
                final String apkSha256 = data.readString();
                final String signerSha256 = data.readString();
                final long sizeBytes = data.readLong();
                final ParcelFileDescriptor apkFd = data.readInt() != 0
                        ? ParcelFileDescriptor.CREATOR.createFromParcel(data)
                        : null;
                final PlayPackageVerifier.PlayPackageEntry entry =
                        new PlayPackageVerifier.PlayPackageEntry(
                                packageName,
                                versionCode,
                                apkFileName,
                                apkSha256,
                                signerSha256,
                                sizeBytes);
                final PlayPackageVerifier.VerificationResult result;
                try (ParcelFileDescriptor ownedFd = apkFd) {
                    data.enforceNoDataAvail();
                    result = installVerifiedStagedApk(entry, ownedFd);
                } catch (IOException closeError) {
                    writeVerificationReply(
                            reply,
                            PlayPackageVerifier.VerificationResult.fail(
                                    "APK_FD_CLOSE_ERROR", closeError.getMessage()));
                    return true;
                }
                writeVerificationReply(reply, result);
                return true;
            }
            if (code == TRANSACTION_INSTALL_PACKAGE_SPLITS) {
                data.enforceInterface(BINDER_DESCRIPTOR);
                enforceAlphaCaller();
                final String packageName = data.readString();
                final long versionCode = data.readLong();
                final String signerSha256 = data.readString();
                final int splitCount = data.readInt();
                if (splitCount <= 0 || splitCount > PlayPackageVerifier.MAX_SPLITS_PER_PACKAGE) {
                    writeVerificationReply(
                            reply,
                            PlayPackageVerifier.VerificationResult.fail(
                                    "INVALID_SPLIT_COUNT",
                                    "Split count outside bounds: " + splitCount));
                    return true;
                }
                final List<PlayPackageVerifier.SplitApkEntry> splits = new ArrayList<>(splitCount);
                final List<ParcelFileDescriptor> splitFds = new ArrayList<>(splitCount);
                PlayPackageVerifier.VerificationResult result;
                try {
                    for (int index = 0; index < splitCount; index++) {
                        final String apkFileName = data.readString();
                        final String apkSha256 = data.readString();
                        final long sizeBytes = data.readLong();
                        final ParcelFileDescriptor fd = data.readInt() != 0
                                ? ParcelFileDescriptor.CREATOR.createFromParcel(data)
                                : null;
                        splits.add(new PlayPackageVerifier.SplitApkEntry(apkFileName, apkSha256, sizeBytes));
                        splitFds.add(fd);
                    }
                    final PlayPackageVerifier.MultiSplitPackageEntry entry =
                            new PlayPackageVerifier.MultiSplitPackageEntry(
                                    packageName,
                                    versionCode,
                                    signerSha256,
                                    splits);
                    data.enforceNoDataAvail();
                    result = installVerifiedStagedSplits(entry, splitFds);
                } finally {
                    closeAllDescriptors(splitFds);
                }
                writeVerificationReply(reply, result);
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    }

    private static void writeVerificationReply(
            Parcel reply, PlayPackageVerifier.VerificationResult result) {
        if (reply != null) {
            reply.writeNoException();
            reply.writeInt(result.ok() ? 1 : 0);
            reply.writeString(result.failureCode());
            reply.writeString(result.message());
        }
    }

    private static void closeAllDescriptors(List<ParcelFileDescriptor> descriptors) {
        for (ParcelFileDescriptor fd : descriptors) {
            if (fd != null) {
                try {
                    fd.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return localBinder;
    }

    /**
     * Verifies a single staged APK delivered across process boundaries via a read-only
     * {@link ParcelFileDescriptor}, enforces strict GSF -> GMS -> Play Store ordering against
     * already-installed packages, verifies SHA-256 and pinned official Google signing cert,
     * and commits the package into {@code /data/app} via {@link PackageInstaller.Session}.
     */
    public PlayPackageVerifier.VerificationResult installVerifiedStagedApk(
            PlayPackageVerifier.PlayPackageEntry entry, ParcelFileDescriptor apkFd) {
        enforceAlphaCaller();
        if (entry == null) {
            return PlayPackageVerifier.VerificationResult.fail("NULL_ENTRY", "Package entry is null");
        }
        if (apkFd == null) {
            return PlayPackageVerifier.VerificationResult.fail("MISSING_APK_FD", "Staged APK descriptor is missing");
        }
        if (entry.sizeBytes() <= 0L || entry.sizeBytes() > MAX_IPC_APK_BYTES) {
            return PlayPackageVerifier.VerificationResult.fail("INVALID_SIZE", "APK size outside permitted bounds");
        }
        final PlayPackageVerifier.MultiSplitPackageEntry wrapped =
                new PlayPackageVerifier.MultiSplitPackageEntry(
                        entry.packageName(),
                        entry.versionCode(),
                        entry.signerSha256(),
                        List.of(new PlayPackageVerifier.SplitApkEntry(
                                entry.apkFileName(),
                                entry.apkSha256(),
                                entry.sizeBytes())));
        return installVerifiedStagedSplits(wrapped, List.of(apkFd));
    }

    /**
     * Verifies a multi-split staged APK set delivered via read-only {@link ParcelFileDescriptor}s,
     * enforces strict GSF -> GMS -> Play Store ordering against installed packages, verifies every
     * split's SHA-256 digest and pinned official Google signing certificate, and commits all splits
     * atomically into {@code /data/app} via a single {@link PackageInstaller.Session}.
     */
    public PlayPackageVerifier.VerificationResult installVerifiedStagedSplits(
            PlayPackageVerifier.MultiSplitPackageEntry entry,
            List<ParcelFileDescriptor> apkFds) {
        enforceAlphaCaller();
        final PlayPackageVerifier.VerificationResult metadataCheck =
                PlayPackageVerifier.validateMultiSplitEntry(entry);
        if (!metadataCheck.ok()) {
            return metadataCheck;
        }
        final List<PlayPackageVerifier.SplitApkEntry> splits = entry.splits();
        if (apkFds == null || apkFds.size() != splits.size()) {
            return PlayPackageVerifier.VerificationResult.fail(
                    "MISSING_APK_FD", "Staged APK descriptor count mismatch");
        }
        for (ParcelFileDescriptor fd : apkFds) {
            if (fd == null) {
                return PlayPackageVerifier.VerificationResult.fail(
                        "MISSING_APK_FD", "Staged APK descriptor is missing");
            }
        }
        final File cacheRoot = getCacheDir();
        if (cacheRoot == null) {
            return PlayPackageVerifier.VerificationResult.fail("CACHE_UNAVAILABLE", "Installer cache dir unavailable");
        }
        final Path tempDir;
        try {
            tempDir = Files.createTempDirectory(cacheRoot.toPath(), "alpha-play-ipc-");
        } catch (IOException ioError) {
            return PlayPackageVerifier.VerificationResult.fail(
                    "IPC_STAGE_FAILED",
                    "Failed creating IPC staging dir: " + ioError.getMessage());
        }
        final List<Path> stagedFiles = new ArrayList<>(splits.size());
        final PlayPackageVerifier.VerificationResult result =
                stageVerifyAndCommitSplits(entry, apkFds, tempDir, stagedFiles);
        final List<String> cleanupFailures = new ArrayList<>();
        for (Path staged : stagedFiles) {
            try {
                Files.deleteIfExists(staged);
            } catch (IOException cleanupError) {
                cleanupFailures.add(staged.getFileName() + ": " + cleanupError.getMessage());
            }
        }
        try {
            Files.deleteIfExists(tempDir);
        } catch (IOException cleanupError) {
            cleanupFailures.add(tempDir.getFileName() + ": " + cleanupError.getMessage());
        }
        if (cleanupFailures.isEmpty()) {
            return result;
        }
        return new PlayPackageVerifier.VerificationResult(
                result.ok(),
                result.failureCode(),
                result.message() + "; staging cleanup failed: " + String.join(", ", cleanupFailures));
    }

    private PlayPackageVerifier.VerificationResult stageVerifyAndCommitSplits(
            PlayPackageVerifier.MultiSplitPackageEntry entry,
            List<ParcelFileDescriptor> apkFds,
            Path tempDir,
            List<Path> stagedFiles) {
        final Path normalizedTemp = tempDir.normalize();
        final List<PlayPackageVerifier.SplitApkEntry> splits = entry.splits();
        try {
            for (int index = 0; index < splits.size(); index++) {
                final PlayPackageVerifier.SplitApkEntry split = splits.get(index);
                final Path stagedFile = normalizedTemp.resolve(split.apkFileName()).normalize();
                if (!stagedFile.startsWith(normalizedTemp) || stagedFile.equals(normalizedTemp)) {
                    return PlayPackageVerifier.VerificationResult.fail(
                            "PATH_ESCAPE", "APK escapes staging dir: " + split.apkFileName());
                }
                stagedFiles.add(stagedFile);
                final long copied = copyBounded(apkFds.get(index), stagedFile, split.sizeBytes());
                if (copied != split.sizeBytes()) {
                    return PlayPackageVerifier.VerificationResult.fail(
                            "APK_SIZE_MISMATCH",
                            "Expected " + split.sizeBytes() + " bytes, received " + copied);
                }
            }
            final PlayPackageVerifier.VerificationResult files =
                    PlayPackageVerifier.verifySplitFiles(entry, stagedFiles);
            if (!files.ok()) return files;
            final Path archive = stagedFiles.size() == 1 ? stagedFiles.get(0) : normalizedTemp;
            final PackageInfo cluster = getPackageManager().getPackageArchiveInfo(
                    archive.toAbsolutePath().toString(), PackageManager.GET_SIGNING_CERTIFICATES);
            final PlayPackageVerifier.VerificationResult verified = PlayPackageVerifier.verifyPackageCluster(
                    entry, packageFacts(cluster), cluster == null ? null : cluster.splitNames);
            if (!verified.ok()) {
                return verified;
            }
            return commitVerifiedPackage(entry.packageName(), entry.versionCode(), entry.signerSha256(), splits, stagedFiles);
        } catch (IOException | RuntimeException ioError) {
            return PlayPackageVerifier.VerificationResult.fail(
                    "IPC_STAGE_FAILED",
                    "Failed staging IPC APK: " + ioError.getMessage());
        }
    }

    private PlayPackageVerifier.InstalledPackage installedPackage(String pkg) {
        try {
            final PackageInfo info = getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            final ApplicationInfo app = info == null ? null : info.applicationInfo;
            final boolean sandboxed = app != null
                    && (app.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0
                    && app.sourceDir != null && app.sourceDir.startsWith("/data/app/");
            return new PlayPackageVerifier.InstalledPackage(packageFacts(info), sandboxed);
        } catch (PackageManager.NameNotFoundException absent) {
            return null;
        }
    }

    private static long copyBounded(ParcelFileDescriptor apkFd, Path destination, long expectedBytes)
            throws IOException {
        long total = 0L;
        final long maxRead = expectedBytes + 1L;
        final byte[] buffer = new byte[COPY_BUFFER_BYTES];
        try (InputStream input = new FileInputStream(apkFd.getFileDescriptor());
                OutputStream output = Files.newOutputStream(destination)) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxRead) {
                    return total;
                }
                output.write(buffer, 0, read);
            }
        }
        return total;
    }

    /**
     * Verifies every staged APK against {@code manifest} and commits each package in
     * strict GSF -> GMS -> Play Store order into {@code /data/app} as an unprivileged user app.
     */
    public PlayPackageVerifier.VerificationResult installSandboxedPlaySuite(
            PlayPackageVerifier.PlayReleaseManifest manifest, Path stagingDirectory) {
        enforceAlphaCaller();
        final PlayPackageVerifier.VerificationResult manifestResult =
                PlayPackageVerifier.verifyManifest(manifest);
        if (!manifestResult.ok()) {
            return manifestResult;
        }
        if (stagingDirectory == null
                || !Files.isDirectory(stagingDirectory)
                || Files.isSymbolicLink(stagingDirectory)) {
            return PlayPackageVerifier.VerificationResult.fail(
                    "INVALID_STAGING_DIR", "Staging directory is missing or unsafe");
        }
        final Map<String, Path> verifiedPaths = new HashMap<>();
        final List<String> executionOrder = new ArrayList<>();
        for (PlayPackageVerifier.PlayPackageEntry entry : manifest.entries()) {
            final Path candidate = stagingDirectory.resolve(entry.apkFileName()).normalize();
            if (!candidate.startsWith(stagingDirectory.normalize())) {
                return PlayPackageVerifier.VerificationResult.fail(
                        "PATH_ESCAPE", "APK escapes staging directory: " + entry.apkFileName());
            }
            final PlayPackageVerifier.ApkArchiveFacts facts = readArchiveFacts(candidate);
            final PlayPackageVerifier.VerificationResult apkResult =
                    PlayPackageVerifier.verifyApk(entry, candidate, facts);
            if (!apkResult.ok()) {
                return apkResult;
            }
            verifiedPaths.put(entry.packageName(), candidate);
            executionOrder.add(entry.packageName());
        }
        final PlayPackageVerifier.VerificationResult orderResult =
                PlayPackageVerifier.validateInstallOrder(executionOrder);
        if (!orderResult.ok()) {
            return orderResult;
        }
        final Set<String> stagedPackages = new HashSet<>();
        for (PlayPackageVerifier.PlayPackageEntry entry : manifest.entries()) {
            final String expectedNext = PlayPackageVerifier.nextRequiredPackage(stagedPackages);
            if (!entry.packageName().equals(expectedNext)) {
                return PlayPackageVerifier.VerificationResult.fail(
                        "ORDER_INVARIANT_BROKEN",
                        "Expected next install " + expectedNext + ", got " + entry.packageName());
            }
            final PlayPackageVerifier.SplitApkEntry singleSplit =
                    new PlayPackageVerifier.SplitApkEntry(
                            entry.apkFileName(), entry.apkSha256(), entry.sizeBytes());
            final PlayPackageVerifier.VerificationResult commitResult =
                    commitVerifiedPackage(
                            entry.packageName(),
                            entry.versionCode(),
                            entry.signerSha256(),
                            List.of(singleSplit),
                            List.of(verifiedPaths.get(entry.packageName())));
            if (!commitResult.ok()) {
                return commitResult;
            }
            stagedPackages.add(entry.packageName());
        }
        return PlayPackageVerifier.VerificationResult.pass();
    }

    /** Extracts archive package identity, version code, and SHA-256 signing certificate digests. */
    private PlayPackageVerifier.ApkArchiveFacts readArchiveFacts(Path apkPath) {
        final PackageManager pm = getPackageManager();
        final PackageInfo archive = pm.getPackageArchiveInfo(
                apkPath.toAbsolutePath().toString(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        return packageFacts(archive);
    }

    private static PlayPackageVerifier.ApkArchiveFacts packageFacts(PackageInfo archive) {
        if (archive == null) {
            return null;
        }
        final SigningInfo signingInfo = archive.signingInfo;
        if (signingInfo == null) {
            return new PlayPackageVerifier.ApkArchiveFacts(
                    archive.packageName,
                    archive.getLongVersionCode(),
                    false,
                    Collections.emptyList());
        }
        final Signature[] signatures = signingInfo.getApkContentsSigners();
        final List<String> digests = new ArrayList<>();
        if (signatures != null) {
            for (Signature signature : signatures) {
                digests.add(PlayPackageVerifier.sha256Bytes(signature.toByteArray()));
            }
        }
        return new PlayPackageVerifier.ApkArchiveFacts(
                archive.packageName,
                archive.getLongVersionCode(),
                signingInfo.hasMultipleSigners(),
                digests);
    }

    private PlayPackageVerifier.VerificationResult commitVerifiedPackage(
            String packageName, long versionCode, String signer,
            List<PlayPackageVerifier.SplitApkEntry> splits, List<Path> apkPaths) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return PlayPackageVerifier.VerificationResult.fail("MAIN_THREAD_BLOCKED", "Installation needs a worker thread");
        }
        if (!committing.compareAndSet(false, true)) {
            return PlayPackageVerifier.VerificationResult.fail("OPERATION_IN_PROGRESS", "Installation already in progress");
        }
        final long caller = Binder.clearCallingIdentity();
        try {
            final Map<String, PlayPackageVerifier.InstalledPackage> installed = new HashMap<>();
            for (String pkg : PlayPackageVerifier.REQUIRED_INSTALL_ORDER) {
                final PlayPackageVerifier.InstalledPackage app = installedPackage(pkg);
                if (app != null) installed.put(pkg, app);
            }
            final PlayPackageVerifier.VerificationResult transition =
                    PlayPackageVerifier.verifyInstallTransition(packageName, versionCode, installed);
            if (!transition.ok()) return transition;
            final PlayPackageVerifier.VerificationResult result =
                    commitUnprivilegedMultiSplitSession(packageName, splits, apkPaths);
            if (!result.ok()) return result;
            return PlayPackageVerifier.verifyInstallReceipt(packageName, versionCode, signer, installedPackage(packageName));
        } catch (RuntimeException unavailable) {
            return PlayPackageVerifier.VerificationResult.fail("INSTALL_SESSION_FAILED", "Cannot verify " + packageName);
        } finally {
            Binder.restoreCallingIdentity(caller);
            committing.set(false);
        }
    }

    /** Commits one or more verified split APKs atomically via PackageInstaller.Session into /data/app. */
    private PlayPackageVerifier.VerificationResult commitUnprivilegedMultiSplitSession(
            String packageName,
            List<PlayPackageVerifier.SplitApkEntry> splits,
            List<Path> apkPaths) {
        long totalBytes = 0L;
        for (PlayPackageVerifier.SplitApkEntry split : splits) {
            totalBytes += split.sizeBytes();
        }
        final PackageInstaller installer = getPackageManager().getPackageInstaller();
        final PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(packageName);
        params.setInstallLocation(PackageInfo.INSTALL_LOCATION_INTERNAL_ONLY);
        params.setSize(totalBytes);
        params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);

        int sessionId = -1;
        PackageInstaller.Session session = null;
        boolean committed = false;
        PendingIntent statusReceiver = null;
        BroadcastReceiver commitReceiver = null;
        try {
            sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);
            final byte[] buffer = new byte[COPY_BUFFER_BYTES];
            for (int index = 0; index < splits.size(); index++) {
                final PlayPackageVerifier.SplitApkEntry split = splits.get(index);
                final Path apkPath = apkPaths.get(index);
                final String entryName = splits.size() == 1
                        ? packageName + ".apk"
                        : split.apkFileName();
                try (InputStream input = Files.newInputStream(apkPath);
                        OutputStream output = session.openWrite(entryName, 0L, split.sizeBytes())) {
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        output.write(buffer, 0, read);
                    }
                    session.fsync(output);
                }
            }
            final String sessionAction = ACTION_INSTALL_COMMIT_RESULT + "." + sessionId;
            final CountDownLatch commitLatch = new CountDownLatch(1);
            final AtomicReference<PlayPackageVerifier.VerificationResult> commitOutcome =
                    new AtomicReference<>();
            final int expectedSessionId = sessionId;
            commitReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (intent == null || !sessionAction.equals(intent.getAction())) {
                        return;
                    }
                    final int receivedSession =
                            intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
                    final String reportedPackage = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
                    if (receivedSession != expectedSessionId
                            || (reportedPackage != null && !packageName.equals(reportedPackage))) {
                        return;
                    }
                    final int status = intent.getIntExtra(
                            PackageInstaller.EXTRA_STATUS,
                            PackageInstaller.STATUS_FAILURE);
                    final String statusMessage =
                            intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                    if (status == PackageInstaller.STATUS_SUCCESS) {
                        commitOutcome.compareAndSet(null, PlayPackageVerifier.VerificationResult.pass());
                    } else {
                        final String detail = statusMessage == null || statusMessage.isBlank()
                                ? "PackageInstaller rejected " + packageName + " with status " + status
                                : statusMessage;
                        commitOutcome.compareAndSet(
                                null,
                                PlayPackageVerifier.VerificationResult.fail(
                                        "INSTALL_COMMIT_STATUS_" + status,
                                        detail));
                    }
                    commitLatch.countDown();
                }
            };
            registerReceiver(
                    commitReceiver,
                    new IntentFilter(sessionAction),
                    Context.RECEIVER_NOT_EXPORTED);
            final Intent callbackIntent = new Intent(sessionAction)
                    .setPackage(getPackageName());
            statusReceiver = PendingIntent.getBroadcast(
                    this,
                    sessionId,
                    callbackIntent,
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(statusReceiver.getIntentSender());
            session.close();
            session = null;
            if (!commitLatch.await(COMMIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                return PlayPackageVerifier.VerificationResult.fail(
                        "INSTALL_COMMIT_TIMEOUT",
                        "Timed out waiting for PackageInstaller commit for " + packageName);
            }
            final PlayPackageVerifier.VerificationResult outcome = commitOutcome.get();
            committed = outcome != null && outcome.ok();
            return outcome != null
                    ? outcome
                    : PlayPackageVerifier.VerificationResult.fail(
                            "INSTALL_COMMIT_UNKNOWN",
                            "PackageInstaller returned no commit status for " + packageName);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return PlayPackageVerifier.VerificationResult.fail(
                    "INSTALL_COMMIT_INTERRUPTED",
                    "Interrupted waiting for PackageInstaller commit for " + packageName);
        } catch (IOException | RuntimeException error) {
            return PlayPackageVerifier.VerificationResult.fail(
                    "INSTALL_SESSION_FAILED",
                    "Failed staging " + packageName + ": " + error.getMessage());
        } finally {
            if (statusReceiver != null) {
                try {
                    statusReceiver.cancel();
                } catch (RuntimeException ignored) {
                }
            }
            if (!committed && sessionId >= 0) {
                try {
                    installer.abandonSession(sessionId);
                } catch (RuntimeException ignored) {
                }
            }
            if (commitReceiver != null) {
                try {
                    unregisterReceiver(commitReceiver);
                } catch (RuntimeException ignored) {
                }
            }
            if (session != null) {
                session.close();
            }
        }
    }

    /** Returns true only for verified Alpha Core or native Alpha OS Settings package names. */
    static boolean isAuthorizedCallerPackage(String packageName) {
        return ALPHA_PACKAGE.equals(packageName) || ALPHA_SETTINGS_PACKAGE.equals(packageName);
    }

    /** Enforces that only a verified preinstalled Alpha system package invokes installation. */
    private void enforceAlphaCaller() {
        final int callingUid = Binder.getCallingUid();
        if (callingUid <= 0) {
            throw new SecurityException("Invalid calling UID");
        }
        final PackageManager pm = getPackageManager();
        final String[] packages = pm.getPackagesForUid(callingUid);
        if (packages == null || packages.length != 1 || !isAuthorizedCallerPackage(packages[0])) {
            throw new SecurityException("Caller UID does not belong exclusively to Alpha");
        }
        final String callerPackage = packages[0];
        final PackageInfo info;
        try {
            info = pm.getPackageInfo(
                    callerPackage,
                    PackageManager.MATCH_SYSTEM_ONLY | PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new SecurityException("Preinstalled Alpha package not found", missing);
        }
        if (info == null || info.applicationInfo == null
                || info.applicationInfo.uid != callingUid
                || !info.applicationInfo.enabled) {
            throw new SecurityException("Alpha package UID or enabled state mismatch");
        }
        final int flags = info.applicationInfo.flags;
        final boolean isSystem =
                (flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
                        != 0;
        if (!isSystem || (flags & ApplicationInfo.FLAG_SUSPENDED) != 0) {
            throw new SecurityException("Alpha package must be an active system app");
        }
        final boolean matchesReleaseCert = pm.hasSigningCertificate(
                callerPackage, ALPHA_SIGNER_SHA256, PackageManager.CERT_INPUT_SHA256);
        final boolean isDebuggableBuild = isDebuggableBuild();
        final boolean matchesDebugCert = isDebuggableBuild
                && pm.hasSigningCertificate(
                        callerPackage,
                        decodeHexDigest(ALPHA_DEBUG_SIGNER_HEX),
                        PackageManager.CERT_INPUT_SHA256);
        if (info.signingInfo == null
                || info.signingInfo.hasMultipleSigners()
                || !isAuthorizedSigner(isDebuggableBuild, matchesReleaseCert, matchesDebugCert)) {
            throw new SecurityException("Alpha signing certificate verification failed");
        }
    }

    /**
     * Returns true only when the running OS build is a debuggable {@code userdebug} or
     * {@code eng} image and {@code Build.IS_DEBUGGABLE} is true (fails closed on {@code user}
     * builds or if the hidden field is unavailable).
     */
    static boolean isDebuggableBuild() {
        if (!"userdebug".equals(Build.TYPE) && !"eng".equals(Build.TYPE)) {
            return false;
        }
        try {
            return Build.class.getField("IS_DEBUGGABLE").getBoolean(null);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    /**
     * Authorizes the release signer unconditionally and the debug signer solely when
     * {@code isDebuggableBuild} is true; {@code user} builds accept only the release signer.
     */
    static boolean isAuthorizedSigner(
            boolean isDebuggableBuild, boolean matchesReleaseCert, boolean matchesDebugCert) {
        return matchesReleaseCert || (isDebuggableBuild && matchesDebugCert);
    }

    /** Decodes a 64-character lowercase hexadecimal SHA-256 digest into 32 bytes. */
    static byte[] decodeHexDigest(String hex) {
        if (hex == null || hex.length() != 64) {
            throw new IllegalArgumentException("Expected 64-char SHA-256 hex digest");
        }
        final byte[] out = new byte[32];
        for (int index = 0; index < 32; index++) {
            final int hi = Character.digit(hex.charAt(index * 2), 16);
            final int lo = Character.digit(hex.charAt(index * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex digit in SHA-256 digest");
            }
            out[index] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}
