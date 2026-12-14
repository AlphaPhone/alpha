// spec/app/startup/instance.md, "Story: Stay one Home"; spec/app/startup/instance.md, "A start reaches the page in its task, builds the first page, or hands itself to the owner"; spec/app/startup/instance.md, "When Android refuses to bring the owner forward, a page is built in the task of the start that asked, and the starts handed to the owner go with it"; spec/app/startup/instance.md, "Trust in handing off does not come back while Alpha runs"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Insets;
import android.net.Uri;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.WebView;
import android.widget.FrameLayout;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.annotation.Config;

/** Verifies MainActivity single-instance handoff, takeover retirement, Home intent classification, and WebView teardown. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class MainActivityInstanceTest {
 private static final class TestMainActivity extends MainActivity {
  final int taskId;
  boolean finishing;
  boolean destroyed;
  boolean bringToFrontResult = true;
  int bringToFrontCalls;
  int endedWebViewCalls;
  int finishedCount;
  int finishedAndRemovedCount;
  int webViewRecoveryRestartCalls;
  int webViewFailureScreens;
  WebView stubWebView;
  PackageInfo stubSelfPackage;
  PackageInfo stubWebViewPackage;
  final List<Intent> receivedIntents = new ArrayList<>();

  TestMainActivity(int taskId, boolean homeTask) {
   this.taskId = taskId;
   setField(this, "homeTask", homeTask);
  }

  @Override public int getTaskId() { return taskId; }
  @Override public boolean isFinishing() { return finishing; }
  @Override public boolean isDestroyed() { return destroyed; }

  @Override public void finish() {
   finishing = true;
   finishedCount++;
  }

  @Override public void finishAndRemoveTask() {
   finishing = true;
   finishedAndRemovedCount++;
  }

  @Override protected void onNewIntent(Intent intent) {
   receivedIntents.add(intent);
  }

  @Override boolean bringToFront(MainActivity live) {
   bringToFrontCalls++;
   return bringToFrontResult;
  }

  @Override void endWebView() {
   endedWebViewCalls++;
   if (stubWebView != null) super.endWebView();
  }

  @Override @SuppressWarnings("unchecked") public <T extends View> T findViewById(int id) {
   if (id == com.getcapacitor.android.R.id.webview && stubWebView != null) return (T) stubWebView;
   return null;
  }

  @Override PackageInfo currentWebViewPackage() {
   return stubWebViewPackage;
  }

  @Override PackageInfo selfPackageInfo() {
   return stubSelfPackage;
  }

  @Override SharedPreferences webViewRecoveryPrefs() {
   return RuntimeEnvironment.getApplication().getSharedPreferences("alpha_webview_recovery", Context.MODE_PRIVATE);
  }

  @Override void showWebViewFailure() {
   webViewFailureScreens++;
  }

  @Override void scheduleWebViewRecoveryRestart() {
   webViewRecoveryRestartCalls++;
  }
 }

 private static void setField(Object target, String name, Object value) {
  try {
   Field field = MainActivity.class.getDeclaredField(name);
   field.setAccessible(true);
   field.set(target, value);
  } catch (ReflectiveOperationException e) {
   throw new AssertionError(e);
  }
 }

 private static void setLivePage(MainActivity activity) {
  setField(null, "livePage", new WeakReference<>(activity));
 }

 private static Intent frontStart(Intent base) {
  try {
   Field name = MainActivity.class.getDeclaredField("FRONT_START");
   Field token = MainActivity.class.getDeclaredField("FRONT_TOKEN");
   name.setAccessible(true);
   token.setAccessible(true);
   return new Intent(base).putExtra((String) name.get(null), (String) token.get(null));
  } catch (ReflectiveOperationException e) {
   throw new AssertionError(e);
  }
 }

 private static void assertRetired(TestMainActivity page) {
  assertEquals(1, page.endedWebViewCalls);
  assertEquals(1, page.finishedCount + page.finishedAndRemovedCount);
  assertFalse(MainActivity.isLive());
 }

 private static void assertTakesOverWithoutAsking(TestMainActivity owner, int taskId) {
  setLivePage(owner);
  TestMainActivity next = new TestMainActivity(taskId, false);
  assertFalse(next.handoffOrRetireLive(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)));
  assertEquals(0, next.bringToFrontCalls);
  assertTrue(owner.receivedIntents.isEmpty());
  assertRetired(owner);
 }

 @Before @After public void resetInstanceState() {
  setLivePage(null);
  setField(null, "handoffUnavailable", false);
  setField(null, "unansweredFrontStarts", 0);
  RuntimeEnvironment.getApplication()
    .getSharedPreferences("alpha_webview_recovery", Context.MODE_PRIVATE)
    .edit().clear().commit();
 }

 private static PackageInfo pkg(String name, long versionCode, long lastUpdateTime) {
  PackageInfo info = new PackageInfo();
  info.packageName = name;
  info.setLongVersionCode(versionCode);
  info.lastUpdateTime = lastUpdateTime;
  return info;
 }

 @Test public void homeTaskStartMatchesHomeWithOptionalDefaultCategory() {
  Intent plainHome = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
  Intent defaultHome = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addCategory(Intent.CATEGORY_DEFAULT);
  Intent launcherHome = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addCategory(Intent.CATEGORY_LAUNCHER);
  Intent plainLauncher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
  Intent homeWithData = new Intent(Intent.ACTION_MAIN, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_HOME);
  Intent homeWithType = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setType("text/plain");

  assertTrue(MainActivity.isHomeTaskStart(plainHome));
  assertTrue(MainActivity.isHomeTaskStart(defaultHome));
  assertFalse(MainActivity.isHomeTaskStart(launcherHome));
  assertFalse(MainActivity.isHomeTaskStart(plainLauncher));
  assertFalse(MainActivity.isHomeTaskStart(homeWithData));
  assertFalse(MainActivity.isHomeTaskStart(homeWithType));
  assertFalse(MainActivity.isHomeTaskStart(null));
 }

 @Test public void refusedCrossTaskBringToFrontRetiresLiveAndTakesOver() {
  TestMainActivity live = new TestMainActivity(10, true);
  setLivePage(live);

  TestMainActivity incoming = new TestMainActivity(20, false);
  incoming.bringToFrontResult = false;
  Intent start = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);

  assertFalse(incoming.handoffOrRetireLive(start));
  assertEquals(1, incoming.bringToFrontCalls);
  assertEquals(1, live.finishedCount);
  assertTrue(live.receivedIntents.isEmpty());
  assertRetired(live);
  assertTakesOverWithoutAsking(incoming, 30);
 }

 @Test public void thirdUnansweredCrossTaskStartRetiresLiveAndTakesOver() {
  TestMainActivity live = new TestMainActivity(10, false);
  setField(live, "resumed", false);
  setLivePage(live);

  Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addCategory(Intent.CATEGORY_DEFAULT);
  TestMainActivity first = new TestMainActivity(20, true);
  assertTrue(first.handoffOrRetireLive(home));
  assertEquals(1, first.bringToFrontCalls);
  assertEquals(0, live.endedWebViewCalls);
  assertEquals(1, live.receivedIntents.size());

  TestMainActivity second = new TestMainActivity(21, true);
  assertTrue(second.handoffOrRetireLive(home));
  assertEquals(1, second.bringToFrontCalls);
  assertEquals(0, live.endedWebViewCalls);
  assertEquals(2, live.receivedIntents.size());

  TestMainActivity third = new TestMainActivity(22, true);
  assertFalse(third.handoffOrRetireLive(home));
  assertEquals(0, third.bringToFrontCalls);
  assertEquals(1, live.finishedAndRemovedCount);
  assertEquals(2, live.receivedIntents.size());
  assertRetired(live);
  assertTakesOverWithoutAsking(third, 30);
 }

 @Test public void frontStartAndSubsequentUntrustedTakeoversRetireLiveImmediately() {
  TestMainActivity first = new TestMainActivity(10, true);
  setLivePage(first);

  Intent frontIntent = frontStart(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
  TestMainActivity second = new TestMainActivity(20, true);
  assertFalse(second.handoffOrRetireLive(frontIntent));
  assertNull(frontIntent.getStringExtra("alpha.frontStart"));
  assertTrue(MainActivity.isHomeTaskStart(frontIntent));
  assertEquals(1, first.finishedCount);
  assertRetired(first);
  assertTakesOverWithoutAsking(second, 30);
 }

 @Test public void finishingLiveActivityStillHasItsWebViewEndedBeforeSuccessorBuilds() {
  TestMainActivity live = new TestMainActivity(10, true);
  live.finishing = true;
  setLivePage(live);

  TestMainActivity successor = new TestMainActivity(10, true);
  Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
  assertFalse(successor.handoffOrRetireLive(home));
  assertEquals(1, live.endedWebViewCalls);
  assertEquals(0, live.finishedCount);
  assertFalse(MainActivity.isLive());
 }

 @Test public void resumedLiveActivityDoesNotExhaustUnansweredFrontStarts() {
  TestMainActivity live = new TestMainActivity(10, false);
  setField(live, "resumed", true);
  setLivePage(live);

  Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
  for (int i = 0; i < 4; i++) {
   TestMainActivity incoming = new TestMainActivity(20 + i, true);
   assertTrue(incoming.handoffOrRetireLive(home));
  }
  assertEquals(0, live.endedWebViewCalls);
  assertEquals(0, live.finishedCount + live.finishedAndRemovedCount);
  assertEquals(4, live.receivedIntents.size());
  assertTrue(MainActivity.isLive());
 }

 // spec/app/assistant/dock.md, "Story: Type without losing the composer"
 @Test public void theLauncherPageEndsAboveEachKeyboardAndReturnsToFullHeight() {
  MainActivity activity = Robolectric.buildActivity(MainActivity.class).get();
  FrameLayout container = new FrameLayout(activity);
  WebView page = new WebView(activity);
  container.addView(page);
  setField(activity, "slot", container);
  ReflectionHelpers.callInstanceMethod(activity, "followWindowInsets");

  int[] childIme = {-1};
  page.setOnApplyWindowInsetsListener((view, insets) -> {
   childIme[0] = insets.getInsets(WindowInsets.Type.ime()).bottom;
   return insets;
  });
  int height = 915;
  for (int keyboard : new int[] {340, 210, 0}) {
   var insets = new WindowInsets.Builder()
     .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard))
     .setVisible(WindowInsets.Type.ime(), keyboard > 0).build();
   container.dispatchApplyWindowInsets(insets);
   container.measure(View.MeasureSpec.makeMeasureSpec(412, View.MeasureSpec.EXACTLY),
     View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
   assertEquals(height - keyboard, page.getMeasuredHeight());
   assertEquals(0, childIme[0]);
  }
  page.destroy();
 }

 @Test public void endWebViewDetachesAndDestroysWebViewIdempotently() {
  FrameLayout container = new FrameLayout(RuntimeEnvironment.getApplication());
  WebView page = new WebView(RuntimeEnvironment.getApplication());
  container.addView(page);
  assertEquals(1, container.getChildCount());

  TestMainActivity activity = new TestMainActivity(10, true);
  activity.stubWebView = page;

  activity.endWebView();
  assertEquals(0, container.getChildCount());

  activity.endWebView();
  assertEquals(0, container.getChildCount());
 }

 @Test public void missingBridgeWithInstalledWebViewRestartsOncePerUpdateTuple() {
  PackageInfo self = pkg("ai.alphacompute.alphaphone", 1383L, 1_000L);
  PackageInfo webView = pkg("com.android.webview", 763221801L, 2_000L);

  TestMainActivity first = new TestMainActivity(10, true);
  first.stubSelfPackage = self;
  first.stubWebViewPackage = webView;
  assertTrue(first.recoverStaleWebViewIfInstalled());
  assertEquals(1, first.webViewRecoveryRestartCalls);

  TestMainActivity second = new TestMainActivity(11, true);
  second.stubSelfPackage = self;
  second.stubWebViewPackage = webView;
  assertFalse(second.recoverStaleWebViewIfInstalled());
  assertEquals(0, second.webViewRecoveryRestartCalls);
 }

 @Test public void nextAppOrWebViewUpdateReArmsOneShotWebViewRecovery() {
  PackageInfo v1383 = pkg("ai.alphacompute.alphaphone", 1383L, 1_000L);
  PackageInfo v1387 = pkg("ai.alphacompute.alphaphone", 1387L, 3_000L);
  PackageInfo webViewOld = pkg("com.android.webview", 763221801L, 2_000L);
  PackageInfo webViewNew = pkg("com.android.webview", 763221900L, 4_000L);

  TestMainActivity first = new TestMainActivity(10, true);
  first.stubSelfPackage = v1383;
  first.stubWebViewPackage = webViewOld;
  assertTrue(first.recoverStaleWebViewIfInstalled());
  assertEquals(1, first.webViewRecoveryRestartCalls);

  TestMainActivity afterOta = new TestMainActivity(11, true);
  afterOta.stubSelfPackage = v1387;
  afterOta.stubWebViewPackage = webViewOld;
  assertTrue(afterOta.recoverStaleWebViewIfInstalled());
  assertEquals(1, afterOta.webViewRecoveryRestartCalls);
  assertFalse(afterOta.recoverStaleWebViewIfInstalled());
  assertEquals(1, afterOta.webViewRecoveryRestartCalls);

  TestMainActivity afterWebViewUpdate = new TestMainActivity(12, true);
  afterWebViewUpdate.stubSelfPackage = v1387;
  afterWebViewUpdate.stubWebViewPackage = webViewNew;
  assertTrue(afterWebViewUpdate.recoverStaleWebViewIfInstalled());
  assertEquals(1, afterWebViewUpdate.webViewRecoveryRestartCalls);
  assertFalse(afterWebViewUpdate.recoverStaleWebViewIfInstalled());
  assertEquals(1, afterWebViewUpdate.webViewRecoveryRestartCalls);
 }

 @Test public void unavailableWebViewExplainsOnlyWhenNoRestartIsScheduled() {
  TestMainActivity failed = new TestMainActivity(10, true);
  failed.stubSelfPackage = pkg("ai.alphacompute.alphaphone", 1383L, 1_000L);
  failed.missingWebView();
  assertEquals(0, failed.webViewRecoveryRestartCalls);
  assertEquals(1, failed.webViewFailureScreens);

  TestMainActivity installed = new TestMainActivity(11, true);
  installed.stubSelfPackage = failed.stubSelfPackage;
  installed.stubWebViewPackage = pkg("com.android.webview", 763221801L, 2_000L);
  installed.missingWebView();
  assertEquals(1, installed.webViewRecoveryRestartCalls);
  assertEquals(0, installed.webViewFailureScreens);

  TestMainActivity stillBroken = new TestMainActivity(12, true);
  stillBroken.stubSelfPackage = installed.stubSelfPackage;
  stillBroken.stubWebViewPackage = installed.stubWebViewPackage;
  stillBroken.missingWebView();
  assertEquals(0, stillBroken.webViewRecoveryRestartCalls);
  assertEquals(1, stillBroken.webViewFailureScreens);
 }

 @Test public void missingBridgeWithoutInstalledWebViewProviderNeverRestarts() {
  TestMainActivity missing = new TestMainActivity(10, true);
  missing.stubSelfPackage = pkg("ai.alphacompute.alphaphone", 1383L, 1_000L);
  missing.stubWebViewPackage = null;
  assertFalse(missing.recoverStaleWebViewIfInstalled());
  assertEquals(0, missing.webViewRecoveryRestartCalls);

  TestMainActivity blankName = new TestMainActivity(11, true);
  blankName.stubSelfPackage = pkg("ai.alphacompute.alphaphone", 1383L, 1_000L);
  blankName.stubWebViewPackage = pkg("", 1L, 1L);
  assertFalse(blankName.recoverStaleWebViewIfInstalled());
  assertEquals(0, blankName.webViewRecoveryRestartCalls);
 }

 @Test public void finishingOrDestroyedActivityNeverSchedulesWebViewRecoveryRestart() {
  PackageInfo self = pkg("ai.alphacompute.alphaphone", 1383L, 1_000L);
  PackageInfo webView = pkg("com.android.webview", 763221801L, 2_000L);

  TestMainActivity finishing = new TestMainActivity(10, true);
  finishing.stubSelfPackage = self;
  finishing.stubWebViewPackage = webView;
  finishing.finishing = true;
  assertFalse(finishing.recoverStaleWebViewIfInstalled());
  assertEquals(0, finishing.webViewRecoveryRestartCalls);

  TestMainActivity destroyed = new TestMainActivity(11, true);
  destroyed.stubSelfPackage = self;
  destroyed.stubWebViewPackage = webView;
  destroyed.destroyed = true;
  assertFalse(destroyed.recoverStaleWebViewIfInstalled());
  assertEquals(0, destroyed.webViewRecoveryRestartCalls);

  TestMainActivity healthy = new TestMainActivity(12, true);
  healthy.stubSelfPackage = self;
  healthy.stubWebViewPackage = webView;
  assertTrue(healthy.recoverStaleWebViewIfInstalled());
  assertEquals(1, healthy.webViewRecoveryRestartCalls);
 }
}
