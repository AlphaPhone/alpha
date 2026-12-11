package ai.alphacompute.playbridge;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** Pure JVM JUnit tests verifying Sandboxed Google Play bridge ordering, signer pinning, and zero-priv-app isolation. */
public final class AlphaPlayBridgeTest {
    private static final String GOOGLE_CERT = SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_SHA256;
    private static final String FAKE_CERT = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String SHA_GSF = "1111111111111111111111111111111111111111111111111111111111111111";
    private static final String SHA_GMS = "2222222222222222222222222222222222222222222222222222222222222222";
    private static final String SHA_STORE = "3333333333333333333333333333333333333333333333333333333333333333";

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static JSONObject validManifestJson() throws Exception {
        return new JSONObject()
            .put("schemaVersion", 1)
            .put("channel", "stable")
            .put("releaseTimestampEpochSec", 1790000000L)
            .put("entries", new JSONArray()
                .put(new JSONObject()
                    .put("packageName", SandboxedPlayPolicy.PACKAGE_GSF)
                    .put("versionCode", 37L)
                    .put("apkFileName", "gsf-37.apk")
                    .put("apkSha256", SHA_GSF)
                    .put("signerSha256", GOOGLE_CERT)
                    .put("sizeBytes", 4_194_304L))
                .put(new JSONObject()
                    .put("packageName", SandboxedPlayPolicy.PACKAGE_GMS)
                    .put("versionCode", 2520L)
                    .put("apkFileName", "gms-2520.apk")
                    .put("apkSha256", SHA_GMS)
                    .put("signerSha256", GOOGLE_CERT)
                    .put("sizeBytes", 64_000_000L))
                .put(new JSONObject()
                    .put("packageName", SandboxedPlayPolicy.PACKAGE_VENDING)
                    .put("versionCode", 4600L)
                    .put("apkFileName", "vending-4600.apk")
                    .put("apkSha256", SHA_STORE)
                    .put("signerSha256", GOOGLE_CERT)
                    .put("sizeBytes", 32_000_000L)));
    }

    private static final class FakeDevice {
        boolean gmsCompatPresent = true;
        boolean installerPresent = true;
        boolean failVerify = false;
        String failPackage = "";
        boolean acknowledgeOnly;
        boolean waitForRemoval;
        String observedSigner;
        boolean injectPrivGrantOnGms = false;
        SandboxedPlayPolicy.InstallManifestSpec stagedManifest = null;
        final Map<String, SandboxedPlayPolicy.PackageInspection> installed = new HashMap<>();
        final List<String> installCalls = new ArrayList<>();
        final List<String> uninstallCalls = new ArrayList<>();

        AlphaPlayBridge createBridge() {
            AlphaPlayBridge.PackageInspector inspector = new AlphaPlayBridge.PackageInspector() {
                @Override public boolean isGmsCompatPresent() {
                    return gmsCompatPresent;
                }

                @Override public boolean isInstallerServicePresent() {
                    return installerPresent;
                }

                @Override public SandboxedPlayPolicy.PackageInspection inspect(String packageName) {
                    return installed.getOrDefault(packageName, SandboxedPlayPolicy.PackageInspection.absent(packageName));
                }
            };
            AlphaPlayBridge.InstallerGateway gateway = new AlphaPlayBridge.InstallerGateway() {
                @Override public SandboxedPlayPolicy.InstallManifestSpec loadStagedManifest() {
                    return stagedManifest;
                }

                @Override public SandboxedPlayPolicy.ValidationOutcome verifyRelease(
                    SandboxedPlayPolicy.InstallManifestSpec manifest
                ) {
                    if (failVerify) {
                        return SandboxedPlayPolicy.ValidationOutcome.fail("MANIFEST_SIGNATURE_INVALID", "Signature rejected");
                    }
                    return SandboxedPlayPolicy.ValidationOutcome.pass();
                }

                @Override public SandboxedPlayPolicy.ValidationOutcome installPackage(
                    SandboxedPlayPolicy.ManifestPackageSpec entry
                ) {
                    installCalls.add(entry.packageName());
                    if (acknowledgeOnly) return SandboxedPlayPolicy.ValidationOutcome.pass();
                    if (entry.packageName().equals(failPackage)) {
                        return SandboxedPlayPolicy.ValidationOutcome.fail("INSTALL_SESSION_FAILED", "Simulated session failure");
                    }
                    boolean privileged = injectPrivGrantOnGms && SandboxedPlayPolicy.PACKAGE_GMS.equals(entry.packageName());
                    installed.put(entry.packageName(), new SandboxedPlayPolicy.PackageInspection(
                        entry.packageName(),
                        true,
                        entry.versionCode(),
                        privileged ? "/system/priv-app/" + entry.apkFileName() : "/data/app/~~sandbox/" + entry.apkFileName(),
                        privileged,
                        false,
                        privileged,
                        false,
                        List.of(observedSigner == null ? entry.signerSha256() : observedSigner)
                    ));
                    return SandboxedPlayPolicy.ValidationOutcome.pass();
                }

                @Override public SandboxedPlayPolicy.ValidationOutcome uninstallPackage(String packageName) {
                    uninstallCalls.add(packageName);
                    if (!waitForRemoval) installed.remove(packageName);
                    return SandboxedPlayPolicy.ValidationOutcome.pass();
                }
            };
            return new AlphaPlayBridge(inspector, gateway);
        }
    }

    @Test
    public void testInstallRequiresObservedVersionAndPreservesUpgradeOrder() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();
        JSONObject manifest = validManifestJson();
        device.acknowledgeOnly = true;
        JSONObject noOp = bridge.installSuite(manifest, null);
        check(!noOp.getBoolean("ok") && "POST_INSTALL_INCOMPLETE".equals(noOp.getString("failureCode")),
            "an acknowledged but missing package cannot advance installation");
        check(device.installCalls.equals(List.of(SandboxedPlayPolicy.PACKAGE_GSF)), "stop at first missing receipt");
        device.acknowledgeOnly = false;
        check(bridge.installSuite(manifest, null).getBoolean("ok"), "initial suite");
        manifest.getJSONArray("entries").getJSONObject(0).put("versionCode", 38L);
        device.installCalls.clear();
        device.acknowledgeOnly = true;
        check(!bridge.installPackage(SandboxedPlayPolicy.PACKAGE_GSF, manifest).getBoolean("ok"), "no-op single update");
        check(!bridge.installSuite(manifest, null).getBoolean("ok"), "installed but stale version");
        check(device.installCalls.equals(List.of(SandboxedPlayPolicy.PACKAGE_GSF, SandboxedPlayPolicy.PACKAGE_GSF)),
            "only the obsolete component is requested");
        device.acknowledgeOnly = false;
        check(bridge.installPackage(SandboxedPlayPolicy.PACKAGE_GSF, manifest).getBoolean("ok"), "single upgrade");
        check(bridge.audit().gsf().versionCode() == 38L, "package manager confirmed the latest version");
    }

    @Test
    public void testSinglePackageIpcAndReceiptAgreeWithVerifiedManifest() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();
        JSONObject manifest = validManifestJson();
        JSONObject primary = manifest.getJSONArray("entries").getJSONObject(0);
        JSONObject split = new JSONObject()
            .put("apkFileName", primary.getString("apkFileName"))
            .put("apkSha256", SHA_GMS)
            .put("sizeBytes", primary.getLong("sizeBytes"));
        primary.put("splits", new JSONArray().put(split));
        JSONObject mismatch = bridge.installPackage(SandboxedPlayPolicy.PACKAGE_GSF, manifest);
        check("PRIMARY_SPLIT_MISMATCH".equals(mismatch.getString("failureCode")), "different primary digest");
        check(device.installCalls.isEmpty(), "mismatched metadata never sent");
        split.put("apkSha256", primary.getString("apkSha256"));
        device.observedSigner = SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256;
        JSONObject receipt = bridge.installPackage(SandboxedPlayPolicy.PACKAGE_GSF, manifest);
        check(!receipt.getBoolean("ok") && "SIGNING_CERT_MISMATCH".equals(receipt.getString("failureCode")),
            "even a trusted alternate certificate cannot confirm this exact request");
    }

    @Test
    public void testOwnerCancellationStopsBeforeNextPackage() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();
        try {
            bridge.installSuite(validManifestJson(), (phase, pkg, code) -> {
                if ("installing_gms".equals(phase)) throw new java.util.concurrent.CancellationException();
            });
            throw new AssertionError("Owner cancellation swallowed");
        } catch (java.util.concurrent.CancellationException expected) {
            check(device.installCalls.equals(List.of(SandboxedPlayPolicy.PACKAGE_GSF)), "no dispatch after cancellation");
        }
        check(bridge.installSuite(validManifestJson(), null).getBoolean("ok"), "owner can resume after cancellation");
        check(device.installCalls.equals(SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER), "verified prefix retained");
    }

    @Test
    public void testUninstallPausesForAndroidOwnerConfirmation() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();
        check(bridge.installSuite(validManifestJson(), null).getBoolean("ok"), "initial suite");
        device.waitForRemoval = true;
        JSONObject pending = bridge.uninstallSuite();
        check(!pending.getBoolean("ok") && "UNINSTALL_PENDING".equals(pending.getString("failureCode")),
            "opening Android confirmation does not prove removal");
        check(device.uninstallCalls.equals(List.of(SandboxedPlayPolicy.PACKAGE_VENDING)), "only one prompt");
        device.installed.remove(SandboxedPlayPolicy.PACKAGE_VENDING);
        device.waitForRemoval = false;
        check(bridge.uninstallSuite().getBoolean("ok"), "continue after owner confirms");
        check(device.uninstallCalls.equals(SandboxedPlayPolicy.REQUIRED_UNINSTALL_ORDER), "resumed in reverse order");
    }

    /** Verifies 1-tap happy path installs strictly in GSF -> GMS -> Play Store order and uninstalls in reverse. */
    @Test
    public void testVerifiedInstallOrderAndReverseUninstall() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();

        JSONObject initial = bridge.statusJson();
        check("idle".equals(initial.getString("phase")), "initial status is idle");
        check(initial.getBoolean("gmsCompatReady"), "GmsCompat + installer ready");
        check(initial.getInt("googlePrivAppGrants") == 0, "zero priv-app grants initially");

        List<String> phases = new ArrayList<>();
        JSONObject result = bridge.installSuite(validManifestJson(), (phase, pkg, code) -> phases.add(phase));
        check(result.getBoolean("ok"), "valid install succeeds");
        check("installed".equals(result.getString("phase")), "final phase is installed");
        check(result.getInt("googlePrivAppGrants") == 0, "zero priv-app grants after install");
        check(result.getBoolean("sandboxedInDataApp"), "all packages reside in /data/app");
        check(
            List.of("verifying", "installing_gsf", "installing_gms", "installing_store", "installed").equals(phases),
            "exact state transitions emitted: " + phases
        );
        check(
            SandboxedPlayPolicy.REQUIRED_INSTALL_ORDER.equals(device.installCalls),
            "packages installed strictly in GSF -> GMS -> Play Store order"
        );

        JSONObject removed = bridge.uninstallSuite();
        check(removed.getBoolean("ok"), "uninstall succeeds");
        check("idle".equals(removed.getString("phase")), "phase returns to idle after uninstall");
        check(
            SandboxedPlayPolicy.REQUIRED_UNINSTALL_ORDER.equals(device.uninstallCalls),
            "uninstall runs strictly in Play Store -> GMS -> GSF order"
        );
    }

    /** Verifies fail-closed rejection on wrong manifest order, untrusted signer, path traversal, and missing GmsCompat. */
    @Test
    public void testFailClosedManifestAndEnvironmentChecks() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();

        JSONObject swapped = validManifestJson();
        JSONArray entries = swapped.getJSONArray("entries");
        JSONObject first = entries.getJSONObject(0);
        JSONObject second = entries.getJSONObject(1);
        entries.put(0, second);
        entries.put(1, first);
        JSONObject wrongOrder = bridge.installSuite(swapped, null);
        check(!wrongOrder.getBoolean("ok"), "GMS before GSF rejected");
        check("INVALID_INSTALL_ORDER".equals(wrongOrder.getString("failureCode")), "wrong order code");
        check(device.installCalls.isEmpty(), "zero packages installed when manifest order invalid");

        JSONObject badSigner = validManifestJson();
        badSigner.getJSONArray("entries").getJSONObject(0).put("signerSha256", FAKE_CERT);
        JSONObject signerRejected = bridge.installSuite(badSigner, null);
        check(!signerRejected.getBoolean("ok"), "untrusted signer rejected");
        check("UNTRUSTED_MANIFEST_SIGNER".equals(signerRejected.getString("failureCode")), "signer failure code");

        JSONObject traversal = validManifestJson();
        traversal.getJSONArray("entries").getJSONObject(0).put("apkFileName", "../evil.apk");
        JSONObject traversalRejected = bridge.installSuite(traversal, null);
        check(!traversalRejected.getBoolean("ok"), "path traversal rejected");
        check("UNSAFE_FILENAME".equals(traversalRejected.getString("failureCode")), "unsafe filename code");

        JSONObject outOfOrderSingle = bridge.installPackage(SandboxedPlayPolicy.PACKAGE_VENDING, validManifestJson());
        check(!outOfOrderSingle.getBoolean("ok"), "direct Play Store install before GSF rejected");
        check("ORDER_INVARIANT_BROKEN".equals(outOfOrderSingle.getString("failureCode")), "step order invariant code");

        device.gmsCompatPresent = false;
        JSONObject noCompat = bridge.installSuite(validManifestJson(), null);
        check(!noCompat.getBoolean("ok"), "missing GmsCompat fails closed");
        check("GMS_COMPAT_MISSING".equals(noCompat.getString("failureCode")), "GMS_COMPAT_MISSING code");
    }

    /** Verifies mid-install failure and privileged-grant detection halt immediately without advancing to Play Store. */
    @Test
    public void testMidInstallFailureAndPrivilegedGrantRefusal() throws Exception {
        FakeDevice failMid = new FakeDevice();
        failMid.failPackage = SandboxedPlayPolicy.PACKAGE_GMS;
        AlphaPlayBridge failBridge = failMid.createBridge();
        JSONObject midResult = failBridge.installSuite(validManifestJson(), null);
        check(!midResult.getBoolean("ok"), "GMS failure halts suite");
        check(
            List.of(SandboxedPlayPolicy.PACKAGE_GSF, SandboxedPlayPolicy.PACKAGE_GMS).equals(failMid.installCalls),
            "Play Store never attempted after GMS failure"
        );

        FakeDevice privDevice = new FakeDevice();
        privDevice.injectPrivGrantOnGms = true;
        AlphaPlayBridge privBridge = privDevice.createBridge();
        JSONObject privResult = privBridge.installSuite(validManifestJson(), null);
        check(!privResult.getBoolean("ok"), "privileged Google grant fails closed");
        check("PRIVILEGED_GRANT_DETECTED".equals(privResult.getString("failureCode")), "priv-app failure code");
        check(privResult.getInt("googlePrivAppGrants") == 1, "priv grant count reported");
        check(
            List.of(SandboxedPlayPolicy.PACKAGE_GSF, SandboxedPlayPolicy.PACKAGE_GMS).equals(privDevice.installCalls),
            "Play Store blocked once privileged grant detected"
        );

        JSONObject refusedUninstall = privBridge.uninstallSuite();
        check(!refusedUninstall.getBoolean("ok"), "refuses uninstalling privileged system Google packages");
        check("PRIVILEGED_GRANT_DETECTED".equals(refusedUninstall.getString("failureCode")), "uninstall refusal code");
    }

    /** Verifies empty-parameter plugin calls resolve staged manifests and fail closed when none is staged. */
    @Test
    public void testStagedManifestFallbackFailsClosedWhenAbsent() throws Exception {
        FakeDevice device = new FakeDevice();
        AlphaPlayBridge bridge = device.createBridge();

        JSONObject missing = bridge.verifyRelease(new JSONObject());
        check(!missing.getBoolean("ok"), "absent staged manifest fails closed");
        check("NULL_MANIFEST".equals(missing.getString("failureCode")), "NULL_MANIFEST when absent");

        device.stagedManifest = AlphaPlayBridge.parseManifest(validManifestJson());
        JSONObject verified = bridge.verifyRelease(new JSONObject());
        check(verified.getBoolean("ok"), "staged manifest resolves and verifies cleanly");

        JSONObject gsfStep = bridge.installPackage(SandboxedPlayPolicy.PACKAGE_GSF, null);
        check(gsfStep.getBoolean("ok"), "stepwise GSF install resolves staged manifest");
        check(List.of(SandboxedPlayPolicy.PACKAGE_GSF).equals(device.installCalls), "GSF installed via staged manifest");
    }

    /** Verifies staged APK path containment refuses missing files, path escapes, and symlinks, and IPC metadata matches service. */
    @Test
    public void testStagedApkPathContainmentAndIpcContract() throws Exception {
        check(
            "ai.alphacompute.playinstaller.IAlphaPlayInstaller".equals(AlphaPlayBridge.INSTALLER_BINDER_DESCRIPTOR),
            "IPC descriptor must match AlphaPlayInstallerService.BINDER_DESCRIPTOR"
        );
        check(
            AlphaPlayBridge.TRANSACTION_INSTALL_PACKAGE == android.os.IBinder.FIRST_CALL_TRANSACTION,
            "IPC transaction code must match AlphaPlayInstallerService.TRANSACTION_INSTALL_PACKAGE"
        );

        Path staging = Files.createTempDirectory("alpha-play-bridge-stage-");
        Path outside = Files.createTempFile("alpha-play-outside-", ".apk");
        try {
            Path validApk = staging.resolve("gsf-37.apk");
            Files.write(validApk, "staged-gsf".getBytes(StandardCharsets.UTF_8));
            Path resolved = AlphaPlayBridge.resolveStagedApkPath(staging, "gsf-37.apk");
            check(validApk.toAbsolutePath().normalize().equals(resolved), "regular staged APK resolves cleanly");
            check(AlphaPlayBridge.resolveStagedApkPath(staging, "missing.apk") == null, "missing APK fails closed");
            check(AlphaPlayBridge.resolveStagedApkPath(staging, "../evil.apk") == null, "path traversal fails closed");
            check(AlphaPlayBridge.resolveStagedApkPath(staging, "/etc/passwd") == null, "absolute path fails closed");

            Path symlinkApk = staging.resolve("link.apk");
            Files.createSymbolicLink(symlinkApk, outside);
            check(AlphaPlayBridge.resolveStagedApkPath(staging, "link.apk") == null, "symlink APK fails closed");
            check(AlphaPlayBridge.resolveStagedApkPath(staging, "notes.txt") == null, "non-apk filename fails closed");
        } finally {
            Files.deleteIfExists(staging.resolve("link.apk"));
            Files.deleteIfExists(staging.resolve("gsf-37.apk"));
            Files.deleteIfExists(staging);
            Files.deleteIfExists(outside);
        }
    }

    @Test
    public void testStagedArtifactDigestPreInstallSignerGuardConcurrencyAndLocationValidation() throws Exception {
        check(SandboxedPlayPolicy.isSandboxedLocation("/data/app/~~abc/com.google.android.gms/base.apk"), "valid /data/app path");
        check(!SandboxedPlayPolicy.isSandboxedLocation("/data/app/"), "bare /data/app/ prefix refused");
        check(!SandboxedPlayPolicy.isSandboxedLocation("/data/app/..\\system\\priv-app"), "backslash refused");
        check(!SandboxedPlayPolicy.isSandboxedLocation("/data/app/foo\u0000bar"), "NUL byte refused");

        SandboxedPlayPolicy.ValidationOutcome nullArgs = AlphaPlayBridge.transactInstall(null, null, null);
        check(!nullArgs.ok() && "INSTALLER_INVALID_ARGS".equals(nullArgs.failureCode()), "null IPC args refused");

        Path staging = Files.createTempDirectory("alpha-play-verify-");
        try {
            byte[] gsfBytes = "gsf-binary-payload".getBytes(StandardCharsets.UTF_8);
            byte[] gmsBytes = "gms-binary-payload-v2".getBytes(StandardCharsets.UTF_8);
            byte[] storeBytes = "store-binary-payload-v3".getBytes(StandardCharsets.UTF_8);
            Files.write(staging.resolve("gsf-37.apk"), gsfBytes);
            Files.write(staging.resolve("gms-2520.apk"), gmsBytes);
            Files.write(staging.resolve("vending-4600.apk"), storeBytes);

            SandboxedPlayPolicy.InstallManifestSpec realManifest = new SandboxedPlayPolicy.InstallManifestSpec(
                1,
                "stable",
                1790000000L,
                List.of(
                    new SandboxedPlayPolicy.ManifestPackageSpec(
                        SandboxedPlayPolicy.PACKAGE_GSF, 37L, "gsf-37.apk",
                        SandboxedPlayPolicy.sha256Hex(gsfBytes), GOOGLE_CERT, gsfBytes.length
                    ),
                    new SandboxedPlayPolicy.ManifestPackageSpec(
                        SandboxedPlayPolicy.PACKAGE_GMS, 2520L, "gms-2520.apk",
                        SandboxedPlayPolicy.sha256Hex(gmsBytes), GOOGLE_CERT, gmsBytes.length
                    ),
                    new SandboxedPlayPolicy.ManifestPackageSpec(
                        SandboxedPlayPolicy.PACKAGE_VENDING, 4600L, "vending-4600.apk",
                        SandboxedPlayPolicy.sha256Hex(storeBytes), GOOGLE_CERT, storeBytes.length
                    )
                )
            );
            check(AlphaPlayBridge.verifyStagedArtifacts(staging, realManifest).ok(), "matching staged APKs verify cleanly");

            byte[] tamperedGms = "gms-tampered-payload!".getBytes(StandardCharsets.UTF_8);
            Files.write(staging.resolve("gms-2520.apk"), tamperedGms);
            SandboxedPlayPolicy.ValidationOutcome digestMismatch = AlphaPlayBridge.verifyStagedArtifacts(staging, realManifest);
            check(
                !digestMismatch.ok() && "STAGED_APK_SHA256_MISMATCH".equals(digestMismatch.failureCode()),
                "same-size tampered APK fails SHA-256 verification"
            );

            Files.write(staging.resolve("gms-2520.apk"), "short".getBytes(StandardCharsets.UTF_8));
            SandboxedPlayPolicy.ValidationOutcome sizeMismatch = AlphaPlayBridge.verifyStagedArtifacts(staging, realManifest);
            check(
                !sizeMismatch.ok() && "STAGED_APK_SIZE_MISMATCH".equals(sizeMismatch.failureCode()),
                "truncated APK fails size verification"
            );
        } finally {
            Files.deleteIfExists(staging.resolve("gsf-37.apk"));
            Files.deleteIfExists(staging.resolve("gms-2520.apk"));
            Files.deleteIfExists(staging.resolve("vending-4600.apk"));
            Files.deleteIfExists(staging);
        }

        FakeDevice spoofedDevice = new FakeDevice();
        spoofedDevice.installed.put(
            SandboxedPlayPolicy.PACKAGE_GSF,
            new SandboxedPlayPolicy.PackageInspection(
                SandboxedPlayPolicy.PACKAGE_GSF,
                true,
                37L,
                "/data/app/~~spoof/gsf-37.apk",
                false,
                false,
                false,
                false,
                List.of(FAKE_CERT)
            )
        );
        AlphaPlayBridge spoofedBridge = spoofedDevice.createBridge();
        JSONObject verifyBlocked = spoofedBridge.verifyRelease(validManifestJson());
        check(
            !verifyBlocked.getBoolean("ok") && "SIGNING_CERT_MISMATCH".equals(verifyBlocked.getString("failureCode")),
            "verifyRelease refuses when existing installed Google package has untrusted signer"
        );
        JSONObject suiteBlocked = spoofedBridge.installSuite(validManifestJson(), null);
        check(
            !suiteBlocked.getBoolean("ok") && "SIGNING_CERT_MISMATCH".equals(suiteBlocked.getString("failureCode")),
            "installSuite refuses when existing installed Google package has untrusted signer"
        );
        check(!spoofedBridge.uninstallSuite().getBoolean("ok") && spoofedDevice.uninstallCalls.isEmpty(),
            "uninstall refuses untrusted signers");
        check(spoofedDevice.installCalls.isEmpty(), "no packages installed when pre-existing signer is untrusted");

        FakeDevice listenerCrashDevice = new FakeDevice();
        AlphaPlayBridge resilientBridge = listenerCrashDevice.createBridge();
        JSONObject okDespiteListener = resilientBridge.installSuite(
            validManifestJson(),
            (phase, pkg, code) -> {
                throw new IllegalStateException("ui listener threw");
            }
        );
        check(okDespiteListener.getBoolean("ok"), "throwing progress listener must not abort installation");

        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        AlphaPlayBridge.PackageInspector idleInspector = new AlphaPlayBridge.PackageInspector() {
            @Override public boolean isGmsCompatPresent() { return true; }
            @Override public boolean isInstallerServicePresent() { return true; }
            @Override public SandboxedPlayPolicy.PackageInspection inspect(String packageName) {
                return SandboxedPlayPolicy.PackageInspection.absent(packageName);
            }
        };
        AlphaPlayBridge.InstallerGateway blockingGateway = new AlphaPlayBridge.InstallerGateway() {
            @Override public SandboxedPlayPolicy.ValidationOutcome verifyRelease(SandboxedPlayPolicy.InstallManifestSpec manifest) {
                entered.countDown();
                try {
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return SandboxedPlayPolicy.ValidationOutcome.fail("ABORTED", "stopped");
            }
            @Override public SandboxedPlayPolicy.ValidationOutcome installPackage(SandboxedPlayPolicy.ManifestPackageSpec entry) {
                return SandboxedPlayPolicy.ValidationOutcome.fail("ABORTED", "stopped");
            }
            @Override public SandboxedPlayPolicy.ValidationOutcome uninstallPackage(String packageName) {
                return SandboxedPlayPolicy.ValidationOutcome.pass();
            }
        };
        AlphaPlayBridge concurrentBridge = new AlphaPlayBridge(idleInspector, blockingGateway);
        Thread first = new Thread(() -> {
            try {
                concurrentBridge.installSuite(validManifestJson(), null);
            } catch (Exception ignored) {
            }
        });
        first.start();
        check(entered.await(3, java.util.concurrent.TimeUnit.SECONDS), "first install entered gateway");
        JSONObject second = concurrentBridge.installSuite(validManifestJson(), null);
        release.countDown();
        first.join(3_000L);
        check(
            !second.getBoolean("ok") && "OPERATION_IN_PROGRESS".equals(second.getString("failureCode")),
            "concurrent installSuite rejected with OPERATION_IN_PROGRESS"
        );
    }

    @Test
    public void testMultiSplitManifestVerificationRotatedGoogleCertsAndPartialResume() throws Exception {
        check(
            AlphaPlayBridge.TRANSACTION_INSTALL_PACKAGE_SPLITS == android.os.IBinder.FIRST_CALL_TRANSACTION + 1,
            "IPC multi-split transaction code must match AlphaPlayInstallerService.TRANSACTION_INSTALL_PACKAGE_SPLITS"
        );
        check(
            !AlphaPlayBridge.transactInstallSplits(null, null, null).ok(),
            "null multi-split IPC args refused"
        );
        check(
            SandboxedPlayPolicy.isOfficialGoogleSigner(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256),
            "rotated v3 Google cert pinned"
        );
        check(
            SandboxedPlayPolicy.isOfficialGoogleSigner(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256),
            "rotated GMS v3 Google cert pinned"
        );
        check(!SandboxedPlayPolicy.isOfficialGoogleSigner(FAKE_CERT), "untrusted cert refused");

        Path staging = Files.createTempDirectory("alpha-play-multisplit-");
        try {
            byte[] gsfBytes = "gsf-v34-base".getBytes(StandardCharsets.UTF_8);
            byte[] gmsBaseBytes = "gms-v263234035-base".getBytes(StandardCharsets.UTF_8);
            byte[] gmsEnBytes = "gms-v263234035-en".getBytes(StandardCharsets.UTF_8);
            byte[] storeBaseBytes = "vending-v85312740-base".getBytes(StandardCharsets.UTF_8);
            byte[] storeAbiBytes = "vending-v85312740-arm64".getBytes(StandardCharsets.UTF_8);
            Files.write(staging.resolve("gsf__base.apk"), gsfBytes);
            Files.write(staging.resolve("gms__base.apk"), gmsBaseBytes);
            Files.write(staging.resolve("gms__split_config.en.apk"), gmsEnBytes);
            Files.write(staging.resolve("vending__base.apk"), storeBaseBytes);
            Files.write(staging.resolve("vending__split_config.arm64_v8a.apk"), storeAbiBytes);

            JSONObject multiJson = new JSONObject()
                .put("schemaVersion", 1)
                .put("channel", "stable")
                .put("releaseTimestampEpochSec", 1796837189L)
                .put("entries", new JSONArray()
                    .put(new JSONObject()
                        .put("packageName", SandboxedPlayPolicy.PACKAGE_GSF)
                        .put("versionCode", 34L)
                        .put("apkFileName", "gsf__base.apk")
                        .put("apkSha256", SandboxedPlayPolicy.sha256Hex(gsfBytes))
                        .put("signerSha256", SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256)
                        .put("sizeBytes", gsfBytes.length)
                        .put("splits", new JSONArray()
                            .put(new JSONObject()
                                .put("apkFileName", "gsf__base.apk")
                                .put("apkSha256", SandboxedPlayPolicy.sha256Hex(gsfBytes))
                                .put("sizeBytes", gsfBytes.length))))
                    .put(new JSONObject()
                        .put("packageName", SandboxedPlayPolicy.PACKAGE_GMS)
                        .put("versionCode", 263234035L)
                        .put("apkFileName", "gms__base.apk")
                        .put("apkSha256", SandboxedPlayPolicy.sha256Hex(gmsBaseBytes))
                        .put("signerSha256", SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_GMS_V3_SHA256)
                        .put("sizeBytes", gmsBaseBytes.length)
                        .put("splits", new JSONArray()
                            .put(new JSONObject()
                                .put("apkFileName", "gms__base.apk")
                                .put("apkSha256", SandboxedPlayPolicy.sha256Hex(gmsBaseBytes))
                                .put("sizeBytes", gmsBaseBytes.length))
                            .put(new JSONObject()
                                .put("apkFileName", "gms__split_config.en.apk")
                                .put("apkSha256", SandboxedPlayPolicy.sha256Hex(gmsEnBytes))
                                .put("sizeBytes", gmsEnBytes.length))))
                    .put(new JSONObject()
                        .put("packageName", SandboxedPlayPolicy.PACKAGE_VENDING)
                        .put("versionCode", 85312740L)
                        .put("apkFileName", "vending__base.apk")
                        .put("apkSha256", SandboxedPlayPolicy.sha256Hex(storeBaseBytes))
                        .put("signerSha256", SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256)
                        .put("sizeBytes", storeBaseBytes.length)
                        .put("splits", new JSONArray()
                            .put(new JSONObject()
                                .put("apkFileName", "vending__base.apk")
                                .put("apkSha256", SandboxedPlayPolicy.sha256Hex(storeBaseBytes))
                                .put("sizeBytes", storeBaseBytes.length))
                            .put(new JSONObject()
                                .put("apkFileName", "vending__split_config.arm64_v8a.apk")
                                .put("apkSha256", SandboxedPlayPolicy.sha256Hex(storeAbiBytes))
                                .put("sizeBytes", storeAbiBytes.length)))));

            SandboxedPlayPolicy.InstallManifestSpec parsed = AlphaPlayBridge.parseManifest(multiJson);
            check(parsed.entries().get(1).isMultiSplit(), "GMS parsed as multi-split");
            check(parsed.entries().get(1).effectiveSplits().size() == 2, "GMS has 2 splits");
            check(AlphaPlayBridge.verifyStagedArtifacts(staging, parsed).ok(), "multi-split staged artifacts pass");

            byte[] corruptedEn = "gms-v263234035-XX".getBytes(StandardCharsets.UTF_8);
            Files.write(staging.resolve("gms__split_config.en.apk"), corruptedEn);
            SandboxedPlayPolicy.ValidationOutcome tamperedSplit = AlphaPlayBridge.verifyStagedArtifacts(staging, parsed);
            check(
                !tamperedSplit.ok() && "STAGED_APK_SHA256_MISMATCH".equals(tamperedSplit.failureCode()),
                "corrupted secondary split rejected"
            );

            Files.deleteIfExists(staging.resolve("vending__split_config.arm64_v8a.apk"));
            Files.write(staging.resolve("gms__split_config.en.apk"), gmsEnBytes);
            SandboxedPlayPolicy.ValidationOutcome missingSplit = AlphaPlayBridge.verifyStagedArtifacts(staging, parsed);
            check(
                !missingSplit.ok() && "STAGED_APK_MISSING".equals(missingSplit.failureCode()),
                "missing secondary split rejected"
            );

            FakeDevice resumeDevice = new FakeDevice();
            resumeDevice.installed.put(
                SandboxedPlayPolicy.PACKAGE_GSF,
                new SandboxedPlayPolicy.PackageInspection(
                    SandboxedPlayPolicy.PACKAGE_GSF,
                    true,
                    34L,
                    "/data/app/~~gsf/base.apk",
                    false,
                    false,
                    false,
                    false,
                    List.of(SandboxedPlayPolicy.OFFICIAL_GOOGLE_SIGNER_V3_SHA256)
                )
            );
            AlphaPlayBridge resumeBridge = resumeDevice.createBridge();
            JSONObject resumed = resumeBridge.installSuite(multiJson, null);
            check(resumed.getBoolean("ok"), "partial suite resumes cleanly from GMS");
            check(
                List.of(SandboxedPlayPolicy.PACKAGE_GMS, SandboxedPlayPolicy.PACKAGE_VENDING).equals(resumeDevice.installCalls),
                "already-installed verified GSF skipped on resume"
            );
        } finally {
            Files.deleteIfExists(staging.resolve("gsf__base.apk"));
            Files.deleteIfExists(staging.resolve("gms__base.apk"));
            Files.deleteIfExists(staging.resolve("gms__split_config.en.apk"));
            Files.deleteIfExists(staging.resolve("vending__base.apk"));
            Files.deleteIfExists(staging.resolve("vending__split_config.arm64_v8a.apk"));
            Files.deleteIfExists(staging);
        }
    }

    /** Standalone JVM entry point for fast verification without Gradle overhead. */
    public static void main(String[] args) throws Exception {
        AlphaPlayBridgeTest suite = new AlphaPlayBridgeTest();
        suite.testInstallRequiresObservedVersionAndPreservesUpgradeOrder();
        suite.testSinglePackageIpcAndReceiptAgreeWithVerifiedManifest();
        suite.testOwnerCancellationStopsBeforeNextPackage();
        suite.testUninstallPausesForAndroidOwnerConfirmation();
        suite.testVerifiedInstallOrderAndReverseUninstall();
        suite.testFailClosedManifestAndEnvironmentChecks();
        suite.testMidInstallFailureAndPrivilegedGrantRefusal();
        suite.testStagedManifestFallbackFailsClosedWhenAbsent();
        suite.testStagedApkPathContainmentAndIpcContract();
        suite.testStagedArtifactDigestPreInstallSignerGuardConcurrencyAndLocationValidation();
        suite.testMultiSplitManifestVerificationRotatedGoogleCertsAndPartialResume();
    }
}
