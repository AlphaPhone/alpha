// spec/app/maps/index.md, "Arriving with Maps away is told once on the phone"; spec/app/maps/navigation.md, "The ongoing notification belongs to the journey whose service runs, and opening it shows Maps"
package ai.alphacompute.thinapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class ThinNavigationServiceTest {
    @Test public void routeAndTurnStayOffThePublicNotificationThroughUpdateAndArrival() {
        Application app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION);
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        var controller = Robolectric.buildService(ThinNavigationService.class).create();
        ThinNavigationService service = controller.get();
        ThinNavigationService.StopListener owner = (session, reason) -> {};
        try {
            assertTrue(ThinNavigationService.start(app, "journey-1", "Destination Delta", "Take Birch", owner, null, () -> true));
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 1);
            assertPrivate(shadowOf(service).getLastForegroundNotification(), "Destination Delta", "Take Birch", true);
            assertEquals(Notification.VISIBILITY_PRIVATE, manager.getNotificationChannel(ThinNavigationService.CHANNEL).getLockscreenVisibility());

            assertTrue(ThinNavigationService.update(app, "journey-1", "Destination Delta", "Turn on Cedar", owner));
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 2);
            assertPrivate(shadowOf(service).getLastForegroundNotification(), "Destination Delta", "Turn on Cedar", true);

            assertTrue(ThinNavigationService.arrived(app, owner, "Reached Delta", "Arrived at Delta"));
            assertPrivate(shadowOf(manager).getNotification(ThinNavigationService.ARRIVAL_NOTIFICATION_ID), "Reached Delta", "Arrived at Delta", false);
        } finally {
            controller.destroy();
        }
    }

    private static void assertPrivate(Notification notice, String title, String text, boolean guiding) {
        assertNotNull(notice);
        assertEquals(Notification.VISIBILITY_PRIVATE, notice.visibility);
        assertEquals(title, notice.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
        assertEquals(text, notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString());
        assertNotNull(notice.contentIntent);
        assertEquals(guiding ? 1 : 0, notice.actions == null ? 0 : notice.actions.length);
        Notification redacted = notice.publicVersion;
        assertNotNull(redacted);
        assertFalse(redacted.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("Delta"));
        assertNull(redacted.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertNull(redacted.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        assertNull(redacted.contentIntent);
        assertTrue(redacted.actions == null || redacted.actions.length == 0);
    }
}
