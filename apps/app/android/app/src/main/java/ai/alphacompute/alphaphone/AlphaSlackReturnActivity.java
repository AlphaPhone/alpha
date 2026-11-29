// spec/app/slack/auth.md, "OAuth callback verifies the state nonce and exchanges the secret code and PKCE verifier; only user tokens (`UserToken`) are admitted"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.slack.AlphaSlackOAuthPlugin;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;

/**
 * Translucent, no-history trampoline receiving {@code alphaphone://slack/oauth/callback},
 * delivering the validated callback to the live {@link AlphaSlackOAuthPlugin} instance,
 * and returning focus to {@link MainActivity} without relying on singleTask alias intent delivery.
 */
public final class AlphaSlackReturnActivity extends Activity {
 @Override protected void onCreate(Bundle savedInstanceState) {
  super.onCreate(savedInstanceState);
  handleCallback(getIntent());
 }

 @Override protected void onNewIntent(Intent intent) {
  super.onNewIntent(intent);
  handleCallback(intent);
 }

 private void handleCallback(Intent intent) {
  AlphaSlackOAuthPlugin.deliverReturn(intent);
  if (intent != null) {
   intent.setData(null);
   intent.setClipData(null);
   intent.replaceExtras((Bundle) null);
  }
  Intent main = Intent.makeMainActivity(new ComponentName(this, MainActivity.class))
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
  try {
   startActivity(main);
  } catch (RuntimeException ignored) {
  }
  finish();
  overridePendingTransition(0, 0);
 }
}
