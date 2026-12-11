package ai.alphacompute.control;

import android.graphics.Rect;
import java.util.List;
import org.junit.Assert;
import org.junit.Test;

public final class AlphaAccessibilityServiceMatchControlTest {

    private static AlphaAccessibilityService.SerializedNode node(
        String id,
        String text,
        String contentDesc,
        String hint,
        boolean clickable,
        boolean editable,
        boolean sensitive
    ) {
        return new AlphaAccessibilityService.SerializedNode(
            id,
            editable ? "input" : "button",
            "",
            text,
            contentDesc,
            hint,
            new Rect(0, 0, 100, 50),
            clickable,
            editable,
            false,
            sensitive
        );
    }

    @Test
    public void matchesUniqueClickableControlIgnoringCaseAndWhitespace() {
        List<AlphaAccessibilityService.SerializedNode> nodes = List.of(
            node("n1", "Save   Note", "", "", true, false, false),
            node("n2", "Delete", "", "", true, false, false)
        );
        AlphaAccessibilityService.ControlMatchResult result =
            AlphaAccessibilityService.matchControlByLabel(nodes, "  save note ", false);
        Assert.assertEquals(AlphaAccessibilityService.NamedControlOutcome.APPLIED, result.outcome);
        Assert.assertEquals("n1", result.nodeId);
    }

    @Test
    public void rejectsAmbiguousMatchesAndSensitiveNodes() {
        List<AlphaAccessibilityService.SerializedNode> duplicate = List.of(
            node("n1", "Open", "", "", true, false, false),
            node("n2", "", "Open", "", true, false, false)
        );
        AlphaAccessibilityService.ControlMatchResult ambig =
            AlphaAccessibilityService.matchControlByLabel(duplicate, "Open", false);
        Assert.assertEquals(AlphaAccessibilityService.NamedControlOutcome.AMBIGUOUS, ambig.outcome);
        Assert.assertNull(ambig.nodeId);

        List<AlphaAccessibilityService.SerializedNode> sensitive = List.of(
            node("n3", "Password", "", "", true, true, true)
        );
        AlphaAccessibilityService.ControlMatchResult hidden =
            AlphaAccessibilityService.matchControlByLabel(sensitive, "Password", true);
        Assert.assertEquals(AlphaAccessibilityService.NamedControlOutcome.NOT_FOUND, hidden.outcome);
        Assert.assertNull(hidden.nodeId);
    }

    @Test
    public void enforcesEditableRequirementForFillAndReturnsDisabledForReadOnly() {
        List<AlphaAccessibilityService.SerializedNode> nodes = List.of(
            node("n1", "", "", "Search contacts", true, true, false),
            node("n2", "Read Only Title", "", "", true, false, false)
        );
        AlphaAccessibilityService.ControlMatchResult editable =
            AlphaAccessibilityService.matchControlByLabel(nodes, "Search contacts", true);
        Assert.assertEquals(AlphaAccessibilityService.NamedControlOutcome.APPLIED, editable.outcome);
        Assert.assertEquals("n1", editable.nodeId);

        AlphaAccessibilityService.ControlMatchResult readOnly =
            AlphaAccessibilityService.matchControlByLabel(nodes, "Read Only Title", true);
        Assert.assertEquals(AlphaAccessibilityService.NamedControlOutcome.DISABLED, readOnly.outcome);
        Assert.assertNull(readOnly.nodeId);
    }
}
