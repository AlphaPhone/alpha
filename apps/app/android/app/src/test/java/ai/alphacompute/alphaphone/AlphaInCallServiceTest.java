package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import com.android.incallui.InCallServiceImpl;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowNotificationManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = AlphaInCallServiceTest.FullScreenIntentShadowNotificationManager.class)
public final class AlphaInCallServiceTest {

    @After
    public void reset() {
        FullScreenIntentShadowNotificationManager.fullScreenIntentAllowed = true;
    }

    @Test
    public void compatInCallServiceShimIsDeclaredDisabledBehindBindInCallService() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        ServiceInfo info = app.getPackageManager().getServiceInfo(
            new ComponentName(app, InCallServiceImpl.class),
            PackageManager.GET_META_DATA | PackageManager.MATCH_DISABLED_COMPONENTS
        );
        assertTrue(AlphaInCallService.class.isAssignableFrom(InCallServiceImpl.class));
        assertFalse(info.enabled);
        assertTrue(info.exported);
        assertEquals("android.permission.BIND_INCALL_SERVICE", info.permission);
        assertNotNull(info.metaData);
        assertTrue(info.metaData.getBoolean("android.telecom.IN_CALL_SERVICE_UI", false));
        assertFalse(info.metaData.getBoolean("android.telecom.IN_CALL_SERVICE_RINGING", true));
    }

    @Test
    public void compatInCallServiceShimCreatesChannelsAndFallsBackWhenFullScreenIntentIsDenied() {
        ServiceController<InCallServiceImpl> controller = Robolectric.buildService(InCallServiceImpl.class).create();
        try {
            NotificationManager notifications = controller.get().getSystemService(NotificationManager.class);
            assertNotNull(notifications);
            assertNotNull(notifications.getNotificationChannel(AlphaInCallService.CHANNEL_ID));
            assertNotNull(notifications.getNotificationChannel(AlphaInCallService.ONGOING_CHANNEL_ID));

            FullScreenIntentShadowNotificationManager.fullScreenIntentAllowed = true;
            assertFalse(AlphaInCallService.shouldLaunchIncomingImmediately(notifications));

            FullScreenIntentShadowNotificationManager.fullScreenIntentAllowed = false;
            assertTrue(AlphaInCallService.shouldLaunchIncomingImmediately(notifications));
        } finally {
            controller.destroy();
        }
    }

    @Implements(NotificationManager.class)
    public static final class FullScreenIntentShadowNotificationManager extends ShadowNotificationManager {
        static boolean fullScreenIntentAllowed = true;

        @Implementation(minSdk = 34)
        protected boolean canUseFullScreenIntent() {
            return fullScreenIntentAllowed;
        }
    }
}
