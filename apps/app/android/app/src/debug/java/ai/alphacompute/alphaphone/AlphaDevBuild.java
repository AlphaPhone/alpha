package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.PayloadCheck;
import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;
import com.getcapacitor.CapConfig;
import com.getcapacitor.ServerPath;
import java.io.File;

/**
 * What a debug build takes from {@code pnpm cli device}: the page pushed to {@code files/alpha-dev-web}, the bridge
 * configuration pushed to {@code files/alpha-dev-server} that loads the page from a development server, and the agent
 * bundle pushed to {@code files/alpha-dev-agent}, each only while it is newer than the installed APK, so an install
 * always wins over an earlier push. The release build's twin of this class takes none of them.
 */
final class AlphaDevBuild {
 private static final String TAG = "AlphaDevBuild";

 private AlphaDevBuild() {}

 /** Where the bridge serves the page from at its origin: the pushed page, or null for the APK's own. */
 static ServerPath page(Context context) {
  File pushed = pushed(context, "alpha-dev-web", "index.html");
  if (pushed == null) return null;
  Log.w(TAG, "Serving the pushed page from " + pushed);
  return new ServerPath(ServerPath.PathType.BASE_PATH, pushed.getAbsolutePath());
 }

 /** The bridge's configuration: the APK's with {@code server.url} on a development server, or null for the APK's own. */
 static CapConfig config(Context context) {
  File pushed = pushed(context, "alpha-dev-server", "capacitor.config.json");
  if (pushed == null) return null;
  Log.w(TAG, "Loading the page from the development server named in " + pushed);
  return CapConfig.loadFromFile(context, pushed.getAbsolutePath());
 }

 /** The payload the agent starts from: the checked one, with the pushed bundle in place of the APK's when there is one. */
 static PayloadCheck.PreparedPayload agent(Context context, PayloadCheck.PreparedPayload checked) {
  File pushed = pushed(context, "alpha-dev-agent", "agent.mjs");
  if (pushed == null || !new File(pushed, "manifest.json").isFile()) return checked;
  Log.w(TAG, "Starting the pushed agent from " + pushed);
  return new PayloadCheck.PreparedPayload(pushed.toPath(), checked.node(), checked.workflowWorker(), checked.extraAssets());
 }

 private static File pushed(Context context, String name, String entry) {
  File dir = new File(context.getFilesDir(), name);
  if (!new File(dir, entry).isFile()) return null;
  try {
   long installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).lastUpdateTime;
   return dir.lastModified() > installed ? dir : null;
  } catch (PackageManager.NameNotFoundException unknown) {
   return null;
  }
 }
}
