// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class AlphaAccessibilityScreenPrivacyTest {
    private static final String PACKAGE = "com.example.reader";

    private static AccessibilityNodeInfo field() {
        var node = AccessibilityNodeInfo.obtain();
        node.setPackageName(PACKAGE);
        node.setClassName("android.view.View");
        node.setVisibleToUser(true);
        node.setEnabled(true);
        node.setBoundsInScreen(new Rect(2, 3, 42, 43));
        node.setText("");
        node.setClickable(true);
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        return node;
    }

    private static List<AlphaAccessibilityService.SerializedNode> capture(AccessibilityNodeInfo node, boolean owner,
        Map<String, Object> handles) throws Exception {
        var collect = AlphaAccessibilityService.class.getDeclaredMethod("collectNodes", AccessibilityNodeInfo.class,
            int.class, boolean.class, int.class, List.class, Map.class, String.class, Rect.class);
        collect.setAccessible(true);
        var seen = new ArrayList<AlphaAccessibilityService.SerializedNode>();
        collect.invoke(null, node, node.getWindowId(), false, 12, seen, handles, PACKAGE,
            owner ? new Rect(0, 0, 200, 200) : null);
        return seen;
    }

    private static void assertWithheld(AccessibilityNodeInfo node) throws Exception {
        var handles = new HashMap<String, Object>();
        assertTrue(capture(node, true, handles).isEmpty());
        assertTrue(handles.isEmpty());
        var redacted = capture(node, false, handles);
        assertEquals(1, redacted.size());
        assertTrue(redacted.get(0).sensitive);
        assertEquals("[REDACTED]", redacted.get(0).hintText);
        assertTrue(handles.isEmpty());
    }

    @Test public void customTextActionUsesEditablePrivacyRulesEvenWithoutTheFlag() throws Exception {
        var node = field();
        node.setEditable(false);
        node.setHintText("Card number");
        assertWithheld(node);

        node.setHintText("Search");
        var handles = new HashMap<String, Object>();
        var visible = capture(node, true, handles);
        assertEquals(1, visible.size());
        assertEquals("Search", visible.get(0).hintText);
        assertTrue(visible.get(0).clickable);
        assertFalse(visible.get(0).editable);
        assertTrue(handles.containsKey(visible.get(0).nodeId));

        node.setText("Owner's private draft");
        node.setContentDescription("Owner's private draft");
        node.setHintText("Filter results");
        var refreshed = capture(node, true, null);
        assertEquals(1, refreshed.size());
        assertEquals("Filter results", refreshed.get(0).hintText);
        assertTrue(refreshed.get(0).text == null || refreshed.get(0).text.isEmpty());
        assertTrue(refreshed.get(0).contentDescription == null || refreshed.get(0).contentDescription.isEmpty());
        assertFalse(refreshed.get(0).clickable);
        assertFalse(refreshed.get(0).editable);
        node.setVisibleToUser(false);
        assertTrue(capture(node, true, null).isEmpty());
    }

    @Test public void showingHintTextCannotReintroduceAnUnlabeledVerificationField() throws Exception {
        var node = field();
        node.setEditable(true);
        node.setShowingHintText(true);
        node.setText("Enter verification code");
        assertWithheld(node);
    }
}
