// spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
package ai.alphacompute.alphaphone;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.os.PatternMatcher;
import android.util.Log;

final class AlphaTelephonyRoles {
 private AlphaTelephonyRoles() {}
 private static final String OVERLAY_CHANGED = "android.intent.action.OVERLAY_CHANGED";
 private static final Class<?>[] COMPONENTS = { AlphaInCallService.class, com.android.incallui.InCallServiceImpl.class, AlphaCallActivity.class, AlphaDialPadActivity.class,
  AlphaSmsDeliverReceiver.class, AlphaMmsWapPushReceiver.class, AlphaMmsResultReceiver.class, AlphaRespondViaMessageService.class,
  AlphaSmsComposeActivity.class, ai.eliza.plugins.messages.MmsFileProvider.class };

 /** Follows changes to the image's package overlays for the lifetime of the launcher process. */
 static void follow(Context context, AlphaImageCapabilities image) {
  follow(context, image, handedToNativeApps(context));
 }

 static void follow(Context context, AlphaImageCapabilities image, boolean handedToNativeApps) {
  Context app = context.getApplicationContext();
  if (handedToNativeApps) {
   syncComponents(app, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
   return;
  }
  IntentFilter overlays = new IntentFilter(OVERLAY_CHANGED);
  overlays.addDataScheme("package");
  overlays.addDataSchemeSpecificPart(app.getPackageName(), PatternMatcher.PATTERN_LITERAL);
  app.registerReceiver(new BroadcastReceiver() {
   @Override public void onReceive(Context changed, Intent intent) { sync(app, image); }
  }, overlays, Context.RECEIVER_NOT_EXPORTED);
  sync(app, image);
 }

 private static void sync(Context context, AlphaImageCapabilities image) {
  boolean admitted = image.admitted(context);
  syncComponents(context, admitted ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
  MainActivity home = MainActivity.live();
  if (home != null) home.refreshImageAdmission(admitted);
 }

 static boolean prepare(Context context) {
  return prepare(context, handedToNativeApps(context));
 }

 static boolean prepare(Context context, boolean handedToNativeApps) {
  if (handedToNativeApps) {
   syncComponents(context, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
   return false;
  }
  return AlphaImageCapability.verified(context) && syncComponents(context, PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
 }

 /** Whether the image names another app, Alpha's native Phone beside a headless core, as Android's default dialer (spec/app/image/index.md). */
 static boolean handedToNativeApps(Context context) {
  return handedToNativeApps(BuildConfig.ALPHA_CORE_HEADLESS, context.getPackageName(), imageDefaultDialer(context));
 }

 static boolean handedToNativeApps(boolean headless, String packageName, String imageDefaultDialer) {
  return headless && !imageDefaultDialer.isEmpty() && !imageDefaultDialer.equals(packageName);
 }

 private static String imageDefaultDialer(Context context) {
  Resources resources = context.getResources();
  int id = resources.getIdentifier("config_defaultDialer", "string", "android");
  return id == 0 ? "" : resources.getString(id);
 }

 private static boolean syncComponents(Context context, int wanted) {
  PackageManager packages = context.getPackageManager();
  boolean ready = true;
  for (Class<?> component : COMPONENTS) {
   ComponentName name = new ComponentName(context, component);
   try {
    if (packages.getComponentEnabledSetting(name) != wanted) {
     packages.setComponentEnabledSetting(name, wanted, PackageManager.DONT_KILL_APP);
     ready &= packages.getComponentEnabledSetting(name) == wanted;
    }
   } catch (RuntimeException refused) {
    ready = false;
    Log.w("AlphaTelephonyRoles", "Role component state unchanged for " + component.getSimpleName());
   }
  }
  return ready;
 }
}
