package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.net.Uri;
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
 @Test public void callbackActivityScrubsIntentAndReturnsToMainActivity() {
  Intent callback = new Intent(Intent.ACTION_VIEW, Uri.parse("alphaphone://slack/oauth/callback?state=0123456789abcdef0123456789abcdef&code=slack-code-1"));
  AlphaSlackReturnActivity activity = Robolectric.buildActivity(AlphaSlackReturnActivity.class, callback).create().get();
  assertTrue(activity.isFinishing());
  assertNull(activity.getIntent().getData());
  Intent next = Shadows.shadowOf(activity).getNextStartedActivity();
  assertNotNull(next);
  assertEquals(MainActivity.class.getName(), next.getComponent().getClassName());
 }
}
