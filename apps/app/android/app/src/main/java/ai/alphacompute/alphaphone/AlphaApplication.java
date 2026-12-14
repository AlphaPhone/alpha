// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone"; spec/app/platform/adoption.md, "Background work the earlier Alpha queued under a worker this Alpha does not ship never runs: at every start the phone cancels that work, and only that"; spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.linux.AlphaLinuxLoopbackBridge;
import ai.alphacompute.alphaphone.overlay.AlphaBootReceiver;
import ai.alphacompute.alphaphone.overlay.AlphaControlRuntimeBridge;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService;
import ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayController;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.eliza.os.agent.AgentCredentials;
import ai.eliza.os.agent.AgentService;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.DeviceCustody;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.util.Log;
import androidx.core.content.ContextCompat;
import androidx.work.Configuration;
import androidx.work.WorkManager;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class AlphaApplication extends Application {
 private static final String TAG = "AlphaApplication";
 private final AtomicBoolean unlockedInitialized = new AtomicBoolean(false);
 private final AtomicBoolean unlockReceiverRegistered = new AtomicBoolean(false);
 private final Runnable unlockedInitOverride;
 private boolean updateGateDeferred;
 private volatile BroadcastReceiver unlockReceiver;
 private CredentialReader.Subscription listening;
 private volatile CredentialStartup credentialStartup;
 private BroadcastReceiver credentialWake;

 static boolean credentialsReady(Context context) {
  if (!(context.getApplicationContext() instanceof AlphaApplication app)) return true;
  var startup = app.credentialStartup;
  return startup != null && startup.ready;
 }

 public AlphaApplication() {
  this(null);
 }

 AlphaApplication(Runnable unlockedInitOverride) {
  this.unlockedInitOverride = unlockedInitOverride;
 }

 @Override protected void attachBaseContext(Context base) {
  super.attachBaseContext(base);
  AlphaResetPlugin.RESET.admitBeforeStartup(base, getProcessName());
  if (android.os.Process.isIsolated() || AlphaResetPlugin.RESET.isRecoveryProcess(base, getProcessName())) return;
  updateGateDeferred = !isUserUnlocked(base);
  if (updateGateDeferred) RuntimeUpdatePause.configureStartAdmission(() -> false);
  else LauncherUpdateCoordinator.configureOnBoot(base);
 }

 @Override public void onCreate() {
  super.onCreate();
  if (android.os.Process.isIsolated() || AlphaResetPlugin.RESET.isRecoveryProcess(this, getProcessName())) return;
  if (!isUserUnlocked(this)) {
   Log.i(TAG, "Deferring unlocked application startup during Direct Boot");
   registerUnlockReceiverOnce();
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
  if (updateGateDeferred) {
   LauncherUpdateCoordinator.configureOnBoot(this);
   updateGateDeferred = false;
  }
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

 public static boolean isUserUnlocked(Context context) {
  if (context == null) return false;
  try {
   UserManager users = context.getSystemService(UserManager.class);
   return users != null && users.isUserUnlocked();
  } catch (RuntimeException unavailable) {
   return false;
  }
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
  AlphaNotificationChannels.describe(this);
  // AgentCredentials.NONE means the upstream supervisor does not require sign-in.
  AgentService.useCredentials(new AgentCredentials() {
   @Override public Active current() { return null; }
   @Override public StorageKey storageKey(Account account, long epoch) { return null; }
  });
  var startup = new CredentialStartup(
   () -> DeviceCustody.reader(this, BuildConfig.CLOUD_API_ORIGIN),
   reader -> watchCredentials(main, reader),
   () -> {
    if (credentialWake != null) {
     unregisterReceiver(credentialWake);
     credentialWake = null;
    }
    resumeAfterCredentialRecovery(this, main);
   });
  credentialStartup = startup;
  startup.run();
  if (!startup.ready) {
   var actions = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
   credentialWake = new BroadcastReceiver() {
    @Override public void onReceive(Context context, Intent intent) { startup.run(); }
   };
   registerWithUserPresent(this, credentialWake, actions);
  }
 }

 // spec/agent/index.md, "An unreadable credential store pauses startup and preserves the current account"
 static void resumeAfterCredentialRecovery(Context context, boolean main) {
  if (!main || !AlphaAgentService.isUnlockedForegroundUser(context)) return;
  try {
   RuntimeUpdatePause.beforeStart();
   AlphaAgentService.ensureAgentStarted(context);
  } catch (IllegalStateException deferred) {
   Log.w(TAG, "Resident start deferred after credential recovery");
  }
 }

 // Main-thread only. Retry the read, never registration or any key deletion or reset.
 static final class CredentialStartup implements Runnable {
  private final Supplier<CredentialReader> open;
  private final Consumer<CredentialReader> install;
  private final Runnable recovered;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private long retryDelay;
  private volatile boolean ready;

  CredentialStartup(Supplier<CredentialReader> open, Consumer<CredentialReader> install, Runnable recovered) {
   this.open = open;
   this.install = install;
   this.recovered = recovered;
  }

  @Override public void run() {
   if (ready) return;
   handler.removeCallbacks(this);
   CredentialReader reader;
   try {
    reader = open.get();
    // A readable journal may point at an unreadable or missing key.
    var active = reader.current();
    if (active != null && active.value().isBlank()) throw new IllegalStateException("Empty credential");
   } catch (RuntimeException unavailable) {
    if (retryDelay == 0L) android.util.Log.w("AlphaApplication", "Credential storage unavailable, retrying");
    retryDelay = retryDelay == 0L ? 2_000L : Math.min(300_000L, retryDelay * 3);
    handler.postDelayed(this, retryDelay);
    return;
   }
   ready = true;
   install.accept(reader);
   if (retryDelay != 0L) recovered.run();
  }
 }

 private void watchCredentials(boolean main, CredentialReader reader) {
  AgentService.useCredentials(new AlphaAgentCredentials(this));
  if (main) {
   AgentService.useGoogleBroker(DeviceCustody.googleBroker(this, BuildConfig.CLOUD_API_ORIGIN));
   AgentService.observe(AlphaAgentService::retireStaleBridges);
  }
  HostedDigestDelivery digests = main ? HostedDigestDelivery.start(this, reader) : null;
  InboxNoticeDelivery inbox = main ? InboxNoticeDelivery.get(this) : null;
  if (inbox != null) inbox.resume();
  var widgets = main && BuildConfig.ALPHA_CORE_HEADLESS
   ? ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync.shared(this) : null;
  var overlay = widgets == null ? null : AlphaFloatingOverlayController.shared(this);
  var lastOwner = new AtomicReference<>(widgets == null ? null : AlphaAgentCredentials.owner(this));
  CredentialReader.Listener observed = notice -> {
   boolean retired = notice instanceof Notice.SignedOutNotice || notice instanceof Notice.ExpiredNotice;
   boolean changed = retired || notice instanceof Notice.Announce;
   if (main && changed) AlphaAgentService.retireStaleBridges();
   if (main && retired) {
    AlphaCoreSignInHost.credentialRetired();
    MainActivity.notifyCredentialRetired();
   }
   if (widgets != null && changed) {
    var current = AlphaAgentCredentials.owner(this);
    var previous = lastOwner.getAndSet(current);
    if (current == null || !current.equals(previous)) {
     AlphaLinuxLoopbackBridge.stopIfRunning();
     AlphaContextRegistryService.clearResident();
     AlphaControlRuntimeBridge.reconcile(this);
     overlay.onResidentChanged();
     widgets.custodyChanged();
    }
   }
   if (main) AlphaNotificationOwner.observe(this, reader, notice);
   if (main) AlphaAgentNoticesPlugin.observe(this, reader, notice);
   if (digests != null) digests.custodyChanged(notice);
   if (inbox != null && changed) inbox.resume();
   if (main && changed) AlphaAgentService.onCloudCredentialNotice(this, notice instanceof Notice.Announce);
  };
  // spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"
  var expiry = main && reader instanceof DeviceCredentialStore store
   ? new Expiry(store, () -> observed.notice(new Notice.ExpiredNotice())) : null;
  listening = reader.listen(notice -> {
   if (expiry != null) expiry.refresh();
   observed.notice(notice);
  });
  if (main) AlphaNotificationOwner.observe(this, reader, null);
  if (main) AlphaAgentNoticesPlugin.observe(this, reader, null);
  if (expiry != null) expiry.refresh();
  if (widgets != null) {
   widgets.start();
   AlphaAgentService.onReady(overlay::onResidentReady);
   AlphaAgentService.onReady(() -> AlphaLocalPiiChoice.ready(this));
   Runnable refresh = () -> { if (expiry != null) expiry.refresh(); };
   var actions = new IntentFilter(Intent.ACTION_USER_BACKGROUND);
   actions.addAction(Intent.ACTION_USER_FOREGROUND);
   actions.addAction(Intent.ACTION_TIME_CHANGED);
   actions.addAction(Intent.ACTION_TIMEZONE_CHANGED);
   actions.addAction(Intent.ACTION_DATE_CHANGED);
   registerWithUserPresent(this, userTransitions(() -> {
    AlphaContextRegistryService.clearResident();
    overlay.onResidentChanged();
    widgets.custodyChanged();
   }, refresh, widgets::localTimeChanged), actions);
  } else if (expiry != null) {
   var actions = new IntentFilter(Intent.ACTION_TIME_CHANGED);
   actions.addAction(Intent.ACTION_USER_FOREGROUND);
   registerWithUserPresent(this, expiry, actions);
  }
 }

 static final class Expiry extends BroadcastReceiver implements Runnable {
  private final DeviceCredentialStore store;
  private final Runnable expired;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private int expiredVersion;

  Expiry(DeviceCredentialStore store, Runnable expired) {
   this.store = store;
   this.expired = expired;
  }

  @Override public void onReceive(Context context, Intent intent) { refresh(); }

  void refresh() {
   handler.removeCallbacks(this);
   handler.post(this);
  }

  @Override public void run() {
   handler.removeCallbacks(this);
   CredentialPolicy.State state;
   try {
    state = store.state();
   } catch (DeviceCredentialStore.StorageFailure unavailable) {
    handler.postDelayed(this, 60_000L);
    return;
   }
   if (!(state.custody() instanceof CredentialPolicy.Custody.Active active)) return;
   long remaining = active.keyExpiresAt() - state.now();
   if (remaining > 0) handler.postDelayed(this, remaining);
   else if (active.version() != expiredVersion) {
    expiredVersion = active.version();
    expired.run();
   }
  }
 }

 // SystemUI can have its own UID. Only the protected USER_PRESENT action may cross that boundary.
 public static void registerWithUserPresent(Context context, BroadcastReceiver receiver, IntentFilter internal) {
  if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
   context.registerReceiver(receiver, internal, Context.RECEIVER_NOT_EXPORTED);
   context.registerReceiver(receiver, new IntentFilter(Intent.ACTION_USER_PRESENT), Context.RECEIVER_EXPORTED);
  } else {
   ContextCompat.registerReceiver(context, receiver, internal, ContextCompat.RECEIVER_NOT_EXPORTED);
   ContextCompat.registerReceiver(context, receiver, new IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED);
  }
 }

 static BroadcastReceiver userTransitions(Runnable retire, Runnable refresh, Runnable localTimeChanged) {
  return new BroadcastReceiver() {
   @Override public void onReceive(Context context, Intent intent) {
    if (Intent.ACTION_USER_BACKGROUND.equals(intent.getAction())) {
     AlphaAgentService.stopRuntime(context);
     retire.run();
     context.stopService(new Intent(context, AlphaFloatingOverlayService.class));
    } else if (Intent.ACTION_TIME_CHANGED.equals(intent.getAction())) {
     refresh.run();
     localTimeChanged.run();
    } else if (Intent.ACTION_TIMEZONE_CHANGED.equals(intent.getAction()) || Intent.ACTION_DATE_CHANGED.equals(intent.getAction())) {
     localTimeChanged.run();
    } else if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
     refresh.run();
    } else if (Intent.ACTION_USER_FOREGROUND.equals(intent.getAction())) {
     refresh.run();
     if (AlphaAgentService.isUnlockedForegroundUser(context))
      AlphaBootReceiver.bootstrapHeadlessCore(context, intent.getAction());
    }
   }
  };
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
