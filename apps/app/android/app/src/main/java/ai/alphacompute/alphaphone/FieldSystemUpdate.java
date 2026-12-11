package ai.alphacompute.alphaphone;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.UserManager;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONObject;

/** Opens the system installer only for the updater and source identities certified inside this launcher. */
final class FieldSystemUpdate {
 static final String PAGE = "field-system-update";
 static final String PACKAGE = "ai.eliza.systemupdater";
 private static final String INSTALLER = "com.android.packageinstaller";
 private static final String ASSETS = "alpha-system-update/";

 private record VerifiedFiles(String launcherPath, String updaterPath, long updatedAt, Uri uri) {}
 private static volatile VerifiedFiles verified;

 private FieldSystemUpdate() {}

 static boolean eligible(Context context) { return installIntent(context, false) != null; }
 static Intent verifiedIntent(Context context) { return installIntent(context, true); }

 private static Intent installIntent(Context context, boolean ownerRequested) {
  try (InputStream metadata = context.getAssets().open(ASSETS + "offer.json")) {
   UserManager users = context.getSystemService(UserManager.class);
   if (users == null || !users.isSystemUser() || !users.isUserUnlocked()
     || users.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS)
     || users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
     || users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
     || !AlphaImageCapability.verified(context)) return null;

   PackageManager packages = context.getPackageManager();
   PackageInfo installed = packages.getPackageInfo(PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
   if (installed.applicationInfo == null || !installed.applicationInfo.enabled) return null;
   String launcherPath = context.getApplicationInfo().sourceDir;
   String updaterPath = installed.applicationInfo.sourceDir;
   VerifiedFiles previous = verified;
   if (!ownerRequested && previous != null && previous.launcherPath.equals(launcherPath)
     && previous.updaterPath.equals(updaterPath) && previous.updatedAt == installed.lastUpdateTime) {
    return installer(packages, previous.uri);
   }
   JSONObject offer = new JSONObject(new String(AlphaUtil.readBounded(metadata, 65536, "Invalid updater offer"), StandardCharsets.UTF_8));
   if (!qualifiedSource(offer, installed, Build.FINGERPRINT)) return null;

   String digest = offer.getString("sha256");
   long bytes = positive(offer, "bytes");
   if (!digest.matches("[0-9a-f]{64}")) return null;
   Path dir = Files.createDirectories(context.getCacheDir().toPath().resolve("field-system-update"));
   Path staged = dir.resolve(digest + ".apk");
   try (InputStream embedded = context.getAssets().open(ASSETS + "system-updater.apk")) {
    stageVerifiedArchive(embedded, staged, bytes, digest);
   }
   PackageInfo candidate = packages.getPackageArchiveInfo(staged.toString(), PackageManager.GET_SIGNING_CERTIFICATES);
   if (!qualifiedCandidate(offer, candidate)) return null;

   Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".browser.fileprovider", staged.toFile());
   Intent view = installer(packages, uri);
   if (view != null) verified = new VerifiedFiles(launcherPath, updaterPath, installed.lastUpdateTime, uri);
   return view;
  } catch (Exception unavailable) {
   return null;
  }
 }

 private static Intent installer(PackageManager packages, Uri uri) {
  Intent view = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
    .setPackage(INSTALLER).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
  ResolveInfo handler = packages.resolveActivity(view, PackageManager.MATCH_SYSTEM_ONLY | PackageManager.MATCH_DEFAULT_ONLY);
  if (handler == null || handler.activityInfo == null || !INSTALLER.equals(handler.activityInfo.packageName)
    || !handler.activityInfo.exported || packages.checkPermission(android.Manifest.permission.INSTALL_PACKAGES, INSTALLER)
    != PackageManager.PERMISSION_GRANTED) return null;
  return view.setComponent(new ComponentName(INSTALLER, handler.activityInfo.name));
 }

 static boolean qualifiedSource(JSONObject offer, PackageInfo installed, String fingerprint) throws Exception {
  if (positive(offer, "schema") != 1 || !PACKAGE.equals(offer.getString("packageName"))
    || installed == null || !PACKAGE.equals(installed.packageName) || installed.applicationInfo == null
    || (installed.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0
    || positive(offer, "versionCode") <= installed.getLongVersionCode()
    || !signedBy(installed, offer.getString("certificateSha256"))) return false;
  JSONArray sources = offer.getJSONArray("sources");
  for (int i = 0; i < sources.length(); i++) {
   JSONObject source = sources.getJSONObject(i);
   if (fingerprint.equals(source.getString("fingerprint")) && installed.getLongVersionCode() == positive(source, "versionCode")) {
    try (InputStream apk = Files.newInputStream(new File(installed.applicationInfo.sourceDir).toPath())) {
     if (AlphaUtil.sha256Hex(apk).equals(source.getString("sha256"))) return true;
    }
   }
  }
  return false;
 }

 static boolean qualifiedCandidate(JSONObject offer, PackageInfo candidate) throws Exception {
  return candidate != null && PACKAGE.equals(candidate.packageName)
    && candidate.getLongVersionCode() == positive(offer, "versionCode")
    && signedBy(candidate, offer.getString("certificateSha256"));
 }

 private static boolean signedBy(PackageInfo info, String digest) {
  if (info.signingInfo == null || info.signingInfo.hasMultipleSigners()) return false;
  Signature[] current = info.signingInfo.getApkContentsSigners();
  return current != null && current.length == 1 && current[0] != null && digest.equals(AlphaUtil.sha256Hex(current[0].toByteArray()));
 }

 private static long positive(JSONObject object, String key) throws Exception {
  Object raw = object.get(key);
  if ((raw instanceof Integer || raw instanceof Long) && ((Number) raw).longValue() > 0) return ((Number) raw).longValue();
  throw new IOException("Invalid updater offer");
 }

 static void stageVerifiedArchive(InputStream embedded, Path staged, long bytes, String digest) throws IOException {
  Path temporary = Files.createTempFile(Objects.requireNonNull(staged.getParent()), ".staging-", ".tmp");
  try {
   if (Files.copy(embedded, temporary, StandardCopyOption.REPLACE_EXISTING) != bytes) throw new IOException("Updater size mismatch");
   try (InputStream in = Files.newInputStream(temporary)) {
    if (!digest.equals(AlphaUtil.sha256Hex(in))) throw new IOException("Updater digest mismatch");
   }
   Files.move(temporary, staged, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  } finally {
   Files.deleteIfExists(temporary);
  }
 }
}
