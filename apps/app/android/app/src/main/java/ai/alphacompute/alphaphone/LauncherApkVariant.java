package ai.alphacompute.alphaphone;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;

enum LauncherApkVariant {
 LAUNCHER("launcher", "/intent"), CORE("core", "/intent/core");

 static final int PACKAGE_FLAGS = PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES
  | PackageManager.MATCH_DISABLED_COMPONENTS;
 final String wireName;

 final String sessionIntent;

 LauncherApkVariant(String wireName, String sessionIntent) {
  this.wireName = wireName;
  this.sessionIntent = sessionIntent;
 }

 boolean admitsSessionIntent(String intent) {
  return sessionIntent.equals(intent) || this == LAUNCHER && intent == null;
 }

 static LauncherApkVariant installed(Context context) throws PackageManager.NameNotFoundException {
  return fromPackage(context.getPackageManager().getPackageInfo(context.getPackageName(), PACKAGE_FLAGS));
 }


 static LauncherApkVariant fromPackage(PackageInfo info) {
  if (info == null || info.activities == null || info.services == null) return null;
  ActivityInfo main = null;
  for (ActivityInfo activity : info.activities) {
   if (MainActivity.class.getName().equals(activity.name)) {
    if (main != null || activity.targetActivity != null) return null;
    main = activity;
   }
  }
  if (main == null) return null;
  ServiceInfo overlay = null;
  boolean autofill = false;
  for (ServiceInfo service : info.services) {
   if ("ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService".equals(service.name)) {
    if (overlay != null) return null;
    overlay = service;
   }
   if ("android.permission.BIND_AUTOFILL_SERVICE".equals(service.permission) && service.exported) autofill = true;
  }
  if (main.exported && overlay == null) return LAUNCHER;
  if (!main.exported && overlay != null && overlay.exported && autofill
    && "ai.alphacompute.permission.AGENT_IPC".equals(overlay.permission)) return CORE;
  return null;
 }
}
