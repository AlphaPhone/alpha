// spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"; spec/app/slack/index.md, "When Slack hands its sign-in to Slack's own app, the launcher opens the waiting consent again once"
package ai.alphacompute.alphaphone.slack;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** The no-history receiver for a browser fallback. It foregrounds only the owner of an accepted return, and reopens a waiting consent that Slack handed to its own app. */
public class AlphaSlackCallbackActivity extends Activity {
 @Override protected void onCreate(Bundle savedInstanceState) {
  super.onCreate(savedInstanceState);
  handle(getIntent());
 }

 @Override protected void onNewIntent(Intent intent) {
  super.onNewIntent(intent);
  handle(intent);
 }

 /** A package with an explicit, credential-free launcher link can name its home activity here. */
 protected Class<? extends Activity> homeForOpenLink() { return null; }

 private void handle(Intent intent) {
  Class<? extends Activity> target = destination(intent);
  AlphaSlackOAuthPlugin.scrub(intent);
  if (target != null) {
   Intent foreground = Intent.makeMainActivity(new ComponentName(this, target))
       .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
   try {
    startActivity(foreground);
   } catch (RuntimeException ignored) {
   }
  }
  finish();
  overridePendingTransition(0, 0);
 }

 private Class<? extends Activity> destination(Intent intent) {
  if (isOpenLink(intent)) return homeForOpenLink();
  if (isHandoff(intent)) return AlphaSlackOAuthPlugin.reopenAfterHandoff() ? null : homeForOpenLink();
  Activity owner = AlphaSlackOAuthPlugin.deliverReturn(intent);
  return owner == null ? null : owner.getClass();
 }

 private static boolean isHandoff(Intent intent) {
  return intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
      && (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
      && intent.getData() != null && "slack".equals(intent.getData().getScheme());
 }

 private static boolean isOpenLink(Intent intent) {
  if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())
      || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false;
  Uri uri = intent.getData();
  return uri != null && uri.isHierarchical() && "alphaphone".equals(uri.getScheme())
      && "slack".equals(uri.getEncodedAuthority()) && "/open".equals(uri.getEncodedPath())
      && uri.getEncodedQuery() == null && uri.getEncodedFragment() == null;
 }
}
