// spec/app/update/index.md, "A background update commits only on Android 12 or newer after startup, while the phone is unlocked, asleep, quiet and silently updatable"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public final class LauncherSelfUpdateAuthorityTest {
 @Test public void sideloadedLauncherCanRequestItsOwnUpdateOnceAndroidConsentAndTargetAllowIt() {
  Application app = RuntimeEnvironment.getApplication();
  var permissions = shadowOf(app);
  var packages = shadowOf(app.getPackageManager());
  permissions.denyPermissions("android.permission.INSTALL_SELF_UPDATES", Manifest.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION);
  packages.setCanRequestPackageInstalls(false);
  assertFalse(LauncherSelfUpdateAuthority.mayRequest(app, 35));

  packages.setCanRequestPackageInstalls(true);
  assertFalse(LauncherSelfUpdateAuthority.mayRequest(app, 35));

  permissions.grantPermissions(Manifest.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION);
  assertFalse(LauncherSelfUpdateAuthority.mayRequest(app, 32));
  assertTrue(LauncherSelfUpdateAuthority.mayRequest(app, 33));

  packages.setCanRequestPackageInstalls(false);
  assertFalse(LauncherSelfUpdateAuthority.mayRequest(app, 33));
  permissions.grantPermissions("android.permission.INSTALL_SELF_UPDATES");
  assertTrue(LauncherSelfUpdateAuthority.mayRequest(app, 33));
 }

 @Test public void signedCoreAndLauncherWithTheSamePackageAndKeyOnlyUpgradeTheirOwnFlavor() throws Exception {
  Application app = RuntimeEnvironment.getApplication();
  var packages = shadowOf(app.getPackageManager());
  var coordinator = LauncherUpdateCoordinator.get(app);
  long next = (long) BuildConfig.VERSION_CODE + 1;
  for (var flavor : LauncherApkVariant.values()) {
   var installed = variantPackage(app, flavor, BuildConfig.VERSION_CODE);
   packages.installPackage(installed);
   String signer = LauncherUpdateCoordinator.appSigner(app);
   var other = flavor == LauncherApkVariant.CORE ? LauncherApkVariant.LAUNCHER : LauncherApkVariant.CORE;
   var selected = new JSONObject().put("schema", "alpha-update/v1").put("variant", flavor.wireName)
    .put("signerSha256", signer).put("apkUrl", "https://example.com/update.apk")
    .put("sha256", "1".repeat(64)).put("sizeBytes", 2048).put("versionCode", next);
   var wrong = new JSONObject(selected.toString()).put("variant", other.wireName);
   var index = new JSONObject().put("schema", "alpha-update/index-v1").put("releases", new JSONArray().put(wrong).put(selected));
   assertEquals(flavor.wireName, offer(index, flavor, signer).release().getString("variant"));
   assertNull(offer(wrong, flavor, signer));
   assertNull(offer(selected, flavor, "0".repeat(64)));
   index.getJSONArray("releases").put(selected);
   assertThrows(IOException.class, () -> offer(index, flavor, signer));

   var staged = Files.createTempFile(app.getCacheDir().toPath(), "alpha-offer", ".apk");
   try {
    packages.setPackageArchiveInfo(staged.toString(), variantPackage(app, flavor, next));
    assertEquals(35, coordinator.validateArchive(staged, next, signer));
    packages.setPackageArchiveInfo(staged.toString(), variantPackage(app, other, next));
    assertThrows(IOException.class, () -> coordinator.validateArchive(staged, next, signer));
    assertFalse(Files.exists(staged));
   } finally {
    Files.deleteIfExists(staged);
   }
  }
 }

 @Test public void replacementCoreDiscardsAnInheritedLauncherSessionAndPreservesItsUncertainJournal() throws Exception {
  Application app = RuntimeEnvironment.getApplication();
  var packages = shadowOf(app.getPackageManager());
  LauncherUpdateCoordinator.configureOnBoot(app);
  packages.installPackage(variantPackage(app, LauncherApkVariant.LAUNCHER, 2));
  var installer = app.getPackageManager().getPackageInstaller();
  var params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
  params.setAppPackageName(app.getPackageName());
  int sessionId = installer.createSession(params);
  var session = installer.getSessionInfo(sessionId);
  String signer = LauncherUpdateCoordinator.appSigner(app);
  var record = new RuntimeUpdatePause.Record("e115e240-34e4-4d3b-be7b-f634c9b80271", sessionId, 4,
   1, "1".repeat(64), 3, "3".repeat(64), signer, true);
  String legacy = "alpha-update://" + app.getPackageName() + "/3/" + record.targetDigest + "/" + signer + "/4/intent";
  ReflectionHelpers.setField(session, "installerPackageName", app.getPackageName());
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(legacy));
  assertTrue(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  packages.installPackage(variantPackage(app, LauncherApkVariant.CORE, 2));
  assertFalse(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(legacy + "/core/automatic"));
  assertTrue(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  assertTrue(LauncherUpdatePolicy.UPDATE_BINDING.matcher(legacy + "/core/automatic").matches());
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(legacy + "/automatic"));
  assertFalse(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  ReflectionHelpers.setField(session, "sealed", true);
  LauncherUpdateCoordinator.UpdatePause.store().acquire(record);
  assertNull(LauncherUpdateCoordinator.UpdatePause.reconcile());
  assertNull(installer.getSessionInfo(sessionId));
  assertEquals(record.id, LauncherUpdateCoordinator.UpdatePause.store().read().id);
 }

 @Test public void coreRemovesAnUnsealedLegacySessionThatNeverAcquiredRuntimeOwnership() throws Exception {
  Application app = RuntimeEnvironment.getApplication();
  shadowOf(app.getPackageManager()).installPackage(variantPackage(app, LauncherApkVariant.CORE, 2));
  var coordinator = LauncherUpdateCoordinator.get(app);
  var installer = app.getPackageManager().getPackageInstaller();
  int id = installer.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
  var session = installer.getSessionInfo(id);
  String signer = LauncherUpdateCoordinator.appSigner(app);
  String referrer = "alpha-update://" + app.getPackageName() + "/3/" + "3".repeat(64) + "/" + signer + "/4/intent";
  ReflectionHelpers.setField(session, "installerPackageName", app.getPackageName());
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(referrer));
  assertNull(coordinator.findPendingSession(installer));
  assertNull(installer.getSessionInfo(id));
 }

 private static LauncherUpdateCoordinator.ParsedOffer offer(JSONObject manifest, LauncherApkVariant variant, String signer) throws Exception {
  return LauncherUpdateCoordinator.parseOfferForPhone(manifest.toString().getBytes(StandardCharsets.UTF_8), variant, signer);
 }

 private static PackageInfo variantPackage(Application app, LauncherApkVariant flavor, long code) {
  var info = new PackageInfo();
  info.packageName = app.getPackageName();
  info.setLongVersionCode(code);
  info.applicationInfo = new ApplicationInfo(app.getApplicationInfo());
  info.applicationInfo.targetSdkVersion = 35;
  info.requestedPermissions = new String[] {Manifest.permission.READ_CONTACTS};
  info.signingInfo = new SigningInfo();
  var key = new Signature(new byte[]{0x12, 0x34});
  shadowOf(info.signingInfo).setSignatures(new Signature[] {key});

  var main = new ActivityInfo();
  main.packageName = info.packageName;
  main.applicationInfo = info.applicationInfo;
  main.name = MainActivity.class.getName();
  main.exported = flavor == LauncherApkVariant.LAUNCHER;
  info.activities = new ActivityInfo[] {main};
  var autofill = new ServiceInfo();
  autofill.packageName = info.packageName;
  autofill.applicationInfo = info.applicationInfo;
  autofill.name = "ai.eliza.plugins.passwords.ElizaPasswordAutofillService";
  autofill.exported = true;
  autofill.permission = Manifest.permission.BIND_AUTOFILL_SERVICE;
  info.services = new ServiceInfo[] {autofill};
  if (flavor == LauncherApkVariant.CORE) {
   var overlay = new ServiceInfo(autofill);
   overlay.name = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService";
   overlay.permission = "ai.alphacompute.permission.AGENT_IPC";
   info.services = new ServiceInfo[] {autofill, overlay};
  }
  return info;
 }
}
