package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import android.provider.Settings;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaDeviceHomeRecoveryTest {
 @Test public void onlyRecoveryDestinationsCanBeRequested() {
  assertEquals(Settings.ACTION_HOME_SETTINGS, AlphaDevicePlugin.homeRecoveryAction("Chooser"));
  assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, AlphaDevicePlugin.homeRecoveryAction("DefaultApps"));
  assertEquals(Settings.ACTION_SETTINGS, AlphaDevicePlugin.homeRecoveryAction("AndroidSettings"));
  assertNull(AlphaDevicePlugin.homeRecoveryAction(Settings.ACTION_DISPLAY_SETTINGS));
  assertNull(AlphaDevicePlugin.homeRecoveryAction(""));
 }
}
