package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.app.Application;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
public final class AlphaSiblingStalenessGuardTest {
    private static final String NATIVE_CLOCK = "ai.alphacompute.native.clock";
    private Application app;
    private ShadowPackageManager shadowPm;

    @Before public void setUp() {
        app = RuntimeEnvironment.getApplication();
        shadowPm = Shadows.shadowOf(app.getPackageManager());
    }

    private void installHost(LauncherApkVariant variant, long versionCode) {
        PackageInfo info = new PackageInfo();
        info.packageName = app.getPackageName();
        info.setLongVersionCode(versionCode);
        info.applicationInfo = new ApplicationInfo(app.getApplicationInfo());

        ActivityInfo main = new ActivityInfo();
        main.packageName = info.packageName;
        main.applicationInfo = info.applicationInfo;
        main.name = MainActivity.class.getName();
        main.exported = (variant == LauncherApkVariant.LAUNCHER);
        info.activities = new ActivityInfo[] { main };

        ServiceInfo autofill = new ServiceInfo();
        autofill.packageName = info.packageName;
        autofill.applicationInfo = info.applicationInfo;
        autofill.name = "ai.eliza.plugins.passwords.ElizaPasswordAutofillService";
        autofill.exported = true;
        autofill.permission = Manifest.permission.BIND_AUTOFILL_SERVICE;

        if (variant == LauncherApkVariant.CORE) {
            ServiceInfo overlay = new ServiceInfo(autofill);
            overlay.name = "ai.alphacompute.alphaphone.overlay.AlphaFloatingOverlayService";
            overlay.permission = "ai.alphacompute.permission.AGENT_IPC";
            info.services = new ServiceInfo[] { autofill, overlay };
        } else {
            info.services = new ServiceInfo[] { autofill };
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

        assertFalse(AlphaCorePluginDispatch.hasCurrentSiblingVersion(app, NATIVE_CLOCK));
    }

    @Test public void monolithicLauncherAllowsMatchingOrNewerNativeClock() {
        installHost(LauncherApkVariant.LAUNCHER, 1754L);
        installSibling(NATIVE_CLOCK, 1754L);
        assertTrue(AlphaCorePluginDispatch.hasCurrentSiblingVersion(app, NATIVE_CLOCK));

        installSibling(NATIVE_CLOCK, 1755L);
        assertTrue(AlphaCorePluginDispatch.hasCurrentSiblingVersion(app, NATIVE_CLOCK));
    }

    @Test public void monolithicLauncherRejectsUninstalledSibling() {
        installHost(LauncherApkVariant.LAUNCHER, 1754L);

        assertFalse(AlphaCorePluginDispatch.hasCurrentSiblingVersion(app, NATIVE_CLOCK));
    }

    @Test public void headlessCoreAdmitsInstalledNativeClockRegardlessOfVersionSkew() {
        installHost(LauncherApkVariant.CORE, 1754L);
        installSibling(NATIVE_CLOCK, 1613L);

        assertTrue(AlphaCorePluginDispatch.hasCurrentSiblingVersion(app, NATIVE_CLOCK));
    }
}
