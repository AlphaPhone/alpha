package ai.alphacompute.alphaphone;

import android.content.Context;
import java.io.IOException;

/**
 * Resolves the launcher OTA manifest URL. Release builds unconditionally use BuildConfig.ALPHA_UPDATE_MANIFEST_URL;
 * debug builds allow an HTTPS override stored in SharedPreferences("alpha-debug-update") under "manifestUrl".
 */
final class LauncherUpdateEndpoint {
 static final String DEBUG_PREFS = "alpha-debug-update";
 static final String DEBUG_MANIFEST_URL_KEY = "manifestUrl";

 private LauncherUpdateEndpoint() {}

 static String manifestUrl(Context context) throws IOException {
  if (!BuildConfig.DEBUG) return BuildConfig.ALPHA_UPDATE_MANIFEST_URL;
  String override = context.getSharedPreferences(DEBUG_PREFS, Context.MODE_PRIVATE)
   .getString(DEBUG_MANIFEST_URL_KEY, null);
  return LauncherUpdatePolicy.resolveManifestUrl(true, BuildConfig.ALPHA_UPDATE_MANIFEST_URL, override);
 }
}
