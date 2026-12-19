package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowPackageManager;

@RunWith(RobolectricTestRunner.class)
public final class AlphaSiblingStalenessGuardTest {
    private static final String NATIVE_CLOCK = "ai.alphacompute.native.clock";
    private Context context;
    private ShadowPackageManager shadowPm;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        shadowPm = Shadows.shadowOf(context.getPackageManager());
    }

    private void installHost(LauncherApkVariant variant, long versionCode) {
        PackageInfo info = new PackageInfo();
        info.packageName = context.getPackageName();
        info.setLongVersionCode(versionCode);

        ActivityInfo main = new ActivityInfo();
        main.packageName = info.packageName;
        main.name = MainActivity.class.getName();
        main.exported = (variant == LauncherApkVariant.LAUNCHER);
        info.activities = new ActivityInfo[] { main };

        if (variant == LauncherApkVariant.CORE) {
            ServiceInfo overlay = new ServiceInfo();
            overlay.packageName = info.packageName;
            overlay.name = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService";
            overlay.exported = true;
            overlay.permission = "ai.alphacompute.permission.AGENT_IPC";

            ServiceInfo autofill = new ServiceInfo();
            autofill.packageName = info.packageName;
            autofill.name = "ai.alphacompute.alphaphone.AlphaAutofillService";
            autofill.exported = true;
            autofill.permission = "android.permission.BIND_AUTOFILL_SERVICE";

            info.services = new ServiceInfo[] { overlay, autofill };
        } else {
            info.services = new ServiceInfo[0];
        }
        shadowPm.installPackage(info);
    }

    private void installSibling(String packageName, long versionCode) {
        PackageInfo info = new PackageInfo();
        info.packageName = packageName;
        info.setLongVersionCode(versionCode);
        shadowPm.installPackage(info);
    }

    @Test public void monolithicLauncherBlocksStalePreinstalledNativeClock() {
        installHost(LauncherApkVariant.LAUNCHER, 1754L);
        installSibling(NATIVE_CLOCK, 1613L);

        assertFalse(AlphaCorePluginDispatch.hasCurrentSiblingVersion(context, NATIVE_CLOCK));
    }

    @Test public void monolithicLauncherAllowsMatchingOrNewerNativeClock() {
        installHost(LauncherApkVariant.LAUNCHER, 1754L);
        installSibling(NATIVE_CLOCK, 1754L);
        assertTrue(AlphaCorePluginDispatch.hasCurrentSiblingVersion(context, NATIVE_CLOCK));

        installSibling(NATIVE_CLOCK, 1755L);
        assertTrue(AlphaCorePluginDispatch.hasCurrentSiblingVersion(context, NATIVE_CLOCK));
    }

    @Test public void monolithicLauncherRejectsUninstalledSibling() {
        installHost(LauncherApkVariant.LAUNCHER, 1754L);

        assertFalse(AlphaCorePluginDispatch.hasCurrentSiblingVersion(context, NATIVE_CLOCK));
    }

    @Test public void headlessCoreAdmitsInstalledNativeClockRegardlessOfVersionSkew() {
        installHost(LauncherApkVariant.CORE, 1754L);
        installSibling(NATIVE_CLOCK, 1613L);

        assertTrue(AlphaCorePluginDispatch.hasCurrentSiblingVersion(context, NATIVE_CLOCK));
    }
}
