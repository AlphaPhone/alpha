// spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"; spec/app/slack/index.md, "When Slack hands its sign-in to Slack's own app, the launcher opens the waiting consent again once"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.slack.AlphaSlackCallbackActivity;
import android.content.Intent;
import android.net.Uri;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** Verifies AlphaSlackReturnActivity scrubs callback URIs and returns focus to MainActivity. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public class AlphaSlackReturnActivityTest {
 @Test public void aCallbackWithoutAnOpeningIsScrubbedWithoutForegroundingAlpha() {
  Intent callback = new Intent(Intent.ACTION_VIEW, Uri.parse("alphaphone://slack/oauth/callback?state=0123456789abcdef0123456789abcdef&code=slack-code-1"));
  callback.putExtra("ignored", "value");
  AlphaSlackReturnActivity activity = Robolectric.buildActivity(AlphaSlackReturnActivity.class, callback).create().get();
  assertTrue(activity.isFinishing());
  assertNull(activity.getIntent().getData());
  assertNull(activity.getIntent().getExtras());
  assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
 }

 @Test public void onlyTheLauncherOpenLinkOrASlackHandoffCanForegroundWithoutConsent() {
  Intent open = new Intent(Intent.ACTION_VIEW, Uri.parse("alphaphone://slack/open"));
  AlphaSlackReturnActivity launcher = Robolectric.buildActivity(AlphaSlackReturnActivity.class, new Intent(open)).create().get();
  Intent next = Shadows.shadowOf(launcher).getNextStartedActivity();
  assertNotNull(next);
  assertEquals(MainActivity.class.getName(), next.getComponent().getClassName());
  assertNull(next.getData());
  assertNull(next.getExtras());

  AlphaSlackReturnActivity handoff = Robolectric.buildActivity(AlphaSlackReturnActivity.class,
      new Intent(Intent.ACTION_VIEW, Uri.parse("slack://T0123456789/magic-login/sample"))).create().get();
  assertNull(handoff.getIntent().getData());
  Intent opened = Shadows.shadowOf(handoff).getNextStartedActivity();
  assertEquals(MainActivity.class.getName(), opened.getComponent().getClassName());
  assertNull(opened.getData());

  for (String address : List.of("alphaphone://slack/open?state=sample", "alphaphone://slack/open#fragment",
      "alphaphone://other/open", "https://slack/open")) {
   Intent refused = new Intent(Intent.ACTION_VIEW, Uri.parse(address));
   AlphaSlackReturnActivity activity = Robolectric.buildActivity(AlphaSlackReturnActivity.class, refused).create().get();
   assertTrue(activity.isFinishing());
   assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
  }

  AlphaSlackCallbackActivity callback = Robolectric.buildActivity(AlphaSlackCallbackActivity.class, open).create().get();
  assertTrue(callback.isFinishing());
  assertNull(Shadows.shadowOf(callback).getNextStartedActivity());
 }
}
