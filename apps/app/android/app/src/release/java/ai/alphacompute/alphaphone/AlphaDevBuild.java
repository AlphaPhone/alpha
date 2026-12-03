package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.PayloadCheck;
import android.content.Context;
import com.getcapacitor.CapConfig;
import com.getcapacitor.ServerPath;

/** The release build takes nothing pushed to the phone: it serves the APK's own page with its own configuration and starts the APK's own agent. */
final class AlphaDevBuild {
 private AlphaDevBuild() {}

 /** No server path, so the bridge serves the APK's page. */
 static ServerPath page(Context context) {
  return null;
 }

 /** No configuration, so the bridge reads the APK's. */
 static CapConfig config(Context context) {
  return null;
 }

 /** The payload exactly as the APK's inventory checked it. */
 static PayloadCheck.PreparedPayload agent(Context context, PayloadCheck.PreparedPayload checked) {
  return checked;
 }
}
