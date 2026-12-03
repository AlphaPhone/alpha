// spec/app/update/page.md, "An update read under another bridge is never taken up or answered by this page"; spec/app/update/index.md, "A page lets a hands-off update go ahead while the owner is idle with no call and normal audio, on screen or asleep"
package ai.alphacompute.alphaphone;

import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebView;
import com.getcapacitor.Bridge;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.WebViewListener;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.json.JSONObject;

/** Delivers the updater's Capacitor replies to the packaged document that made the call, including while its WebMessage queue sleeps. */
final class LauncherPageReplies extends WebViewListener {
 private static final Pattern DOCUMENT = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
 private static final String PACKAGED = "window.top===window && window.location.origin==='https://localhost'";
 private final Bridge bridge;
 private final Runnable navigating;
 private volatile long generation;
 private volatile boolean closed;

 LauncherPageReplies(Bridge bridge, Runnable navigating) {
  this.bridge = bridge;
  this.navigating = navigating;
 }

 private void documentChanged() {
  generation++;
  navigating.run();
 }

 @Override public void onPageStarted(WebView view) { documentChanged(); }

 @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
  documentChanged();
  return false;
 }

 void closed() {
  closed = true;
  generation++;
 }

 void changed() {
  if (!closed && bridge.getServerUrl() == null) {
   bridge.eval("if (" + PACKAGED + ") window.dispatchEvent(new Event('alpha-launcher-update-changed'))", null);
  }
 }

 void call(PluginCall original, boolean answering, Consumer<PluginCall> run) {
  String document = original.getString("launcherDocument");
  if (bridge.getServerUrl() != null || (!answering && !original.getData().has("launcherDocument"))) {
   run.accept(original);
   return;
  }
  if (closed || document == null || !DOCUMENT.matcher(document).matches()) {
   original.reject("Update document changed");
   return;
  }
  Reply reply = new Reply(original, document, generation);
  if (!answering) {
   run.accept(reply);
   return;
  }
  bridge.eval(reply.current, matching -> {
   if (!closed && generation == reply.visit && "true".equals(matching)) run.accept(reply);
   else reply.reject("Update document changed");
  });
 }

 private final class Reply extends PluginCall {
  private final PluginCall original;
  private final String current;
  private final long visit;

  Reply(PluginCall original, String document, long visit) {
   super(null, original.getPluginId(), original.getCallbackId(), original.getMethodName(), original.getData());
   this.original = original;
   this.current = PACKAGED + " && window.alphaLauncherUpdateDocument===" + JSONObject.quote(document);
   this.visit = visit;
  }

  private void finish(boolean success, JSObject value) {
   if (visit == generation) {
    JSObject result = new JSObject().put("callbackId", getCallbackId()).put("pluginId", getPluginId())
     .put("methodName", getMethodName()).put("save", false).put("success", success).put(success ? "data" : "error", value);
    bridge.eval("if (" + current + ") window.Capacitor.fromNative(" + result + ")", null);
   }
   original.release(bridge);
  }

  @Override public void resolve() { resolve(new JSObject()); }
  @Override public void resolve(JSObject data) { finish(true, data); }
  @Override public void reject(String message, String code, Exception cause, JSObject data) {
   finish(false, new JSObject().put("message", message).put("code", code));
  }
 }
}
