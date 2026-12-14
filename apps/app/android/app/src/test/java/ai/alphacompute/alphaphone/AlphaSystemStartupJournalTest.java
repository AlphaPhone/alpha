// spec/app/startup/recovery.md, "A failure before the page has drawn, or a failure to draw at any time, shows the failure screen once, cancels every dialog open on its surface, and is recorded"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.eliza.plugins.system.crash.CrashLog;
import android.content.Context;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginHandle;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35, shadows = AlphaSystemStartupJournalTest.Host.class)
public final class AlphaSystemStartupJournalTest {
 // Keep Capacitor method indexing, dispatch and the journal real without opening a WebView.
 @Implements(value = Plugin.class, isInAndroidSdk = false)
 public static final class Host {
  @Implementation protected Context getContext() { return RuntimeEnvironment.getApplication(); }
  @Implementation protected void initializeActivityLaunchers() {}
 }

 private static final class Call extends PluginCall {
  boolean resolved;
  String error;
  Call(String kind, String type) {
   super(null, "ElizaSystem", "test", "recordRendererFailure",
    new JSObject().put("kind", kind).put("errorClass", type).put("message", "private detail"));
  }
  @Override public void resolve() { resolved = true; }
  @Override public void reject(String message, String code) { error = code; }
 }

 @Test public void earlyFailureRecordsOnlyTheFixedStartupClass() throws Exception {
  Context context = RuntimeEnvironment.getApplication();
  CrashLog.clear(context);
  PluginHandle system = new PluginHandle(null, AlphaSystemPlugin.class);
  assertEquals("ElizaSystem", system.getId());
  Call startup = new Call("startup", "FailedToStart");
  system.invoke("recordRendererFailure", startup);
  assertTrue(startup.resolved);
  for (Call other : new Call[]{new Call("render", "FailedToStart"), new Call("startup", "OtherValue")}) {
   system.invoke("recordRendererFailure", other);
   assertEquals("INVALID_ARGUMENT", other.error);
   assertFalse(other.resolved);
  }
  var entries = CrashLog.read(context).getJSONArray("entries");
  assertEquals(1, entries.length());
  var entry = entries.getJSONObject(0);
  assertEquals("renderer", entry.getString("source"));
  assertEquals("startup", entry.getString("kind"));
  assertEquals("FailedToStart", entry.getString("errorClass"));
  assertFalse(entry.toString().contains("private detail"));
 }
}
