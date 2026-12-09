// spec/app/update/page.md, "Continue update is sent once per tap, never while the last one is still going"
package ai.alphacompute.alphaphone;

import android.app.Activity;
import android.os.Bundle;
import ai.alphacompute.ipc.AlphaIpcContract;

public final class AlphaUpdateConfirmationActivity extends Activity {
 private boolean resumed;
 private boolean attempted;

 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  String caller = getCallingPackage();
  if (state != null || !AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE.equals(caller)
    || !AlphaIpcContract.hasCoreSignature(this, caller)) finish();
 }

 @Override protected void onPostResume() {
  super.onPostResume();
  resumed = true;
  openWhenVisible();
 }

 @Override public void onWindowFocusChanged(boolean focused) {
  super.onWindowFocusChanged(focused);
  if (focused) openWhenVisible();
 }

 @Override protected void onPause() {
  resumed = false;
  super.onPause();
  if (!isFinishing()) finish();
 }

 boolean canOpenInstaller() {
  return resumed && hasWindowFocus() && !isFinishing() && !isDestroyed();
 }

 private void openWhenVisible() {
  if (attempted || !canOpenInstaller()) return;
  attempted = true;
  try {
   String activationId = getIntent().getStringExtra(AlphaIpcContract.EXTRA_UPDATE_ACTIVATION_ID);
   if (LauncherUpdateCoordinator.get(this).continueFromSettings(this, activationId)) setResult(RESULT_OK);
  } catch (Exception unavailable) {
   setResult(RESULT_CANCELED);
  } finally {
   finish();
  }
 }
}
