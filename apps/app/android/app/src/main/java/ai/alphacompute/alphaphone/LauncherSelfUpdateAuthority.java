// spec/app/update/index.md, "A background update commits only on Android 12 or newer after startup, while the phone is unlocked, asleep, quiet and silently updatable"
package ai.alphacompute.alphaphone;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/** Android's eligibility to request an unattended session for Alpha's verified own-package archive. */
final class LauncherSelfUpdateAuthority {
 private LauncherSelfUpdateAuthority() {}

 static boolean mayRequest(Context context, int archiveTargetSdk) {
  int api = Build.VERSION.SDK_INT;
  if (api < 31) return false;
  if (context.checkSelfPermission("android.permission.INSTALL_SELF_UPDATES") == PackageManager.PERMISSION_GRANTED) return true;
  return context.getPackageManager().canRequestPackageInstalls()
   && context.checkSelfPermission(Manifest.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION) == PackageManager.PERMISSION_GRANTED
   && archiveTargetSdk >= minimumTargetSdk(api);
 }

 private static int minimumTargetSdk(int api) {
  return switch (api) {
   case 31, 32 -> 29;
   case 33 -> 30;
   case 34 -> 31;
   case 35 -> 33;
   case 36 -> 34;
   default -> 35;
  };
 }
}
