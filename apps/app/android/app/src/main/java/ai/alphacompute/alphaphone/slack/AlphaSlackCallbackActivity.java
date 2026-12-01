// spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"
package ai.alphacompute.alphaphone.slack;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** The no-history receiver for a browser fallback. It foregrounds only the owner of an accepted return. */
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
  Class<? extends Activity> target = isOpenLink(intent) ? homeForOpenLink() : null;
  if (target == null) {
   Activity owner = AlphaSlackOAuthPlugin.deliverReturn(intent);
   if (owner != null) target = owner.getClass();
  }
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

 private static boolean isOpenLink(Intent intent) {
  if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())
      || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return false;
  Uri uri = intent.getData();
  return uri != null && uri.isHierarchical() && "alphaphone".equals(uri.getScheme())
      && "slack".equals(uri.getEncodedAuthority()) && "/open".equals(uri.getEncodedPath())
      && uri.getEncodedQuery() == null && uri.getEncodedFragment() == null;
 }
}
