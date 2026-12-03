package ai.alphacompute.playbridge;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Android bridge orchestrating Sandboxed Google Play status audits, fail-closed
 * GSF -> GMS -> Play Store verified installation, and user-app removal.
 */
public final class AlphaPlayBridge {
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

    /** Constructs a bridge backed by live Android {@link PackageManager} and {@code AlphaPlayInstaller}. */
    public AlphaPlayBridge(Context context) {
        this(new AndroidPackageInspector(context.getApplicationContext()), new AndroidInstallerGateway(context.getApplicationContext()));
    }

    /** Constructs a bridge with explicit ports for deterministic JVM unit verification. */
    public AlphaPlayBridge(PackageInspector inspector, InstallerGateway gateway) {
        this.inspector = inspector;
        this.gateway = gateway;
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
        if (current.googlePrivAppGrants() > 0 || !current.sandboxedInDataApp()) {
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail("PRIVILEGED_GRANT_DETECTED", "Privileged Google grant detected"),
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
        SandboxedPlayPolicy.SandboxAudit before = audit();
        if (!before.gmsCompatReady() || before.googlePrivAppGrants() > 0 || !before.sandboxedInDataApp()) {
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
        Set<String> alreadyInstalled = installedPackageSet(before);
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
        if (!commitOutcome.ok()) {
            return serializeOutcome(commitOutcome, after);
        }
        if (after.googlePrivAppGrants() > 0 || !after.sandboxedInDataApp() || !after.signersVerified()) {
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(
                    after.failureCode().isEmpty() ? "PRIVILEGED_GRANT_DETECTED" : after.failureCode(),
                    after.failureMessage().isEmpty() ? "Post-install sandbox audit failed" : after.failureMessage()
                ),
                after
            );
        }
        return serializeOutcome(SandboxedPlayPolicy.ValidationOutcome.pass(), after);
    }

    /**
     * Executes the complete fail-closed 1-tap Sandboxed Google Play installation workflow:
     * {@code verifying -> installing_gsf -> installing_gms -> installing_store -> installed | failed}.
     */
    public JSONObject installSuite(JSONObject manifestJson, ProgressListener listener) throws JSONException {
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
        if (before.googlePrivAppGrants() > 0 || !before.sandboxedInDataApp()) {
            notifyProgress(listener, "failed", "", "PRIVILEGED_GRANT_DETECTED");
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail("PRIVILEGED_GRANT_DETECTED", "Privileged Google grant detected"),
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
        Set<String> completed = new HashSet<>();
        for (SandboxedPlayPolicy.ManifestPackageSpec entry : manifest.entries()) {
            SandboxedPlayPolicy.ValidationOutcome orderCheck =
                SandboxedPlayPolicy.validateStepOrder(entry.packageName(), completed);
            if (!orderCheck.ok()) {
                notifyProgress(listener, "failed", entry.packageName(), orderCheck.failureCode());
                return serializeOutcome(orderCheck, audit());
            }
            notifyProgress(listener, phaseForPackage(entry.packageName()), entry.packageName(), "");
            SandboxedPlayPolicy.ValidationOutcome stepResult = gateway.installPackage(entry);
            SandboxedPlayPolicy.SandboxAudit stepAudit = audit();
            if (!stepResult.ok()) {
                notifyProgress(listener, "failed", entry.packageName(), stepResult.failureCode());
                return serializeOutcome(stepResult, stepAudit);
            }
            if (stepAudit.googlePrivAppGrants() > 0 || !stepAudit.sandboxedInDataApp() || !stepAudit.signersVerified()) {
                String code = stepAudit.failureCode().isEmpty() ? "PRIVILEGED_GRANT_DETECTED" : stepAudit.failureCode();
                notifyProgress(listener, "failed", entry.packageName(), code);
                return serializeOutcome(
                    SandboxedPlayPolicy.ValidationOutcome.fail(code, stepAudit.failureMessage()),
                    stepAudit
                );
            }
            completed.add(entry.packageName());
        }
        SandboxedPlayPolicy.SandboxAudit finalAudit = audit();
        if (!"installed".equals(finalAudit.phase())) {
            String code = finalAudit.failureCode().isEmpty() ? "POST_INSTALL_INCOMPLETE" : finalAudit.failureCode();
            notifyProgress(listener, "failed", "", code);
            return serializeOutcome(
                SandboxedPlayPolicy.ValidationOutcome.fail(code, "Final sandbox audit did not confirm installed state"),
                finalAudit
            );
        }
        notifyProgress(listener, "installed", "", "");
        return serializeOutcome(SandboxedPlayPolicy.ValidationOutcome.pass(), finalAudit);
    }

    /** Uninstalls sandboxed Google Play packages in reverse dependency order, refusing any privileged package. */
    public JSONObject uninstallSuite() throws JSONException {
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
            SandboxedPlayPolicy.ValidationOutcome removed = gateway.uninstallPackage(pkg);
            if (!removed.ok()) {
                return serializeOutcome(removed, audit());
            }
        }
        return serializeOutcome(SandboxedPlayPolicy.ValidationOutcome.pass(), audit());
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
                entries.add(new SandboxedPlayPolicy.ManifestPackageSpec(
                    item.optString("packageName", null),
                    item.optLong("versionCode", 0L),
                    item.optString("apkFileName", null),
                    item.optString("apkSha256", null),
                    item.optString("signerSha256", null),
                    item.optLong("sizeBytes", 0L)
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
            listener.onPhase(phase, pkg, failureCode);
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

        @Override public boolean isGmsCompatPresent() {
            PackageManager pm = context.getPackageManager();
            try {
                PackageInfo info = pm.getPackageInfo(
                    SandboxedPlayPolicy.GMS_COMPAT_PACKAGE,
                    PackageManager.MATCH_SYSTEM_ONLY
                );
                return info != null && info.applicationInfo != null && info.applicationInfo.enabled;
            } catch (PackageManager.NameNotFoundException missing) {
                return false;
            }
        }

        @Override public boolean isInstallerServicePresent() {
            PackageManager pm = context.getPackageManager();
            Intent intent = new Intent(SandboxedPlayPolicy.INSTALLER_ACTION)
                .setPackage(SandboxedPlayPolicy.INSTALLER_PACKAGE);
            ResolveInfo resolved = pm.resolveService(intent, PackageManager.MATCH_SYSTEM_ONLY);
            return resolved != null && resolved.serviceInfo != null;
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
                            digests.add(SandboxedPlayPolicy.sha256Hex(sig.toByteArray()));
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
        private static final String STAGED_DIR = "sandboxed-play";
        private static final String STAGED_MANIFEST_FILE = "release-manifest.json";
        private final Context context;

        AndroidInstallerGateway(Context context) {
            this.context = context;
        }

        @Override public SandboxedPlayPolicy.InstallManifestSpec loadStagedManifest() {
            Path manifestPath = context.getNoBackupFilesDir().toPath()
                .resolve(STAGED_DIR)
                .resolve(STAGED_MANIFEST_FILE);
            if (!Files.isRegularFile(manifestPath) || Files.isSymbolicLink(manifestPath)) {
                return null;
            }
            try {
                String raw = Files.readString(manifestPath, StandardCharsets.UTF_8);
                return parseManifest(new JSONObject(raw));
            } catch (IOException | JSONException unreadable) {
                return null;
            }
        }

        @Override public SandboxedPlayPolicy.ValidationOutcome verifyRelease(
            SandboxedPlayPolicy.InstallManifestSpec manifest
        ) {
            PackageManager pm = context.getPackageManager();
            Intent intent = new Intent(SandboxedPlayPolicy.INSTALLER_ACTION)
                .setPackage(SandboxedPlayPolicy.INSTALLER_PACKAGE);
            ResolveInfo resolved = pm.resolveService(intent, PackageManager.MATCH_SYSTEM_ONLY);
            if (resolved == null || resolved.serviceInfo == null) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALLER_MISSING",
                    "AlphaPlayInstaller service is not installed on this system image"
                );
            }
            return SandboxedPlayPolicy.validateManifest(manifest);
        }

        @Override public SandboxedPlayPolicy.ValidationOutcome installPackage(
            SandboxedPlayPolicy.ManifestPackageSpec entry
        ) {
            Intent intent = new Intent(SandboxedPlayPolicy.INSTALLER_ACTION)
                .setPackage(SandboxedPlayPolicy.INSTALLER_PACKAGE)
                .putExtra("packageName", entry.packageName())
                .putExtra("versionCode", entry.versionCode())
                .putExtra("apkFileName", entry.apkFileName())
                .putExtra("apkSha256", entry.apkSha256())
                .putExtra("signerSha256", entry.signerSha256())
                .putExtra("sizeBytes", entry.sizeBytes());
            try {
                if (context.startService(intent) == null) {
                    return SandboxedPlayPolicy.ValidationOutcome.fail(
                        "INSTALLER_UNREACHABLE",
                        "Unable to start AlphaPlayInstaller for " + entry.packageName()
                    );
                }
                return SandboxedPlayPolicy.ValidationOutcome.pass();
            } catch (RuntimeException error) {
                return SandboxedPlayPolicy.ValidationOutcome.fail(
                    "INSTALL_DISPATCH_FAILED",
                    error.getMessage() == null ? "Install dispatch failed" : error.getMessage()
                );
            }
        }

        @Override public SandboxedPlayPolicy.ValidationOutcome uninstallPackage(String packageName) {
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
