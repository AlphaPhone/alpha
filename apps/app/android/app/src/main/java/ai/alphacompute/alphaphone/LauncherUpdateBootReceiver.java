package ai.alphacompute.alphaphone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-arms periodic and post-boot launcher update checks after reboot or self-update replacement. */
public final class LauncherUpdateBootReceiver extends BroadcastReceiver {
 @Override public void onReceive(Context context, Intent intent) {
  if (context == null || intent == null) return;
  String action = intent.getAction();
  if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
  LauncherUpdateScheduler.ensureScheduled(context);
  LauncherUpdateScheduler.scheduleBootCheck(context);
 }
}
