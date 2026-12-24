// spec/app/messages/index.md, "Story: Start a new message"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;

import android.content.Intent;
import android.net.Uri;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class SmsDraftOpenRequestTest {
 @Test public void aTextLinkOpensItsDraftWithTheTextItCarries() {
  String longText = "a".repeat(1500);
  assertEquals(draft("Review me"), parse(new Intent(Intent.ACTION_SENDTO, Uri.parse("sms:+15555550100?body=Review%20me"))));
  assertEquals(draft("Tom & Ana"), parse(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+15555550100?subject=x&body=Tom%20%26+Ana"))));
  assertEquals(draft(longText), parse(new Intent(Intent.ACTION_SENDTO, Uri.parse("sms:+15555550100?body=" + longText))));
  assertEquals(draft("On my way"), parse(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:+15555550100")).putExtra("sms_body", "On my way")));
 }

 private static SmsDraftOpenRequest.Draft draft(String body) {
  return new SmsDraftOpenRequest.Draft(List.of("+15555550100"), body);
 }

 private static SmsDraftOpenRequest.Draft parse(Intent intent) {
  return SmsDraftOpenRequest.parse(intent, Intent.ACTION_SENDTO);
 }
}
