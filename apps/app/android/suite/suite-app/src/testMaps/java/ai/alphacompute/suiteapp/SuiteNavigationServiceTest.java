// spec/app/maps/index.md, "Arriving with Maps away is told once on the phone"; spec/app/maps/navigation.md, "The ongoing notification belongs to the journey whose service runs, and opening it shows Maps"
package ai.alphacompute.suiteapp;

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
import android.content.Intent;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class SuiteNavigationServiceTest {
    @Test public void routeAndTurnStayOffThePublicNotificationThroughUpdateAndArrival() {
        Application app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION);
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        var controller = Robolectric.buildService(SuiteNavigationService.class).create();
        SuiteNavigationService service = controller.get();
        SuiteNavigationService.StopListener owner = (session, reason) -> {};
        try {
            assertTrue(SuiteNavigationService.start(app, "journey-1", "Destination Delta", "Take Birch", owner, null, () -> true));
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 1);
            assertPrivate(shadowOf(service).getLastForegroundNotification(), "Destination Delta", "Take Birch", true);
            assertEquals(Notification.VISIBILITY_PRIVATE, manager.getNotificationChannel(SuiteNavigationService.CHANNEL).getLockscreenVisibility());

            assertTrue(SuiteNavigationService.update(app, "journey-1", "Destination Delta", "Turn on Cedar", owner));
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 2);
            assertPrivate(shadowOf(service).getLastForegroundNotification(), "Destination Delta", "Turn on Cedar", true);

            assertTrue(SuiteNavigationService.arrived(app, owner, "Reached Delta", "Arrived at Delta"));
            assertPrivate(shadowOf(manager).getNotification(SuiteNavigationService.ARRIVAL_NOTIFICATION_ID), "Reached Delta", "Arrived at Delta", false);
        } finally {
            controller.destroy();
        }
    }

    // spec/app/maps/index.md, "The notification of this journey opens Maps on its guidance, or stops it"
    @Test public void aTapBelongsToTheRendererAndJourneyThatPublishedItEvenIfTheNextIdMatches() {
        Application app = RuntimeEnvironment.getApplication();
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION);
        var controller = Robolectric.buildService(SuiteNavigationService.class).create();
        var service = controller.get();
        SuiteNavigationService.StopListener owner = (session, reason) -> {};
        try {
            assertTrue(SuiteNavigationService.start(app, "journey-1", "First", "First turn", owner, null, () -> true));
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 1);
            Notification first = shadowOf(service).getLastForegroundNotification();
            Intent oldOpen = shadowOf(first.contentIntent).getSavedIntent();
            Intent oldStop = shadowOf(first.actions[0].actionIntent).getSavedIntent();
            assertNotNull(oldOpen.getIdentifier());
            assertTrue(first.contentIntent.isImmutable());
            assertFalse(SuiteNavigationService.offerFromIntent(new Intent(SuiteNavigationService.ACTION_SHOW_MAPS)));
            Intent delivered = new Intent(oldOpen);
            assertTrue(SuiteNavigationService.offerFromIntent(delivered));
            assertFalse(SuiteNavigationService.offerFromIntent(delivered));

            assertTrue(SuiteNavigationService.start(app, "journey-1", "Second", "Second turn", owner, null, () -> true));
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 2);
            service.onStartCommand(shadowOf(app).getNextStartedService(), 0, 3);
            Notification next = shadowOf(service).getLastForegroundNotification();
            Intent open = shadowOf(next.contentIntent).getSavedIntent();
            assertFalse(oldOpen.filterEquals(open));
            assertNull(SuiteNavigationService.consumeShowMaps(owner));
            assertFalse(SuiteNavigationService.offerFromIntent(new Intent(oldOpen)));
            service.onStartCommand(oldStop, 0, 4);
            assertEquals("journey-1", SuiteNavigationService.activeSession());

            assertTrue(SuiteNavigationService.offerFromIntent(new Intent(open)));
            assertNull(SuiteNavigationService.consumeShowMaps((session, reason) -> {}));
            assertEquals("journey-1", SuiteNavigationService.consumeShowMaps(owner));
            assertNull(SuiteNavigationService.consumeShowMaps(owner));
            assertTrue(SuiteNavigationService.offerFromIntent(new Intent(open)));
            SuiteNavigationService.clearShowMaps((session, reason) -> {});
            assertEquals("journey-1", SuiteNavigationService.consumeShowMaps(owner));
            assertTrue(SuiteNavigationService.offerFromIntent(new Intent(open)));
            SuiteNavigationService.clearShowMaps(owner);
            assertNull(SuiteNavigationService.consumeShowMaps(owner));

            assertTrue(SuiteNavigationService.arrived(app, owner, "Arrived", "At destination"));
            var manager = app.getSystemService(NotificationManager.class);
            var arrived = shadowOf(manager).getNotification(SuiteNavigationService.ARRIVAL_NOTIFICATION_ID);
            assertFalse(SuiteNavigationService.offerFromIntent(new Intent(shadowOf(arrived.contentIntent).getSavedIntent())));
            assertTrue(SuiteNavigationService.offerFromIntent(new Intent(open)));
            service.onStartCommand(shadowOf(next.actions[0].actionIntent).getSavedIntent(), 0, 5);
            assertNull(SuiteNavigationService.consumeShowMaps(owner));
            assertFalse(SuiteNavigationService.offerFromIntent(new Intent(open)));
            assertNull(SuiteNavigationService.activeSession());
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
