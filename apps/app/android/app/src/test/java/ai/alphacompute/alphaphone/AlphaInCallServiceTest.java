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
import android.os.Bundle;
import android.telecom.Call;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.view.View;
import com.android.incallui.InCallServiceImpl;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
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
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowNotificationManager;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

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

    // spec/app/phone/index.md, "Story: Know when a call is live"
    @Test
    public void aCallWaitingForASimIsPlacedWithTheOneTheOwnerChooses() throws Exception {
        ServiceController<InCallServiceImpl> controller = Robolectric.buildService(InCallServiceImpl.class).create();
        try {
            TelecomManager telecom = controller.get().getSystemService(TelecomManager.class);
            ArrayList<PhoneAccountHandle> accounts = new ArrayList<>();
            for (String name : new String[] {"Personal", "Work"}) {
                PhoneAccountHandle account = new PhoneAccountHandle(new ComponentName("com.android.phone", "Telephony"), name);
                telecom.registerPhoneAccount(PhoneAccount.builder(account, name).build());
                accounts.add(account);
            }
            List<Object> chosen = new ArrayList<>();
            Class<?> telecomSide = Class.forName("com.android.internal.telecom.IInCallAdapter");
            Object adapter = Proxy.newProxyInstance(telecomSide.getClassLoader(), new Class<?>[] {telecomSide}, (proxy, method, args) -> {
                if ("phoneAccountSelected".equals(method.getName())) chosen.addAll(List.of(args[1], args[2]));
                return null;
            });
            Bundle extras = new Bundle();
            extras.putParcelableArrayList(Call.AVAILABLE_PHONE_ACCOUNTS, accounts);
            Call.Details details = Shadow.newInstanceOf(Call.Details.class);
            ReflectionHelpers.setField(details, "mState", Call.STATE_SELECT_PHONE_ACCOUNT);
            ReflectionHelpers.setField(details, "mIntentExtras", extras);
            Class<?> adapterType = Class.forName("android.telecom.InCallAdapter");
            Call waiting = ReflectionHelpers.callConstructor(Call.class,
                new ClassParameter(Class.forName("android.telecom.Phone"), null),
                ClassParameter.from(String.class, "TC@1"),
                new ClassParameter(adapterType, adapterType.getConstructor(telecomSide).newInstance(adapter)),
                ClassParameter.from(int.class, Call.STATE_SELECT_PHONE_ACCOUNT),
                ClassParameter.from(String.class, controller.get().getPackageName()),
                ClassParameter.from(int.class, 35));
            ReflectionHelpers.setField(waiting, "mDetails", details);
            controller.get().onCallAdded(waiting);

            AlphaCallActivity screen = Robolectric.buildActivity(AlphaCallActivity.class).setup().get();
            ArrayList<View> found = new ArrayList<>();
            screen.getWindow().getDecorView().findViewsWithText(found, "Personal", View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, found.size());
            found.clear();
            screen.getWindow().getDecorView().findViewsWithText(found, "Work", View.FIND_VIEWS_WITH_TEXT);
            found.get(0).performClick();
            assertEquals(List.of(accounts.get(1), false), chosen);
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
