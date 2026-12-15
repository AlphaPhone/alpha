// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import ai.alphacompute.alphaphone.R;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public final class AlphaInferenceNoticeTest {
    @Test public void sheetVisitsKeepPrivateScreenFeedbackWithoutAnnouncingTheProvider() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var host = activity.get();
            var overlay = new AlphaFloatingOverlayController(host, () -> null);
            try (var client = overlay.chatClientForTest()) {
                View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
                host.setContentView(root);
                setField(overlay, "rootView", root);
                View privacy = root.findViewById(R.id.alpha_overlay_privacy_badge);
                for (boolean sensitive : new boolean[] {true, false}) {
                    callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET));
                    overlay.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                        "ai.alphacompute.native.browser", "Browser", null, sensitive, false, "", 1));
                    assertEquals(sensitive ? View.VISIBLE : View.GONE, privacy.getVisibility());
                    assertQuietHeader(getField(overlay, "sheetHeaderRow"));
                    callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.PILL));
                }
            }
        }
    }

    private static void assertQuietHeader(View view) {
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_NONE, view.getAccessibilityLiveRegion());
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) assertQuietHeader(group.getChildAt(i));
        }
    }
}
