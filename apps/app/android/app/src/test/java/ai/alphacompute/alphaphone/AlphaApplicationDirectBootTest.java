package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.overlay.AlphaBootReceiver;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.UserManager;
import androidx.work.Configuration;
import androidx.work.WorkManager;
import androidx.work.impl.WorkManagerImpl;
import androidx.work.testing.SynchronousExecutor;
import androidx.work.testing.WorkManagerTestInitHelper;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaApplicationDirectBootTest {

 @Before
 public void resetWorkManagerBefore() {
  WorkManagerImpl.setDelegate(null);
 }

 @After
 public void resetWorkManagerAfter() {
  WorkManagerImpl.setDelegate(null);
 }

 @Test
 public void directBootDefersUnlockedStartupUntilUnlockAndRunsExactlyOnce() {
  Application baseApp = RuntimeEnvironment.getApplication();
  UserManager users = baseApp.getSystemService(UserManager.class);
  Shadows.shadowOf(users).setUserUnlocked(false);

  assertFalse(WorkManager.isInitialized());
  assertFalse(AlphaApplication.isUserUnlocked(baseApp));

  AtomicInteger initRuns = new AtomicInteger();
  AlphaApplication alphaApp = new AlphaApplication(() -> {
   AlphaStoredState.retireWork(baseApp);
   LauncherUpdateScheduler.ensureScheduled(baseApp);
   initRuns.incrementAndGet();
  });
  alphaApp.attachBaseContext(baseApp);
  alphaApp.onCreate();

  assertEquals(0, initRuns.get());
  assertFalse(alphaApp.isUnlockedInitCompleted());
  assertFalse(WorkManager.isInitialized());
  assertThrows(IllegalStateException.class, RuntimeUpdatePause::beforeStart);
  assertFalse(AlphaApplication.ensureUnlockedInit(alphaApp));

  AlphaBootReceiver receiver = new AlphaBootReceiver();
  receiver.onReceive(alphaApp, new Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED));
  assertEquals(0, initRuns.get());
  assertFalse(alphaApp.isUnlockedInitCompleted());

  WorkManagerTestInitHelper.initializeTestWorkManager(
   baseApp,
   new Configuration.Builder().setExecutor(new SynchronousExecutor()).build()
  );
  Shadows.shadowOf(users).setUserUnlocked(true);
  assertTrue(AlphaApplication.isUserUnlocked(baseApp));

  assertTrue(AlphaApplication.ensureUnlockedInit(alphaApp));
  assertEquals(1, initRuns.get());
  assertTrue(alphaApp.isUnlockedInitCompleted());
  assertFalse(AlphaApplication.ensureUnlockedInit(alphaApp));
  assertEquals(1, initRuns.get());
 }

 @Test
 public void workManagerHelpersDoNotThrowWhenWorkManagerIsUninitialized() {
  Application baseApp = RuntimeEnvironment.getApplication();
  assertFalse(WorkManager.isInitialized());

  AlphaStoredState.retireWork(baseApp);
  LauncherUpdateScheduler.ensureScheduled(baseApp);
  LauncherUpdateScheduler.scheduleBootCheck(baseApp);

  assertFalse(WorkManager.isInitialized());
 }

 @Test
 public void bootReceiverTriggersDeferredUnlockedInitOnceAcrossUnlockAndBootCompleted() {
  Application baseApp = RuntimeEnvironment.getApplication();
  UserManager users = baseApp.getSystemService(UserManager.class);
  Shadows.shadowOf(users).setUserUnlocked(false);

  AtomicInteger initRuns = new AtomicInteger();
  AlphaApplication alphaApp = new AlphaApplication(initRuns::incrementAndGet);
  alphaApp.attachBaseContext(baseApp);
  alphaApp.onCreate();
  assertEquals(0, initRuns.get());
  assertFalse(alphaApp.isUnlockedInitCompleted());

  Shadows.shadowOf(users).setUserUnlocked(true);
  AlphaBootReceiver receiver = new AlphaBootReceiver();
  receiver.onReceive(alphaApp, new Intent(Intent.ACTION_USER_UNLOCKED));

  assertEquals(1, initRuns.get());
  assertTrue(alphaApp.isUnlockedInitCompleted());

  receiver.onReceive(alphaApp, new Intent(Intent.ACTION_BOOT_COMPLETED));
  assertEquals(1, initRuns.get());
  assertFalse(AlphaApplication.ensureUnlockedInit(alphaApp));
 }

 @Test
 public void unlockBetweenInitialCheckAndListenerRegistrationCannotStrandStartup() {
  Application baseApp = RuntimeEnvironment.getApplication();
  UserManager users = baseApp.getSystemService(UserManager.class);
  Shadows.shadowOf(users).setUserUnlocked(false);
  AtomicInteger runs = new AtomicInteger();
  AlphaApplication app = new AlphaApplication(runs::incrementAndGet);
  app.attachBaseContext(new ContextWrapper(baseApp) {
   @Override public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags) {
    if (filter.hasAction(Intent.ACTION_USER_UNLOCKED)) Shadows.shadowOf(users).setUserUnlocked(true);
    return super.registerReceiver(receiver, filter, flags);
   }
  });
  assertThrows(IllegalStateException.class, RuntimeUpdatePause::beforeStart);
  app.onCreate();
  assertTrue(app.isUnlockedInitCompleted());
  assertEquals(1, runs.get());
  RuntimeUpdatePause.beforeStart();
  assertFalse(app.ensureUnlockedInit());
 }

 @Test
 public void missingOrUnavailableUserServiceIsNeverProofOfUnlock() {
  Application baseApp = RuntimeEnvironment.getApplication();
  for (boolean unavailable : new boolean[]{false, true}) {
   Context context = new ContextWrapper(baseApp) {
    @Override public Object getSystemService(String name) {
     if (!Context.USER_SERVICE.equals(name)) return super.getSystemService(name);
     if (unavailable) throw new IllegalStateException("User service not ready");
     return null;
    }
   };
   assertFalse(AlphaApplication.isUserUnlocked(context));
  }
 }

 @Test
 public void unlockedStartRunsInitializationImmediatelyOnCreate() {
  Application baseApp = RuntimeEnvironment.getApplication();
  UserManager users = baseApp.getSystemService(UserManager.class);
  Shadows.shadowOf(users).setUserUnlocked(true);

  AtomicInteger initRuns = new AtomicInteger();
  AlphaApplication alphaApp = new AlphaApplication(initRuns::incrementAndGet);
  alphaApp.attachBaseContext(baseApp);
  alphaApp.onCreate();

  assertEquals(1, initRuns.get());
  assertTrue(alphaApp.isUnlockedInitCompleted());
  assertFalse(AlphaApplication.ensureUnlockedInit(alphaApp));
 }
}
