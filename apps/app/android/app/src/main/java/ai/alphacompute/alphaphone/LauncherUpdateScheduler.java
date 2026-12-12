package ai.alphacompute.alphaphone;

import android.content.Context;
import android.util.Log;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import java.util.concurrent.TimeUnit;

/** Schedules periodic and post-boot background launcher OTA checks through WorkManager. */
final class LauncherUpdateScheduler {
 private static final String TAG = "LauncherUpdateScheduler";
 static final String PERIODIC_WORK = "alpha-launcher-auto-update";
 static final String BOOT_WORK = "alpha-launcher-boot-update";
 private static final Constraints CONSTRAINTS = new Constraints.Builder()
  .setRequiredNetworkType(NetworkType.UNMETERED)
  .setRequiresBatteryNotLow(true)
  .build();

 private LauncherUpdateScheduler() {}

 static void ensureScheduled(Context context) {
  if (context == null) return;
  WorkManager work = workManagerOrNull(context);
  if (work == null) return;
  PeriodicWorkRequest periodic = new PeriodicWorkRequest.Builder(
   LauncherUpdateWorker.class, 6, TimeUnit.HOURS, 1, TimeUnit.HOURS)
   .setConstraints(CONSTRAINTS)
   .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
   .build();
  work.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, periodic);
 }

 static void scheduleBootCheck(Context context) {
  if (context == null) return;
  WorkManager work = workManagerOrNull(context);
  if (work == null) return;
  OneTimeWorkRequest bootCheck = new OneTimeWorkRequest.Builder(LauncherUpdateWorker.class)
   .setInitialDelay(45, TimeUnit.SECONDS)
   .setConstraints(CONSTRAINTS)
   .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
   .build();
  work.enqueueUniqueWork(BOOT_WORK, ExistingWorkPolicy.REPLACE, bootCheck);
 }

 private static WorkManager workManagerOrNull(Context context) {
  try {
   return WorkManager.getInstance(context.getApplicationContext());
  } catch (IllegalStateException unavailable) {
   Log.w(TAG, "Skipping launcher update scheduling while WorkManager is unavailable: " + unavailable.getMessage());
   return null;
  }
 }
}
