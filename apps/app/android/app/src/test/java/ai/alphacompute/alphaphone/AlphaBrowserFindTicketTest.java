// spec/app/browser/address.md, "Story: Find in page"; spec/app/browser/address.md, "Only the answer to the latest search counts"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.Looper;
import android.webkit.WebView;
import androidx.appcompat.app.AppCompatActivity;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Verifies that {@link AlphaBrowserPlugin#find}, {@link AlphaBrowserPlugin#findNext},
 * {@link AlphaBrowserPlugin#clearFind}, and {@link AlphaBrowserPlugin#findResult} bind every
 * native find result to the active search's navigation and ticket.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaBrowserFindTicketTest {
 private static final String SESSION = "find-session";
 private static final String TAB_ID = "tab-1";

 static final class Engine extends WebView {
  final List<String> queries = new ArrayList<>();
  final List<Boolean> steps = new ArrayList<>();
  int clearedMatches;
  Engine(Context context) { super(context); }
  @Override public void findAllAsync(String find) { queries.add(find); }
  @Override public void findNext(boolean forward) { steps.add(forward); }
  @Override public void clearMatches() { clearedMatches++; }
 }

 static final class TestCall extends PluginCall {
  JSObject reply;
  String failure;

  TestCall(String method, JSObject data) { super(null, "AlphaBrowser", "test", method, data); }
  @Override public void resolve(JSObject value) { reply = value; }
  @Override public void resolve() { reply = new JSObject(); }
  @Override public void reject(String reason) { failure = reason; }
  @Override public void reject(String reason, String code) { failure = reason; }
  @Override public void reject(String reason, String code, Exception ex, JSObject data) { failure = reason; }
 }

 private final List<JSObject> findReplies = new ArrayList<>();
 private AppCompatActivity activity;
 private AlphaBrowserPlugin plugin;
 private AlphaBrowserPlugin.Tab tab;
 private Engine engine;

 @Before public void openCommittedTab() throws Exception {
  activity = Robolectric.buildActivity(AppCompatActivity.class).get();
  plugin = new AlphaBrowserPlugin() {
   @Override public Context getContext() { return activity; }
   @Override public AppCompatActivity getActivity() { return activity; }
   @Override protected void notifyListeners(String event, JSObject data) {
    if ("findResult".equals(event)) findReplies.add(data);
   }
  };
  engine = new Engine(activity);
  tab = new AlphaBrowserPlugin.Tab();
  tab.id = TAB_ID;
  tab.web = engine;
  tab.url = "https://news.example/on-device-agents";
  tab.committed = true;
  tab.loading = false;
  tab.error = "";
  tab.navigation = 2L;
  tabs().put(tab.id, tab);
  setField("session", SESSION);
  setField("presentedId", TAB_ID);
 }

 @SuppressWarnings("unchecked")
 private Map<String, AlphaBrowserPlugin.Tab> tabs() throws Exception {
  Field field = AlphaBrowserPlugin.class.getDeclaredField("tabs");
  field.setAccessible(true);
  return (Map<String, AlphaBrowserPlugin.Tab>) field.get(plugin);
 }

 private void setField(String name, Object value) throws Exception {
  Field field = AlphaBrowserPlugin.class.getDeclaredField(name);
  field.setAccessible(true);
  field.set(plugin, value);
 }

 private static JSObject baseArgs() {
  JSObject data = new JSObject();
  data.put("session", SESSION);
  data.put("id", TAB_ID);
  return data;
 }

 @Test public void findRepliesCarryTheActiveTicketAndNavigationAndClearDropsLateCallbacks() throws Exception {
  TestCall first = new TestCall("find", baseArgs().put("query", "agent").put("navigation", "2").put("ticket", 41));
  plugin.find(first);
  shadowOf(Looper.getMainLooper()).idle();
  assertNotNull(first.reply);
  assertNull(first.failure);
  assertEquals(List.of("agent"), engine.queries);

  plugin.findResult(tab, 0, 4, true);
  assertEquals(1, findReplies.size());
  JSObject firstReply = findReplies.get(0);
  assertEquals("2", firstReply.getString("navigation"));
  assertEquals(41L, firstReply.getLong("ticket"));
  assertEquals(1, firstReply.getInt("index"));
  assertEquals(4, firstReply.getInt("count"));
  assertTrue(firstReply.getBoolean("done"));

  TestCall next = new TestCall("findNext", baseArgs().put("forward", true));
  plugin.findNext(next);
  shadowOf(Looper.getMainLooper()).idle();
  assertNotNull(next.reply);
  assertEquals(List.of(true), engine.steps);
  plugin.findResult(tab, 1, 4, true);
  assertEquals(41L, findReplies.get(1).getLong("ticket"));
  assertEquals(2, findReplies.get(1).getInt("index"));

  TestCall second = new TestCall("find", baseArgs().put("query", "device").put("navigation", "2").put("ticket", 42));
  plugin.find(second);
  shadowOf(Looper.getMainLooper()).idle();
  assertNotNull(second.reply);
  plugin.findResult(tab, 0, 2, true);
  assertEquals(42L, findReplies.get(2).getLong("ticket"));
  assertEquals("2", findReplies.get(2).getString("navigation"));

  TestCall clear = new TestCall("clearFind", baseArgs());
  plugin.clearFind(clear);
  shadowOf(Looper.getMainLooper()).idle();
  assertNotNull(clear.reply);
  assertEquals(1, engine.clearedMatches);
  assertTrue(findReplies.get(3).getBoolean("cleared"));

  plugin.findResult(tab, 0, 2, true);
  assertEquals(4, findReplies.size());
 }

 @Test public void staleNavigationOrInvalidTicketIsRejectedWithoutOverwritingActiveFind() throws Exception {
  TestCall initial = new TestCall("find", baseArgs().put("query", "agent").put("navigation", "2").put("ticket", 10));
  plugin.find(initial);
  shadowOf(Looper.getMainLooper()).idle();
  assertNotNull(initial.reply);

  JSObject[] invalid = new JSObject[] {
   baseArgs().put("query", "other").put("navigation", "1").put("ticket", 11),
   baseArgs().put("query", "other").put("navigation", "2").put("ticket", 0),
   baseArgs().put("query", "other").put("navigation", "2").put("ticket", -3),
   baseArgs().put("query", "other").put("navigation", "2").put("ticket", 1.5),
   baseArgs().put("query", "other").put("navigation", "2").put("ticket", 9_007_199_254_740_992L),
   baseArgs().put("query", "other").put("ticket", 12),
  };
  for (JSObject args : invalid) {
   TestCall rejected = new TestCall("find", args);
   plugin.find(rejected);
   shadowOf(Looper.getMainLooper()).idle();
   assertNull(rejected.reply);
   assertNotNull(rejected.failure);
  }

  plugin.findResult(tab, 0, 3, true);
  assertEquals(1, findReplies.size());
  assertEquals(10L, findReplies.get(0).getLong("ticket"));
  assertEquals("2", findReplies.get(0).getString("navigation"));

  TestCall emptied = new TestCall("find", baseArgs().put("query", ""));
  plugin.find(emptied);
  shadowOf(Looper.getMainLooper()).idle();
  assertNotNull(emptied.reply);
  assertEquals(1, engine.clearedMatches);

  plugin.findResult(tab, 0, 3, true);
  assertEquals(1, findReplies.size());
  assertFalse(engine.queries.contains("other"));
 }
}
