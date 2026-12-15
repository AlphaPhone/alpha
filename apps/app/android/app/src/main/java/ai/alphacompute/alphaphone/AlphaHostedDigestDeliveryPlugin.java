// spec/app/digests/index.md
package ai.alphacompute.alphaphone;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.function.BiConsumer;
import org.json.JSONObject;

@CapacitorPlugin(name = "AlphaHostedDigestDelivery",
 permissions = @Permission(alias = "notifications", strings = Manifest.permission.POST_NOTIFICATIONS))
public final class AlphaHostedDigestDeliveryPlugin extends Plugin {
 private static final String UNAVAILABLE = "Hosted digest delivery is unavailable";
 private AutoCloseable watching;

 @Override public void load() {
  watching = HostedDigestDelivery.subscribe(() -> notifyListeners("changed", new JSObject()));
 }

 @Override protected void handleOnDestroy() {
  if (watching != null) {
   try { watching.close(); }
   catch (Exception ignored) { }
   watching = null;
  }
  super.handleOnDestroy();
 }

 private interface Operation { JSObject run(HostedDigestDelivery delivery, HostedDigestDelivery.Visit visit) throws Exception; }

 private static HostedDigestDelivery current(PluginCall call) {
  var delivery = HostedDigestDelivery.running();
  if (delivery == null) call.reject(UNAVAILABLE);
  return delivery;
 }

 private static void guarded(PluginCall call, BiConsumer<HostedDigestDelivery, Runnable> queue, Operation action) {
  var delivery = current(call);
  if (delivery == null) return;
  var visit = delivery.visit();
  queue.accept(delivery, () -> {
   try {
    visit.check();
    JSObject result = action.run(delivery, visit);
    visit.check();
    call.resolve(result);
   } catch (Exception unavailable) {
    call.reject(UNAVAILABLE);
   }
  });
 }

 private static JSObject with(String key, JSONObject value) {
  JSObject response = new JSObject();
  response.put(key, value == null ? JSONObject.NULL : value);
  return response;
 }

 @PluginMethod public void read(PluginCall call) {
  guarded(call, HostedDigestDelivery::executeRead, (delivery, visit) -> with("snapshot", delivery.read()));
 }

 private static String viewLease(PluginCall call) {
  String lease = call.getString("lease");
  if (lease == null || !lease.matches("[a-f0-9-]{36}")) throw new IllegalArgumentException("Invalid digest view");
  return lease;
 }

 @PluginMethod public void syncManual(PluginCall call) {
  guarded(call, HostedDigestDelivery::execute, (delivery, visit) -> {
   delivery.syncManual(viewLease(call), visit);
   return new JSObject();
  });
 }

 @PluginMethod public void setBackground(PluginCall call) {
  Boolean enabled = call.getBoolean("enabled");
  if (enabled == null) {
   call.reject("Choose whether to enable background delivery");
   return;
  }
  guarded(call, HostedDigestDelivery::execute, (delivery, visit) -> {
   delivery.setBackground(enabled, viewLease(call), visit);
   return new JSObject();
  });
 }

 @PluginMethod public void enableNotifications(PluginCall call) {
  var delivery = current(call);
  if (delivery == null) return;
  var visit = delivery.visit();
  delivery.executeRead(() -> {
   try {
    visit.check();
    var guard = delivery.admitted(viewLease(call));
    var activity = getActivity();
    if (activity == null) { call.reject(LateLaunch.CLOSED); return; }
    activity.runOnUiThread(() -> {
     try {
      guard.check();
      visit.check();
      if (activity.isDestroyed() || !activity.hasWindowFocus()) { call.reject(LateLaunch.CLOSED); return; }
      PermissionState state = getPermissionState("notifications");
      if (Build.VERSION.SDK_INT >= 33 && (state == PermissionState.PROMPT || state == PermissionState.PROMPT_WITH_RATIONALE)) {
       LateLaunch.ask(call, () -> requestPermissionForAlias("notifications", call, "notificationPermission"));
       return;
      }
      boolean permissionGranted = Build.VERSION.SDK_INT < 33 || state == PermissionState.GRANTED;
      Intent settings = new Intent(permissionGranted ? Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS : Settings.ACTION_APP_NOTIFICATION_SETTINGS)
       .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
      if (permissionGranted) settings.putExtra(Settings.EXTRA_CHANNEL_ID, HostedDigestNotices.CHANNEL);
      activity.startActivity(settings);
      call.resolve();
     } catch (Exception unavailable) {
      call.reject("Android digest notification settings are unavailable");
     }
    });
   } catch (Exception unavailable) {
    call.reject(UNAVAILABLE);
   }
  });
 }

 @PermissionCallback private void notificationPermission(PluginCall call) {
  HostedDigestDelivery.refreshNotices();
  call.resolve();
 }

 @PluginMethod public void peekNotice(PluginCall call) {
  guarded(call, HostedDigestDelivery::executeRead, (delivery, visit) -> with("notice", delivery.peekNotice()));
 }

 @PluginMethod public void settleNotice(PluginCall call) {
  var receipt = HostedDigestDelivery.Settlement.parse(call.getData());
  if (receipt == null) {
   call.reject("Invalid digest notice or view");
   return;
  }
  guarded(call, HostedDigestDelivery::execute, (delivery, visit) -> {
   delivery.settleNotice(receipt, visit);
   return new JSObject();
  });
 }
}
