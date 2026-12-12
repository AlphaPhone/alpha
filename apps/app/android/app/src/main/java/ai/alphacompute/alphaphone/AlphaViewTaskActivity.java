// spec/app/shell/index.md, "Story: Open each app in its own task"
package ai.alphacompute.alphaphone;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One built-in app of the launcher in a task of its own, so that Android's Recents lists it beside the other apps,
 * switches to it and closes it with a fling. It holds no page of its own: it borrows the launcher's one page while it
 * is in front. Each app opens through its own alias, `.views.<View>`, whose label is the title Recents gives its task.
 */
public final class AlphaViewTaskActivity extends MainActivity {
 private static final String TAG = "AlphaViewTask";
 private static final String SCHEME = "alpha-task";
 private static final Set<String> VIEWS = Set.of(
   "Phone", "Messages", "Contacts", "Browser", "Inbox", "Telegram", "Slack", "Signal",
   "Calendar", "Clock", "Reminders", "Camera", "Photos", "Maps", "Notes",
   "Files", "Drive", "Workflows", "Wallet", "Settings");
 private static volatile Boolean built;

 /** Whether this launcher was built to open each app in its own task, as its page's `build-flags.json` records. */
 static boolean enabled(Context context) {
  Boolean known = built;
  if (known != null) return known;
  try (InputStream source = context.getAssets().open("public/build-flags.json")) {
   known = "tasks".equals(new JSONObject(new String(source.readAllBytes(), StandardCharsets.UTF_8)).optString("launcher"));
  } catch (IOException | JSONException unreadable) {
   known = false;
  }
  built = known;
  return known;
 }

 /** Opens `view` in its own task, or brings that task to the front where it is open already: only on a launcher built to. */
 static boolean open(Context source, String view) {
  if (source == null || view == null || !VIEWS.contains(view) || !enabled(source)) return false;
  Intent task = new Intent().setClassName(source.getPackageName(), AlphaViewTaskActivity.class.getPackageName() + ".views." + view)
    .setData(new Uri.Builder().scheme(SCHEME).authority("view").appendPath(view).build())
    .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_NEW_TASK);
  try {
   source.startActivity(task, ActivityOptions.makeCustomAnimation(source, R.anim.alpha_view_rise, R.anim.alpha_view_stay).toBundle());
   return true;
  } catch (RuntimeException unavailable) {
   Log.w(TAG, "The app's task could not be started", unavailable);
   return false;
  }
 }

 private static String viewOf(Intent intent) {
  Uri data = intent == null ? null : intent.getData();
  if (data == null || !SCHEME.equals(data.getScheme()) || !"view".equals(data.getAuthority())) return null;
  String view = data.getLastPathSegment();
  return view != null && VIEWS.contains(view) ? view : null;
 }

 private String view;

 @Override public void onCreate(Bundle state) {
  view = enabled(this) ? viewOf(getIntent()) : null;
  super.onCreate(null);
  if (view == null) {
   if (!enabled(this)) startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   finishAndRemoveTask();
   return;
  }
  setTaskDescription(new ActivityManager.TaskDescription.Builder().setLabel(view).build());
 }

 @Override String front() { return view; }

 @Override boolean isViewTask() { return true; }
}
