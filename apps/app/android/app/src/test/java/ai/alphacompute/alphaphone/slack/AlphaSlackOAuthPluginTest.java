// spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"; spec/app/slack/index.md, "When Slack hands its sign-in to Slack's own app, the launcher opens the waiting consent again once"
package ai.alphacompute.alphaphone.slack;

import java.lang.ref.Reference;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Looper;
import androidx.activity.ComponentActivity;
import androidx.browser.auth.AuthTabIntent;
import androidx.browser.customtabs.CustomTabsService;
import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

/** Verifies AlphaSlackOAuthPlugin URI validation and Chrome Custom Tabs intent selection. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public class AlphaSlackOAuthPluginTest {
 private static final String STATE = "0123456789abcdef0123456789abcdef";
 private static final String AGENT_STATE = "Q2xhdWRlIHNpZ25zIGluIHRvIFNsYWNrIG9uIGFn_-x";
 private static final String LAUNCHER = "/oauth/callback";
 private static final String STANDALONE = "/oauth/standalone";

 private static final class TestCall extends PluginCall {
  JSObject answer;
  String failure;
  int settlements;

  TestCall() { this(new JSObject()); }
  TestCall(JSObject data) { super(null, "AlphaSlackOAuth", "test", "authorize", data); }

  @Override public void resolve(JSObject value) { answer = value; settlements++; }
  @Override public void resolve() { settlements++; }
  @Override public void reject(String reason) { failure = reason; settlements++; }
 }

 private static Intent returned(String path, String state, String outcome) {
  return new Intent(Intent.ACTION_VIEW, Uri.parse("alphaphone://slack" + path + "?state=" + state + "&" + outcome));
 }

 private static Uri authorization(String state) { return Uri.parse("https://slack.com/oauth/v2/authorize?state=" + state); }

 @Test public void authorizeUriValidatorAcceptsPkceUserUrlAndRejectsUnsafeUrls() {
  Uri valid = Uri.parse("https://slack.com/oauth/v2/authorize?client_id=123.456&user_scope=channels:read&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fcallback&code_challenge=abc&code_challenge_method=S256&state=" + STATE);
  assertTrue(AlphaSlackOAuthPlugin.isValidAuthorizeUri(valid, "/oauth/callback"));

  Uri agentState = Uri.parse("https://slack.com/oauth/v2/authorize?client_id=123.456&user_scope=channels:read&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fcallback&code_challenge=abc&code_challenge_method=S256&state=" + AGENT_STATE);
  assertTrue(AlphaSlackOAuthPlugin.isValidAuthorizeUri(agentState, "/oauth/callback"));

  Uri botScope = Uri.parse("https://slack.com/oauth/v2/authorize?client_id=123.456&scope=chat:write&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fcallback&code_challenge=abc&code_challenge_method=S256&state=" + STATE);
  assertFalse(AlphaSlackOAuthPlugin.isValidAuthorizeUri(botScope, "/oauth/callback"));

  Uri wrongHost = Uri.parse("https://evil.example/oauth/v2/authorize?client_id=123.456&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fcallback&code_challenge=abc&code_challenge_method=S256&state=" + STATE);
  assertFalse(AlphaSlackOAuthPlugin.isValidAuthorizeUri(wrongHost, "/oauth/callback"));

  Uri insecure = Uri.parse("http://slack.com/oauth/v2/authorize?client_id=123.456&redirect_uri=alphaphone%3A%2F%2Fslack%2Foauth%2Fcallback&code_challenge=abc&code_challenge_method=S256&state=" + STATE);
  assertFalse(AlphaSlackOAuthPlugin.isValidAuthorizeUri(insecure, "/oauth/callback"));
 }

 @Test public void authBrowserIntentPrefersCustomTabsAndFallsBackToActionView() {
  PackageManager pm = RuntimeEnvironment.getApplication().getPackageManager();
  Uri target = Uri.parse("https://slack.com/oauth/v2/authorize?state=" + STATE);

  Intent fallback = AlphaSlackOAuthPlugin.buildAuthBrowserIntent(pm, target);
  assertEquals(Intent.ACTION_VIEW, fallback.getAction());
  assertTrue(fallback.hasCategory(Intent.CATEGORY_BROWSABLE));
  assertNull(fallback.getPackage());
  assertFalse(fallback.hasExtra("android.support.customtabs.extra.SESSION"));

  ShadowPackageManager shadowPm = Shadows.shadowOf(pm);
  ComponentName chromeService = new ComponentName("com.android.chrome", "org.chromium.chrome.browser.customtabs.CustomTabsConnectionService");
  shadowPm.addServiceIfNotPresent(chromeService);
  shadowPm.addIntentFilterForService(chromeService, new IntentFilter("android.support.customtabs.action.CustomTabsService"));

  Intent customTab = AlphaSlackOAuthPlugin.buildAuthBrowserIntent(pm, target);
  assertEquals("com.android.chrome", customTab.getPackage());
  assertTrue(customTab.hasExtra("android.support.customtabs.extra.SESSION"));
 }

 @Test public void anOlderBrowserReturnsOnlyToTheMatchingPendingOwner() {
  try (var owner = Robolectric.buildActivity(ComponentActivity.class).setup()) {
   var activity = owner.get();
   var plugin = new AlphaSlackOAuthPlugin();
   var call = new TestCall();
   plugin.launchConsent(call, activity, authorization(STATE), STANDALONE);
   expectFallbackBrowser(activity);

   for (Intent invalid : new Intent[] {
       returned(LAUNCHER, STATE, "code=sample"), returned(STANDALONE, AGENT_STATE, "code=sample"),
       returned(STANDALONE, STATE, "state=" + STATE + "&code=sample"),
       returned(STANDALONE, STATE, "code=sample&code=other"), returned(STANDALONE, STATE, "code="),
       returned(STANDALONE, STATE, "code=sample&error=denied"),
       returned(STANDALONE, STATE, "code=sample").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) }) {
    AlphaSlackCallbackActivity carrier = Robolectric.buildActivity(AlphaSlackCallbackActivity.class, invalid).create().get();
    assertTrue(carrier.isFinishing());
    assertNull(carrier.getIntent().getData());
    assertNull(Shadows.shadowOf(carrier).getNextStartedActivity());
   }
   var wrongCancel = new TestCall(new JSObject().put("state", AGENT_STATE));
   plugin.cancel(wrongCancel);
   Shadows.shadowOf(Looper.getMainLooper()).idle();
   assertEquals(1, wrongCancel.settlements);
   assertNull(wrongCancel.failure);
   assertEquals(0, call.settlements);

   Intent callback = returned(STANDALONE, STATE, "code=sample");
   AlphaSlackCallbackActivity carrier = Robolectric.buildActivity(AlphaSlackCallbackActivity.class, callback).create().get();
   Intent front = Shadows.shadowOf(carrier).getNextStartedActivity();
   assertNotNull(front);
   assertEquals(activity.getComponentName(), front.getComponent());
   assertNull(front.getData());
   assertEquals("sample", call.answer.getString("code"));
   assertNull(AlphaSlackOAuthPlugin.deliverReturn(returned(STANDALONE, STATE, "code=sample")));
   assertEquals(1, call.settlements);

   var abandoned = new TestCall();
   plugin.launchConsent(abandoned, activity, authorization(AGENT_STATE), STANDALONE);
   expectFallbackBrowser(activity);
   var cancel = new TestCall(new JSObject().put("state", AGENT_STATE));
   plugin.cancel(cancel);
   Shadows.shadowOf(Looper.getMainLooper()).idle();
   assertEquals(1, cancel.settlements);
   assertNull(cancel.failure);
   assertEquals("Slack authorization canceled", abandoned.failure);
   AlphaSlackCallbackActivity late = Robolectric.buildActivity(AlphaSlackCallbackActivity.class,
       returned(STANDALONE, AGENT_STATE, "code=sample")).create().get();
   assertTrue(late.isFinishing());
   assertNull(Shadows.shadowOf(late).getNextStartedActivity());
   assertEquals(1, abandoned.settlements);
  }
 }

 @Test public void slacksHandoffToItsOwnAppReopensTheWaitingConsentOnce() {
  try (var owner = Robolectric.buildActivity(ComponentActivity.class).setup()) {
   var activity = owner.get();
   var plugin = new AlphaSlackOAuthPlugin();
   var call = new TestCall();
   plugin.launchConsent(call, activity, authorization(STATE), STANDALONE);
   assertEquals(authorization(STATE), expectFallbackBrowser(activity).getData());

   AlphaSlackCallbackActivity handoff = Robolectric.buildActivity(AlphaSlackCallbackActivity.class, handoff()).create().get();
   assertTrue(handoff.isFinishing());
   assertNull(handoff.getIntent().getData());
   assertNull(Shadows.shadowOf(handoff).getNextStartedActivity());
   assertEquals(authorization(STATE), expectFallbackBrowser(activity).getData());
   assertEquals(0, call.settlements);

   AlphaSlackCallbackActivity again = Robolectric.buildActivity(AlphaSlackCallbackActivity.class, handoff()).create().get();
   assertTrue(again.isFinishing());
   assertNull(Shadows.shadowOf(again).getNextStartedActivity());
   assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
   assertEquals(0, call.settlements);

   AlphaSlackCallbackActivity carrier = Robolectric.buildActivity(AlphaSlackCallbackActivity.class,
       returned(STANDALONE, STATE, "code=sample")).create().get();
   assertEquals(activity.getComponentName(), Shadows.shadowOf(carrier).getNextStartedActivity().getComponent());
   assertEquals("sample", call.answer.getString("code"));
   assertEquals(1, call.settlements);
   Reference.reachabilityFence(plugin);
  }
 }

 private static Intent handoff() {
  return new Intent(Intent.ACTION_VIEW, Uri.parse("slack://T0123456789/magic-login/sample"));
 }

 private static Intent expectFallbackBrowser(ComponentActivity activity) {
  var shadow = Shadows.shadowOf(activity);
  var result = shadow.getNextStartedActivityForResult();
  var view = shadow.getNextStartedActivity();
  assertNotNull(result);
  assertNotNull(view);
  assertEquals(Intent.ACTION_VIEW, view.getAction());
  assertEquals(view.getData(), result.intent.getData());
  assertEquals(-1, result.requestCode);
  return view;
 }

 @Test public void authTabResultsAreBoundToTheOpeningAndSettleAtMostOnce() {
  PackageManager pm = RuntimeEnvironment.getApplication().getPackageManager();
  ShadowPackageManager shadowPm = Shadows.shadowOf(pm);
  ComponentName service = new ComponentName("com.android.chrome", "ChromeCustomTabsService");
  shadowPm.addServiceIfNotPresent(service);
  IntentFilter filter = new IntentFilter("android.support.customtabs.action.CustomTabsService");
  filter.addCategory(CustomTabsService.CATEGORY_AUTH_TAB);
  shadowPm.addIntentFilterForService(service, filter);

  try (var owner = Robolectric.buildActivity(ComponentActivity.class).setup()) {
   var activity = owner.get();
   var shadow = Shadows.shadowOf(activity);
   var registry = activity.getActivityResultRegistry();
   var plugin = new AlphaSlackOAuthPlugin();

   var previous = new TestCall();
   plugin.launchConsent(previous, activity, authorization(STATE), LAUNCHER);
   var first = shadow.getNextStartedActivityForResult();
   assertNotNull(first);
   assertEquals("com.android.chrome", first.intent.getPackage());
   assertEquals("alphaphone", first.intent.getStringExtra(AuthTabIntent.EXTRA_REDIRECT_SCHEME));

   var current = new TestCall();
   plugin.launchConsent(current, activity, authorization(AGENT_STATE), LAUNCHER);
   var second = shadow.getNextStartedActivityForResult();
   assertNotNull(second);
   assertEquals("Slack authorization superseded", previous.failure);
   Intent stale = returned(LAUNCHER, STATE, "code=retired");
   assertTrue(registry.dispatchResult(first.requestCode, AuthTabIntent.RESULT_OK, stale));
   assertNull(stale.getData());
   assertEquals(1, previous.settlements);
   assertEquals(0, current.settlements);

   Intent good = returned(LAUNCHER, AGENT_STATE, "code=sample");
   assertTrue(registry.dispatchResult(second.requestCode, AuthTabIntent.RESULT_OK, good));
   assertNull(good.getData());
   assertEquals("sample", current.answer.getString("code"));
   assertNull(AlphaSlackOAuthPlugin.deliverReturn(returned(LAUNCHER, AGENT_STATE, "code=sample")));
   assertEquals(1, current.settlements);

   var closed = new TestCall();
   plugin.launchConsent(closed, activity, authorization(STATE), LAUNCHER);
   var third = shadow.getNextStartedActivityForResult();
   assertTrue(registry.dispatchResult(third.requestCode, AuthTabIntent.RESULT_CANCELED, null));
   assertEquals("Slack authorization closed", closed.failure);
   assertNull(AlphaSlackOAuthPlugin.deliverReturn(returned(LAUNCHER, STATE, "code=sample")));

   var invalidResult = new TestCall();
   plugin.launchConsent(invalidResult, activity, authorization(STATE), LAUNCHER);
   var invalidTab = shadow.getNextStartedActivityForResult();
   Intent wrongRoute = returned(STANDALONE, STATE, "code=sample");
   assertTrue(registry.dispatchResult(invalidTab.requestCode, AuthTabIntent.RESULT_OK, wrongRoute));
   assertNull(wrongRoute.getData());
   assertEquals("Slack authorization returned an invalid result", invalidResult.failure);

   var directlyReturned = new TestCall();
   plugin.launchConsent(directlyReturned, activity, authorization(AGENT_STATE), LAUNCHER);
   var fourth = shadow.getNextStartedActivityForResult();
   assertEquals(activity, AlphaSlackOAuthPlugin.deliverReturn(returned(LAUNCHER, AGENT_STATE, "error=access_denied")));
   assertTrue(registry.dispatchResult(fourth.requestCode, AuthTabIntent.RESULT_CANCELED, null));
   assertEquals("access_denied", directlyReturned.answer.getString("error"));
   assertEquals(1, directlyReturned.settlements);
  }
 }
}
