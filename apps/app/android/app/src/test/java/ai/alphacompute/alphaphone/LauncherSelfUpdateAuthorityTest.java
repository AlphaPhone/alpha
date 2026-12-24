// spec/app/update/index.md, "A background update commits only on Android 12 or newer after startup, while the phone is unlocked, asleep, quiet and silently updatable"
// spec/app/update/index.md, "Each installed flavor selects only the well-formed release matching its own flavor and signing root"
// spec/app/update/index.md, "A staged APK is admitted only when its parsed package flavor matches the installed flavor"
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
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public final class LauncherSelfUpdateAuthorityTest {
 @Before public void setUp() {
  LauncherUpdateCoordinator.resetForTest();
 }

 @After public void tearDown() {
  LauncherUpdateCoordinator.resetForTest();
 }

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
   var unknown = new JSONObject(selected.toString()).put("variant", "other");
   var index = new JSONObject().put("schema", "alpha-update/index-v1")
    .put("releases", new JSONArray().put(wrong).put(unknown).put(selected));
   assertEquals(flavor.wireName, offer(index, flavor, signer).release().getString("variant"));
   assertNull(offer(wrong, flavor, signer));
   assertNull(offer(unknown, flavor, signer));
   assertNull(offer(selected, flavor, "0".repeat(64)));
   var malformedUnknown = new JSONObject(unknown.toString()).put("apkUrl", "http://example.com/update.apk");
   assertThrows(IOException.class, () -> offer(
    new JSONObject().put("schema", "alpha-update/index-v1").put("releases", new JSONArray().put(malformedUnknown).put(selected)),
    flavor, signer));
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
  String unsealed = "alpha-update://" + app.getPackageName() + "/3/" + record.targetDigest + "/" + signer + "/4/intent";
  ReflectionHelpers.setField(session, "installerPackageName", app.getPackageName());
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(unsealed));
  assertTrue(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  packages.installPackage(variantPackage(app, LauncherApkVariant.CORE, 2));
  assertFalse(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(unsealed + "/core/automatic"));
  assertTrue(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  assertTrue(LauncherUpdatePolicy.UPDATE_BINDING.matcher(unsealed + "/core/automatic").matches());
  ReflectionHelpers.setField(session, "referrerUri", Uri.parse(unsealed + "/automatic"));
  assertFalse(LauncherUpdateCoordinator.UpdatePause.binds(record, session));
  ReflectionHelpers.setField(session, "sealed", true);
  LauncherUpdateCoordinator.UpdatePause.store().acquire(record);
  assertNull(LauncherUpdateCoordinator.UpdatePause.reconcile());
  assertNull(installer.getSessionInfo(sessionId));
  assertEquals(record.id, LauncherUpdateCoordinator.UpdatePause.store().read().id);
 }

 @Test public void coreRemovesAnUnsealedSessionThatNeverAcquiredRuntimeOwnership() throws Exception {
  Application app = RuntimeEnvironment.getApplication();
  LauncherUpdateCoordinator.configureOnBoot(app);
  shadowOf(app.getPackageManager()).installPackage(variantPackage(app, LauncherApkVariant.CORE, 2));
  var coordinator = LauncherUpdateCoordinator.get(app);
  var installer = app.getPackageManager().getPackageInstaller();
  String signer = LauncherUpdateCoordinator.appSigner(app);
  for (String suffix : new String[] {"/intent", ""}) {
   int id = installer.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
   var session = installer.getSessionInfo(id);
   String referrer = "alpha-update://" + app.getPackageName() + "/3/" + "3".repeat(64) + "/" + signer + "/4" + suffix;
   ReflectionHelpers.setField(session, "installerPackageName", app.getPackageName());
   ReflectionHelpers.setField(session, "referrerUri", Uri.parse(referrer));
   assertNull(coordinator.findPendingSession(installer));
   assertNull(installer.getSessionInfo(id));
  }
 }

 // spec/app/update/index.md, "Story: Install an update"
 @Test public void anUpdateInterruptedWhileTheAgentIsPausedLetsTheAgentStartAgain() throws Exception {
  Application app = RuntimeEnvironment.getApplication();
  var apk = Files.createTempFile(app.getCacheDir().toPath(), "installed", ".apk");
  app.getApplicationInfo().sourceDir = apk.toString();
  shadowOf(app.getPackageManager()).installPackage(variantPackage(app, LauncherApkVariant.LAUNCHER, BuildConfig.VERSION_CODE));
  LauncherUpdateCoordinator.configureOnBoot(app);
  var coordinator = LauncherUpdateCoordinator.get(app);
  var preparation = new LauncherUpdatePolicy.UpdateBarrier.Preparation<LauncherUpdateCoordinator.BridgeClient>(null, true, Set.of());
  LauncherUpdateCoordinator.UpdatePause.acquire(preparation.id, 41, BuildConfig.VERSION_CODE + 1L, "3".repeat(64), 1);
  assertThrows(IllegalStateException.class, RuntimeUpdatePause::beforeStart);

  Thread.currentThread().interrupt();
  ReflectionHelpers.callInstanceMethod(coordinator, "finishPreparation",
   ReflectionHelpers.ClassParameter.from(LauncherUpdatePolicy.UpdateBarrier.Preparation.class, preparation),
   ReflectionHelpers.ClassParameter.from(boolean.class, true));

  assertTrue(Thread.interrupted());
  RuntimeUpdatePause.beforeStart();
 }

 private static LauncherUpdateCoordinator.ParsedOffer offer(JSONObject manifest, LauncherApkVariant variant, String signer) throws Exception {
  return LauncherUpdateCoordinator.parseOfferForPhone(manifest.toString().getBytes(StandardCharsets.UTF_8), variant, signer);
 }

 @Test public void fieldInstallerRequiresTheQualifiedSourceAndMatchingNewSystemUpdaterArchive() throws Exception {
  Application app = RuntimeEnvironment.getApplication();
  var installed = variantPackage(app, LauncherApkVariant.LAUNCHER, 37);
  installed.packageName = FieldSystemUpdate.PACKAGE;
  installed.applicationInfo.flags |= ApplicationInfo.FLAG_SYSTEM;
  var source = Files.createTempFile(app.getCacheDir().toPath(), "disabled-updater-", ".apk");
  Files.write(source, new byte[]{1, 2, 3});
  installed.applicationInfo.sourceDir = source.toString();
  byte[] successor = {4, 5, 6};
  String digest = AlphaUtil.sha256Hex(successor);
  String certificate = AlphaUtil.sha256Hex(new byte[]{0x12, 0x34});
  String fingerprint = "Alpha/alpha_stallion_phone/stallion:17/test/old:user/release-keys";
  JSONObject offer = new JSONObject().put("schema", 1).put("packageName", FieldSystemUpdate.PACKAGE)
    .put("versionCode", 38).put("sha256", digest).put("bytes", successor.length).put("certificateSha256", certificate)
    .put("sources", new JSONArray().put(new JSONObject().put("fingerprint", fingerprint).put("versionCode", 37)
      .put("sha256", AlphaUtil.sha256Hex(Files.readAllBytes(source)))));
  var staged = source.resolveSibling(digest + ".apk");
  FieldSystemUpdate.stageVerifiedArchive(new ByteArrayInputStream(successor), staged, successor.length, digest);
  var candidate = variantPackage(app, LauncherApkVariant.LAUNCHER, 38);
  candidate.packageName = FieldSystemUpdate.PACKAGE;
  var packages = shadowOf(app.getPackageManager());
  packages.setPackageArchiveInfo(staged.toString(), candidate);
  assertTrue(FieldSystemUpdate.qualifiedSource(offer, installed, fingerprint));
  assertTrue(FieldSystemUpdate.qualifiedCandidate(offer, app.getPackageManager().getPackageArchiveInfo(staged.toString(),
    android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)));
  assertFalse(FieldSystemUpdate.qualifiedSource(offer, installed, fingerprint + "-other"));
  assertThrows(IOException.class, () -> FieldSystemUpdate.stageVerifiedArchive(new ByteArrayInputStream(new byte[]{7,8,9}), staged, successor.length, digest));
  assertThrows(IOException.class, () -> FieldSystemUpdate.stageVerifiedArchive(new ByteArrayInputStream(successor), staged, successor.length + 1L, digest));
  assertEquals(digest, AlphaUtil.sha256Hex(Files.readAllBytes(staged)));
  Files.write(source, new byte[]{3, 2, 1});
  assertFalse(FieldSystemUpdate.qualifiedSource(offer, installed, fingerprint));
  installed.setLongVersionCode(38);
  assertFalse(FieldSystemUpdate.qualifiedSource(offer, installed, fingerprint));
  candidate.packageName = app.getPackageName();
  assertFalse(FieldSystemUpdate.qualifiedCandidate(offer, candidate));
  candidate.packageName = FieldSystemUpdate.PACKAGE;
  offer.put("certificateSha256", "0".repeat(64));
  assertFalse(FieldSystemUpdate.qualifiedCandidate(offer, candidate));
  assertNull(FieldSystemUpdate.verifiedIntent(app));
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
