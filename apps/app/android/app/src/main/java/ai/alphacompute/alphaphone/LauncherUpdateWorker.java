package ai.alphacompute.alphaphone;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** Periodic and post-boot background launcher update worker backed by LauncherUpdateCoordinator. */
public final class LauncherUpdateWorker extends Worker {
 public LauncherUpdateWorker(@NonNull Context context, @NonNull WorkerParameters params) {
  super(context, params);
 }

 @NonNull @Override public Result doWork() {
  LauncherUpdateCoordinator.BackgroundOutcome outcome =
   LauncherUpdateCoordinator.get(getApplicationContext()).runBackgroundCycle();
  return outcome == LauncherUpdateCoordinator.BackgroundOutcome.DEFERRED_RETRYABLE
   ? Result.retry()
   : Result.success();
 }

 @Override public void onStopped() {
  LauncherUpdateCoordinator.get(getApplicationContext()).stopBackgroundCycle();
 }
}
