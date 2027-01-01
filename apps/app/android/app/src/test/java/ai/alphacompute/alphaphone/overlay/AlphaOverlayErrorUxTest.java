package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.app.Application;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayErrorUxTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void tryAgainKeepsTheCalmNoticeAndRestoresAnEditableDraftUntilSend() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var controller = new AlphaFloatingOverlayController(app, () -> new AlphaAgentService.Session(1L, "owner"));
        AtomicInteger streamCalls = new AtomicInteger();
        List<String> receivedPrompts = new CopyOnWriteArrayList<>();
        CountDownLatch failedAttemptDone = new CountDownLatch(1);
        CountDownLatch retryAttemptDone = new CountDownLatch(1);
        AgentChannel channel = newControlledChannel(turn -> {
            receivedPrompts.add(turn.getString("text"));
            int call = streamCalls.incrementAndGet();
            if (call == 1) {
                failedAttemptDone.countDown();
                return new TurnResponse(
                    200,
                    "data: " + new JSONObject().put("type", "done").put("fullText", "").put("failureKind", "provider_issue").put("planAction", "retry") + "\n\n"
                );
            }
            retryAttemptDone.countDown();
            return new TurnResponse(
                200,
                "data: " + new JSONObject().put("type", "done").put("fullText", "Alarm set for 7:00 AM.") + "\n\n"
            );
        });
        assertTrue(channel.open(1L, "err-ux-1", Path.of("/tmp/err-ux-1.sock")));

        try {
            controller.chatClientForTest().configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            controller.chatClientForTest().setTransientRetryBackoffMsForTest(5L);
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();

            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            assertNotNull(input);
            assertNotNull(send);
            input.setText("Set an alarm for 7am");
            assertTrue("The sheet must be ready for a typed turn", send.isEnabled() && send.performClick());

            waitForMainCondition(() -> failedAttemptDone.getCount() == 0L);
            waitForMainCondition(() -> findTextView(root, AlphaOverlayChatClient.PROVIDER_ISSUE_ERROR) != null);

            TextView noticeView = findTextView(root, AlphaOverlayChatClient.PROVIDER_ISSUE_ERROR);
            assertNotNull(noticeView);
            assertEquals(controller.activeSecondaryColorForTest(), noticeView.getCurrentTextColor());
            assertNotEquals(controller.activeDangerColorForTest(), noticeView.getCurrentTextColor());

            View tryAgainPill = findByContentDescription(root, "Try again");
            assertNotNull(tryAgainPill);
            assertNull(findByContentDescription(root, "Open Settings"));

            var failedRoute = controller.chatClientForTest().draftRoute();
            input.setText("Tomorrow please");
            assertTrue(tryAgainPill.performClick());
            tryAgainPill.performClick();
            drainFrame();
            assertEquals("Tomorrow please\nSet an alarm for 7am", input.getText().toString());
            assertEquals(input.length(), input.getSelectionStart());
            assertEquals("Send", send.getContentDescription());
            assertFalse(controller.isTurnInFlight());
            assertEquals(failedRoute, controller.chatClientForTest().draftRoute());
            assertEquals(1, streamCalls.get());
            assertNotNull(findTextView(root, AlphaOverlayChatClient.PROVIDER_ISSUE_ERROR));
            assertNull(findByContentDescription(root, "Try again"));

            input.setText("Set an alarm for 7am tomorrow");
            assertTrue(send.performClick());
            waitForMainCondition(() -> retryAttemptDone.getCount() == 0L);
            waitForMainCondition(() -> findTextView(root, "Alarm set for 7:00 AM.") != null);

            assertEquals(List.of("Set an alarm for 7am", "Set an alarm for 7am tomorrow"), receivedPrompts);
            assertNull(findByContentDescription(root, "Try again"));
            assertNotNull(findTextView(root, "Alarm set for 7:00 AM."));
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void timeoutAcrossAHostChangeRestoresOnlyTheSameOwnersTranscriptWithoutRetry() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var serving = new AtomicReference<>(new AlphaAgentService.Session(1L, "owner"));
        var controller = new AlphaFloatingOverlayController(app, serving::get);
        var calls = new AtomicInteger();
        var release = new CountDownLatch(1);
        String prompt = "Summarize the latest unread messages";
        String notice = "Already shown.\n\nAlpha couldn’t confirm the result. Check the conversation before sending again.";
        var channel = newControlledChannel(text -> {
            calls.incrementAndGet();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Missing host detach");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return new TurnResponse(200, "data: {\"type\":\"token\",\"fullText\":\"Already shown.\"}\n\n"
                + "data: {\"type\":\"done\",\"failureKind\":\"timeout\",\"fullText\":\"Draft\"}\n\n");
        });
        assertTrue(channel.open(1L, "err-timeout", Path.of("/tmp/err-timeout.sock")));
        try {
            controller.chatClientForTest().configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            View root = attachAndOpen(controller);
            ((EditText) root.findViewById(R.id.alpha_overlay_input)).setText(prompt);
            assertTrue(root.findViewById(R.id.alpha_overlay_send).performClick());
            waitForMainCondition(() -> calls.get() == 1);
            controller.detachFallbackService(app);
            drainFrame();
            assertNull(controller.debugRootView());
            release.countDown();
            waitForMainCondition(() -> !controller.isTurnInFlight());

            for (int visit = 0; visit < 2; visit++) {
                View reopened = attachAndOpen(controller);
                assertNotNull(findTextView(reopened, prompt));
                assertNotNull(findTextView(reopened, notice));
                assertNull(findTextView(reopened, "Draft"));
                assertNull(findByContentDescription(reopened, "Try again"));
                assertEquals("", ((EditText) reopened.findViewById(R.id.alpha_overlay_input)).getText().toString());
                controller.detachFallbackService(app);
                drainFrame();
                assertNull(controller.debugRootView());
            }
            serving.set(new AlphaAgentService.Session(1L, "other"));
            View replacement = attachAndOpen(controller);
            assertNull(findTextView(replacement, prompt));
            assertNull(findTextView(replacement, notice));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            channel.retire(1L);
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void returningFromSettingsReadsOnlyTheCurrentCompletedTurnAndNeverResends() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        Shadows.shadowOf(app.getSystemService(android.os.UserManager.class)).setUserForeground(true);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var serving = new AtomicReference<>(new AlphaAgentService.Session(1L, "owner"));
        var controller = new AlphaFloatingOverlayController(app, serving::get);
        var client = controller.chatClientForTest();
        var sends = new AtomicInteger();
        var reads = new AtomicInteger();
        var release = new CountDownLatch(1);
        var ownerChanged = new CountDownLatch(1);
        var channel = newControlledChannel(text -> {
            sends.incrementAndGet();
            return new TurnResponse(200, "data: " + new JSONObject().put("type", "done").put("userMessageId", "row-one")
                .put("messageId", "row-two").put("fullText", "Maple") + "\n\n");
        }, request -> {
            int attempt = reads.incrementAndGet();
            if (attempt == 2 || attempt == 3) {
                try {
                    if (!(attempt == 2 ? release : ownerChanged).await(10, TimeUnit.SECONDS)) {
                        throw new IOException("Missing change during history read");
                    }
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IOException(stopped);
                }
            }
            return historyPage(request);
        });
        assertTrue(channel.open(1L, "return-ux", Path.of("/tmp/return-ux.sock")));
        try {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            View root = attachAndOpen(controller);
            client.startNewConversation();
            ((EditText) root.findViewById(R.id.alpha_overlay_input)).setText("Name a tree");
            assertTrue(root.findViewById(R.id.alpha_overlay_send).performClick());
            waitForMainCondition(() -> !controller.isTurnInFlight() && findTextView(root, "Maple") != null);
            var route = client.draftRoute();
            controller.collapseSheet();
            drainFrame();
            controller.onForegroundWindowChanged("ai.alphacompute.os.settings", "AlphaSettingsHubActivity", true, true);
            drainFrame();
            assertNull(controller.debugRootView());
            View restored = attachAndOpen(controller);
            assertTrue("visible replacement", controller.isRootVisible());
            assertTrue("mounted composer", restored.findViewById(R.id.alpha_overlay_input).isShown());
            assertEquals(route, client.draftRoute());
            waitForMainCondition(() -> reads.get() == 1);
            waitForMainCondition(() -> findTextView(restored, "Maple") != null);
            assertNotNull(findTextView(restored, "Name a tree"));
            assertNull(findTextView(restored, "Older message"));
            assertEquals("", ((EditText) restored.findViewById(R.id.alpha_overlay_input)).getText().toString());
            assertEquals(route, client.draftRoute());
            assertEquals(1, reads.get());

            controller.detachFallbackService(app);
            drainFrame();
            View replacement = attachAndOpen(controller);
            waitForMainCondition(() -> reads.get() == 2);
            var input = (EditText) replacement.findViewById(R.id.alpha_overlay_input);
            input.setText("Another question");
            release.countDown();
            java.util.concurrent.ExecutorService worker = org.robolectric.util.ReflectionHelpers.getField(client, "worker");
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            drainFrame();
            assertNull(findTextView(replacement, "Maple"));
            assertNull(findTextView(replacement, "Name a tree"));
            assertEquals("Another question", input.getText().toString());
            input.setText("");
            controller.detachFallbackService(app);
            drainFrame();
            View switched = attachAndOpen(controller);
            waitForMainCondition(() -> reads.get() == 3);
            serving.set(new AlphaAgentService.Session(1L, "other"));
            ownerChanged.countDown();
            worker.submit(() -> {}).get(5, TimeUnit.SECONDS);
            drainFrame();
            assertNull(findTextView(switched, "Maple"));
            assertNull(findTextView(switched, "Name a tree"));
            assertEquals(1, sends.get());
        } finally {
            release.countDown();
            ownerChanged.countDown();
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            client.close();
            channel.retire(1L);
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private static JSONObject historyPage(String key) throws JSONException {
        return new JSONObject().put("hasMore", true).put("messages", new org.json.JSONArray()
            .put(new JSONObject().put("id", "old").put("role", "assistant").put("text", "Older message"))
            .put(new JSONObject().put("id", "row-one").put("role", "user").put("text", "Name a tree").put("clientMessageId", key))
            .put(new JSONObject().put("id", "row-two").put("role", "assistant").put("text", "Maple")));
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void historyCannotReplaceTheCompletedPairWithPartialFailedOrUnrelatedRows() throws Exception {
        var pair = new AlphaOverlayChatClient.CompletedPair(4L, "turn", "row-one", "row-two", 11, 5);
        for (String field : List.of("user", "answer", "request", "failed", "truncated", "short", "later")) {
            var page = historyPage("turn");
            var rows = page.getJSONArray("messages");
            switch (field) {
                case "user" -> rows.getJSONObject(1).put("id", "another");
                case "answer" -> rows.getJSONObject(2).put("id", "another");
                case "request" -> rows.getJSONObject(1).put("clientMessageId", "another");
                case "failed" -> rows.getJSONObject(2).put("failureKind", "timeout");
                case "truncated" -> rows.getJSONObject(2).put("truncated", true);
                case "short" -> rows.getJSONObject(2).put("text", "Ma");
                case "later" -> rows.put(new JSONObject().put("role", "assistant").put("text", "Later"));
            }
            pair.read(page, (prompt, reply) -> org.junit.Assert.fail(field));
        }
    }

    private View attachAndOpen(AlphaFloatingOverlayController controller) {
        controller.attachFallbackService(app);
        drainFrame();
        controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
        drainFrame();
        controller.expandFromAssist("launcher", "", false);
        drainFrame();
        return controller.debugRootView();
    }

    @Test
    public void timeoutMarkerUsesOnlyTheStageAndHttpStatus() {
        var reply = new AlphaOverlayChatClient.StreamedReply("Private request");
        assertEquals("stream-timeout-before-head", reply.timeoutSource(0));
        assertEquals("stream-timeout-head", reply.timeoutSource(200));
        reply.acknowledged = true;
        reply.progressLabel = "Private step";
        assertEquals("stream-timeout-ack", reply.timeoutSource(200));
        reply.sawToolOrMutation = true;
        assertEquals("stream-timeout-activity", reply.timeoutSource(200));
        reply.ready = true;
        assertEquals("stream-timeout-ready", reply.timeoutSource(200));
        reply.words.append("Private response");
        assertEquals("Overlay turn failure source=stream-timeout-output http=200",
            AlphaOverlayChatClient.formatTurnFailureLogSummary(reply.timeoutSource(200), 200, null, null));
    }

    @Test
    public void configErrorsSurfaceOpenSettingsPillAndNextMessageClearsStalePills() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var controller = new AlphaFloatingOverlayController(app, () -> new AlphaAgentService.Session(1L, "owner"));
        AtomicInteger turnNum = new AtomicInteger();
        CountDownLatch firstSettled = new CountDownLatch(1);
        CountDownLatch secondSettled = new CountDownLatch(1);
        AgentChannel channel = newControlledChannel(prompt -> {
            int call = turnNum.incrementAndGet();
            if (call == 1) {
                firstSettled.countDown();
                return new TurnResponse(
                    200,
                    "data: " + new JSONObject()
                        .put("type", "done")
                        .put("fullText", "")
                        .put("failureKind", "credential_invalid")
                        .put("planAction", "sign-in")
                        + "\n\n"
                );
            }
            secondSettled.countDown();
            return new TurnResponse(
                200,
                "data: " + new JSONObject().put("type", "done").put("fullText", "All set now.") + "\n\n"
            );
        });
        assertTrue(channel.open(1L, "err-ux-2", Path.of("/tmp/err-ux-2.sock")));

        try {
            controller.chatClientForTest().configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            controller.chatClientForTest().setTransientRetryBackoffMsForTest(5L);
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();

            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            input.setText("Check my inbox");
            assertTrue("The sheet must be ready for a typed turn", send.isEnabled() && send.performClick());

            waitForMainCondition(() -> firstSettled.getCount() == 0L);
            waitForMainCondition(() -> findTextView(root, AlphaOverlayChatClient.AUTH_REQUIRED_ERROR) != null);

            TextView authNotice = findTextView(root, AlphaOverlayChatClient.AUTH_REQUIRED_ERROR);
            assertNotNull(authNotice);
            assertEquals(controller.activeSecondaryColorForTest(), authNotice.getCurrentTextColor());
            assertNotEquals(controller.activeDangerColorForTest(), authNotice.getCurrentTextColor());
            View oldRetry = findByContentDescription(root, "Try again");
            assertNotNull(oldRetry);
            assertNotNull(findByContentDescription(root, "Open Settings"));

            input.setText("Try something else");
            assertTrue("The sheet must be ready for a typed turn", send.isEnabled() && send.performClick());
            waitForMainCondition(() -> secondSettled.getCount() == 0L);
            waitForMainCondition(() -> findTextView(root, "All set now.") != null);

            assertNull(findByContentDescription(root, "Try again"));
            assertNull(findByContentDescription(root, "Open Settings"));
            assertNotNull(findTextView(root, AlphaOverlayChatClient.AUTH_REQUIRED_ERROR));
            oldRetry.performClick();
            assertEquals("", input.getText().toString());
            assertFalse(controller.isTurnInFlight());
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void signedOutUnconfiguredTurnImmediatelySurfacesNoAiProviderAndOpenSettingsPill() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud"));
        assertTrue("Cloud without credentials must be unavailable", !AlphaOverlayChatClient.hasConfiguredAiEngine(app));
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = new AlphaFloatingOverlayController(app, null);
        AgentChannel closedChannel = newControlledChannel(prompt -> new TurnResponse(200, ""));
        AtomicInteger startCalls = new AtomicInteger();

        try {
            controller.chatClientForTest().configureAgentForTest(
                () -> closedChannel,
                startCalls::incrementAndGet,
                cb -> () -> {},
                15_000L,
                200L
            );
            controller.chatClientForTest().setAiEngineConfiguredSupplierForTest(null);
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();

            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            input.setText("Open notes");
            assertTrue("The sheet must be ready for a typed turn", send.isEnabled() && send.performClick());

            waitForMainCondition(() -> findTextView(root, AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR) != null);

            assertEquals(0, startCalls.get());
            TextView notice = findTextView(root, AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR);
            assertNotNull(notice);
            assertEquals(controller.activeSecondaryColorForTest(), notice.getCurrentTextColor());
            assertNotNull(findByContentDescription(root, "Try again"));
            assertNotNull(findByContentDescription(root, "Open Settings"));
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    // spec/app/assistant/composer.md, "Story: Write in the conversation showing"
    @Test
    public void failedDraftKeepsQuoteAndAttachmentTogetherAndRequiresSameResidentAndChat() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var owner = new AlphaAgentService.Session(1L, "owner");
        var serving = new AtomicReference<>(owner);
        var controller = new AlphaFloatingOverlayController(app, serving::get);
        try {
            var client = controller.chatClientForTest();
            client.configureAgentForTest(() -> null, () -> {}, cb -> () -> {}, 15_000L, 200L);
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();

            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);
            controller.onVoiceTranscript("Earlier message");
            drainFrame();
            assertTrue(controller.isTurnInFlight());
            controller.cancelChatClientTurnForTest();
            controller.onAssistantError(AlphaOverlayChatClient.PROVIDER_ISSUE_ERROR);
            drainFrame();
            View spokenRetry = findByContentDescription(root, "Try again");
            assertNotNull(spokenRetry);
            controller.onVoiceState(true, "Listening");
            spokenRetry.performClick();
            assertEquals("", input.getText().toString());
            controller.onVoiceState(false, "");
            assertTrue(spokenRetry.performClick());
            assertEquals("Earlier message", input.getText().toString());
            assertFalse(controller.isTurnInFlight());
            assertFalse(client.isVoiceActivityActive());
            serving.set(new AlphaAgentService.Session(1L, "other"));
            assertTrue(send.performClick());
            assertFalse(controller.isTurnInFlight());
            assertEquals("Earlier message", input.getText().toString());
            serving.set(owner);
            assertTrue(send.performClick());
            assertTrue(controller.isTurnInFlight());
            assertFalse(client.isSpokenTurnPending());
            controller.cancelChatClientTurnForTest();
            controller.onAssistantDone("Earlier reply", false);
            drainFrame();
            assertTrue(findTextView(root, "Earlier reply").performClick());
            assertTrue(findByContentDescription(root, "Reply").performClick());
            assertEquals("Earlier reply", controller.currentQuotedText());
            controller.addPendingAttachmentForTest(
                new AlphaOverlayAttachments.AttachmentItem("one", "note.txt", "text/plain", "eA==", false));
            assertTrue(send.performClick()); // Attachment only, no typed prompt.
            controller.cancelChatClientTurnForTest();
            controller.onAssistantError(AlphaOverlayChatClient.AUTH_REQUIRED_ERROR);
            drainFrame();
            View retry = findByContentDescription(root, "Try again");
            assertNotNull(retry);
            var failed = client.draftRoute();

            input.setText("Keep my newer text");
            retry.performClick();
            assertEquals("Keep my newer text", input.getText().toString());
            input.setText("");
            for (var stale : List.of(new AlphaAgentService.Session(1L, "other"), new AlphaAgentService.Session(2L, "owner"))) {
                serving.set(stale);
                retry.performClick();
                assertEquals("", controller.currentQuotedText());
                assertEquals(0, controller.pendingAttachmentCount());
            }
            serving.set(owner);
            assertTrue(retry.performClick());
            assertEquals("Earlier reply", controller.currentQuotedText());
            assertEquals(1, controller.pendingAttachmentCount());
            assertEquals("Send", send.getContentDescription());
            assertNotNull(findByContentDescription(root, "Open Settings"));
            assertEquals(failed, client.draftRoute());
            assertFalse(controller.isTurnInFlight());

            input.setText("Added and then removed");
            input.setText("");
            serving.set(new AlphaAgentService.Session(2L, "owner"));
            assertTrue(send.performClick());
            assertFalse(controller.isTurnInFlight());
            assertEquals("Earlier reply", controller.currentQuotedText());
            assertEquals(1, controller.pendingAttachmentCount());
            serving.set(owner);
            assertTrue(send.performClick());
            assertTrue(controller.isTurnInFlight());
            controller.cancelChatClientTurnForTest();
            controller.onAssistantError(AlphaOverlayChatClient.PROVIDER_ISSUE_ERROR);
            drainFrame();
            retry = findByContentDescription(root, "Try again");
            assertNotNull(retry);
            client.adoptConversation("another-chat");
            retry.performClick();
            assertEquals("", controller.currentQuotedText());
            assertEquals(0, controller.pendingAttachmentCount());
            assertFalse(controller.isTurnInFlight());
        } finally {
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    @Test
    public void queuedVoiceDraftRequiresTheSameLiveRouteUntilItReachesTheEditor() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var owner = new AlphaAgentService.Session(1L, "owner");
        var controller = new AlphaFloatingOverlayController(app, () -> owner);
        var client = controller.chatClientForTest();
        var host = new java.util.concurrent.atomic.AtomicBoolean(true);
        try {
            client.configureAgentForTest(() -> null, () -> {}, cb -> () -> {}, 15_000L, 200L);
            client.setSpeechDispatchForTest((plugin, method, id, options, resolve, reject) -> {
                if (AlphaOverlayChatClientVoiceTest.answerDeviceDecoder(method, resolve)) return true;
                switch (method) {
                    case "startRecording" -> resolve.accept(new JSONObject(java.util.Map.of("recordingId", id, "status", "recording")));
                    case "stopRecording", "transcribeLocalRecording", "discardRecording", "cancelRecording" -> resolve.accept(new JSONObject());
                    default -> throw new AssertionError(method);
                }
                return true;
            });
            controller.attachFallbackService(app);
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            java.util.function.Consumer<String> begin = words -> client.continueHandedOffVoice("", words,
                ignored -> { throw new AssertionError("A silent continuation cannot send"); }, null, host::get);
            begin.accept("stopped");
            assertTrue(client.finishCurrentRecording());
            client.stopActiveVoiceSession();
            drainFrame();
            assertFalse(controller.isSheetExpanded());

            begin.accept("lost host");
            assertTrue(client.finishCurrentRecording());
            host.set(false);
            drainFrame();
            assertFalse(controller.isSheetExpanded());

            host.set(true);
            begin.accept("superseded");
            assertTrue(client.finishCurrentRecording());
            begin.accept("current words");
            drainFrame();
            assertFalse(controller.isSheetExpanded());
            assertTrue(client.finishCurrentRecording());
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            EditText input = controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_input);
            assertEquals("current words", input.getText().toString());
            assertFalse(controller.isTurnInFlight());
        } finally {
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            client.close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/voice/index.md, "Story: Hold a spoken conversation"
    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    // spec/app/assistant/chats.md, "Story: Act on Alpha's newest answer"
    @Test
    public void queuedSpeechStaysWithItsChatAndAChoiceNeverTakesTheOwnersDraft() throws Exception {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var owner = new AlphaAgentService.Session(1L, "owner");
        var serving = new AtomicReference<>(owner);
        var controller = new AlphaFloatingOverlayController(app, serving::get);
        var sent = new CopyOnWriteArrayList<JSONObject>();
        var channel = newControlledChannel(turn -> {
            sent.add(turn);
            return new TurnResponse(200, "data: {\"type\":\"done\",\"fullText\":\"Done\"}\n\n");
        });
        assertTrue(channel.open(1L, "choice-owner", Path.of("/tmp/choice-owner.sock")));
        try {
            var client = controller.chatClientForTest();
            client.configureAgentForTest(() -> null, () -> {}, cb -> () -> {}, 15_000L, 200L);
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View send = root.findViewById(R.id.alpha_overlay_send);

            controller.onVoiceTranscript("Old speech");
            controller.onVoiceDraft("Old draft");
            client.adoptConversation("replacement");
            drainFrame();
            assertFalse(controller.isTurnInFlight());
            assertEquals("", input.getText().toString());

            controller.onVoiceTranscript("Other owner's speech");
            serving.set(new AlphaAgentService.Session(1L, "other"));
            drainFrame();
            assertFalse(controller.isTurnInFlight());
            assertEquals("", input.getText().toString());
            // A fresh owner must not inherit the earlier handoff when this test supplies the choice reply.
            assertEquals("replacement", client.draftRoute().handed());
            client.invalidateResident();
            assertEquals("", client.draftRoute().handed());
            serving.set(owner);

            input.setText("Find coffee");
            assertTrue(send.performClick());
            controller.cancelChatClientTurnForTest();
            controller.onAssistantDone("Choose\n[CHOICE:maps-share id=coffee]\nShare=Share once\nNo thanks=Decline\n[/CHOICE]", false);
            drainFrame();
            View choice = findByContentDescription(root, "Decline");
            assertNotNull(choice);
            assertTrue(choice.isEnabled());
            input.setText("My newer words");
            input.setSelection(3, 8);
            assertFalse(choice.isEnabled());
            choice.performClick();
            assertEquals("My newer words", input.getText().toString());
            assertEquals(3, input.getSelectionStart());
            assertEquals(8, input.getSelectionEnd());
            input.setText("");
            controller.addPendingAttachmentForTest(
                new AlphaOverlayAttachments.AttachmentItem("one", "private.txt", "text/plain", "eA==", false));
            assertFalse(choice.isEnabled());
            choice.performClick();
            assertEquals(1, controller.pendingAttachmentCount());
            assertFalse(controller.isTurnInFlight());
            assertTrue(findByContentDescription(root, "Remove private.txt").performClick());
            serving.set(new AlphaAgentService.Session(1L, "other"));
            choice.performClick();
            assertFalse(controller.isTurnInFlight());
            assertEquals("", input.getText().toString());

            serving.set(owner);
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            client.setAskBeforeActingSupplierForTest(() -> false);
            controller.setSeeScreenEnabledForTest(true);
            controller.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot("com.example.viewer",
                "Viewer", null, false, false, "Private summary", 1, 42));
            assertTrue(choice.performClick());
            assertTrue(controller.isTurnInFlight());
            assertNotNull(findTextView(root, "No thanks"));
            assertFalse(choice.isEnabled());
            assertEquals("", input.getText().toString());
            waitForMainCondition(() -> !controller.isTurnInFlight());
            assertEquals(1, sent.size());
            var answer = sent.get(0);
            assertEquals("No thanks", answer.getString("text"));
            assertTrue(answer.getJSONObject("metadata").getBoolean("askBeforeActing"));
            assertEquals(1, answer.getJSONObject("metadata").length());
            assertFalse(answer.has("images"));
            drainFrame();
            choice.performClick();
            assertFalse(controller.isTurnInFlight());
            input.setText("What about tea?");
            assertTrue(send.performClick());
            waitForMainCondition(() -> !controller.isTurnInFlight());
            assertEquals(2, sent.size());
            var typed = sent.get(1).optJSONObject("metadata");
            assertTrue(typed == null || !typed.optBoolean("askBeforeActing"));
        } finally {
            channel.retire(1L);
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void buildSettingsIntentTargetsAlphaSettingsRoutesWithSystemFallback() {
        Intent fallback = AlphaFloatingOverlayController.buildSettingsIntent(
            app,
            AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_ACCOUNT
        );
        assertEquals(Settings.ACTION_SETTINGS, fallback.getAction());

        ShadowPackageManager shadowPm = Shadows.shadowOf(app.getPackageManager());
        ResolveInfo resolved = new ResolveInfo();
        resolved.activityInfo = new ActivityInfo();
        resolved.activityInfo.packageName = AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE;
        resolved.activityInfo.name = "ai.alphacompute.os.settings.AlphaSettingsHubActivity";
        Intent filterIntent = new Intent(AlphaHeadlessViewOpenHandler.OS_SETTINGS_OPEN_ACTION)
            .setPackage(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE);
        shadowPm.addResolveInfoForIntent(filterIntent, resolved);

        Intent accountIntent = AlphaFloatingOverlayController.buildSettingsIntent(
            app,
            AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_ACCOUNT
        );
        assertEquals(AlphaHeadlessViewOpenHandler.OS_SETTINGS_OPEN_ACTION, accountIntent.getAction());
        assertEquals(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE, accountIntent.getPackage());
        assertEquals("account", accountIntent.getStringExtra(AlphaHeadlessViewOpenHandler.OS_SETTINGS_EXTRA_ROUTE));

        Intent aiIntent = AlphaFloatingOverlayController.buildSettingsIntent(
            app,
            AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_AI
        );
        assertEquals("provider-keys", aiIntent.getStringExtra(AlphaHeadlessViewOpenHandler.OS_SETTINGS_EXTRA_ROUTE));
    }

    private record TurnResponse(int status, String sseBody) {}

    @FunctionalInterface
    private interface TurnResponder {
        TurnResponse respond(JSONObject turn) throws JSONException;
    }

    @FunctionalInterface
    private interface HistoryResponder {
        JSONObject get(String request) throws JSONException, IOException;
    }

    private static AgentChannel newControlledChannel(TurnResponder responder) throws Exception {
        return newControlledChannel(responder, null);
    }

    private static AgentChannel newControlledChannel(TurnResponder responder, HistoryResponder history) throws Exception {
        var requestId = new AtomicReference<String>();
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"GET\",\"path\":\"/api/conversations\",\"stream\":false},"
                + "{\"method\":\"POST\",\"path\":\"/api/conversations\",\"stream\":false},"
                + "{\"method\":\"GET\",\"path\":\"/api/conversations/conv-ux/messages\",\"stream\":false},"
                + "{\"method\":\"POST\",\"path\":\"/api/conversations/conv-ux/messages/stream\",\"stream\":true}]"
        ));
        AgentSocketClient socket = new AgentSocketClient(path -> new AgentSocketClient.Link() {
            private final ByteArrayOutputStream request = new ByteArrayOutputStream();

            @Override public OutputStream output() {
                return request;
            }

            @Override public InputStream input() throws IOException {
                try {
                    JSONObject req = new JSONObject(request.toString(StandardCharsets.UTF_8));
                    String id = req.getString("id");
                    JSONObject payload = req.getJSONObject("payload");
                    String reqPath = payload.getString("path");
                    boolean readHistory = "/api/conversations/conv-ux/messages".equals(reqPath);
                    if ("/api/conversations".equals(reqPath) || readHistory) {
                        if (readHistory && (history == null || !"GET".equals(payload.getString("method")))) {
                            throw new IOException("Unexpected conversation request");
                        }
                        String body = readHistory ? history.get(requestId.get()).toString() : "GET".equals(payload.getString("method"))
                            ? "{\"conversations\":[]}"
                            : "{\"conversation\":{\"id\":\"conv-ux\",\"roomId\":\"room-ux\"}}";
                        JSONObject result = new JSONObject()
                            .put("status", 200)
                            .put("bodyBase64", Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)));
                        return new ByteArrayInputStream((new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                    String reqBodyJson = new String(
                        Base64.getDecoder().decode(payload.optString("bodyBase64", "")),
                        StandardCharsets.UTF_8
                    );
                    JSONObject turn = new JSONObject(reqBodyJson);
                    requestId.set(turn.optString("clientMessageId"));
                    TurnResponse resp = responder.respond(turn);
                    StringBuilder frames = new StringBuilder();
                    frames.append(new JSONObject().put("id", id).put("stream", "response").put("status", resp.status())).append('\n');
                    if (resp.sseBody() != null) {
                        frames.append(new JSONObject()
                            .put("id", id)
                            .put("stream", "chunk")
                            .put("dataBase64", Base64.getEncoder().encodeToString(resp.sseBody().getBytes(StandardCharsets.UTF_8)))).append('\n');
                    }
                    frames.append(new JSONObject().put("id", id).put("stream", "complete")).append('\n');
                    return new ByteArrayInputStream(frames.toString().getBytes(StandardCharsets.UTF_8));
                } catch (JSONException invalid) {
                    throw new IOException(invalid);
                }
            }

            @Override public void close() {}
        }, System::nanoTime);
        return new AgentChannel(policy, socket);
    }

    private static void drainFrame() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
    }

    private static void waitForMainCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(20));
            if (condition.getAsBoolean()) return;
            Thread.sleep(20L);
        }
        assertTrue("Timed out waiting for overlay state", condition.getAsBoolean());
    }

    private static TextView findTextView(View root, String exactText) {
        if (root == null) return null;
        for (TextView tv : collectTextViews(root)) {
            if (tv.getVisibility() == View.VISIBLE && exactText.contentEquals(tv.getText())) {
                return tv;
            }
        }
        return null;
    }

    private static List<TextView> collectTextViews(View root) {
        List<TextView> out = new ArrayList<>();
        if (root == null) return out;
        if (root instanceof TextView tv) {
            out.add(tv);
        }
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                out.addAll(collectTextViews(vg.getChildAt(i)));
            }
        }
        return out;
    }

    private static View findByContentDescription(View root, String description) {
        if (root == null || description == null) return null;
        if (root.getVisibility() != View.VISIBLE) return null;
        CharSequence contentDesc = root.getContentDescription();
        if (contentDesc != null && description.contentEquals(contentDesc)) return root;
        if (root instanceof ViewGroup vg) {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findByContentDescription(vg.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }
}
