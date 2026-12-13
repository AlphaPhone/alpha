package ai.alphacompute.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class AlphaVolumeWindowTest {
    @Test public void touchingTheVolumeRailKeepsTheSameTouchableGap() {
        var window = AccessibilityWindowInfo.obtain();
        var root = AccessibilityNodeInfo.obtain();
        root.setPackageName("com.android.systemui");
        var shadow = shadowOf(window);
        shadow.setRoot(root);
        shadow.setType(AccessibilityWindowInfo.TYPE_SYSTEM);
        shadow.setDisplayId(Display.DEFAULT_DISPLAY);
        shadow.setTitle("VolumeDialog");
        shadow.setBoundsInScreen(new Rect(901, 802, 1059, 1759));
        var windows = List.of(window);
        var expected = new AlphaAccessibilityService.VolumeRail(false, 901, 901, 802, 1059, 1759);
        assertEquals(expected, AlphaAccessibilityService.findVolumeRail(windows, 1080, 2424));
        shadow.setFocused(true);
        assertEquals(expected, AlphaAccessibilityService.findVolumeRail(windows, 1080, 2424));
        shadow.setType(AccessibilityWindowInfo.TYPE_APPLICATION);
        assertNull(AlphaAccessibilityService.findVolumeRail(windows, 1080, 2424));
        shadow.setType(AccessibilityWindowInfo.TYPE_SYSTEM);
        shadow.setDisplayId(2);
        assertNull(AlphaAccessibilityService.findVolumeRail(windows, 1080, 2424));
        shadow.setDisplayId(Display.DEFAULT_DISPLAY);
        shadow.setBoundsInScreen(new Rect(0, 0, 1080, 2424));
        assertNull(AlphaAccessibilityService.findVolumeRail(windows, 1080, 2424));
    }
}
