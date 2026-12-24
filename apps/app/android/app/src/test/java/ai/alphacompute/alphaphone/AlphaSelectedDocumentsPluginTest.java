// spec/app/assistant/attachments.md, "Story: Choose files to attach"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.pm.PackageInfo;
import android.os.Environment;
import android.webkit.WebView;
import com.getcapacitor.Bridge;
import com.getcapacitor.CapConfig;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowEnvironment;
import org.robolectric.shadows.ShadowWebView;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35, shadows = AlphaSelectedDocumentsPluginTest.StorageGranted.class)
public final class AlphaSelectedDocumentsPluginTest {
 private static final long MODIFIED = 1_797_900_000_123L;

 @Implements(Environment.class)
 public static final class StorageGranted extends ShadowEnvironment {
  @Implementation protected static boolean isExternalStorageManager() { return true; }
 }

 public static final class Host extends MainActivity {
  @Override boolean isForegroundFocused() { return true; }
 }

 private static final class Call extends PluginCall {
  final CompletableFuture<JSObject> answer = new CompletableFuture<>();
  Call(JSObject data) { super(null, "SelectedDocuments", "test", "reviewStorageAttachment", data); }
  @Override public void resolve(JSObject data) { answer.complete(data); }
  @Override public void reject(String reason) { answer.complete(new JSObject()); }
 }

 @Test public void anUnchangedPhoneFileIsReviewedAndAChangedOneIsRefused() throws Exception {
  PackageInfo provider = new PackageInfo();
  provider.packageName = "com.android.webview";
  provider.versionName = "150.0.0.0";
  ShadowWebView.setCurrentWebViewPackage(provider);
  File file = new File(Environment.getExternalStorageDirectory(), "plan.txt");
  Files.write(file.toPath(), "Plan".getBytes(StandardCharsets.UTF_8));
  assertTrue(file.setLastModified(MODIFIED));
  Host activity = Robolectric.buildActivity(Host.class).get();
  WebView page = new WebView(activity);
  page.setId(com.getcapacitor.android.R.id.webview);
  activity.getWindow().setContentView(page);
  AlphaSelectedDocumentsPlugin plugin = new AlphaSelectedDocumentsPlugin();
  plugin.setBridge(new Bridge.Builder(activity)
   .setConfig(new CapConfig.Builder(activity).setResolveServiceWorkerRequests(false).create()).create());

  assertNotNull("a row the folder listing gave", review(plugin, 4, MODIFIED));
  assertNotNull("a row the media index gave, whose times are whole seconds", review(plugin, 4, MODIFIED / 1000 * 1000));
  assertNull(review(plugin, 5, MODIFIED));
  assertNull(review(plugin, 4, MODIFIED + 1000));
 }

 private static String review(AlphaSelectedDocumentsPlugin plugin, long size, long modified) throws Exception {
  Call call = new Call(new JSObject("{\"path\":\"plan.txt\",\"name\":\"plan.txt\",\"mimeType\":\"text/plain\",\"directory\":false,\"size\":"
   + size + ",\"modified\":" + modified + "}"));
  plugin.reviewStorageAttachment(call);
  return call.answer.get(10, TimeUnit.SECONDS).getString("reviewed");
 }
}
