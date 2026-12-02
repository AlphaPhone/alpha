// spec/app/shell/index.md, "Story: Open each app in its own task"
package ai.alphacompute.alphaphone;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.ColorDrawable;
import android.webkit.WebView;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import com.getcapacitor.CapConfig;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One built-in app of the launcher in a task of its own, so that Android's Recents lists it beside the other apps,
 * switches to it and closes it with a fling. It draws the launcher's own page, held on that one app. Each app opens
 * through its own alias, `.views.<View>`, whose label is the title Recents gives its task.
 */
public final class AlphaViewTaskActivity extends MainActivity {
 private static final String TAG = "AlphaViewTask";
 private static final String SCHEME = "alpha-task";
 private static final Set<String> VIEWS = Set.of(
   "Phone", "Messages", "Contacts", "Browser", "Inbox", "Telegram", "Slack",
   "Calendar", "Clock", "Reminders", "Camera", "Photos", "Maps", "Notes",
   "Files", "Workflows", "Wallet", "Settings");

 private static final String FORWARDED = "alpha.forwarded";
 private static final Map<String, String> OPENED_BY = Map.of(
   SmsNoticeOpenRequest.ACTION, "Messages",
   SmsDraftOpenRequest.ACTION, "Messages",
   AlphaNavigationService.ACTION_SHOW_MAPS, "Maps",
   AlphaNoteRecordingService.ACTION_SHOW_NOTES, "Notes",
   "ai.alphacompute.alphaphone.OPEN_HOSTED_RESULT", "Workflows",
   "ai.alphacompute.alphaphone.OPEN_GMAIL_NOTICE", "Inbox");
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

 /** Hands an intent that opens one app, such as a notification's, to that app's own task, where its page takes it. */
 static boolean forward(Context source, Intent intent) {
  String view = intent == null || intent.getAction() == null ? null : OPENED_BY.get(intent.getAction());
  return view != null && start(source, view, new Intent(intent));
 }

 /** Opens `view` in its own task, or brings that task to the front where it is open already. */
 static boolean open(Context source, String view) {
  return start(source, view, null);
 }

 private static boolean start(Context source, String view, Intent forwarded) {
  if (source == null || view == null || !VIEWS.contains(view) || !enabled(source)) return false;
  String alias = AlphaViewTaskActivity.class.getPackageName() + ".views." + view;
  Intent task = new Intent().setClassName(source.getPackageName(), alias)
    .setData(new Uri.Builder().scheme(SCHEME).authority("view").appendPath(view).build())
    .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT | Intent.FLAG_ACTIVITY_NEW_TASK);
  if (forwarded != null) task.putExtra(FORWARDED, forwarded);
  try {
   source.startActivity(task, isOpen(source, alias)
     ? ActivityOptions.makeCustomAnimation(source, R.anim.alpha_view_rise, R.anim.alpha_view_stay).toBundle()
     : ActivityOptions.makeCustomAnimation(source, 0, 0).toBundle());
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

 private static final long SETTLE_AT_LATEST_MS = 3000;
 private static final String RISING = "document.documentElement.setAttribute('data-alpha-task-rising', '')";
 private static final String SETTLED = "document.documentElement.removeAttribute('data-alpha-task-rising')";

 private String view;
 private boolean settled;

 @Override public void onCreate(Bundle state) {
  view = enabled(this) ? viewOf(getIntent()) : null;
  if (view == null) {
   super.onCreate(null);
   if (!enabled(this)) startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
   finishAndRemoveTask();
   return;
  }
  setTaskDescription(new ActivityManager.TaskDescription.Builder().setLabel(view).build());
  Intent forwarded = forwardedIn(getIntent());
  if (forwarded != null) setIntent(forwarded);
  seeThrough();
  super.onCreate(state);
  seeThrough();
  WebView page = getBridge() == null ? null : getBridge().getWebView();
  if (page == null) return;
  getWindow().getDecorView().setAlpha(0f);
  page.postDelayed(this::settle, SETTLE_AT_LATEST_MS);
 }

 private void seeThrough() {
  getWindow().setFormat(PixelFormat.TRANSLUCENT);
  getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
 }

 /** Shows the task, held unseen over Home while its page starts, as its page begins to rise. */
 void reveal() {
  if (!isFinishing() && !isDestroyed()) getWindow().getDecorView().setAlpha(1f);
 }

 /** Whether `alias`'s task is open already: its window then rises as its page would; a new task's page rises itself. */
 private static boolean isOpen(Context source, String alias) {
  ActivityManager manager = source.getSystemService(ActivityManager.class);
  if (manager == null) return false;
  for (ActivityManager.AppTask task : manager.getAppTasks()) {
   try {
    Intent base = task.getTaskInfo().baseIntent;
    if (base != null && base.getComponent() != null && alias.equals(base.getComponent().getClassName())) return true;
   } catch (RuntimeException gone) {
    continue;
   }
  }
  return false;
 }

 @Override protected void onNewIntent(Intent intent) {
  Intent forwarded = forwardedIn(intent);
  super.onNewIntent(forwarded == null ? intent : forwarded);
 }

 private static Intent forwardedIn(Intent intent) {
  try {
   if (intent == null) return null;
   if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return intent.getParcelableExtra(FORWARDED, Intent.class);
   return intent.getParcelableExtra(FORWARDED) instanceof Intent forwarded ? forwarded : null;
  } catch (RuntimeException foreignExtras) {
   return null;
  }
 }

 /** Makes the task's window opaque once its page has risen over Home, or at the latest after three seconds. */
 void settle() {
  if (settled || isFinishing() || isDestroyed()) return;
  settled = true;
  reveal();
  setTranslucent(false);
  WebView page = getBridge() == null ? null : getBridge().getWebView();
  if (page != null) page.evaluateJavascript(SETTLED, null);
 }

 /** Steps out of the way at once, as the monolith takes an app away at once. */
 @Override public boolean moveTaskToBack(boolean nonRoot) {
  boolean moved = super.moveTaskToBack(nonRoot);
  overridePendingTransition(0, 0);
  return moved;
 }

 @Override boolean isViewTask() { return true; }

 @Override protected void load() {
  if (view == null) return;
  config = heldOn(this, view);
  WebView page = findViewById(com.getcapacitor.android.R.id.webview);
  if (page != null) {
   page.setBackgroundColor(Color.TRANSPARENT);
   if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
    WebViewCompat.addDocumentStartJavaScript(page, RISING, Set.of("https://localhost"));
   }
  }
  super.load();
 }

 private static CapConfig heldOn(Context context, String view) {
  try (InputStream source = context.getAssets().open("capacitor.config.json")) {
   JSONObject json = new JSONObject(new String(source.readAllBytes(), StandardCharsets.UTF_8));
   JSONObject server = json.optJSONObject("server");
   if (server == null) server = new JSONObject();
   server.put("appStartPath", "/?surface=task&view=" + view);
   json.put("server", server);
   return new CapConfig(context.getAssets(), json);
  } catch (IOException | JSONException unreadable) {
   Log.w(TAG, "The launcher's page could not be held on its app", unreadable);
   return CapConfig.loadDefault(context);
  }
 }
}
