package ai.alphacompute.control;

import android.view.accessibility.AccessibilityEvent;
import java.util.concurrent.CountDownLatch;
import org.junit.Assert;
import org.junit.Test;

public final class AlphaAccessibilityServiceWindowChangeWaitersTest {

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test
    public void identifyingTheSignedCalendarWindowNeverEnablesPhoneUse() {
        String pkg = "ai.alphacompute.native.calendar";
        String activity = "ai.alphacompute.nativeapp.calendar.CalendarActivity";
        Assert.assertTrue(AlphaControlPolicy.isBlockedTarget(pkg, activity));
        for (String name : new String[]{activity, ""}) {
            Assert.assertTrue(AlphaAccessibilityService.visibleOwnerCalendar(pkg, name, false, () -> true));
            Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(pkg, name, false, () -> false));
            Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(pkg, name, true, () -> true));
        }
        Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(pkg, "OtherActivity", false, () -> true));
        Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar("ai.alphacompute.calendar", activity, false, () -> true));
        Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(pkg, activity, false, () -> { throw new SecurityException(); }));
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    @Test
    public void aKeyboardEventDoesNotNameTheCalendarActivityOrAuthorizeAnotherApp() {
        String pkg = "ai.alphacompute.native.calendar";
        String ime = "com.android.inputmethod.latin";
        var live = AlphaAccessibilityService.resolveLiveForegroundTarget(null, pkg, ime, "android.inputmethodservice.SoftInputWindow");
        Assert.assertEquals(pkg, live.packageName);
        Assert.assertEquals("", live.activityName);
        Assert.assertTrue(AlphaAccessibilityService.calendarEventCompatible(ime, "android.inputmethodservice.SoftInputWindow", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible("", "", ime + "/.Service"));
        Assert.assertTrue(AlphaAccessibilityService.calendarEventCompatible(pkg, "", null));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible(ime, "", null));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible(ime, "", ime + ".other/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible("other.app", "", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible(ime, "", ime + "/"));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible(pkg, "UnrelatedActivity", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible("com.android.systemui", "", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.calendarEventCompatible("com.android.settings", "", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(ime, "", false, () -> true));
        Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(live.packageName, live.activityName, true, () -> true));
        Assert.assertFalse(AlphaAccessibilityService.visibleOwnerCalendar(live.packageName, live.activityName, false, () -> false));

        String home = "com.android.launcher3";
        Assert.assertTrue(AlphaAccessibilityService.surfaceEventCompatible(home, home, "com.android.launcher3.uioverrides.QuickstepLauncher", null));
        Assert.assertTrue(AlphaAccessibilityService.surfaceEventCompatible(home, ime, "android.inputmethodservice.SoftInputWindow", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.surfaceEventCompatible(home, ime, "", null));
        Assert.assertFalse(AlphaAccessibilityService.surfaceEventCompatible(home, "other.app", "", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.surfaceEventCompatible(home, "com.android.systemui", "", ime + "/.Service"));
        Assert.assertFalse(AlphaAccessibilityService.surfaceEventCompatible(home, home, "com.android.launcher3.RecentsActivity", ime + "/.Service"));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void screenshotCannotSurviveAnExcursionBetweenTheTwoObservationsOfTheSameWindow() {
        var window = new AlphaAccessibilityService.ScreenshotWindow();
        int focus = AccessibilityEvent.WINDOWS_CHANGE_FOCUSED;
        int active = AccessibilityEvent.WINDOWS_CHANGE_ACTIVE;
        int removed = AccessibilityEvent.WINDOWS_CHANGE_REMOVED;
        for (int change : new int[] { focus, active, focus | active }) {
            var first = window.select(31, new Object());
            window.onWindow(31, change, () -> false);
            window.onWindow(45, removed, () -> false);
            window.onWindow(45, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS, () -> false);
            window.onWindow(45, change, () -> true);
            Assert.assertTrue(first.getAsBoolean());
            window.onWindow(49, change, () -> false);
            window.onWindow(31, change, () -> false);
            Assert.assertFalse(first.getAsBoolean());
        }

        var second = window.select(31, new Object());
        window.onWindow(31, removed | active, () -> true);
        window.onWindow(31, focus, () -> false);
        Assert.assertFalse(second.getAsBoolean());

        var oldRequest = new Object();
        var third = window.select(31, oldRequest);
        window.retire();
        var request = new Object();
        var fresh = window.select(31, request);
        window.finish(oldRequest);
        Assert.assertFalse(third.getAsBoolean());
        Assert.assertTrue(fresh.getAsBoolean());
        window.finish(request);
        Assert.assertFalse(fresh.getAsBoolean());
    }

    @Test
    public void samePackageAndActivityWindowStateChangedDoesNotTripWaiter() {
        AlphaAccessibilityService.WindowChangeWaiters waiters = new AlphaAccessibilityService.WindowChangeWaiters();
        CountDownLatch latch = new CountDownLatch(1);
        waiters.register(latch);

        String currentPkg = "ai.alphacompute.native.notes";
        String currentAct = "ai.alphacompute.nativeapp.notes.NotesActivity";
        String resolvedSameAct = AlphaAccessibilityService.resolveNextActivity(
            currentPkg,
            currentPkg,
            currentAct,
            "android.widget.FrameLayout"
        );

        boolean notifiedState = waiters.onWindowEvent(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            currentPkg,
            currentPkg,
            currentAct,
            resolvedSameAct
        );
        Assert.assertFalse(notifiedState);
        Assert.assertEquals(1L, latch.getCount());

        boolean notifiedWindows = waiters.onWindowEvent(
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            currentPkg,
            currentPkg,
            currentAct,
            currentAct
        );
        Assert.assertFalse(notifiedWindows);
        Assert.assertEquals(1L, latch.getCount());
    }

    @Test
    public void packageOrActivityChangeTripsRegisteredWaiterOnce() {
        AlphaAccessibilityService.WindowChangeWaiters waiters = new AlphaAccessibilityService.WindowChangeWaiters();

        CountDownLatch activityLatch = new CountDownLatch(1);
        waiters.register(activityLatch);
        boolean notifiedActivity = waiters.onWindowEvent(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.notes",
            "ai.alphacompute.nativeapp.notes.NotesActivity",
            "ai.alphacompute.nativeapp.notes.NoteEditorActivity"
        );
        Assert.assertTrue(notifiedActivity);
        Assert.assertEquals(0L, activityLatch.getCount());

        CountDownLatch packageLatch = new CountDownLatch(1);
        waiters.register(packageLatch);
        boolean notifiedPackage = waiters.onWindowEvent(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.browser",
            "ai.alphacompute.nativeapp.notes.NotesActivity",
            "ai.alphacompute.nativeapp.browser.BrowserActivity"
        );
        Assert.assertTrue(notifiedPackage);
        Assert.assertEquals(0L, packageLatch.getCount());

        CountDownLatch unregisteredLatch = new CountDownLatch(1);
        waiters.register(unregisteredLatch);
        waiters.unregister(unregisteredLatch);
        boolean notifiedAfterUnregister = waiters.onWindowEvent(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            "ai.alphacompute.native.browser",
            "com.google.android.apps.nexuslauncher",
            "ai.alphacompute.nativeapp.browser.BrowserActivity",
            "com.google.android.apps.nexuslauncher.NexusLauncherActivity"
        );
        Assert.assertTrue(notifiedAfterUnregister);
        Assert.assertEquals(1L, unregisteredLatch.getCount());
    }
}
