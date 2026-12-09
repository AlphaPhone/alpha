package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import ai.alphacompute.alphaphone.R;
import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayReviewQueueTest {

    @Test public void newestReviewCardPromotesImmediatelyAheadOfIgnoredOlderCardsAndCancelsCleanly() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            AlphaFloatingOverlayController overlay = mountedSheetOverlay(activity.get());
            List<Boolean> calendarShareChoices = new ArrayList<>();
            List<Boolean> browserOpenChoices = new ArrayList<>();
            List<Boolean> smsDraftChoices = new ArrayList<>();

            overlay.onProposalReview(
                "Share calendar events?",
                "Today's schedule",
                "Share",
                "Cancel",
                calendarShareChoices::add
            );
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Share calendar events?"));
            TextView badge = getField(overlay, "screenReviewQueueBadge");
            assertEquals(View.GONE, badge.getVisibility());

            overlay.onProposalReview(
                "Open website in Browser?",
                "https://example.com/",
                "Open link",
                "Cancel",
                browserOpenChoices::add
            );
            shadowOf(Looper.getMainLooper()).idle();
            LinearLayout activeCard = getField(overlay, "screenReviewRow");
            assertNotNull(findTextView(activeCard, "Open website in Browser?"));
            assertNotNull(findTextView(activeCard, "Open link"));
            badge = getField(overlay, "screenReviewQueueBadge");
            assertEquals(View.VISIBLE, badge.getVisibility());
            assertEquals("1 of 2", String.valueOf(badge.getText()));
            assertTrue(calendarShareChoices.isEmpty());

            overlay.onProposalReview(
                "Open text message draft?",
                "To: Carson",
                "Open draft",
                "Cancel",
                smsDraftChoices::add
            );
            shadowOf(Looper.getMainLooper()).idle();
            activeCard = getField(overlay, "screenReviewRow");
            assertNotNull(findTextView(activeCard, "Open text message draft?"));
            badge = getField(overlay, "screenReviewQueueBadge");
            assertEquals("1 of 3", String.valueOf(badge.getText()));

            assertTrue(findTextView(activeCard, "Cancel").performClick());
            assertEquals(List.of(false), smsDraftChoices);
            assertTrue(browserOpenChoices.isEmpty());
            assertTrue(calendarShareChoices.isEmpty());

            activeCard = getField(overlay, "screenReviewRow");
            assertNotNull(findTextView(activeCard, "Open website in Browser?"));
            badge = getField(overlay, "screenReviewQueueBadge");
            assertEquals("1 of 2", String.valueOf(badge.getText()));

            assertTrue(findTextView(activeCard, "Open link").performClick());
            assertEquals(List.of(true), browserOpenChoices);
            assertTrue(calendarShareChoices.isEmpty());

            activeCard = getField(overlay, "screenReviewRow");
            assertNotNull(findTextView(activeCard, "Share calendar events?"));
            badge = getField(overlay, "screenReviewQueueBadge");
            assertEquals(View.GONE, badge.getVisibility());

            assertTrue(findTextView(activeCard, "Cancel").performClick());
            assertEquals(List.of(false), calendarShareChoices);
            assertNull(getField(overlay, "screenReviewRow"));
        }
    }

    @Test public void submittingNewPromptPrunesAbandonedLocalReviewsWhilePreservingTrackedApprovals() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            AlphaFloatingOverlayController overlay = mountedSheetOverlay(activity.get());
            View root = getField(overlay, "rootView");
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);

            List<Boolean> staleLocalA = new ArrayList<>();
            List<Boolean> staleLocalB = new ArrayList<>();
            overlay.onProposalReview("Share calendar events?", "Earlier turn", "Share", "Cancel", staleLocalA::add);
            overlay.onProposalReview("Open dialer?", "Earlier dial", "Open dialer", "Cancel", staleLocalB::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open dialer?"));

            composer.setText("Open Browser and go to https://example.com");
            assertTrue(send.performClick());
            shadowOf(Looper.getMainLooper()).idle();

            assertNull(getField(overlay, "screenReviewRow"));
            assertEquals(1, staleLocalA.size());
            assertNull(staleLocalA.get(0));
            assertEquals(1, staleLocalB.size());
            assertNull(staleLocalB.get(0));

            callInstanceMethod(overlay, "cancelActiveTurnAndResetUi");
            shadowOf(Looper.getMainLooper()).idle();

            List<Boolean> trackedChoices = new ArrayList<>();
            List<Boolean> localChoices = new ArrayList<>();
            overlay.onTrackedProposalReview(
                "appr-slack-1",
                "slack",
                "Send Slack message?",
                "#general",
                "Send",
                "Cancel",
                trackedChoices::add
            );
            overlay.onProposalReview(
                "Open website in Browser?",
                "https://example.com/",
                "Open link",
                "Cancel",
                localChoices::add
            );
            shadowOf(Looper.getMainLooper()).idle();
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open website in Browser?"));
            assertEquals("1 of 2", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            composer.setText("Check my notes");
            assertTrue(send.performClick());
            shadowOf(Looper.getMainLooper()).idle();

            assertEquals(1, localChoices.size());
            assertNull(localChoices.get(0));
            assertTrue(trackedChoices.isEmpty());
            LinearLayout remainingCard = getField(overlay, "screenReviewRow");
            assertNotNull(findTextView(remainingCard, "Send Slack message?"));
            assertEquals("appr-slack-1", getField(overlay, "pendingReviewId"));
            assertEquals(View.GONE, ((TextView) getField(overlay, "screenReviewQueueBadge")).getVisibility());
        }
    }

    @Test public void trackedReviewDismissalHandlesBothQueuedAndActiveReviewsCleanly() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            AlphaFloatingOverlayController overlay = mountedSheetOverlay(activity.get());
            List<Boolean> firstTracked = new ArrayList<>();
            List<Boolean> secondTracked = new ArrayList<>();
            List<Boolean> thirdTracked = new ArrayList<>();

            overlay.onTrackedProposalReview("rev-1", "email", "Send email 1?", "First", "Send", "Cancel", firstTracked::add);
            overlay.onTrackedProposalReview("rev-2", "email", "Send email 2?", "Second", "Send", "Cancel", secondTracked::add);
            overlay.onTrackedProposalReview("rev-3", "email", "Send email 3?", "Third", "Send", "Cancel", thirdTracked::add);
            shadowOf(Looper.getMainLooper()).idle();

            assertEquals("rev-3", getField(overlay, "pendingReviewId"));
            assertEquals("1 of 3", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            overlay.dismissTrackedProposalReview("rev-2");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("rev-3", getField(overlay, "pendingReviewId"));
            assertEquals("1 of 2", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            overlay.dismissTrackedProposalReview("rev-3");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("rev-1", getField(overlay, "pendingReviewId"));
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Send email 1?"));
            assertEquals(View.GONE, ((TextView) getField(overlay, "screenReviewQueueBadge")).getVisibility());

            overlay.dismissTrackedProposalReview("rev-1");
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(getField(overlay, "screenReviewRow"));
            assertNull(getField(overlay, "pendingReviewId"));
            assertTrue(firstTracked.isEmpty());
            assertTrue(secondTracked.isEmpty());
            assertTrue(thirdTracked.isEmpty());
        }
    }

    @Test public void liveCoreScreenReviewStaysAheadWhileQueuedProposalsOrderNewestFirst() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            AlphaFloatingOverlayController overlay = mountedSheetOverlay(host);
            var session = new AlphaVoiceInteractionSession(
                host,
                new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host)
            );
            setField(overlay, "coreAssistVisit", session.new CoreAssistVisit());
            overlay.setSeeScreenEnabledForTest(true);

            List<Boolean> screenChoices = new ArrayList<>();
            List<Boolean> olderProposal = new ArrayList<>();
            List<Boolean> newerProposal = new ArrayList<>();

            overlay.onScreenReview("Press Save?", "Active screen control", screenChoices::add);
            overlay.onTrackedProposalReview("rev-old", "slack", "Older Slack?", "Old", "Send", "Cancel", olderProposal::add);
            overlay.onTrackedProposalReview("rev-new", "slack", "Newer Slack?", "New", "Send", "Cancel", newerProposal::add);
            shadowOf(Looper.getMainLooper()).idle();

            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Press Save?"));
            assertEquals("1 of 3", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            assertTrue(findTextView(getField(overlay, "screenReviewRow"), "Approve").performClick());
            assertEquals(List.of(true), screenChoices);
            assertEquals("rev-new", getField(overlay, "pendingReviewId"));
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Newer Slack?"));
            assertEquals("1 of 2", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            assertTrue(findTextView(getField(overlay, "screenReviewRow"), "Cancel").performClick());
            assertEquals(List.of(false), newerProposal);
            assertEquals("rev-old", getField(overlay, "pendingReviewId"));
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Older Slack?"));
            assertEquals(View.GONE, ((TextView) getField(overlay, "screenReviewQueueBadge")).getVisibility());
        }
    }

    private static AlphaFloatingOverlayController mountedSheetOverlay(Activity host) {
        AlphaFloatingOverlayController overlay =
            callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
        View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
        host.setContentView(root);
        setField(overlay, "rootView", root);
        callInstanceMethod(
            overlay,
            "setMode",
            from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET)
        );
        return overlay;
    }

    private static TextView findTextView(View view, String exactText) {
        if (view == null) return null;
        if (view instanceof TextView textView && exactText.equals(String.valueOf(textView.getText()))) {
            return textView;
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextView(group.getChildAt(i), exactText);
                if (found != null) return found;
            }
        }
        return null;
    }
}
