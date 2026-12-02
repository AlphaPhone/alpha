// spec/app/startup/instance.md, "Story: Stay one Home"; spec/app/startup/instance.md, "A start reaches the page in its task, builds the first page, or hands itself to the owner"; spec/app/startup/instance.md, "When Android refuses to bring the owner forward, the start that asked builds its own page, and every start waiting on the owner is delivered to it"; spec/app/startup/instance.md, "Trust in handing off does not come back while Alpha runs"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.webkit.WebView;
import android.widget.FrameLayout;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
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
  WebView stubWebView;
  final List<Intent> receivedIntents = new ArrayList<>();

  TestMainActivity(int taskId, boolean homeTask) {
   this.taskId = taskId;
   setHomeTaskForTest(homeTask);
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
 }

 @Before @After public void resetInstanceState() {
  MainActivity.resetInstanceStateForTest();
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
  MainActivity.setLivePageForTest(live);

  TestMainActivity incoming = new TestMainActivity(20, false);
  incoming.bringToFrontResult = false;
  Intent start = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);

  assertFalse(incoming.handoffOrRetireLive(start));
  assertEquals(1, incoming.bringToFrontCalls);
  assertTrue(MainActivity.isHandoffUnavailableForTest());
  assertEquals(0, MainActivity.unansweredFrontStartsForTest());
  assertEquals(1, live.endedWebViewCalls);
  assertEquals(1, live.finishedCount);
  assertEquals(0, live.finishedAndRemovedCount);
  assertTrue(live.receivedIntents.isEmpty());
  assertFalse(MainActivity.isLive());
 }

 @Test public void thirdUnansweredCrossTaskStartRetiresLiveAndTakesOver() {
  TestMainActivity live = new TestMainActivity(10, false);
  live.setResumedForTest(false);
  MainActivity.setLivePageForTest(live);

  Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addCategory(Intent.CATEGORY_DEFAULT);
  TestMainActivity first = new TestMainActivity(20, true);
  assertTrue(first.handoffOrRetireLive(home));
  assertEquals(1, first.bringToFrontCalls);
  assertEquals(1, MainActivity.unansweredFrontStartsForTest());
  assertFalse(MainActivity.isHandoffUnavailableForTest());
  assertEquals(0, live.endedWebViewCalls);
  assertEquals(1, live.receivedIntents.size());

  TestMainActivity second = new TestMainActivity(21, true);
  assertTrue(second.handoffOrRetireLive(home));
  assertEquals(1, second.bringToFrontCalls);
  assertEquals(2, MainActivity.unansweredFrontStartsForTest());
  assertFalse(MainActivity.isHandoffUnavailableForTest());
  assertEquals(0, live.endedWebViewCalls);
  assertEquals(2, live.receivedIntents.size());

  TestMainActivity third = new TestMainActivity(22, true);
  assertFalse(third.handoffOrRetireLive(home));
  assertEquals(0, third.bringToFrontCalls);
  assertTrue(MainActivity.isHandoffUnavailableForTest());
  assertEquals(0, MainActivity.unansweredFrontStartsForTest());
  assertEquals(1, live.endedWebViewCalls);
  assertEquals(0, live.finishedCount);
  assertEquals(1, live.finishedAndRemovedCount);
  assertEquals(2, live.receivedIntents.size());
  assertFalse(MainActivity.isLive());
 }

 @Test public void frontStartAndSubsequentUntrustedTakeoversRetireLiveImmediately() {
  TestMainActivity first = new TestMainActivity(10, true);
  MainActivity.setLivePageForTest(first);

  Intent frontIntent = MainActivity.createFrontStartIntentForTest(
    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME));
  TestMainActivity second = new TestMainActivity(20, true);
  assertFalse(second.handoffOrRetireLive(frontIntent));
  assertTrue(MainActivity.isHandoffUnavailableForTest());
  assertNull(frontIntent.getStringExtra("alpha.frontStart"));
  assertTrue(MainActivity.isHomeTaskStart(frontIntent));
  assertEquals(1, first.endedWebViewCalls);
  assertEquals(1, first.finishedCount);

  MainActivity.setLivePageForTest(second);
  TestMainActivity third = new TestMainActivity(30, false);
  Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
  assertFalse(third.handoffOrRetireLive(launcher));
  assertTrue(MainActivity.isHandoffUnavailableForTest());
  assertEquals(1, second.endedWebViewCalls);
  assertEquals(1, second.finishedCount);
  assertFalse(MainActivity.isLive());
 }

 @Test public void finishingLiveActivityStillHasItsWebViewEndedBeforeSuccessorBuilds() {
  TestMainActivity live = new TestMainActivity(10, true);
  live.finishing = true;
  MainActivity.setLivePageForTest(live);

  TestMainActivity successor = new TestMainActivity(10, true);
  Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
  assertFalse(successor.handoffOrRetireLive(home));
  assertFalse(MainActivity.isHandoffUnavailableForTest());
  assertEquals(1, live.endedWebViewCalls);
  assertEquals(0, live.finishedCount);
  assertFalse(MainActivity.isLive());
 }

 @Test public void resumedLiveActivityDoesNotExhaustUnansweredFrontStarts() {
  TestMainActivity live = new TestMainActivity(10, false);
  live.setResumedForTest(true);
  MainActivity.setLivePageForTest(live);

  Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
  for (int i = 0; i < 4; i++) {
   TestMainActivity incoming = new TestMainActivity(20 + i, true);
   assertTrue(incoming.handoffOrRetireLive(home));
  }
  assertFalse(MainActivity.isHandoffUnavailableForTest());
  assertEquals(0, MainActivity.unansweredFrontStartsForTest());
  assertEquals(0, live.endedWebViewCalls);
  assertEquals(4, live.receivedIntents.size());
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

  // Second call (e.g. delayed onDestroy after retireForTakeover) is a clean no-op.
  activity.endWebView();
  assertEquals(0, container.getChildCount());
 }
}
