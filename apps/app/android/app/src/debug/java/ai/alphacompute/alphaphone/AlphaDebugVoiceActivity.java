package ai.alphacompute.alphaphone;

import android.app.Activity;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Keep a foreground window for voice instrumentation, independent of HOME handoffs. */
public final class AlphaDebugVoiceActivity extends Activity {
 private final CountDownLatch ready = new CountDownLatch(1);
 private boolean resumed;
 private volatile boolean foreground;

 @Override protected void onResume() {
  super.onResume();
  resumed = true;
  updateFocus(hasWindowFocus());
 }

 @Override protected void onPause() {
  resumed = false;
  foreground = false;
  super.onPause();
 }

 @Override public void onWindowFocusChanged(boolean focused) {
  super.onWindowFocusChanged(focused);
  updateFocus(focused);
 }

 private void updateFocus(boolean focused) {
  foreground = resumed && focused;
  if (foreground) ready.countDown();
 }

 boolean awaitForeground() throws InterruptedException {
  return ready.await(5, TimeUnit.SECONDS) && foreground;
 }

 boolean foreground() {
  return foreground;
 }
}
