// spec/app/update/index.md, "A background update commits only on Android 12 or newer after startup, while the phone is unlocked, asleep, quiet and silently updatable"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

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
}
