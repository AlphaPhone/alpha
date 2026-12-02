// spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.slack.AlphaSlackCallbackActivity;
import android.app.Activity;

/** The launcher can also be opened with the credential-free link on the hosted Slack help page. */
public final class AlphaSlackReturnActivity extends AlphaSlackCallbackActivity {
 @Override protected Class<? extends Activity> homeForOpenLink() { return MainActivity.class; }
}
