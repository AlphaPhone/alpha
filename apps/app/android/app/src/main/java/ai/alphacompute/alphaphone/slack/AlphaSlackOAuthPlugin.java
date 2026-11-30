// spec/app/slack/auth.md, "Adding a workspace presents scope consent first, then opens PKCE OAuth with a fresh state nonce"
package ai.alphacompute.alphaphone.slack;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Bundle;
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
import java.util.concurrent.atomic.AtomicReference;

/** Native Slack OAuth browser launcher, callback receiver, and CORS-free Slack API HTTP relay. */
@CapacitorPlugin(name = "AlphaSlackOAuth")
public final class AlphaSlackOAuthPlugin extends Plugin {
 private static final String ACTION_CUSTOM_TABS_CONNECTION = "android.support.customtabs.action.CustomTabsService";
 private static final String EXTRA_CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION";
 private static final String EXTRA_CUSTOM_TABS_TITLE_VISIBILITY = "android.support.customtabs.extra.TITLE_VISIBILITY";
 private static final int SHOW_PAGE_TITLE = 1;
 private static final AtomicReference<WeakReference<AlphaSlackOAuthPlugin>> active =
     new AtomicReference<>(new WeakReference<>(null));

 private PluginCall pending;
 private String nonce;

 @Override public void load() {
  active.set(new WeakReference<>(this));
 }

 /** Forwards a Slack OAuth callback intent captured by {@code AlphaSlackReturnActivity} to the live plugin instance. */
 public static boolean deliverReturn(Intent intent) {
  if (intent == null) return false;
  AlphaSlackOAuthPlugin instance = active.get().get();
  if (instance == null) return false;
  Intent copy = new Intent(intent);
  android.app.Activity activity = instance.getActivity();
  if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
   activity.runOnUiThread(() -> instance.consumeReturn(copy));
   return true;
  }
  return instance.consumeReturn(copy);
 }

 static boolean isValidAuthorizeUri(Uri uri, String callbackPath) {
  if (uri == null || callbackPath == null || !uri.isHierarchical() || !"https".equals(uri.getScheme())) return false;
  if (!"slack.com".equals(uri.getEncodedAuthority()) || !"/oauth/v2/authorize".equals(uri.getEncodedPath())) return false;
  if (!("alphaphone://slack" + callbackPath).equals(uri.getQueryParameter("redirect_uri"))) return false;
  if (!"S256".equals(uri.getQueryParameter("code_challenge_method")) || uri.getQueryParameter("scope") != null) return false;
  String state = uri.getQueryParameter("state");
  return state != null && state.matches("[A-Za-z0-9_-]{32}");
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

 private boolean foreground(android.app.Activity activity) {
  var lock = activity.getSystemService(android.app.KeyguardManager.class);
  var users = activity.getSystemService(android.os.UserManager.class);
  return !activity.isFinishing() && !activity.isDestroyed() && activity.hasWindowFocus()
      && activity instanceof androidx.lifecycle.LifecycleOwner owner
      && owner.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
      && lock != null && !lock.isDeviceLocked() && users != null && users.isUserUnlocked();
 }

 @PluginMethod public void request(PluginCall call) {
  String address = call.getString("url", "");
  Uri url = Uri.parse(address);
  String cloud = getConfig().getString("cloudOrigin");
  boolean registration = (cloud + "/.well-known/alpha-slack").equals(address)
      && "GET".equals(call.getString("method")) && !call.getData().has("data");
  boolean mailbox = "POST".equals(call.getString("method"))
      && ((cloud + "/api/slack/oauth").equals(address)
          || (cloud + "/api/slack/events/read").equals(address));
  boolean api = url.isHierarchical() && "https".equals(url.getScheme()) && "slack.com".equals(url.getEncodedAuthority())
      && url.getEncodedPath() != null && url.getEncodedPath().matches("/api/[A-Za-z][A-Za-z0-9.]*");
  var transport = getBridge().getPlugin("CapacitorHttp");
  if ((!api && !registration && !mailbox) || !Boolean.TRUE.equals(call.getBoolean("disableRedirects"))
      || transport == null || !(transport.getInstance() instanceof com.getcapacitor.plugin.CapacitorHttp http)) {
   call.reject("Slack transport unavailable"); return;
  }
  if (registration) call.getData().put("headers", new JSObject());
  http.request(call);
 }

 @PluginMethod public void authorize(PluginCall call) {
  String source = call.getString("url");
  if (source == null) { call.reject("No Slack authorization request"); return; }
  Uri uri = Uri.parse(source);
  if (!isValidAuthorizeUri(uri, callbackPath())) {
   call.reject("Invalid Slack authorization request"); return;
  }
  String state = uri.getQueryParameter("state");
  android.app.Activity activity = getActivity();
  if (activity == null) { call.reject("Open Alpha to connect Slack"); return; }
  active.set(new WeakReference<>(this));
  activity.runOnUiThread(() -> {
   if (!foreground(activity)) { call.reject("Open Alpha to connect Slack"); return; }
   if (pending != null) pending.reject("Slack authorization superseded");
   pending = call;
   nonce = state;
   Intent browserIntent = buildAuthBrowserIntent(activity.getPackageManager(), uri);
   try {
    activity.startActivity(browserIntent);
   } catch (RuntimeException customTabUnavailable) {
    if (browserIntent.getPackage() != null) {
     try {
      activity.startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
      return;
     } catch (RuntimeException unavailable) {
      pending = null;
      nonce = null;
      call.reject("No Slack authorization browser");
      return;
     }
    }
    pending = null;
    nonce = null;
    call.reject("No Slack authorization browser");
   }
  });
 }

 @Override protected void handleOnNewIntent(Intent intent) {
  consumeReturn(intent);
 }

 boolean consumeReturn(Intent intent) {
  if (intent == null) return false;
  Uri url = intent.getData();
  if (!Intent.ACTION_VIEW.equals(intent.getAction()) || url == null || !url.isHierarchical()
      || !"alphaphone".equals(url.getScheme()) || !"slack".equals(url.getEncodedAuthority())
      || !Objects.equals(callbackPath(), url.getEncodedPath()) || url.getEncodedFragment() != null) return false;
  intent.setData(null);
  if (pending == null || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false;
  var states = url.getQueryParameters("state");
  if (states.size() != 1 || !Objects.equals(nonce, states.get(0))) return false;
  var codes = url.getQueryParameters("code");
  var errors = url.getQueryParameters("error");
  if (!(codes.size() == 1 && errors.isEmpty() || errors.size() == 1 && codes.isEmpty())) return false;
  PluginCall caller = pending;
  pending = null;
  nonce = null;
  caller.resolve(new JSObject().put("state", states.get(0)).put("code", codes.isEmpty() ? "" : codes.get(0)).put("error", errors.isEmpty() ? "" : errors.get(0)));
  return true;
 }

 @Override protected void handleOnDestroy() {
  WeakReference<AlphaSlackOAuthPlugin> current = active.get();
  if (current.get() == this) active.compareAndSet(current, new WeakReference<>(null));
  if (pending != null) pending.reject("Slack authorization ended");
  pending = null;
  nonce = null;
 }
}
