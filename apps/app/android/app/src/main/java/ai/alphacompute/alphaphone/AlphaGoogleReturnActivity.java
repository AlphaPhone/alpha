// spec/app/inbox/index.md, "The owner authorizes Gmail in Google and Inbox checks access on return"; spec/cloud/index.md, "Each return is on the environment's web origin, at the paths Alpha's App Links open, and a Google connection returns to Alpha's own connect return"
package ai.alphacompute.alphaphone;

import android.app.Activity;
import android.os.Bundle;

/**
 * Translucent, no-history trampoline receiving Alpha's Google connect return: it brings Alpha back to the front,
 * where Inbox checks access again on its own, and closes the browser task the return arrived in. Nothing the link
 * carries is read or kept, since the cloud's account list is what Inbox believes.
 */
public final class AlphaGoogleReturnActivity extends Activity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getIntent().setData(null);
        AlphaBillingReturnActivity.bringPackageToFront(this, getPackageName());
        if (getTaskId() == MainActivity.liveTaskId()) finish();
        else finishAndRemoveTask();
        overridePendingTransition(0, 0);
    }
}
