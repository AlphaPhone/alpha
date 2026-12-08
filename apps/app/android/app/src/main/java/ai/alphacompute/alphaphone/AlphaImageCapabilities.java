package ai.alphacompute.alphaphone;

import ai.eliza.plugins.messages.ImageCapability;
import android.content.Context;
import android.content.pm.PackageManager;

/** Reads the image owner's provisioning and the SDK's release, install and image-feature gates. */
final class AlphaImageCapabilities {
 static final AlphaImageCapabilities IMAGE = new AlphaImageCapabilities(BuildConfig.DEBUG);
 private final ImageCapability host;

 AlphaImageCapabilities(boolean debug) {
  host = new ImageCapability(true, debug, false, 0);
 }

 boolean canHost(Context context) { return host.admitted(context); }

 boolean admitted(Context context) {
  return canHost(context) && provisionedByImage(context);
 }

 static boolean aospImage(Context context) {
  return IMAGE.host.provisioned(context) && provisionedByImage(context);
 }

 static boolean roleEnabled(String role){return "home".equals(role)||"assistant".equals(role);}
 static boolean defaultAppEnabled(Context context,String role){return "dial".equals(role)&&aospImage(context);}

 /** New images declare provisioning at boot. Older images apply the same decision to the installed APK. */
 private static boolean provisionedByImage(Context context) {
  try {
   PackageManager packages = context.getPackageManager();
   String target = context.getPackageName();
   return (!BuildConfig.ALPHA_CORE_HEADLESS && packages.hasSystemFeature(target + ".image_provisioning", 1))
    || packages.getResourcesForApplication(target).getBoolean(R.bool.alpha_aosp_image_capability);
  } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
   return false;
  }
 }
}
