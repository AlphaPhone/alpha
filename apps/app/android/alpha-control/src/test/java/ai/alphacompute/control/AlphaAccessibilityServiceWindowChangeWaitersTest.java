package ai.alphacompute.control;

import android.view.accessibility.AccessibilityEvent;
import java.util.concurrent.CountDownLatch;
import org.junit.Assert;
import org.junit.Test;

public final class AlphaAccessibilityServiceWindowChangeWaitersTest {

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
