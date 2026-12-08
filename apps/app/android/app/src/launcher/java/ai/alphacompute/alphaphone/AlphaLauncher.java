// spec/app/telephony/callBar.md, "Story: See my live call over every view"
package ai.alphacompute.alphaphone;

final class AlphaLauncher {
 private AlphaLauncher() {}

 static void register(MainActivity activity, boolean imageHost) {
  if (imageHost) activity.registerPlugin(AlphaOngoingCallPlugin.class);
  if (AlphaImageCapability.verified(activity)) AlphaTelephonyDeletions.get(activity).start();
 }

 static void refreshImageAdmission(MainActivity activity, boolean admitted) {
  com.getcapacitor.PluginHandle handle = activity.getBridge().getPlugin("AlphaOngoingCall");
  if (handle != null && handle.getInstance() instanceof AlphaOngoingCallPlugin plugin) plugin.refreshImageAdmission(admitted);
  if (admitted) AlphaTelephonyDeletions.get(activity).start();
 }
}
