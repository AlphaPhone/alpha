// spec/app/settings/reset.md
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.system.reset.DataReset;
import ai.eliza.plugins.system.reset.DataResetCopy;
import ai.eliza.plugins.system.reset.DataResetPlugin;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "ElizaReset")
public final class AlphaResetPlugin extends DataResetPlugin {
 static final DataReset RESET = DataReset.builder("reset-alpha", AlphaResetRecoveryActivity.class)
  .recoveryProcessSuffix(":reset_recovery").logTag("AlphaReset").build();

 @Override protected DataReset reset() { return RESET; }

 @Override protected DataResetCopy copy() {
  boolean separateSettings;
  try {
   separateSettings = AlphaIpcContract.hasCoreSignature(getContext(), AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE);
  } catch (RuntimeException unknown) {
   separateSettings = true;
  }
  if (!separateSettings) return super.copy();
  return DataResetCopy.forProduct("Alpha").disclosure(
   "Permanently delete conversations, settings, sign-ins and files stored in this app. Alpha and its pending work will stop. There is no backup or undo.\n\n"
    + "If you saved provider keys in the separate Alpha Settings app, it keeps its copies. To erase those too, cancel and remove your keys in Alpha Settings first.\n\n"
    + "Other apps, device-wide photos and files, remote account data and subscriptions stay unchanged. Confirm, then unlock your device to continue."
  ).build();
 }
}
