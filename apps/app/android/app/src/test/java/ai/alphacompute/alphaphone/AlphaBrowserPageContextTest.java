// spec/app/browser/reading.md, "A question asked while Browser is the open screen reads the tab in front once, only when it is a normal tab whose HTTPS page has committed and Browser page for Alpha is on"; spec/app/browser/reading.md, "A read shares up to 6,000 characters with the address and title, labels text reported by page scripts as unverified, and shares only the address and title when unreadable"; spec/app/browser/reading.md, "A page that may hold a password, a payment or a code hands over nothing, nor does a read that failed or came too late"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.alphaphone.browser.AlphaBottomSheet;
import ai.alphacompute.alphaphone.browser.AlphaPageContext;
import ai.alphacompute.alphaphone.browser.AlphaReviewedReading;
import ai.alphacompute.alphaphone.browser.SiteSearch;
import ai.eliza.plugins.browsersurface.BrowserPageReading;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.os.Looper;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowDialog;

/**
 * Verifies bounded isolated-world readiness and empty-capture retries in
 * {@link AlphaBrowserPlugin#readPageContext}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public final class AlphaBrowserPageContextTest {
 private static final String SESSION = "session-1";
 private static final String TAB_ID = "tab-1";
 private static final String PAGE_URL = "https://news.example/article";

 static final class Engine extends WebView {
  String shown = PAGE_URL;
  String pageTitle = "Loading";
  final Queue<String> scriptedEvaluations = new ArrayDeque<>();
  int evaluateCalls;
  Engine(Context context) { super(context); }
  @Override public String getUrl() { return shown; }
  @Override public String getTitle() { return pageTitle; }
  @Override public void evaluateJavascript(String script, ValueCallback<String> callback) {
   evaluateCalls++;
   if (callback != null && !scriptedEvaluations.isEmpty()) {
    String next = scriptedEvaluations.poll();
    callback.onReceiveValue("__NULL__".equals(next) ? null : next);
   }
  }
 }

 static final class TestCall extends PluginCall {
  JSObject answer;
  String failure;
  String code;
  int settlements;

  TestCall(JSObject data) { super(null, "AlphaBrowser", "test", "pageContext", data); }
  @Override public void resolve(JSObject value) { answer = value; settlements++; }
  @Override public void resolve() { settlements++; }
  @Override public void reject(String reason) { failure = reason; settlements++; }
  @Override public void reject(String reason, String errorCode) { failure = reason; code = errorCode; settlements++; }
  @Override public void reject(String reason, String errorCode, Exception ex, JSObject data) { failure = reason; code = errorCode; settlements++; }
 }

 static final class FakeWorld implements AlphaBrowserPlugin.PageWorld {
  boolean available = true;
  boolean ready = true;
  int readyChecks;
  int evaluateCalls;
  int readyOnCheck = 1;
  final Queue<String> scriptedResults = new ArrayDeque<>();
  final Queue<Boolean> scriptedFailures = new ArrayDeque<>();
  Runnable onEvaluate;

  @Override public boolean available() { return available; }
  @Override public boolean isolated() { return true; }
  @Override public boolean ready() {
   readyChecks++;
   return ready && readyChecks >= readyOnCheck;
  }
  @Override public void evaluate(String script, Consumer<String> result, Runnable failure) {
   evaluateCalls++;
   if (onEvaluate != null) onEvaluate.run();
   if (!scriptedFailures.isEmpty() && Boolean.TRUE.equals(scriptedFailures.poll())) {
    failure.run();
    return;
   }
   String next = scriptedResults.poll();
   if (next != null) result.accept(next);
  }
 }

 private AlphaBrowserPlugin plugin;
 private AlphaBrowserPlugin.Tab tab;
 private Engine engine;

 @Before public void openCommittedTab() throws Exception {
  plugin = new AlphaBrowserPlugin();
  Context context = RuntimeEnvironment.getApplication();
  engine = new Engine(context);
  tab = new AlphaBrowserPlugin.Tab();
  tab.id = TAB_ID;
  tab.web = engine;
  tab.url = PAGE_URL;
  tab.committed = true;
  tab.loading = false;
  tab.error = "";
  tab.navigation = 7L;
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

 private TestCall pageContextCall() {
  JSObject data = new JSObject();
  data.put("session", SESSION);
  data.put("id", TAB_ID);
  data.put("url", PAGE_URL);
  data.put("navigation", String.valueOf(tab.navigation));
  return new TestCall(data);
 }

 private static void advanceMs(long millis) {
  shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));
 }

 @Test public void unavailableReadingWorldResolvesUnreadableImmediatelyWithoutRetrying() {
  FakeWorld world = new FakeWorld();
  world.available = false;
  world.ready = false;
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);

  assertEquals(1, call.settlements);
  assertNull(call.failure);
  assertNotNull(call.answer);
  assertEquals(AlphaPageContext.UNREADABLE, call.answer.getString("withheld"));
  assertEquals(PAGE_URL, call.answer.getString("url"));
  assertEquals("Loading", call.answer.getString("title"));
  assertEquals(0, world.evaluateCalls);
  assertEquals(0, world.readyChecks);
 }

 @Test public void transientUnreadyWorldRetriesWithinDeadlineAndReturnsVisibleText() {
  FakeWorld world = new FakeWorld();
  world.readyOnCheck = 3;
  world.scriptedResults.add("{\"text\":\"Hydrated headline\",\"truncated\":false}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);
  assertEquals(0, call.settlements);
  assertEquals(0, world.evaluateCalls);

  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(0, call.settlements);
  assertEquals(0, world.evaluateCalls);

  engine.pageTitle = "Breaking News";
  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(1, call.settlements);
  assertNull(call.failure);
  assertNotNull(call.answer);
  assertEquals("Hydrated headline", call.answer.getString("text"));
  assertFalse(call.answer.has("pageWorld"));
  assertEquals(PAGE_URL, call.answer.getString("url"));
  assertEquals("Breaking News", call.answer.getString("title"));
  assertFalse(call.answer.has("withheld"));
  assertEquals(1, world.evaluateCalls);

  advanceMs(AlphaPageContext.READ_DEADLINE_MS);
  assertEquals(1, call.settlements);
 }

 @Test public void transientEmptyCaptureRetriesUntilHydratedContentAppears() {
  FakeWorld world = new FakeWorld();
  world.scriptedResults.add("{\"text\":\"\",\"truncated\":false}");
  world.scriptedResults.add("{\"text\":\"   \\n\\t \",\"truncated\":false}");
  world.scriptedResults.add("{\"text\":\"Loaded article body\",\"truncated\":false}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);
  assertEquals(0, call.settlements);
  assertEquals(1, world.evaluateCalls);

  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(0, call.settlements);
  assertEquals(2, world.evaluateCalls);

  engine.pageTitle = "Article Ready";
  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(1, call.settlements);
  assertEquals(3, world.evaluateCalls);
  assertNotNull(call.answer);
  assertEquals("Loaded article body", call.answer.getString("text"));
  assertEquals("Article Ready", call.answer.getString("title"));
  assertFalse(call.answer.has("withheld"));

  advanceMs(AlphaPageContext.READ_DEADLINE_MS);
  assertEquals(1, call.settlements);
 }

 @Test public void persistentEmptyCaptureResolvesUnreadableAtDeadlineAndNeverReturnsEmptyText() {
  FakeWorld world = new FakeWorld();
  for (int i = 0; i < 12; i++) world.scriptedResults.add("{\"text\":\"\",\"truncated\":false}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);
  assertEquals(0, call.settlements);

  advanceMs(AlphaPageContext.READ_DEADLINE_MS + AlphaPageContext.READ_RETRY_MS);
  assertEquals(1, call.settlements);
  assertNull(call.failure);
  assertNotNull(call.answer);
  assertEquals(AlphaPageContext.UNREADABLE, call.answer.getString("withheld"));
  assertFalse(call.answer.has("text"));
  assertEquals(PAGE_URL, call.answer.getString("url"));
  assertTrue(world.evaluateCalls >= 2);
 }

 @Test public void sensitivePageResolvesImmediatelyWithOriginOnlyAndNeverRetries() {
  FakeWorld world = new FakeWorld();
  world.scriptedResults.add("{\"withheld\":\"sensitive-page\"}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);

  assertEquals(1, call.settlements);
  assertEquals(1, world.evaluateCalls);
  assertNotNull(call.answer);
  assertEquals(AlphaPageContext.SENSITIVE_PAGE, call.answer.getString("withheld"));
  assertEquals("https://news.example", call.answer.getString("url"));

  advanceMs(AlphaPageContext.READ_DEADLINE_MS);
  assertEquals(1, call.settlements);
  assertEquals(1, world.evaluateCalls);
 }

 @Test public void explicitUnreadableResultDoesNotRetry() {
  FakeWorld world = new FakeWorld();
  world.scriptedResults.add("{\"withheld\":\"unreadable\"}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);

  assertEquals(1, call.settlements);
  assertEquals(1, world.evaluateCalls);
  assertNotNull(call.answer);
  assertEquals(AlphaPageContext.UNREADABLE, call.answer.getString("withheld"));
  assertEquals(PAGE_URL, call.answer.getString("url"));

  advanceMs(AlphaPageContext.READ_DEADLINE_MS);
  assertEquals(1, call.settlements);
  assertEquals(1, world.evaluateCalls);
 }

 @Test public void navigationDuringRetryRejectsPageChangedAndDropsPendingReads() {
  FakeWorld world = new FakeWorld();
  world.scriptedResults.add("{\"text\":\"\",\"truncated\":false}");
  world.scriptedResults.add("{\"text\":\"Stale content\",\"truncated\":false}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, world);
  assertEquals(0, call.settlements);
  assertEquals(1, world.evaluateCalls);

  tab.url = "https://other.example/";
  engine.shown = "https://other.example/";
  tab.navigation = 8L;

  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(1, call.settlements);
  assertNull(call.answer);
  assertEquals("page-changed", call.code);
  assertEquals(1, world.evaluateCalls);

  advanceMs(AlphaPageContext.READ_DEADLINE_MS);
  assertEquals(1, call.settlements);
 }

 @Test public void transientEvaluateFailureRetriesAndEmptyTextWithLinksIsAcceptedImmediately() throws Exception {
  FakeWorld retrying = new FakeWorld();
  retrying.scriptedFailures.add(true);
  retrying.scriptedFailures.add(false);
  retrying.scriptedResults.add("{\"text\":\"Recovered text\",\"truncated\":false}");
  TestCall retryCall = pageContextCall();

  plugin.readPageContext(retryCall, retrying);
  assertEquals(0, retryCall.settlements);
  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(1, retryCall.settlements);
  assertEquals("Recovered text", retryCall.answer.getString("text"));
  assertEquals(2, retrying.evaluateCalls);

  FakeWorld linksOnly = new FakeWorld();
  linksOnly.scriptedResults.add("{\"text\":\"\",\"truncated\":false,\"links\":[{\"text\":\"Read story\",\"url\":\"https://news.example/story\"}]}");
  TestCall linksCall = pageContextCall();

  plugin.readPageContext(linksCall, linksOnly);
  assertEquals(1, linksCall.settlements);
  assertEquals(1, linksOnly.evaluateCalls);
  assertFalse(linksCall.answer.has("withheld"));
  assertEquals(1, linksCall.answer.getJSONArray("links").length());
 }

 @Test public void pageWorldFallbackRetriesNullEvaluationAndRecovers() throws Exception {
  engine.scriptedEvaluations.add("null");
  engine.scriptedEvaluations.add("__NULL__");
  engine.scriptedEvaluations.add("{\"text\":\"Recovered via page world\",\"truncated\":false}");
  TestCall call = pageContextCall();

  plugin.readPageContext(call, AlphaBrowserPlugin.PageWorld.of(null, engine));
  assertEquals(0, call.settlements);
  assertEquals(1, engine.evaluateCalls);

  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(0, call.settlements);
  assertEquals(2, engine.evaluateCalls);

  advanceMs(AlphaPageContext.READ_RETRY_MS);
  assertEquals(1, call.settlements);
  assertNull(call.failure);
  assertNotNull(call.answer);
  assertEquals("Recovered via page world", call.answer.getString("text"));
  assertTrue(call.answer.getBoolean("pageWorld"));
  assertFalse(call.answer.has("withheld"));
 }

 @Test public void reviewedReadingFallsBackToPageWorldWhenIsolatedWorldIsUnavailable() throws Exception {
  try (var controller = Robolectric.buildActivity(Activity.class).setup()) {
   Activity activity = controller.get();
   Engine page = new Engine(activity);
   page.shown = PAGE_URL;
   page.scriptedEvaluations.add("{\"text\":\"Reviewed excerpt from page world\",\"truncated\":false}");
   AlphaReviewedReading reviewed = new AlphaReviewedReading(activity, ignored -> {}, false);
   TestCall askCall = new TestCall(new JSObject());

   reviewed.reviewQuestion(askCall, TAB_ID, page, null, () -> true);
   assertEquals(0, askCall.settlements);
   Dialog dialog = ShadowDialog.getLatestDialog();
   assertTrue(dialog instanceof AlphaBottomSheet);
   ((AlphaBottomSheet) dialog).getPositiveButton().performClick();
   shadowOf(Looper.getMainLooper()).idle();

   assertEquals(1, askCall.settlements);
   assertNull(askCall.failure);
   assertNotNull(askCall.answer);
   assertEquals("Reviewed excerpt from page world", askCall.answer.getString("text"));

   page.scriptedEvaluations.add("{\"text\":\"Dismissed excerpt\",\"truncated\":false}");
   TestCall cancelledCall = new TestCall(new JSObject());
   reviewed.reviewQuestion(cancelledCall, TAB_ID, page, null, () -> true);
   Dialog cancelDialog = ShadowDialog.getLatestDialog();
   assertTrue(cancelDialog instanceof AlphaBottomSheet);
   ((AlphaBottomSheet) cancelDialog).getNegativeButton().performClick();
   shadowOf(Looper.getMainLooper()).idle();
   assertEquals(1, cancelledCall.settlements);
   assertEquals(AlphaReviewedReading.READING_CANCELLED, cancelledCall.code);

   page.shown = "https://accounts.google.com/signin";
   int callsBeforeSensitive = page.evaluateCalls;
   TestCall sensitiveCall = new TestCall(new JSObject());
   reviewed.reviewQuestion(sensitiveCall, TAB_ID, page, null, () -> true);
   assertEquals(1, sensitiveCall.settlements);
   assertEquals(BrowserPageReading.SENSITIVE_PAGE, sensitiveCall.code);
   assertEquals(callsBeforeSensitive, page.evaluateCalls);
  }
 }

 @Test public void searchSiteEnforcesPageGuardSensitivityAndVisibleTextInputFilters() throws Exception {
  String generated = SiteSearch.script("felines");
  assertTrue(generated.contains("input[type=password]"));
  assertTrue(generated.contains("getComputedStyle"));
  assertTrue(generated.contains("textTypes"));
  assertTrue(generated.contains("[data-secret]"));
  assertTrue(generated.contains("not\\u0028\\u005btype\\u003dsubmit\\u005d\\u0029"));

  JSObject staleNav = new JSObject();
  staleNav.put("session", SESSION);
  staleNav.put("id", TAB_ID);
  staleNav.put("query", "felines");
  staleNav.put("url", PAGE_URL);
  staleNav.put("navigation", "999");
  TestCall staleCall = new TestCall(staleNav);
  plugin.runSearchSite(staleCall);
  assertEquals(1, staleCall.settlements);
  assertEquals("page-changed", staleCall.code);
  assertEquals(0, engine.evaluateCalls);

  tab.url = "https://accounts.google.com/signin";
  JSObject sensitive = new JSObject();
  sensitive.put("session", SESSION);
  sensitive.put("id", TAB_ID);
  sensitive.put("query", "felines");
  sensitive.put("url", tab.url);
  sensitive.put("navigation", String.valueOf(tab.navigation));
  TestCall sensitiveCall = new TestCall(sensitive);
  plugin.runSearchSite(sensitiveCall);
  assertEquals(1, sensitiveCall.settlements);
  assertEquals("sensitive-page", sensitiveCall.code);
  assertEquals(0, engine.evaluateCalls);

  tab.url = PAGE_URL;
  engine.scriptedEvaluations.add("\"submitted\"");
  JSObject valid = new JSObject();
  valid.put("session", SESSION);
  valid.put("id", TAB_ID);
  valid.put("query", "felines");
  valid.put("url", PAGE_URL);
  valid.put("navigation", String.valueOf(tab.navigation));
  TestCall okCall = new TestCall(valid);
  plugin.runSearchSite(okCall);
  assertEquals(1, okCall.settlements);
  assertNull(okCall.failure);
  assertNotNull(okCall.answer);
  assertTrue(okCall.answer.getBoolean("submitted"));
  assertTrue(okCall.answer.getBoolean("ready"));
  assertEquals(1, engine.evaluateCalls);
 }
}
