package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.R;
import ai.eliza.os.agent.AgentChannel;
import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayReviewQueueTest {

    private static AlphaOverlayChatClient.ConversationSummary chat(String id, String room) {
        return new AlphaOverlayChatClient.ConversationSummary(id, room, "Chat", 1);
    }

    private static void startGuardedChat(AlphaFloatingOverlayController overlay) {
        callInstanceMethod(overlay, "requestChatSwitch",
            from(AlphaOverlayChatClient.ConversationSummary.class, null), from(List.class, List.of()));
    }

    private static void chooseSavedChat(AlphaFloatingOverlayController overlay, String id, String room) {
        callInstanceMethod(overlay, "requestChatSwitch",
            from(AlphaOverlayChatClient.ConversationSummary.class, chat(id, room)), from(List.class, List.of()));
    }

    private static void showSavedMessages(AlphaFloatingOverlayController overlay, AlphaOverlayChatClient.StoredMessage... rows) {
        callInstanceMethod(overlay, "requestChatSwitch",
            from(AlphaOverlayChatClient.ConversationSummary.class, chat("one", "room")), from(List.class, List.of(rows)));
    }

    // spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"
    @Test public void onlyTheLatestSavedQuestionInThisVisitCanSubmitAndOnlyOnce() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var owner = new AlphaAgentService.Session(5, "owner");
            var serving = new AtomicReference<>(owner);
            var overlay = new AlphaFloatingOverlayController(activity.get(), serving::get);
            reopenSheetOverlay(overlay, activity.get());
            var client = overlay.chatClientForTest();
            client.configureAgentForTest(() -> null, () -> {}, cb -> () -> {}, 15_000L, 200L);
            try {
                View root = getField(overlay, "rootView");
                EditText editor = getField(overlay, "inputField");
                var first = new AlphaOverlayChatClient.StoredMessage("1", false,
                    "Coffee?\n[CHOICE:maps-share id=coffee]\nCoffee please=Coffee\nNo coffee=Skip coffee\n[/CHOICE]", 1, null);
                var next = new AlphaOverlayChatClient.StoredMessage("2", true, "What about lunch?", 2, null);
                var last = new AlphaOverlayChatClient.StoredMessage("3", false,
                    "Lunch?\n[CHOICE:maps-share id=lunch]\nLunch please=Lunch\nNo lunch=Skip lunch\n[/CHOICE]", 3, null);
                showSavedMessages(overlay, first, next);
                assertFalse(findTextView(root, "Coffee").isEnabled());
                showSavedMessages(overlay, first, next, last);
                var older = findTextView(root, "Coffee");
                var original = findTextView(root, "Lunch");
                assertFalse(older.isEnabled());
                assertTrue(original.isEnabled());
                older.performClick();
                assertFalse(overlay.isTurnInFlight());

                callInstanceMethod(overlay, "setMode", from(AlphaFloatingOverlayController.Mode.class,
                    AlphaFloatingOverlayController.Mode.SHEET));
                assertFalse(original.isAttachedToWindow());
                original.performClick();
                assertFalse(overlay.isTurnInFlight());
                var current = findTextView(root, "Lunch");
                assertTrue(current.isEnabled());
                serving.set(new AlphaAgentService.Session(5, "other"));
                current.performClick();
                assertFalse(overlay.isTurnInFlight());
                assertEquals("", editor.getText().toString());
                serving.set(owner);
                assertTrue(current.performClick());
                assertTrue(overlay.isTurnInFlight());
                assertNotNull(findTextView(root, "Lunch please"));
                assertFalse(current.isEnabled());
                callInstanceMethod(overlay, "cancelActiveTurnAndResetUi");
                showSavedMessages(overlay, last);
                assertFalse(findTextView(root, "Lunch").isEnabled());
                var otherOption = findTextView(root, "Skip lunch");
                assertFalse(otherOption.isEnabled());
                otherOption.performClick();
                assertFalse(overlay.isTurnInFlight());
                var thread = new AlphaOverlayChatClient.StoredMessage("4", false,
                    "[CHOICE:inbox-thread-lunch id=lunch]\nreply=Reply to Alex\nsnooze=Snooze\narchive=Archive\n[/CHOICE]", 4, null);
                showSavedMessages(overlay, thread);
                var archive = findTextView(root, "Archive");
                assertTrue(archive.isEnabled());
                assertEquals(LinearLayout.VERTICAL, ((LinearLayout) archive.getParent()).getOrientation());
                assertEquals(Math.round(48 * root.getResources().getDisplayMetrics().density), archive.getMinHeight());
                showSavedMessages(overlay, first);
                assertTrue(findTextView(root, "Coffee").isEnabled());
            } finally {
                client.close();
            }
        }
    }

    // spec/app/assistant/chats.md, "A question of Alpha's is answered once, and again only when its answer could not be sent"
    @Test public void unfinishedQuestionsAndBusyOrRefusedAnswersLeaveTheComposerAndQuestionUntouched() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = new AlphaFloatingOverlayController(activity.get(), () -> new AlphaAgentService.Session(5, "owner"));
            reopenSheetOverlay(overlay, activity.get());
            var client = overlay.chatClientForTest();
            client.configureAgentForTest(() -> null, () -> {}, cb -> () -> {}, 15_000L, 200L);
            try {
                View root = getField(overlay, "rootView");
                EditText editor = getField(overlay, "inputField");
                client.activateConversation(chat("one", "room"), 5);
                String reply = "Choose\n[CHOICE:maps-share id=travel]\nHide Ask Alpha=Hide\nWalk there=Walk\n[/CHOICE]";
                overlay.beginAssistantTurnForTest();
                overlay.onAssistantDelta(reply);
                shadowOf(Looper.getMainLooper()).idle();
                var partial = findTextView(root, "Walk");
                assertFalse(partial.isEnabled());
                overlay.onAssistantDone(reply, false);
                shadowOf(Looper.getMainLooper()).idle();
                partial.performClick();
                assertFalse(overlay.isTurnInFlight());
                var walk = findTextView(root, "Walk");
                assertTrue(walk.isEnabled());
                editor.setText("  Unsent words  ");
                editor.setSelection(2, 8);
                assertFalse(walk.isEnabled());
                walk.performClick();
                assertEquals("  Unsent words  ", editor.getText().toString());
                assertEquals(2, editor.getSelectionStart());
                assertEquals(8, editor.getSelectionEnd());
                editor.setText("");
                overlay.onProposalReview("Review?", "Details", "Continue", "Cancel", ignored -> {});
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(walk.isEnabled());
                walk.performClick();
                assertFalse(overlay.isTurnInFlight());
                assertEquals("", editor.getText().toString());
                assertTrue(findTextView(getField(overlay, "screenReviewRow"), "Cancel").performClick());
                assertTrue(findTextView(root, "Hide").performClick());
                assertFalse(overlay.isTurnInFlight());
                assertEquals("", editor.getText().toString());
                assertTrue(walk.isEnabled());
                assertTrue(walk.performClick());
                assertTrue(overlay.isTurnInFlight());
                assertNotNull(findTextView(root, "Walk there"));
            } finally {
                client.close();
            }
        }
    }

    @Test public void anUnsentDraftAndSelectionStayWithOnlyTheirExactRoomOwnerAndEpoch() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var serving = new AtomicReference<>(new AlphaAgentService.Session(5, "owner"));
            var overlay = new AlphaFloatingOverlayController(activity.get(), serving::get);
            reopenSheetOverlay(overlay, activity.get());
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            EditText editor = getField(overlay, "inputField");
            client.activateConversation(chat("one", "room"), 5);
            editor.setText("  exact words  ");
            editor.setSelection(2, 7);
            startGuardedChat(overlay);
            assertEquals("", editor.getText().toString());
            assertEquals("", client.activeConversationId());
            editor.setText("new chat draft");
            chooseSavedChat(overlay, "one", "other-room");
            assertEquals("", editor.getText().toString());
            chooseSavedChat(overlay, "one", "room");
            assertEquals("  exact words  ", editor.getText().toString());
            assertEquals(2, editor.getSelectionStart());
            assertEquals(7, editor.getSelectionEnd());
            startGuardedChat(overlay);
            assertEquals("new chat draft", editor.getText().toString());

            for (var other : List.of(new AlphaAgentService.Session(5, "other"), new AlphaAgentService.Session(6, "owner"))) {
                serving.set(other);
                overlay.onResidentChanged();
                shadowOf(Looper.getMainLooper()).idle();
                reopenSheetOverlay(overlay, activity.get());
                chooseSavedChat(overlay, "one", "room");
                EditText replacement = getField(overlay, "inputField");
                assertEquals("", replacement.getText().toString());
                assertEquals("one", client.activeConversationId());
            }
            client.close();
        }
    }

    // spec/app/calendar/sharing.md, "A late answer belongs to the message that asked for the edit"
    @Test public void residentCalendarAnswerStaysWithTheOldQuestionWithoutReopeningSpeakingOrReplacingADraft() {
        for (String scenario : List.of("later", "collapsed", "detached", "empty", "other-owner", "session", "chat", "hidden", "locked", "changed")) {
            try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
                var host = activity.get();
                var users = shadowOf(host.getSystemService(android.os.UserManager.class));
                users.setUserForeground(true);
                users.setUserUnlocked(true);
                users.setIsSystemUser(true);
                shadowOf(host.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
                var lock = shadowOf(host.getSystemService(android.app.KeyguardManager.class));
                lock.setKeyguardLocked(false);
                lock.setIsDeviceLocked(false);
                var owner = new AlphaAgentService.Session(5, "owner");
                var serving = new AtomicReference<>(owner);
                var overlay = new AlphaFloatingOverlayController(host, serving::get);
                reopenSheetOverlay(overlay, host);
                AlphaOverlayChatClient client = getField(overlay, "chatClient");
                try {
                    client.activateConversation(chat("one", "room"), 5);
                    java.util.concurrent.atomic.AtomicLong epoch = getField(overlay, "uiTurnEpoch");
                    epoch.incrementAndGet();
                    setField(overlay, "turnInFlight", true);
                    callInstanceMethod(overlay, "appendMessageBubble", from(boolean.class, true), from(String.class, "Am I free?"));
                    var receive = overlay.captureCalendarAnswer(owner, "one", scenario.equals("changed") ? "Different" : "Am I free?");
                    assertNotNull(receive);
                    overlay.onAssistantDone(scenario.equals("empty") ? "" : "Choose calendars", false);
                    shadowOf(Looper.getMainLooper()).idle();
                    ViewGroup rows = getField(overlay, "messagesList");
                    View question = rows.getChildAt(rows.getChildCount() - 1);
                    overlay.beginAssistantTurnForTest();
                    overlay.onAssistantDone("Other answer", false);
                    shadowOf(Looper.getMainLooper()).idle();
                    EditText editor = getField(overlay, "inputField");
                    editor.setText("Unsent draft");
                    switch (scenario) {
                        case "collapsed" -> {
                            setField(overlay, "fallbackServiceHost", host);
                            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
                            overlay.collapseSheet();
                            assertSame(rows, getField(overlay, "messagesList"));
                        }
                        case "detached" -> {
                            overlay.collapseSheet();
                            assertNull(getField(overlay, "messagesList"));
                        }
                        case "other-owner" -> serving.set(new AlphaAgentService.Session(5, "other"));
                        case "session" -> serving.set(new AlphaAgentService.Session(6, "owner"));
                        case "chat" -> client.activateConversation(chat("two", "other-room"), 5);
                        case "hidden" -> setField(overlay, "protectedForeground", true);
                        case "locked" -> lock.setKeyguardLocked(true);
                    }
                    var mode = overlay.currentMode();
                    receive.accept("No conflicts");
                    receive.accept("Duplicate");
                    shadowOf(Looper.getMainLooper()).idle();
                    boolean retained = List.of("later", "collapsed", "empty").contains(scenario);
                    assertEquals(scenario, retained, findTextView(question, "No conflicts") != null);
                    assertNull(findTextView(rows.getChildAt(rows.getChildCount() - 1), "No conflicts"));
                    assertNull(findTextView(rows, "Duplicate"));
                    assertEquals(mode, overlay.currentMode());
                    assertEquals("Unsent draft", editor.getText().toString());
                    assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
                } finally {
                    org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
                    lock.setKeyguardLocked(false);
                    client.close();
                }
            }
        }
    }

    // spec/app/drive/agent.md, "Story: Execute approved Drive actions with phone-verified cards, live revocation, untrusted-data framing and strict bounds"
    @Test public void longStandaloneReviewsScrollWithoutHidingEitherChoice() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
            shadowOf(host.getSystemService(android.os.PowerManager.class)).setIsInteractive(true);
            var lock = shadowOf(host.getSystemService(android.app.KeyguardManager.class));
            lock.setIsDeviceLocked(false);
            lock.setKeyguardLocked(false);
            var overlay = new AlphaFloatingOverlayController(host, () -> new AlphaAgentService.Session(5, "owner"));
            org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true);
            try {
                List<Boolean> choices = new ArrayList<>();
                String detail = "Google account owner@example.test\n" + "Edit document line\n".repeat(160) + "Final edit";
                overlay.externalReviewPresenter().showReview("drive:1", "drive", "Edit document?", detail,
                    "Approve", "Decline", choices::add);
                shadowOf(Looper.getMainLooper()).idle();
                ViewGroup window = getField(overlay, "standaloneReviewWindow");
                assertNotNull(window);
                int size = Math.round(320 * host.getResources().getDisplayMetrics().density);
                window.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.AT_MOST));
                window.layout(0, 0, size, window.getMeasuredHeight());
                TextView contents = findTextView(window, detail);
                assertNotNull(contents);
                assertTrue(contents.getParent() instanceof android.widget.ScrollView);
                var scroll = (android.widget.ScrollView) contents.getParent();
                assertTrue(scroll.getHeight() > 0 && scroll.canScrollVertically(1));
                scroll.scrollTo(0, contents.getHeight());
                assertTrue(scroll.getScrollY() > 0);
                assertFalse(scroll.canScrollVertically(1));
                for (String label : List.of("Approve", "Decline")) {
                    TextView button = findTextView(window, label);
                    assertNotNull(button);
                    var bounds = new android.graphics.Rect();
                    button.getDrawingRect(bounds);
                    window.offsetDescendantRectToMyCoords(button, bounds);
                    assertTrue(label, bounds.height() > 0 && bounds.top >= 0 && bounds.bottom <= window.getHeight());
                }
                assertTrue(choices.isEmpty());
                assertTrue(findTextView(window, "Decline").performClick());
                assertEquals(List.of(false), choices);
                assertFalse(overlay.hasStandaloneReviewWindowForTest());

                overlay.externalReviewPresenter().showReview("drive:2", "drive", "Edit document?", "Final edit",
                    "Approve", "Decline", choices::add);
                shadowOf(Looper.getMainLooper()).idle();
                ViewGroup dimmed = getField(overlay, "standaloneReviewWindow");
                dimmed.layout(0, 0, size, size);
                for (float y : new float[] {1, -20}) {
                    assertTrue(overlay.hasStandaloneReviewWindowForTest());
                    var tap = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, size / 2f, y, 0);
                    dimmed.dispatchTouchEvent(tap);
                    tap.recycle();
                }
                assertEquals(java.util.Arrays.asList(false, null), choices);
                assertFalse(overlay.hasStandaloneReviewWindowForTest());
            } finally {
                callInstanceMethod(overlay, "dismissStandaloneReviewCards");
                org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(false);
                overlay.chatClientForTest().close();
            }
        }
    }

    // spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
    @Test public void delayedEmailReviewStaysAfterItsOwnReplyOrRequestWhenTheReplyWasEmpty() {
        for (String reply : List.of("Email prepared", "")) {
            try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
                var overlay = mountedSheetOverlay(activity.get());
                AlphaOverlayChatClient client = getField(overlay, "chatClient");
                client.activateConversation(chat("one", "room"), 5);
                var coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, null);
                client.setReviewCoordinatorForTest(coordinator);
                try {
                    overlay.beginAssistantTurnForTest();
                    ViewGroup rows = getField(overlay, "messagesList");
                    if (reply.isEmpty()) {
                        callInstanceMethod(overlay, "appendMessageBubble", from(boolean.class, true), from(String.class, "Write an email"));
                    }
                    var offered = client.conversationReviews(() -> true);
                    overlay.onAssistantDone(reply, false);
                    shadowOf(Looper.getMainLooper()).idle();
                    View anchor = rows.getChildAt(rows.getChildCount() - 1);
                    assertNotNull(anchor);
                    overlay.beginAssistantTurnForTest();
                    overlay.onAssistantDone("Unrelated reply", false);
                    shadowOf(Looper.getMainLooper()).idle();
                    View later = rows.getChildAt(rows.getChildCount() - 1);
                    var draft = new AlphaHeadlessReviewCoordinator.EmailDraft("request", List.of("a@example.com"),
                        List.of(), "Lunch", "Noon");
                    assertTrue(coordinator.presentEmailDraft(draft, offered));
                    shadowOf(Looper.getMainLooper()).idle();
                    View card = getField(overlay, "screenReviewRow");
                    assertNotNull(card);
                    assertEquals(rows.indexOfChild(anchor) + 1, rows.indexOfChild(card));
                    assertTrue(rows.indexOfChild(card) < rows.indexOfChild(later));
                } finally {
                    client.close();
                }
            }
        }
    }

    // spec/app/assistant/cards.md, "A pending phone-step review card stays anchored to the turn that offered it"
    // spec/app/assistant/chats.md, "The conversation keeps its newest message in view until the owner scrolls up from it"
    @Test public void emailAfterAHostChangeKeepsItsReplyAndDoesNotPullTheReaderToALaterTurn() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var host = activity.get();
            var overlay = mountedSheetOverlay(host);
            setField(overlay, "activeWindowType", android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            var coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, null);
            client.setReviewCoordinatorForTest(coordinator);
            var main = shadowOf(Looper.getMainLooper());
            try {
                client.activateConversation(chat("one", "room"), 5);
                overlay.beginAssistantTurnForTest();
                var offered = client.conversationReviews(() -> true);
                var reply = new AlphaOverlayChatClient.StreamedReply("Draft an email");
                client.consumeEventObject(new JSONObject().put("type", "delta").put("text", "Draft ready"), reply, null, false);
                main.idle();
                overlay.onAccessibilityDisconnected();
                main.idle();
                reopenSheetOverlay(overlay, host);
                assertNull(getField(overlay, "activeAssistantBubble"));
                var values = new JSONObject().put("mode", "local-compose").put("targetId", "inbox")
                    .put("emailDraft", new JSONObject().put("requestMessageId", "mail").put("subject", "Lunch"));
                var action = new JSONObject().put("action", "INBOX_COMPOSE_EMAIL").put("data", new JSONObject().put("values", values));
                client.consumeEventObject(new JSONObject().put("type", "done").put("actionResults", new JSONArray().put(action)),
                    reply, null, false);
                overlay.onAssistantDone(reply.words.toString(), false);
                main.idle();
                ViewGroup rows = getField(overlay, "messagesList");
                View anchor = rows.getChildAt(rows.getChildCount() - 1);
                assertNotNull(findTextView(anchor, "Draft ready"));
                overlay.beginAssistantTurnForTest();
                overlay.onAssistantDone("Later reply", false);
                main.idle();
                View later = rows.getChildAt(rows.getChildCount() - 1);
                assertNotNull(findTextView(later, "Later reply"));

                View transcript = getField(overlay, "messagesScroll");
                int size = Math.round(320 * host.getResources().getDisplayMetrics().density);
                anchor.setMinimumHeight(size * 2);
                later.setMinimumHeight(size * 2);
                Runnable layout = () -> {
                    rows.forceLayout();
                    transcript.forceLayout();
                    int exact = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY);
                    transcript.measure(exact, exact);
                    transcript.layout(0, 0, size, size);
                };
                layout.run();
                assertTrue(transcript.getScrollY() > size);
                int reading = size / 2;
                transcript.scrollTo(0, reading);
                assertTrue(coordinator.presentEmailDraft(reply.pendingEmailDraft, offered));
                main.idle();
                layout.run();
                View card = getField(overlay, "screenReviewRow");
                assertNotNull(card);
                assertEquals(rows.indexOfChild(anchor) + 1, rows.indexOfChild(card));
                assertTrue(rows.indexOfChild(card) < rows.indexOfChild(later));
                assertEquals(reading, transcript.getScrollY());
                assertTrue(findTextView(card, "Cancel").performClick());
                assertFalse(coordinator.presentEmailDraft(reply.pendingEmailDraft, offered));
                main.idle();
                assertNull(getField(overlay, "screenReviewRow"));
            } finally {
                client.close();
            }
        }
    }

    @Test public void contactLookupCannotCarryAnEmailAcrossAReturnToTheSameChatOrResidentChange() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = mountedSheetOverlay(activity.get());
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            client.activateConversation(chat("one", "room"), 5);
            var coordinator = new AlphaHeadlessReviewCoordinator(true, query -> {
                client.adoptConversation("other");
                client.activateConversation(chat("one", "room"), 5);
                return null;
            }, null, null);
            client.setReviewCoordinatorForTest(coordinator);
            try {
                var draft = new AlphaHeadlessReviewCoordinator.EmailDraft("request", List.of(),
                    List.of("Jordan"), "Lunch", "Noon");
                assertFalse(coordinator.presentEmailDraft(draft, client.conversationReviews(() -> true)));
                var retired = client.conversationReviews(() -> true);
                client.invalidateResident();
                assertFalse(retired.isCurrent());
                assertTrue(coordinator.captureSnapshot(false).summaries().isEmpty());
                shadowOf(Looper.getMainLooper()).idle();
                assertNull(getField(overlay, "screenReviewRow"));
            } finally {
                client.close();
            }
        }
    }

    // spec/kit/attempt.md, "A sent attempt ends as its own answer says, or as unknown when no answer can be trusted"
    @Test public void aSendThatFailedIsToldInTheNextChatButNeverToTheNextOwner() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = mountedSheetOverlay(activity.get());
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            var executor = Executors.newSingleThreadExecutor();
            var coordinator = new AlphaHeadlessReviewCoordinator(true, null, null, executor);
            client.setReviewCoordinatorForTest(coordinator);
            var main = shadowOf(Looper.getMainLooper());
            byte[] drafts = new JSONObject().put("drafts", new JSONArray().put(new JSONObject()
                .put("id", "dr-1").put("channel", "C1").put("text", "Hello").put("revision", 1))).toString()
                .getBytes(StandardCharsets.UTF_8);
            try {
                for (String next : List.of("chat", "chat again", "owner")) {
                    client.activateConversation(chat("one", "room"), 5);
                    var answer = new CompletableFuture<AgentChannel.Response>();
                    AlphaHeadlessReviewCoordinator.Rpc rpc = (method, path, body) -> "POST".equals(method) ? answer
                        : CompletableFuture.completedFuture(AlphaHeadlessReviewCoordinator.ROUTE_SLACK_DRAFTS.equals(path)
                            ? new AgentChannel.Response(200, drafts) : null);
                    var offered = client.conversationReviews(() -> true);
                    assertEquals(next, 1, coordinator.pollAndReviewPending(rpc, offered, java.util.Set.of(), Instant.now()));
                    main.idle();
                    var approve = new AlphaHeadlessReviewCoordinator.PendingReviewDecision("slack:dr-1", "approve");
                    assertEquals(1, coordinator.applyDecisions(coordinator.captureSnapshot(false), List.of(approve), offered).size());
                    main.idle();
                    if ("owner".equals(next)) {
                        overlay.onResidentChanged();
                        main.idle();
                        reopenSheetOverlay(overlay, activity.get());
                    } else {
                        callInstanceMethod(overlay, "startNewChatFromOverlay");
                    }
                    assertNull(next, getField(overlay, "screenReviewRow"));
                    answer.complete(new AgentChannel.Response(200, "{\"phase\":\"not_sent\"}".getBytes(StandardCharsets.UTF_8)));
                    executor.submit(() -> {}).get(5, TimeUnit.SECONDS);
                    main.idle();
                    assertEquals(next, "owner".equals(next) ? null : "outcome:slack:dr-1", getField(overlay, "pendingReviewId"));
                }
            } finally {
                client.close();
            }
        }
    }

    @Test public void onlyAnExplicitCurrentDiscardMayDropTheMessageAndAttachment() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = mountedSheetOverlay(activity.get());
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            client.activateConversation(chat("one", "room"), 5);
            EditText editor = getField(overlay, "inputField");
            editor.setText("keep this");
            overlay.addPendingAttachmentForTest(new AlphaOverlayAttachments.AttachmentItem(
                "id", "file.txt", "text/plain", "YQ==", false));
            for (String decision : List.of("cancel", "edit", "approve")) {
                startGuardedChat(overlay);
                shadowOf(Looper.getMainLooper()).idle();
                View card = getField(overlay, "screenReviewRow");
                assertNotNull(card);
                TextView discard = findTextView(card, "Discard");
                TextView keep = findTextView(card, "Keep editing");
                assertNotNull(discard);
                assertNotNull(keep);
                if (decision.equals("edit")) editor.setText("edited");
                assertTrue((decision.equals("cancel") ? keep : discard).performClick());
                if (!decision.equals("approve")) {
                    assertEquals("one", client.activeConversationId());
                    assertEquals(decision.equals("cancel") ? "keep this" : "edited", editor.getText().toString());
                    assertEquals(1, overlay.pendingAttachmentCount());
                }
            }
            assertEquals("", editor.getText().toString());
            assertEquals("", client.activeConversationId());
            assertEquals(0, overlay.pendingAttachmentCount());
            client.close();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Config(qualifiers = "w412dp-h915dp")
    @Test public void failedHistoryReadAndAnActiveTurnKeepTheOldDestinationAndEdits() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var owner = new AlphaAgentService.Session(1, "owner");
            var serving = new AtomicReference<>(owner);
            var overlay = new AlphaFloatingOverlayController(activity.get(), serving::get);
            reopenSheetOverlay(overlay, activity.get());
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            client.configureAgentForTest(() -> null, null, null, 1000L, 20L);
            client.activateConversation(chat("one", "room"), owner.epoch());
            EditText editor = getField(overlay, "inputField");
            editor.setText("one");
            callInstanceMethod(overlay, "selectHistoryConversation",
                from(AlphaOverlayChatClient.ConversationSummary.class, chat("two", "second")));
            editor.setText("newer words");
            ExecutorService worker = getField(client, "worker");
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("one", client.activeConversationId());
            assertEquals("newer words", editor.getText().toString());
            overlay.beginAssistantTurnForTest();
            startGuardedChat(overlay);
            assertEquals("one", client.activeConversationId());
            assertEquals("newer words", editor.getText().toString());
            assertTrue(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
            callInstanceMethod(overlay, "cancelActiveTurnAndResetUi");
            overlay.setSeeScreenEnabledForTest(true);
            var listing = new JSONArray();
            for (int i = 1; i <= 6; i++) listing.put(new JSONObject().put("id", "private-" + i)
                .put("roomId", "room-" + i).put("title", "Private subject").put("updatedAt", 10 - i));
            var chats = new JSONObject().put("body", new JSONObject().put("conversations", listing).toString());
            var messages = new JSONObject().put("body", """
                {"messages":[{"id":"reply","text":"Restored answer","role":"assistant"}]}
                """);
            var paths = new java.util.concurrent.CopyOnWriteArrayList<String>();
            record DelayedRead(CompletableFuture<Void> requested, CompletableFuture<JSONObject> release) {}
            var delayed = new AtomicReference<DelayedRead>();
            var channel = AlphaBrokerTurnBridgeTest.channelWithRoutes("""
                [{"method":"GET","path":"/api/conversations"},{"method":"GET","path":"/api/conversations/private-1/messages"},
                 {"method":"GET","path":"/api/conversations/private-2/messages"}]
                """, null, (path, payload) -> {
                    paths.add(path);
                    if (path.equals("/api/conversations")) return chats;
                    if (path.equals("/api/conversations/private-2/messages")) return null;
                    var read = delayed.getAndSet(null);
                    if (read == null) return messages;
                    read.requested().complete(null);
                    return read.release().join();
                });
            try {
                client.configureAgentForTest(() -> channel, null, null, 1000L, 20L);
                View send = getField(overlay, "sendButton");
                java.util.function.Consumer<String> submit = text -> {
                    editor.setText(text);
                    assertTrue(send.performClick());
                    assertFalse(overlay.isTurnInFlight());
                };
                submit.accept("Press Add attachment");
                submit.accept("Press Search chat");
                submit.accept("Press Chat history on the Ask Alpha sheet");
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
                ViewGroup list = getField(overlay, "sheetHistoryList");
                assertEquals(6, list.getChildCount());
                submit.accept("What controls are on the Ask Alpha sheet?");
                ViewGroup transcript = getField(overlay, "messagesList");
                var descriptions = new ArrayList<View>();
                transcript.getChildAt(transcript.getChildCount() - 1).findViewsWithText(descriptions,
                    "Open chat in position 1", View.FIND_VIEWS_WITH_TEXT);
                assertEquals(1, descriptions.size());
                String answer = ((TextView) descriptions.get(0)).getText().toString();
                assertFalse(answer.contains("Open chat in position 6"));
                assertFalse(answer.contains("Private subject") || answer.contains("private-") || answer.contains("room-"));
                String open = "Press Open chat in position 1 on the Ask Alpha sheet";
                for (String position : List.of("01", "6", "1 private")) {
                    String invalid = open.replace("1", position);
                    submit.accept(invalid);
                    assertEquals(invalid, editor.getText().toString());
                }
                var scroll = (View) list.getParent();
                scroll.scrollTo(0, 1);
                submit.accept(open);
                assertEquals(open, editor.getText().toString());
                scroll.scrollTo(0, 0);
                serving.set(new AlphaAgentService.Session(1, "other"));
                submit.accept(open);
                assertEquals(open, editor.getText().toString());
                serving.set(owner);
                assertEquals(List.of("/api/conversations"), paths);
                TextView status = getField(overlay, "sheetHistoryStatus");
                String moved = "Chat moved out of view. Choose again.";
                for (boolean fail : List.of(false, true)) {
                    var read = new DelayedRead(new CompletableFuture<>(), new CompletableFuture<>());
                    delayed.set(read);
                    try {
                        submit.accept(open);
                        read.requested().get(5, TimeUnit.SECONDS);
                        scroll.scrollTo(0, 1);
                        scroll.scrollTo(0, 0);
                        assertEquals(moved, status.getText().toString());
                    } finally {
                        read.release().complete(fail ? null : messages);
                    }
                    worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                    shadowOf(Looper.getMainLooper()).idle();
                    assertEquals(moved, status.getText().toString());
                    assertEquals("one", client.activeConversationId());
                    assertTrue(list.isShown());
                    assertNull(findTextView(transcript, "Restored answer"));
                }
                submit.accept(open);
                assertTrue(list.getChildAt(1).performClick());
                scroll.scrollTo(0, 1);
                scroll.scrollTo(0, 0);
                assertEquals("Opening chat…", status.getText().toString());
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("Could not open conversation.", status.getText().toString());
                assertEquals("one", client.activeConversationId());
                submit.accept(open);
                editor.setText("Newer edit");
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idle();
                assertEquals("one", client.activeConversationId());
                assertEquals("Newer edit", editor.getText().toString());
                record LateRead(boolean newerNotice, JSONObject reply) {}
                for (var late : List.of(new LateRead(false, null), new LateRead(true, null), new LateRead(true, messages))) {
                    var read = new DelayedRead(new CompletableFuture<>(), new CompletableFuture<>());
                    delayed.set(read);
                    try {
                        submit.accept(open);
                        read.requested().get(5, TimeUnit.SECONDS);
                        assertEquals("Opening chat…", status.getText().toString());
                        editor.setText("Keep this draft");
                        editor.setSelection(5, 9);
                        if (late.newerNotice()) {
                            setField(overlay, "pendingScreenReviewRequiresCoreVisit", true);
                            assertTrue(list.getChildAt(1).performClick());
                        }
                    } finally {
                        setField(overlay, "pendingScreenReviewRequiresCoreVisit", false);
                        read.release().complete(late.reply());
                    }
                    worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                    shadowOf(Looper.getMainLooper()).idle();
                    assertEquals("one", client.activeConversationId());
                    assertEquals("room", client.draftRoute().room());
                    assertEquals("Keep this draft", editor.getText().toString());
                    assertEquals(5, editor.getSelectionStart());
                    assertEquals(9, editor.getSelectionEnd());
                    assertTrue(list.isShown());
                    if (late.newerNotice()) {
                        assertTrue(status.isShown());
                        assertEquals("Finish the current turn or review before switching chats.", status.getText().toString());
                    } else {
                        assertFalse(status.isShown());
                        assertEquals("", status.getText().toString());
                    }
                }
                submit.accept(open);
                worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
                shadowOf(Looper.getMainLooper()).idle();
                String first = "/api/conversations/private-1/messages";
                assertEquals(List.of("/api/conversations", first, first, first,
                    "/api/conversations/private-2/messages", first, first, first, first, first), paths);
                assertEquals("private-1", client.activeConversationId());
                assertEquals("room-1", client.draftRoute().room());
                assertFalse(list.isShown());
                assertNotNull(findTextView(transcript, "Restored answer"));
            } finally {
                channel.retire(owner.epoch());
                client.close();
            }
        }
    }

    @Test public void losingAnOverlayHostRetiresEveryDecisionAndDoesNotStrandTheReply() {
        for (boolean success : List.of(true, false)) {
            try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
                Activity host = activity.get();
                var overlay = mountedSheetOverlay(host);
                setField(overlay, "activeWindowType", android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY);
                var session = new AlphaVoiceInteractionSession(host, new AlphaVoiceInteractionSessionService.WarmOverlayWebViewPool(host));
                setField(overlay, "coreAssistVisit", session.new CoreAssistVisit());
                overlay.setSeeScreenEnabledForTest(true);
                overlay.beginAssistantTurnForTest();
                List<Boolean> proposal = new ArrayList<>();
                List<Boolean> screen = new ArrayList<>();
                overlay.onProposalReview("Send?", "Draft", "Send", "Cancel", proposal::add);
                overlay.onScreenReview("Press?", "Button", screen::add);
                shadowOf(Looper.getMainLooper()).idle();
                View oldApproval = findTextView(getField(overlay, "screenReviewRow"), "Approve");
                assertNotNull(oldApproval);

                overlay.onAccessibilityDisconnected();
                if (success) overlay.onAssistantDone("Done", false);
                else overlay.onAssistantError("Unavailable");
                shadowOf(Looper.getMainLooper()).idle();
                assertFalse(Boolean.TRUE.equals(getField(overlay, "turnInFlight")));
                assertNull(getField(overlay, "screenReviewRow"));
                assertNull(getField(overlay, "pendingScreenReview"));
                assertEquals(java.util.Collections.singletonList(null), screen);
                assertEquals(java.util.Collections.singletonList(null), proposal);

                reopenSheetOverlay(overlay, host);
                List<Boolean> next = new ArrayList<>();
                overlay.onProposalReview("New?", "New action", "Continue", "Cancel", next::add);
                shadowOf(Looper.getMainLooper()).idle();
                oldApproval.performClick();
                assertEquals(java.util.Collections.singletonList(null), screen);
                assertTrue(next.isEmpty());
                assertTrue(findTextView(getField(overlay, "screenReviewRow"), "Continue").performClick());
                assertEquals(List.of(true), next);
                AlphaOverlayChatClient client = getField(overlay, "chatClient");
                client.close();
            }
        }
    }

    @Test public void losingTheOriginatingSheetBeforeAReviewIsPostedRetiresTheDecision() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var overlay = mountedSheetOverlay(activity.get());
            List<Boolean> choices = new ArrayList<>();
            overlay.onProposalReview("Review", "Earlier visit", "Approve", "Cancel", choices::add);
            callInstanceMethod(overlay, "detachWindow");
            reopenSheetOverlay(overlay, activity.get());
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(java.util.Collections.singletonList(null), choices);
            assertNull(getField(overlay, "screenReviewRow"));
            AlphaOverlayChatClient client = getField(overlay, "chatClient");
            client.close();
        }
    }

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

    @Test public void deviceProposalsPollDescLandsNewestOnTopAndSurvivesNewPromptWithoutResurrection() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            AlphaFloatingOverlayController overlay = mountedSheetOverlay(activity.get());
            View root = getField(overlay, "rootView");
            EditText composer = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            AtomicReference<JSONArray> serverProposals = new AtomicReference<>(new JSONArray());
            List<String> decisionPaths = new ArrayList<>();
            AlphaHeadlessDeviceActionClient.Rpc rpc = deviceProposalsRpc(serverProposals, decisionPaths);
            AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
                slot -> "a".repeat(64),
                query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Carson", "+15550101234", false),
                new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                    @Override public boolean isAppInstalled(String appKey) {
                        return true;
                    }

                    @Override public boolean supportsCalendarReads() {
                        return true;
                    }

                    @Override public Instant now() {
                        return Instant.parse("2026-12-09T18:00:00Z");
                    }

                    @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                        return true;
                    }
                },
                executor
            );

            serverProposals.set(new JSONArray()
                .put(deviceProposalJson(
                    "prop-02c",
                    "2026-12-09T19:05:00Z",
                    new JSONObject()
                        .put("type", "calendar_create_local")
                        .put("fields", new JSONObject()
                            .put("title", "Taco Night")
                            .put("start", "2026-12-10T18:00:00.000Z")
                            .put("end", "2026-12-10T19:00:00.000Z")
                            .put("timeZone", "America/Los_Angeles"))
                ))
                .put(deviceProposalJson(
                    "prop-02b",
                    "2026-12-09T19:03:00Z",
                    new JSONObject()
                        .put("type", "calendar_availability")
                        .put("start", "2026-12-10T18:00:00.000Z")
                        .put("end", "2026-12-10T21:00:00.000Z")
                        .put("timeZone", "America/Los_Angeles")
                ))
                .put(deviceProposalJson(
                    "prop-02a",
                    "2026-12-09T19:01:00Z",
                    new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-09").put("days", 1)
                )));

            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> batchOne =
                client.pollAndReviewPendingProposals(rpc, 1L, overlay::onTrackedProposalReview,
                    AlphaHeadlessDeviceActionClientTest.calendarTurn(client, rpc, serverProposals.get()));
            shadowOf(Looper.getMainLooper()).idle();

            assertEquals(3, batchOne.size());
            assertEquals("device-proposal:prop-02c", getField(overlay, "pendingReviewId"));
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open new calendar event draft?"));
            assertEquals("1 of 3", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            assertTrue(findTextView(getField(overlay, "screenReviewRow"), "Cancel").performClick());
            assertEquals(
                AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
                batchOne.get(2).get(5, TimeUnit.SECONDS)
            );
            assertEquals("device-proposal:prop-02b", getField(overlay, "pendingReviewId"));
            assertEquals("1 of 2", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            assertTrue(findTextView(getField(overlay, "screenReviewRow"), "Cancel").performClick());
            assertEquals(
                AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER,
                batchOne.get(1).get(5, TimeUnit.SECONDS)
            );
            assertEquals("device-proposal:prop-02a", getField(overlay, "pendingReviewId"));
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Share calendar events?"));
            assertEquals(View.GONE, ((TextView) getField(overlay, "screenReviewQueueBadge")).getVisibility());

            serverProposals.set(new JSONArray()
                .put(deviceProposalJson(
                    "prop-02a",
                    "2026-12-09T19:01:00Z",
                    new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-09").put("days", 1)
                )));
            composer.setText("Open Browser and go to https://example.com");
            assertTrue(send.performClick());
            shadowOf(Looper.getMainLooper()).idle();

            assertEquals("device-proposal:prop-02a", getField(overlay, "pendingReviewId"));
            assertFalse(batchOne.get(0).isDone());
            callInstanceMethod(overlay, "cancelActiveTurnAndResetUi");
            shadowOf(Looper.getMainLooper()).idle();

            List<Boolean> browserChoices = new ArrayList<>();
            overlay.onProposalReview(
                "Open website in Browser?",
                "https://example.com/",
                "Open link",
                "Cancel",
                browserChoices::add
            );
            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> repollSameSession =
                client.pollAndReviewPendingProposals(rpc, 1L, overlay::onTrackedProposalReview,
                    AlphaHeadlessDeviceActionClientTest.calendarTurn(client, rpc, serverProposals.get()));
            shadowOf(Looper.getMainLooper()).idle();

            assertTrue(repollSameSession.isEmpty());
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open website in Browser?"));
            assertEquals("1 of 2", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            callInstanceMethod(overlay, "collapseSheet");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(
                AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED,
                batchOne.get(0).get(5, TimeUnit.SECONDS)
            );
            assertEquals(1, browserChoices.size());
            assertNull(browserChoices.get(0));

            reopenSheetOverlay(overlay, activity.get());
            List<Boolean> freshBrowserAfterReopen = new ArrayList<>();
            overlay.onProposalReview(
                "Open website in Browser?",
                "https://example.org/",
                "Open link",
                "Cancel",
                freshBrowserAfterReopen::add
            );
            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> resurfacedPoll =
                client.pollAndReviewPendingProposals(rpc, 1L, overlay::onTrackedProposalReview,
                    AlphaHeadlessDeviceActionClientTest.calendarTurn(client, rpc, serverProposals.get()));
            shadowOf(Looper.getMainLooper()).idle();

            assertEquals(1, resurfacedPoll.size());
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open website in Browser?"));
            assertEquals("1 of 2", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));

            serverProposals.set(new JSONArray()
                .put(deviceProposalJson(
                    "prop-05b",
                    "2026-12-09T19:10:00Z",
                    new JSONObject()
                        .put("type", "sms_compose")
                        .put("target", new JSONObject().put("kind", "contact").put("query", "Carson"))
                        .put("body", "Running five minutes late")
                        .put("draft", true)
                ))
                .put(deviceProposalJson(
                    "prop-02a",
                    "2026-12-09T19:01:00Z",
                    new JSONObject().put("type", "calendar_read_day").put("date", "2026-12-09").put("days", 1)
                )));
            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> freshDevicePoll =
                client.pollAndReviewPendingProposals(rpc, 1L, overlay::onTrackedProposalReview,
                    AlphaHeadlessDeviceActionClientTest.calendarTurn(client, rpc, serverProposals.get()));
            shadowOf(Looper.getMainLooper()).idle();

            assertEquals(1, freshDevicePoll.size());
            assertEquals("device-proposal:prop-05b", getField(overlay, "pendingReviewId"));
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open text message draft?"));
            assertEquals("1 of 3", String.valueOf(((TextView) getField(overlay, "screenReviewQueueBadge")).getText()));
            assertEquals(2, decisionPaths.size());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void newChatClearsAndSuppressesStaleTrackedReviewsWithoutSilentlyApproving() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            var serving = new AlphaAgentService.Session(5, "owner");
            var overlay = new AlphaFloatingOverlayController(activity.get(), () -> serving);
            reopenSheetOverlay(overlay, activity.get());
            try (AlphaOverlayChatClient client = getField(overlay, "chatClient")) {
                client.activateConversation(chat("conv-calendar-1", "room-calendar"), serving.epoch());
                exerciseTrackedReviewSwitch(overlay, client);
            }
        }
    }

    private static void exerciseTrackedReviewSwitch(AlphaFloatingOverlayController overlay, AlphaOverlayChatClient chatClient) {
        List<Boolean> staleChoices = new ArrayList<>();
        overlay.onTrackedProposalReview(
            "rev-cal-stale",
            "calendar",
            "Share calendar events?",
            "Read today's events",
            "Allow",
            "Cancel",
            staleChoices::add
        );
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("rev-cal-stale", getField(overlay, "pendingReviewId"));
        assertNotNull(getField(overlay, "screenReviewRow"));

        assertEquals("conv-calendar-1", chatClient.activeConversationId());
        assertTrue(overlay.isRootVisible());
        assertTrue("A tracked proposal alone must allow a conversation switch",
            Boolean.TRUE.equals(callInstanceMethod(overlay, "canChangeChat")));
        assertEquals(0, ((EditText) getField(overlay, "inputField")).length());
        assertEquals(0, overlay.pendingAttachmentCount());
        startGuardedChat(overlay);
        shadowOf(Looper.getMainLooper()).idle();

        assertEquals("New chat must actually leave the old conversation", "", chatClient.activeConversationId());
        assertNull(getField(overlay, "pendingReviewId"));
        assertNull(getField(overlay, "screenReviewRow"));
        assertEquals(1, staleChoices.size());
        assertNull(staleChoices.get(0));

        List<Boolean> repolledStaleChoices = new ArrayList<>();
        overlay.onTrackedProposalReview(
            "rev-cal-stale",
            "calendar",
            "Share calendar events?",
            "Read today's events",
            "Allow",
            "Cancel",
            repolledStaleChoices::add
        );
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(getField(overlay, "pendingReviewId"));
        assertNull(getField(overlay, "screenReviewRow"));
        assertEquals(1, repolledStaleChoices.size());
        assertNull(repolledStaleChoices.get(0));

        List<Boolean> freshNewChatChoices = new ArrayList<>();
        overlay.onTrackedProposalReview(
            "rev-fresh-new-chat",
            "email",
            "Send reply?",
            "New chat draft",
            "Send",
            "Cancel",
            freshNewChatChoices::add
        );
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("rev-fresh-new-chat", getField(overlay, "pendingReviewId"));
        assertNotNull(getField(overlay, "screenReviewRow"));
        assertTrue(freshNewChatChoices.isEmpty());

        chooseSavedChat(overlay, "conv-calendar-1", "room-calendar");
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("conv-calendar-1", chatClient.activeConversationId());
        assertEquals(1, freshNewChatChoices.size());
        assertNull(freshNewChatChoices.get(0));

        List<Boolean> restoredOwnerChoices = new ArrayList<>();
        overlay.onTrackedProposalReview(
            "rev-cal-stale",
            "calendar",
            "Share calendar events?",
            "Read today's events",
            "Allow",
            "Cancel",
            restoredOwnerChoices::add
        );
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("rev-cal-stale", getField(overlay, "pendingReviewId"));
        View restoredRow = getField(overlay, "screenReviewRow");
        assertNotNull(restoredRow);
        assertTrue(restoredOwnerChoices.isEmpty());
        TextView allowBtn = findTextView(restoredRow, "Allow");
        assertNotNull(allowBtn);
        allowBtn.performClick();
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, restoredOwnerChoices.size());
        assertEquals(Boolean.TRUE, restoredOwnerChoices.get(0));
    }

    private static AlphaHeadlessDeviceActionClient.Rpc deviceProposalsRpc(
        AtomicReference<JSONArray> proposalsRef,
        List<String> decisionPaths
    ) {
        return (method, path, body, headers) -> {
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    JSONArray caps = new JSONArray()
                        .put("sms.compose.v1")
                        .put("sms.compose.v2")
                        .put("calendar.draft.v1")
                        .put("calendar.day-read.v1")
                        .put("calendar.availability-read.v1");
                    JSONObject capObj = new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", "agent-12345")
                        .put("identityId", "owner-999")
                        .put("deviceActions", new JSONObject().put("protocol", 1).put("capabilities", caps));
                    return CompletableFuture.completedFuture(
                        new AgentChannel.Response(200, capObj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    JSONObject ctxObj = new JSONObject()
                        .put("agentId", "agent-12345")
                        .put("installationId", "agent-12345")
                        .put("subjectUserId", "owner-999")
                        .put("enrollmentId", "enroll-abc");
                    return CompletableFuture.completedFuture(
                        new AgentChannel.Response(200, ctxObj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    JSONObject listObj = new JSONObject().put("proposals", proposalsRef.get());
                    return CompletableFuture.completedFuture(
                        new AgentChannel.Response(200, listObj.toString().getBytes(StandardCharsets.UTF_8))
                    );
                }
                if (path.endsWith("/decision")) {
                    decisionPaths.add(path);
                }
                JSONObject okObj = new JSONObject().put("digest", "b".repeat(64));
                return CompletableFuture.completedFuture(
                    new AgentChannel.Response(200, okObj.toString().getBytes(StandardCharsets.UTF_8))
                );
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
    }

    private static JSONObject deviceProposalJson(String id, String expiresAt, JSONObject operation) throws Exception {
        return new JSONObject()
            .put("id", id)
            .put("digest", "b".repeat(64))
            .put("state", "pending")
            .put("expiresAt", expiresAt)
            .put("payload", new JSONObject()
                .put("action", "device_action")
                .put("version", 1)
                .put("installationId", "agent-12345")
                .put("enrollmentId", "enroll-abc")
                .put("operation", operation));
    }

    private static AlphaFloatingOverlayController mountedSheetOverlay(Activity host) {
        AlphaFloatingOverlayController overlay =
            callConstructor(AlphaFloatingOverlayController.class, from(Context.class, host));
        reopenSheetOverlay(overlay, host);
        return overlay;
    }

    private static void reopenSheetOverlay(AlphaFloatingOverlayController overlay, Activity host) {
        View root = callInstanceMethod(overlay, "buildRootHierarchy", from(Context.class, host));
        host.setContentView(root);
        setField(overlay, "rootView", root);
        callInstanceMethod(
            overlay,
            "setMode",
            from(AlphaFloatingOverlayController.Mode.class, AlphaFloatingOverlayController.Mode.SHEET)
        );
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
