// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone"; spec/app/platform/adoption.md, "Background work the earlier Alpha queued under a worker this Alpha does not ship never runs: at every start the phone cancels that work, and only that"; spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
package ai.alphacompute.alphaphone;

import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.eliza.os.agent.AgentService;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.UserManager;
import android.util.Log;
import androidx.work.Configuration;
import androidx.work.WorkManager;
import java.util.concurrent.atomic.AtomicBoolean;

public final class AlphaApplication extends Application {
 private static final String TAG = "AlphaApplication";
 private final AtomicBoolean unlockedInitialized = new AtomicBoolean(false);
 private final AtomicBoolean unlockReceiverRegistered = new AtomicBoolean(false);
 private final Runnable unlockedInitOverride;
 private volatile BroadcastReceiver unlockReceiver;
 private CredentialReader.Subscription listening;

 public AlphaApplication() {
  this(null);
 }

 AlphaApplication(Runnable unlockedInitOverride) {
  this.unlockedInitOverride = unlockedInitOverride;
 }

 @Override protected void attachBaseContext(Context base) {
  super.attachBaseContext(base);
  AlphaResetPlugin.RESET.admitBeforeStartup(base, getProcessName());
  if (!android.os.Process.isIsolated() && !AlphaResetPlugin.RESET.isRecoveryProcess(base, getProcessName())) LauncherUpdateCoordinator.configureOnBoot(base);
 }

 @Override public void onCreate() {
  super.onCreate();
  if (android.os.Process.isIsolated() || AlphaResetPlugin.RESET.isRecoveryProcess(this, getProcessName())) return;
  if (!isUserUnlocked(this)) {
   Log.i(TAG, "Deferring unlocked application startup during Direct Boot");
   registerUnlockReceiverOnce();
   return;
  }
  ensureUnlockedInit();
 }

 public static boolean ensureUnlockedInit(Context context) {
  if (context == null) return false;
  if (context instanceof AlphaApplication) {
   return ((AlphaApplication) context).ensureUnlockedInit();
  }
  Context app = context.getApplicationContext();
  if (app instanceof AlphaApplication) {
   return ((AlphaApplication) app).ensureUnlockedInit();
  }
  return false;
 }

 boolean ensureUnlockedInit() {
  if (android.os.Process.isIsolated() || AlphaResetPlugin.RESET.isRecoveryProcess(this, getProcessName())) return false;
  if (!isUserUnlocked(this)) return false;
  if (!unlockedInitialized.compareAndSet(false, true)) return false;
  unregisterUnlockReceiverQuietly();
  if (unlockedInitOverride != null) {
   unlockedInitOverride.run();
  } else {
   runUnlockedInit();
  }
  return true;
 }

 boolean isUnlockedInitCompleted() {
  return unlockedInitialized.get();
 }

 static boolean isUserUnlocked(Context context) {
  if (context == null) return false;
  UserManager users = context.getSystemService(UserManager.class);
  return users == null || users.isUserUnlocked();
 }

 private void registerUnlockReceiverOnce() {
  if (!unlockReceiverRegistered.compareAndSet(false, true)) return;
  BroadcastReceiver receiver = new BroadcastReceiver() {
   @Override public void onReceive(Context context, Intent intent) {
    if (intent != null && Intent.ACTION_USER_UNLOCKED.equals(intent.getAction())) {
     ensureUnlockedInit();
    }
   }
  };
  unlockReceiver = receiver;
  IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
  try {
   if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
   } else {
    registerReceiver(receiver, filter);
   }
  } catch (RuntimeException unavailable) {
   unlockReceiver = null;
   unlockReceiverRegistered.set(false);
   Log.w(TAG, "Unable to register user-unlock listener: " + unavailable.getMessage());
  }
 }

 private void unregisterUnlockReceiverQuietly() {
  BroadcastReceiver receiver = unlockReceiver;
  if (receiver == null) return;
  unlockReceiver = null;
  try {
   unregisterReceiver(receiver);
  } catch (IllegalArgumentException ignored) {
  }
 }

 private static void ensureWorkManagerInitialized(Context context) {
  if (WorkManager.isInitialized()) return;
  try {
   WorkManager.initialize(context.getApplicationContext(), new Configuration.Builder().build());
  } catch (IllegalStateException ignored) {
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "WorkManager initialization deferred: " + unavailable.getMessage());
  }
 }

 private void runUnlockedInit() {
  boolean main = getPackageName().equals(getProcessName());
  if (main) ensureWorkManagerInitialized(this);
  if (main) AlphaTelephonyRoles.follow(this, AlphaImageCapabilities.IMAGE);
  if (main) AlphaEarlier.retireWork(this);
  if (main) LauncherUpdateScheduler.ensureScheduled(this);
  if (main) AlphaLegacyAgentArchive.putBack(this);
  if (main) LegacyMessagingGrants.erase(this);
  AlphaAgentCredentials credentials = new AlphaAgentCredentials(this);
  AgentService.useCredentials(DeviceCustody.agentCredentials(this, BuildConfig.CLOUD_API_ORIGIN));
  if (main) AgentService.useGoogleBroker(DeviceCustody.googleBroker(this, BuildConfig.CLOUD_API_ORIGIN));
  CredentialReader reader = credentials.reader();
  HostedDigestDelivery digests = main ? HostedDigestDelivery.start(this, reader) : null;
  InboxNoticeDelivery inbox = main ? InboxNoticeDelivery.get(this) : null;
  if (inbox != null) inbox.resume();
  listening = reader.listen(notice -> {
   if (main) AlphaNotificationOwner.observe(this, reader, notice);
   if (main) AlphaAgentNoticesPlugin.observe(this, reader, notice);
   if (digests != null) digests.custodyChanged(notice);
   if (inbox != null && (notice instanceof Notice.Announce || notice instanceof Notice.SignedOutNotice || notice instanceof Notice.ExpiredNotice)) inbox.resume();
   AlphaAgentService.onCloudCredentialNotice(this, notice instanceof Notice.Announce);
  });
  if (main) AlphaNotificationOwner.observe(this, reader, null);
  if (main) AlphaAgentNoticesPlugin.observe(this, reader, null);
  if (main && BuildConfig.ALPHA_CORE_HEADLESS) {
   ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController.shared(this);
   ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.shared(this).start();
  }
  AlphaNotificationChannels.describe(this);
 }

 @Override public void onTrimMemory(int level) {
  super.onTrimMemory(level);
  String processName = getProcessName();
  if (!android.os.Process.isIsolated()
   && !AlphaResetPlugin.RESET.isRecoveryProcess(this, processName)
   && (processName == null || processName.isEmpty() || getPackageName().equals(processName))) {
   if (AlphaLocalInferenceHost.shared(this).onTrimMemory(level)) {
    AlphaAgentService.releaseSpeechForMemoryPressure("trim_memory_" + level);
   }
  }
 }
}
