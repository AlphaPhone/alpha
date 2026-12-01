package ai.alphacompute.alphaphone.slack;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import org.junit.Test;
import org.junit.runner.RunWith;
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
}
