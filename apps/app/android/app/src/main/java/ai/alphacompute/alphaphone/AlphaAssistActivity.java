package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** The image's text Ask Alpha entry. Android owns the invoking task. */
public class AlphaAssistActivity extends Activity {
 boolean admittedCaller() { return true; }

 static boolean unlocked(Context context) {
  return AlphaIpcContract.isInteractiveAndUnlocked(context);
 }

 @Override protected void onCreate(Bundle state) {
  super.onCreate(state);
  try {
   Intent incoming = getIntent();
   if (state == null && incoming != null && Intent.ACTION_ASSIST.equals(incoming.getAction())
     && AlphaImageCapability.verified(this) && AlphaSenseAdmission.available(this) && unlocked(this) && admittedCaller()) {
    if (!ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService.showActiveOverlay(this, "sense", null, true)) {
     MainActivity.openTextAsk(this);
    }
   }
  } finally {
   finish();
  }
 }
}
