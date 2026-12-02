// spec/app/shell/index.md, "Story: Open each app in its own task"
package ai.alphacompute.alphaphone;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentSender;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.activity.result.ActivityResultRegistry;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContract;
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult;
import androidx.core.app.ActivityCompat;
import androidx.core.app.ActivityOptionsCompat;

/**
 * The page's results, asked for from whichever window holds the page and answered there, as each window's own registry
 * would; the page outlives the windows that borrow it, so its results cannot belong to one of them.
 */
final class AlphaResults extends ActivityResultRegistry {
 static final AlphaResults REGISTRY = new AlphaResults();
 private static final Handler MAIN = new Handler(Looper.getMainLooper());

 @Override public <I, O> void onLaunch(int requestCode, ActivityResultContract<I, O> contract, I input, ActivityOptionsCompat options) {
  Activity from = AlphaPage.launcher();
  if (from == null) {
   MAIN.post(() -> dispatchResult(requestCode, Activity.RESULT_CANCELED, null));
   return;
  }
  ActivityResultContract.SynchronousResult<O> known = contract.getSynchronousResult(from, input);
  if (known != null) {
   MAIN.post(() -> dispatchResult(requestCode, known.getValue()));
   return;
  }
  Intent intent = contract.createIntent(from, input);
  if (intent.getExtras() != null && intent.getExtras().getClassLoader() == null) intent.setExtrasClassLoader(from.getClassLoader());
  Bundle shown = options == null ? null : options.toBundle();
  if (intent.hasExtra(StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE)) {
   shown = intent.getBundleExtra(StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE);
   intent.removeExtra(StartActivityForResult.EXTRA_ACTIVITY_OPTIONS_BUNDLE);
  }
  if (RequestMultiplePermissions.ACTION_REQUEST_PERMISSIONS.equals(intent.getAction())) {
   String[] asked = intent.getStringArrayExtra(RequestMultiplePermissions.EXTRA_PERMISSIONS);
   ActivityCompat.requestPermissions(from, asked == null ? new String[0] : asked, requestCode);
  } else if (StartIntentSenderForResult.ACTION_INTENT_SENDER_REQUEST.equals(intent.getAction())) {
   IntentSenderRequest request = intent.getParcelableExtra(StartIntentSenderForResult.EXTRA_INTENT_SENDER_REQUEST);
   try {
    ActivityCompat.startIntentSenderForResult(from, request.getIntentSender(), requestCode, request.getFillInIntent(),
      request.getFlagsMask(), request.getFlagsValues(), 0, shown);
   } catch (IntentSender.SendIntentException refused) {
    MAIN.post(() -> dispatchResult(requestCode, Activity.RESULT_CANCELED, new Intent()
      .setAction(StartIntentSenderForResult.ACTION_INTENT_SENDER_REQUEST)
      .putExtra(StartIntentSenderForResult.EXTRA_SEND_INTENT_EXCEPTION, refused)));
   }
  } else {
   ActivityCompat.startActivityForResult(from, intent, requestCode, shown);
  }
 }

 private static final String SAVED = "alpha.page.results";

 /** Keeps what the page asked for across the process's death, beside the window's own state. */
 void save(Bundle state) {
  Bundle results = new Bundle();
  onSaveInstanceState(results);
  state.putBundle(SAVED, results);
 }

 /** Reads back what a page before the process's death asked for, once, before the new page registers again. */
 void restore(Bundle state) {
  Bundle results = state == null ? null : state.getBundle(SAVED);
  if (results != null) onRestoreInstanceState(results);
 }

 boolean permissionsAnswered(int requestCode, String[] permissions, int[] grants) {
  return dispatchResult(requestCode, Activity.RESULT_OK, new Intent()
    .putExtra(RequestMultiplePermissions.EXTRA_PERMISSIONS, permissions)
    .putExtra(RequestMultiplePermissions.EXTRA_PERMISSION_GRANT_RESULTS, grants));
 }
}
