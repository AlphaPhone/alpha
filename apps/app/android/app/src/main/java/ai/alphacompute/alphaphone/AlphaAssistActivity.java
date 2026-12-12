package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** An ordinary gesture or tile requests text. Only the separately verified power entry requests voice. */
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
    ai.alphacompute.alphaphone.overlay.AlphaVoiceInteractionService.showOverlay(this, "sense", null, this instanceof AlphaPowerVoiceActivity);
   }
  } finally {
   finish();
  }
 }
}
