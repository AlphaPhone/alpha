// spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"; spec/app/slack/index.md, "When Slack hands its sign-in to Slack's own app, the launcher opens the waiting consent again once"
package ai.alphacompute.alphaphone.slack;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.annotation.MainThread;
import androidx.browser.auth.AuthTabIntent;
import androidx.browser.customtabs.CustomTabsClient;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.lang.ref.WeakReference;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Native Slack OAuth browser launcher and callback receiver: the agent starts each sign-in, and the code goes back to it. */
@CapacitorPlugin(name = "AlphaSlackOAuth")
public final class AlphaSlackOAuthPlugin extends Plugin {
 private static final String ACTION_CUSTOM_TABS_CONNECTION = "android.support.customtabs.action.CustomTabsService";
 private static final String EXTRA_CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION";
 private static final String EXTRA_CUSTOM_TABS_TITLE_VISIBILITY = "android.support.customtabs.extra.TITLE_VISIBILITY";
 private static final int SHOW_PAGE_TITLE = 1;
 private static final AtomicReference<WeakReference<AlphaSlackOAuthPlugin>> active =
     new AtomicReference<>(new WeakReference<>(null));

 private sealed interface BrowserLaunch permits AuthTabLaunch, BrowserView {}
 private enum BrowserView implements BrowserLaunch { INSTANCE }
 private record PendingConsent(PluginCall call, Activity owner, Uri consent, String path, String state, BrowserLaunch browser, boolean reopened) {}

 private static final class AuthTabLaunch implements BrowserLaunch {
  private final WeakReference<AlphaSlackOAuthPlugin> receiver;
  private final ActivityResultLauncher<Intent> launcher;

  AuthTabLaunch(ComponentActivity owner, AlphaSlackOAuthPlugin plugin) {
   receiver = new WeakReference<>(plugin);
   launcher = owner.getActivityResultRegistry().register("alpha-slack-" + UUID.randomUUID(),
       new StartActivityForResult(), this::returned);
  }

  private void returned(ActivityResult result) {
   Intent data = result.getData();
   Uri returned = data == null ? null : data.getData();
   scrub(data);
   try {
    AlphaSlackOAuthPlugin plugin = receiver.get();
    if (plugin != null) plugin.acceptAuthTab(this, result.getResultCode(), returned);
   } finally {
    new Handler(Looper.getMainLooper()).post(launcher::unregister);
   }
  }

  void retire() { receiver.clear(); }
 }

 private PendingConsent pending;

 @Override public void load() {
  active.set(new WeakReference<>(this));
 }

 /** Consumes a callback on the UI thread and returns the activity that started the accepted sign-in. */
 @MainThread
 public static Activity deliverReturn(Intent intent) {
  AlphaSlackOAuthPlugin instance = active.get().get();
  return instance == null ? null : instance.consumeView(intent);
 }

 /** Opens the waiting consent again, once, after Slack handed its sign-in to Slack's own app; false when none waits to be reopened. */
 @MainThread
 public static boolean reopenAfterHandoff() {
  AlphaSlackOAuthPlugin instance = active.get().get();
  return instance != null && instance.reopen();
 }

 static boolean isValidAuthorizeUri(Uri uri, String callbackPath) {
  if (uri == null || !uri.isHierarchical() || !"https".equals(uri.getScheme())) return false;
  if (!"/oauth/callback".equals(callbackPath) && !"/oauth/standalone".equals(callbackPath)) return false;
  if (!"slack.com".equals(uri.getEncodedAuthority()) || !"/oauth/v2/authorize".equals(uri.getEncodedPath())) return false;
  if (!uri.getQueryParameters("redirect_uri").equals(List.of("alphaphone://slack" + callbackPath))) return false;
  if (!"S256".equals(uri.getQueryParameter("code_challenge_method")) || uri.getQueryParameter("scope") != null) return false;
  var states = uri.getQueryParameters("state");
  return states.size() == 1 && states.get(0).matches("[A-Za-z0-9_-]{32,128}");
 }

 static Intent buildAuthBrowserIntent(PackageManager packages, Uri uri) {
  Intent intent = new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE);
  String customTabsPackage = resolveCustomTabsPackage(packages, uri);
  if (customTabsPackage != null) {
   Bundle extras = new Bundle();
   extras.putBinder(EXTRA_CUSTOM_TABS_SESSION, null);
   intent.putExtras(extras);
   intent.putExtra(EXTRA_CUSTOM_TABS_TITLE_VISIBILITY, SHOW_PAGE_TITLE);
   intent.setPackage(customTabsPackage);
  }
  return intent;
 }

 private static String resolveCustomTabsPackage(PackageManager packages, Uri uri) {
  if (packages == null) return null;
  List<ResolveInfo> services = packages.queryIntentServices(new Intent(ACTION_CUSTOM_TABS_CONNECTION), 0);
  if (services == null || services.isEmpty()) return null;
  Set<String> supported = new HashSet<>();
  for (ResolveInfo info : services) {
   if (info.serviceInfo != null && info.serviceInfo.packageName != null) supported.add(info.serviceInfo.packageName);
  }
  if (supported.isEmpty()) return null;
  ResolveInfo preferred = packages.resolveActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE), 0);
  if (preferred != null && preferred.activityInfo != null && supported.contains(preferred.activityInfo.packageName)) {
   return preferred.activityInfo.packageName;
  }
  return supported.iterator().next();
 }

 private String callbackPath() {
  return getConfig().getString("callbackPath");
 }

 private boolean foreground(Activity activity) {
  var lock = activity.getSystemService(android.app.KeyguardManager.class);
  var users = activity.getSystemService(android.os.UserManager.class);
  return !activity.isFinishing() && !activity.isDestroyed() && activity.hasWindowFocus()
      && activity instanceof androidx.lifecycle.LifecycleOwner owner
      && owner.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
      && lock != null && !lock.isDeviceLocked() && users != null && users.isUserUnlocked();
 }

 @PluginMethod public void authorize(PluginCall call) {
  String source = call.getString("url");
  if (source == null) { call.reject("No Slack authorization request"); return; }
  Uri uri = Uri.parse(source);
  String path = callbackPath();
  if (!isValidAuthorizeUri(uri, path)) {
   call.reject("Invalid Slack authorization request"); return;
  }
  Activity activity = getActivity();
  if (activity == null) { call.reject("Open Alpha to connect Slack"); return; }
  activity.runOnUiThread(() -> {
   if (!foreground(activity)) { call.reject("Open Alpha to connect Slack"); return; }
   launchConsent(call, activity, uri, path);
  });
 }

 @PluginMethod public void cancel(PluginCall call) {
  String state = call.getString("state");
  new Handler(Looper.getMainLooper()).post(() -> {
   if (state != null && active.get().get() == this && pending != null && state.equals(pending.state())) {
    rejectPending("Slack authorization canceled");
   }
   call.resolve();
  });
 }

 void launchConsent(PluginCall call, Activity owner, Uri uri, String path) {
  active.set(new WeakReference<>(this));
  rejectPending("Slack authorization superseded");
  open(call, owner, uri, path, false);
 }

 private boolean reopen() {
  PendingConsent attempt = pending;
  if (attempt == null || attempt.reopened() || attempt.owner().isFinishing() || attempt.owner().isDestroyed()) return false;
  retirePending();
  open(attempt.call(), attempt.owner(), attempt.consent(), attempt.path(), true);
  return true;
 }

 private void open(PluginCall call, Activity owner, Uri uri, String path, boolean reopened) {
  String state = uri.getQueryParameter("state");
  Intent view = buildAuthBrowserIntent(owner.getPackageManager(), uri);
  String provider = view.getPackage();
  if (owner instanceof ComponentActivity component && provider != null) {
   AuthTabLaunch launch = null;
   try {
    if (CustomTabsClient.isAuthTabSupported(owner, provider)) {
     launch = new AuthTabLaunch(component, this);
     pending = new PendingConsent(call, owner, uri, path, state, launch, reopened);
     var tab = new AuthTabIntent.Builder().build();
     tab.intent.setPackage(provider);
     tab.launch(launch.launcher, uri, "alphaphone");
     return;
    }
   } catch (RuntimeException unavailable) {
    if (launch != null) {
     launch.retire();
     launch.launcher.unregister();
    }
   }
  }
  pending = new PendingConsent(call, owner, uri, path, state, BrowserView.INSTANCE, reopened);
  try {
   owner.startActivity(view);
  } catch (RuntimeException unavailable) {
   if (provider != null) {
    try {
     owner.startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
     return;
    } catch (RuntimeException noBrowser) {
    }
   }
   rejectPending("No Slack authorization browser");
  }
 }

 @Override protected void handleOnNewIntent(Intent intent) {
  consumeView(intent);
 }

 private Activity consumeView(Intent intent) {
  if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
  Uri url = intent.getData();
  if (slackAddress(url)) intent.setData(null);
  if ((intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return null;
  return acceptReturn(url);
 }

 private void acceptAuthTab(AuthTabLaunch launch, int resultCode, Uri returned) {
  if (pending == null || pending.browser() != launch) return;
  if (active.get().get() != this) {
   rejectPending("Slack authorization superseded");
   return;
  }
  if (resultCode == AuthTabIntent.RESULT_OK && acceptReturn(returned) != null) return;
  rejectPending(resultCode == AuthTabIntent.RESULT_CANCELED
      ? "Slack authorization closed" : "Slack authorization returned an invalid result");
 }

 private static boolean slackAddress(Uri url) {
  return url != null && url.isHierarchical() && "alphaphone".equals(url.getScheme()) && "slack".equals(url.getEncodedAuthority());
 }

 private Activity acceptReturn(Uri url) {
  PendingConsent attempt = pending;
  if (attempt == null || active.get().get() != this || attempt.owner().isFinishing() || attempt.owner().isDestroyed() || !slackAddress(url)
      || !Objects.equals(attempt.path(), url.getEncodedPath()) || url.getEncodedFragment() != null) return null;
  var states = url.getQueryParameters("state");
  if (!states.equals(List.of(attempt.state()))) return null;
  var codes = url.getQueryParameters("code");
  var errors = url.getQueryParameters("error");
  if (!(codes.size() == 1 && !codes.get(0).isEmpty() && errors.isEmpty()
      || errors.size() == 1 && !errors.get(0).isEmpty() && codes.isEmpty())) return null;
  retirePending();
  attempt.call().resolve(new JSObject().put("state", attempt.state()).put("code", codes.isEmpty() ? "" : codes.get(0)).put("error", errors.isEmpty() ? "" : errors.get(0)));
  return attempt.owner();
 }

 static void scrub(Intent intent) {
  if (intent == null) return;
  intent.setData(null);
  intent.setClipData(null);
  intent.replaceExtras((Bundle) null);
 }

 private PendingConsent retirePending() {
  PendingConsent attempt = pending;
  pending = null;
  if (attempt != null && attempt.browser() instanceof AuthTabLaunch launch) launch.retire();
  return attempt;
 }

 private void rejectPending(String reason) {
  PendingConsent attempt = retirePending();
  if (attempt != null) attempt.call().reject(reason);
 }

 @Override protected void handleOnDestroy() {
  WeakReference<AlphaSlackOAuthPlugin> current = active.get();
  if (current.get() == this) active.compareAndSet(current, new WeakReference<>(null));
  rejectPending("Slack authorization ended");
 }
}
