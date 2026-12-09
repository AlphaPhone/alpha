// spec/app/shell/index.md, "Phone and Messages exist only on an Alpha image, and Contacts only where that image admits it"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.net.Uri;
import android.os.Looper;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowApplicationPackageManager;

/** The role components across a self-update of Alpha on an Alpha image, with Android at its package and overlay boundary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = AlphaTelephonyRolesTest.InstalledImage.class)
public final class AlphaTelephonyRolesTest {
    private static final List<Class<?>> COMPONENTS = Arrays.asList(AlphaInCallService.class, AlphaCallActivity.class,
        AlphaDialPadActivity.class, AlphaSmsDeliverReceiver.class, AlphaMmsWapPushReceiver.class, AlphaMmsResultReceiver.class,
        AlphaRespondViaMessageService.class, AlphaSmsComposeActivity.class, ai.eliza.plugins.messages.MmsFileProvider.class);
    private final AlphaImageCapabilities release = new AlphaImageCapabilities(false);

    @After
    public void reset() {
        InstalledImage.overlayApplied = false;
        InstalledImage.provisioningFeature = false;
    }

    @Test
    public void componentsFollowTheImageOverlayAndroidReappliesAfterTheUpdateStartedAlpha() {
        Application app = RuntimeEnvironment.getApplication();
        app.getApplicationInfo().flags |= ApplicationInfo.FLAG_SYSTEM;

        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            enableAll(app);
            InstalledImage.overlayApplied = true;
            AlphaTelephonyRoles.follow(app, release);
            assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));
            overlayChanged(app);
            assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));
            assertFalse(AlphaTelephonyRoles.prepare(app));
            assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));
            return;
        }

        AlphaTelephonyRoles.follow(app, release);
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));

        InstalledImage.overlayApplied = true;
        overlayChanged(app);
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_ENABLED), states(app));

        InstalledImage.provisioningFeature = true;
        InstalledImage.overlayApplied = false;
        overlayChanged(app);
        assertEquals(
            states(BuildConfig.ALPHA_CORE_HEADLESS
                ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                : PackageManager.COMPONENT_ENABLED_STATE_ENABLED),
            states(app)
        );

        app.getApplicationInfo().flags &= ~ApplicationInfo.FLAG_SYSTEM;
        overlayChanged(app);
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));
    }

    @Test
    public void headlessModeDisablesPreEnabledTelephonyComponentsAndRefusesPrepare() {
        Application app = RuntimeEnvironment.getApplication();
        app.getApplicationInfo().flags |= ApplicationInfo.FLAG_SYSTEM;
        InstalledImage.overlayApplied = true;
        InstalledImage.provisioningFeature = true;
        enableAll(app);
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_ENABLED), states(app));

        AlphaTelephonyRoles.follow(app, release, true);
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));

        overlayChanged(app);
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));

        enableAll(app);
        assertFalse(AlphaTelephonyRoles.prepare(app, true));
        assertEquals(states(PackageManager.COMPONENT_ENABLED_STATE_DISABLED), states(app));
    }

    private static void enableAll(Application app) {
        PackageManager packages = app.getPackageManager();
        for (Class<?> component : COMPONENTS) {
            packages.setComponentEnabledSetting(
                new ComponentName(app, component),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            );
        }
    }

    private static void overlayChanged(Application app) {
        app.sendBroadcast(new Intent("android.intent.action.OVERLAY_CHANGED", Uri.fromParts("package", app.getPackageName(), null)));
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static List<Integer> states(int state) {
        return COMPONENTS.stream().map(component -> state).collect(Collectors.toList());
    }

    private static List<Integer> states(Application app) {
        PackageManager packages = app.getPackageManager();
        return COMPONENTS.stream().map(component -> packages.getComponentEnabledSetting(new ComponentName(app, component))).collect(Collectors.toList());
    }

    /** An Alpha image: it declares the image feature, and applies its provisioning overlay to the installed package once Android has re-applied it. */
    @Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
    public static final class InstalledImage extends ShadowApplicationPackageManager {
        static boolean overlayApplied;
        static boolean provisioningFeature;

        @Implementation
        @Override
        protected boolean hasSystemFeature(String name, int version) {
            String target = RuntimeEnvironment.getApplication().getPackageName();
            return version <= 1 && (name.equals(target + ".aosp_image") || provisioningFeature && name.equals(target + ".image_provisioning"));
        }

        @Implementation
        @Override
        protected Resources getResourcesForApplication(String packageName) throws PackageManager.NameNotFoundException {
            Resources process = super.getResourcesForApplication(packageName);
            return new Resources(process.getAssets(), process.getDisplayMetrics(), process.getConfiguration()) {
                @Override public boolean getBoolean(int id) {
                    return id == R.bool.alpha_aosp_image_capability ? overlayApplied : super.getBoolean(id);
                }
            };
        }
    }
}
