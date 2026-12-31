// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.KeyguardManager;
import android.graphics.Rect;
import android.os.PowerManager;
import android.os.UserManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;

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

    private static AccessibilityNodeInfo label(String name) {
        var label = AccessibilityNodeInfo.obtain();
        label.setPackageName(PACKAGE);
        label.setClassName("android.widget.TextView");
        label.setVisibleToUser(true);
        label.setBoundsInScreen(new Rect(48, 3, 180, 43));
        label.setText(name);
        return label;
    }

    private static AccessibilityNodeInfo siblings(AccessibilityNodeInfo first, AccessibilityNodeInfo second) {
        var root = AccessibilityNodeInfo.obtain();
        root.setPackageName(PACKAGE);
        root.setVisibleToUser(true);
        root.setBoundsInScreen(new Rect(0, 0, 200, 200));
        shadowOf(root).addChild(first);
        shadowOf(root).addChild(second);
        return root;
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

    @Test public void aLinkedNameFindsAnEmptyFieldAndStaysPublicWithoutTheDraft() throws Exception {
        var node = field();
        node.setEditable(true);
        var caption = label("Delivery instructions");
        shadowOf(node).setLabeledBy(caption);
        var root = siblings(node, caption);
        var handles = new HashMap<String, Object>();
        var empty = capture(root, true, handles);
        var match = AlphaAccessibilityService.matchControlByLabel(empty, "Delivery instructions", true);
        assertEquals(AlphaAccessibilityService.NamedControlOutcome.APPLIED, match.outcome);
        assertTrue(handles.containsKey(match.nodeId));

        node.setShowingHintText(true);
        node.setText("Type here");
        var hinted = capture(root, true, handles);
        assertEquals("Delivery instructions", hinted.get(0).contentDescription);
        assertEquals(AlphaAccessibilityService.NamedControlOutcome.NOT_FOUND,
            AlphaAccessibilityService.matchControlByLabel(hinted, "Type here", true).outcome);

        node.setShowingHintText(false);
        node.setText("Owner's private instructions");
        node.setContentDescription(node.getText());
        var populated = capture(root, true, null).get(0);
        assertEquals("Delivery instructions", populated.contentDescription);
        assertNull(populated.text);
        assertNull(populated.hintText);

        node.setEnabled(false);
        handles.clear();
        var disabled = capture(root, true, handles);
        assertEquals(AlphaAccessibilityService.NamedControlOutcome.DISABLED,
            AlphaAccessibilityService.matchControlByLabel(disabled, "Delivery instructions", true).outcome);
        assertTrue(handles.isEmpty());
    }

    @Test public void relabelingTheSameFieldRetiresItsPreparedFill() throws Exception {
        for (boolean owner : List.of(true, false)) {
            var node = field();
            node.setEditable(true);
            node.setHintText("Street and number");
            node.setContentDescription("Shipping address");
            var caption = label("Shipping address");
            shadowOf(node).setLabeledBy(caption);
            var root = siblings(node, caption);
            var handles = new HashMap<String, Object>();
            var visible = capture(root, owner, handles);
            var captured = handles.get(visible.get(0).nodeId);
            var current = AlphaAccessibilityService.class.getDeclaredMethod("samePreparedField", captured.getClass(), AccessibilityNodeInfo.class);
            current.setAccessible(true);
            assertNull(visible.get(0).hintText);
            assertEquals(true, current.invoke(null, captured, node));
            node.setContentDescription("Billing address");
            assertEquals(false, current.invoke(null, captured, node));
            node.setContentDescription("Shipping address");
            node.setHintText("Billing address");
            assertEquals(false, current.invoke(null, captured, node));
            node.setHintText("Street and number");
            assertEquals(true, current.invoke(null, captured, node));
            caption.setText("Billing address");
            shadowOf(node).setLabeledBy(caption);
            assertEquals(false, current.invoke(null, captured, node));
            var replacement = field();
            replacement.setEditable(true);
            replacement.setHintText("Shipping address");
            assertEquals(false, current.invoke(null, captured, replacement));

            var address = field();
            address.setEditable(true);
            address.setContentDescription("Address");
            address.setHintText("Shipping");
            handles.clear();
            var fields = capture(address, owner, handles);
            var shipping = AlphaAccessibilityService.matchControlByLabel(fields, "Shipping", true);
            assertEquals(AlphaAccessibilityService.NamedControlOutcome.APPLIED, shipping.outcome);
            var prepared = handles.get(shipping.nodeId);
            assertEquals(true, current.invoke(null, prepared, address));
            address.setHintText("Billing");
            assertEquals(false, current.invoke(null, prepared, address));
        }
    }

    @Test public void aLinkedSecretIsWithheldFromBothTheFieldAndItsVisibleCaption() throws Exception {
        var node = field();
        node.setEditable(true);
        node.setHintText("Type here");
        node.setContentDescription("Number");
        var pin = label("PIN");
        shadowOf(node).setLabeledBy(pin);
        shadowOf(pin).setLabelFor(node);
        var root = siblings(pin, node);
        var handles = new HashMap<String, Object>();
        assertTrue(capture(root, true, handles).isEmpty());
        var redacted = capture(root, false, handles);
        assertEquals(2, redacted.size());
        assertTrue(redacted.stream().allMatch(item -> item.sensitive));
        assertEquals("[REDACTED]", redacted.get(0).text);
        assertEquals("[REDACTED]", redacted.get(1).hintText);
        assertTrue(handles.isEmpty());

        var other = label("Code");
        other.setContentDescription("Verification code");
        shadowOf(node).setLabeledBy(other);
        assertWithheld(node);

        node.setText("Owner's private draft");
        shadowOf(node).setLabeledBy(label(node.getText().toString()));
        assertWithheld(node);
    }

    private static void assertPrivateSiblings(AccessibilityNodeInfo field, AccessibilityNodeInfo caption) throws Exception {
        for (boolean fieldFirst : List.of(true, false)) {
            var root = fieldFirst ? siblings(field, caption) : siblings(caption, field);
            var handles = new HashMap<String, Object>();
            assertTrue(capture(root, true, handles).isEmpty());
            assertTrue(handles.isEmpty());
            for (var item : capture(root, false, handles)) {
                assertTrue(item.sensitive);
                for (var value : new String[]{item.text, item.contentDescription, item.hintText}) {
                    assertTrue(value == null || value.equals("[REDACTED]"));
                }
            }
            assertTrue(handles.isEmpty());
        }
    }

    private static void checkOneWayLabels() throws Exception {
        var number = field();
        number.setEditable(true);
        number.setContentDescription("Number");
        var pin = label("PIN");
        shadowOf(pin).setLabelFor(number);
        assertPrivateSiblings(number, pin);

        String draft = "Owner's private instructions";
        for (String text : List.of(draft, "Delivery: " + draft, draft + " (unsaved)")) {
            var node = field();
            node.setEditable(true);
            node.setText(draft);
            node.setHintText("Delivery instructions");
            var caption = label(text);
            shadowOf(node).setLabeledBy(caption);
            assertPrivateSiblings(node, caption);
            caption.setText("Delivery instructions");
            caption.setContentDescription(text);
            shadowOf(node).setLabeledBy(caption);
            assertPrivateSiblings(node, caption);
            caption.setContentDescription(null);
            caption.setHintText(text);
            shadowOf(node).setLabeledBy(caption);
            assertPrivateSiblings(node, caption);
        }
    }

    @Test public void aOneWayLabelProtectsBothSiblingsInEitherOrder() throws Exception {
        checkOneWayLabels();
    }

    @Test public void shortEntriesKeepTheirFieldNamesButStillHideValueEchoes() throws Exception {
        var node = field();
        node.setEditable(true);
        node.setHintText("Search");
        node.setText("a");
        var handles = new HashMap<String, Object>();
        var search = AlphaAccessibilityService.matchControlByLabel(capture(node, true, handles), "Search", true);
        assertTrue(handles.containsKey(search.nodeId));
        node.setText("1");
        var caption = label("Address line 1");
        shadowOf(node).setLabeledBy(caption);
        handles.clear();
        var address = AlphaAccessibilityService.matchControlByLabel(capture(siblings(node, caption), true, handles), "Address line 1", true);
        assertTrue(handles.containsKey(address.nodeId));
        for (var echo : List.of("1", "Value: 1", "1 (unsaved)")) {
            caption.setText(echo);
            shadowOf(node).setLabeledBy(caption);
            assertPrivateSiblings(node, caption);
        }
    }

    @Test public void aLatePinCaptionProtectsOtherControlsUnderEitherKindOfFocus() {
        var controller = Robolectric.buildService(AlphaAccessibilityService.class).create();
        try {
            var service = controller.get();
            var owner = shadowOf(service.getSystemService(UserManager.class));
            owner.setIsSystemUser(true);
            owner.setUserUnlocked(true);
            owner.setUserForeground(true);
            shadowOf(service.getSystemService(PowerManager.class)).setIsInteractive(true);
            var lock = shadowOf(service.getSystemService(KeyguardManager.class));
            lock.setKeyguardLocked(false);
            lock.setIsDeviceLocked(false);
            var number = field();
            number.setEditable(true);
            number.setHintText("Number");
            number.setFocused(true);
            var save = label("Save");
            save.setClickable(true);
            var root = siblings(number, save);
            for (int i = 0; i < AlphaControlPolicy.MAX_OBSERVED_NODES * 8; i++) shadowOf(root).addChild(label(""));
            shadowOf(service).setRootInActiveWindow(root);
            var ordinary = service.peekObservation(false, 12);
            assertEquals(AlphaControlPolicy.ScreenProtection.ScreenClear, ordinary.protection);
            assertTrue(ordinary.nodes.stream().anyMatch(node -> node.clickable && "Save".equals(node.text)));
            var pin = label("PIN");
            shadowOf(pin).setLabelFor(number);
            shadowOf(root).addChild(pin);
            shadowOf(service).setRootInActiveWindow(root);
            for (var input : List.of(true, false)) {
                number.setFocused(input);
                number.setAccessibilityFocused(!input);
                var protectedView = service.peekObservation(false, 12);
                assertEquals(AlphaControlPolicy.ScreenProtection.SensitiveView, protectedView.protection);
                assertTrue(protectedView.nodes.isEmpty());
            }
            var incomplete = siblings(number, save);
            shadowOf(incomplete).addChild(number);
            shadowOf(service).setRootInActiveWindow(incomplete);
            assertEquals(AlphaControlPolicy.ScreenProtection.SensitiveView, service.peekObservation(false, 12).protection);
        } finally {
            controller.destroy();
        }
    }

    @Implements(AccessibilityNodeInfo.class)
    public static class RelinkedCaption extends ShadowAccessibilityNodeInfo {
        @Override @Implementation
        protected boolean refresh() {
            if ("PIN".equals(getText())) setLabelFor(getParent().getChild(0));
            return super.refresh();
        }
    }

    @Test @Config(sdk = 32, shadows = RelinkedCaption.class)
    public void aNewlyLinkedCaptionCanRetireAnAlreadyPreparedFill() throws Exception {
        var number = field();
        number.setEditable(true);
        number.setHintText("Number");
        var caption = label("Reference");
        var handles = new HashMap<String, Object>();
        var items = capture(siblings(number, caption), true, handles);
        var captured = handles.get(AlphaAccessibilityService.matchControlByLabel(items, "Number", true).nodeId);
        var current = AlphaAccessibilityService.class.getDeclaredMethod("samePreparedField", captured.getClass(), AccessibilityNodeInfo.class);
        current.setAccessible(true);
        assertEquals(true, current.invoke(null, captured, number));
        caption.setText("PIN");
        assertEquals(false, current.invoke(null, captured, number));
    }

    @Implements(AccessibilityNodeInfo.class)
    public static class ListLabels extends ShadowAccessibilityNodeInfo {
        @Implementation(minSdk = 36)
        protected List<AccessibilityNodeInfo> getLabeledByList() {
            var label = super.getLabeledBy();
            return label == null ? List.of() : List.of(label);
        }

        @Override @Implementation
        protected AccessibilityNodeInfo getLabeledBy() { return null; }
    }

    @Test @Config(sdk = 36, shadows = ListLabels.class)
    public void aListOnlyLabelCanIdentifyAFieldAndProtectItsDraft() throws Exception {
        var node = field();
        node.setEditable(true);
        var caption = label("Message");
        shadowOf(node).setLabeledBy(caption);
        var fields = capture(siblings(caption, node), true, new HashMap<>());
        assertEquals(AlphaAccessibilityService.NamedControlOutcome.APPLIED,
            AlphaAccessibilityService.matchControlByLabel(fields, "Message", true).outcome);
        checkOneWayLabels();
    }

    @Test public void anInvalidLinkDoesNotFallBackToAnUnrelatedHint() throws Exception {
        var node = field();
        node.setEditable(true);
        node.setHintText("Search");
        var caption = label("Filter");
        caption.setVisibleToUser(false);
        shadowOf(node).setLabeledBy(caption);
        assertWithheld(node);
        caption.setVisibleToUser(true);
        caption.setPackageName("com.example.other");
        shadowOf(node).setLabeledBy(caption);
        assertWithheld(node);
        var overlay = AccessibilityWindowInfo.obtain();
        shadowOf(overlay).setId(19);
        caption.setPackageName(PACKAGE);
        shadowOf(caption).setAccessibilityWindowInfo(overlay);
        shadowOf(node).setLabeledBy(caption);
        assertWithheld(node);
        shadowOf(node).setLabeledBy(field());
        assertWithheld(node);
    }
}
