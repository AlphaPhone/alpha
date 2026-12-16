package ai.alphacompute.alphaphone.overlay;

import ai.eliza.os.agent.AgentChannel;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;

public final class AlphaOverlayCapabilityNegotiationTest {

    @Test
    public void parsesValidScreenPressAndScreenFillAndRejectsUnsafeControlChars() throws Exception {
        AlphaHeadlessDeviceActionClient.DeviceOperation press =
            AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "screen_press").put("label", "  Save draft  ")
            );
        Assert.assertTrue(press instanceof AlphaHeadlessDeviceActionClient.ScreenPressOperation);
        Assert.assertEquals("Save draft", ((AlphaHeadlessDeviceActionClient.ScreenPressOperation) press).label());

        AlphaHeadlessDeviceActionClient.DeviceOperation fill =
            AlphaHeadlessDeviceActionClient.parseDeviceOperation(
                new JSONObject().put("type", "screen_fill").put("label", "Note body").put("value", "Line 1\n\tLine 2")
            );
        Assert.assertTrue(fill instanceof AlphaHeadlessDeviceActionClient.ScreenFillOperation);
        AlphaHeadlessDeviceActionClient.ScreenFillOperation fillOp =
            (AlphaHeadlessDeviceActionClient.ScreenFillOperation) fill;
        Assert.assertEquals("Note body", fillOp.label());
        Assert.assertEquals("Line 1\n\tLine 2", fillOp.value());

        Assert.assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "screen_press").put("label", "   ")
        ));
        Assert.assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "screen_fill").put("label", "Field").put("value", "bad\u2028sep")
        ));
        Assert.assertNull(AlphaHeadlessDeviceActionClient.parseDeviceOperation(
            new JSONObject().put("type", "screen_fill").put("label", "Field").put("value", "bad\u0007bell")
        ));
    }

    @Test
    public void screenControlOperationsAlwaysRequireOwnerReviewAndPostDeterministicReceipts() throws Exception {
        AlphaHeadlessDeviceActionClient.ScreenPressOperation pressOp =
            new AlphaHeadlessDeviceActionClient.ScreenPressOperation("New note");
        AlphaHeadlessDeviceActionClient.PendingDeviceProposal pressProposal =
            new AlphaHeadlessDeviceActionClient.PendingDeviceProposal("prop-1", "dig-1", "enr-1", "2099-01-01T00:00:00Z", pressOp);
        Assert.assertFalse(AlphaHeadlessDeviceActionClient.canExecuteDirectlyWithoutReview(pressProposal));

        AlphaHeadlessDeviceActionClient.ScreenFillOperation fillOp =
            new AlphaHeadlessDeviceActionClient.ScreenFillOperation("Title", "Groceries");
        AlphaHeadlessDeviceActionClient.PendingDeviceProposal fillProposal =
            new AlphaHeadlessDeviceActionClient.PendingDeviceProposal("prop-2", "dig-2", "enr-1", "2099-01-01T00:00:00Z", fillOp);
        Assert.assertFalse(AlphaHeadlessDeviceActionClient.canExecuteDirectlyWithoutReview(fillProposal));

        List<String> receipts = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String raw = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            if (path.endsWith("/decision")) {
                return CompletableFuture.completedFuture(new AgentChannel.Response(200, "{}".getBytes(StandardCharsets.UTF_8)));
            }
            if (path.endsWith("/claim")) {
                return CompletableFuture.completedFuture(
                    new AgentChannel.Response(200, "{\"attemptId\":\"att-1\"}".getBytes(StandardCharsets.UTF_8))
                );
            }
            if (path.endsWith("/receipt") || path.endsWith("/result")) {
                receipts.add(raw);
                return CompletableFuture.completedFuture(new AgentChannel.Response(200, "{}".getBytes(StandardCharsets.UTF_8)));
            }
            return CompletableFuture.completedFuture(new AgentChannel.Response(404, "{}".getBytes(StandardCharsets.UTF_8)));
        };

        AtomicReference<AlphaHeadlessDeviceActionClient.ScreenControlOutcome> nextOutcome =
            new AtomicReference<>(AlphaHeadlessDeviceActionClient.ScreenControlOutcome.APPLIED);
        AlphaHeadlessDeviceActionClient.DeviceActionExecutor exec =
            new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                @Override public boolean isAppInstalled(String appKey) {
                    return true;
                }

                @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
                    return false;
                }

                @Override public AlphaHeadlessDeviceActionClient.ScreenControlOutcome pressScreenControl(String label) {
                    return nextOutcome.get();
                }

                @Override public AlphaHeadlessDeviceActionClient.ScreenControlOutcome fillScreenControl(String label, String value) {
                    return nextOutcome.get();
                }
            };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            null,
            exec,
            Executors.newSingleThreadExecutor()
        );
        try {
            AlphaHeadlessDeviceActionClient.EnrollmentState state = new AlphaHeadlessDeviceActionClient.EnrollmentState(
                1L, "agent-1", "ident-1", "enr-1",
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                List.of(AlphaHeadlessDeviceActionClient.CAP_SCREEN_CONTROL), Map.of()
            );
            AlphaHeadlessDeviceActionClient.ExecutionOutcome applied = client.reviewAndExecuteDeviceProposal(
                rpc, state, pressProposal, (title, detail, approveLabel, cancelLabel, onDecision) -> {
                    Assert.assertEquals("Press on screen?", title);
                    Assert.assertEquals("Press", approveLabel);
                    onDecision.accept(true);
                }
            ).get(5, TimeUnit.SECONDS);
            Assert.assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, applied);
            Assert.assertEquals(1, receipts.size());
            JSONObject receipt1 = new JSONObject(receipts.get(0)).getJSONObject("receipt");
            Assert.assertEquals("applied", receipt1.getString("outcome"));
            Assert.assertEquals("screen_press", receipt1.getJSONObject("result").getString("kind"));

            nextOutcome.set(AlphaHeadlessDeviceActionClient.ScreenControlOutcome.NOT_FOUND);
            AlphaHeadlessDeviceActionClient.ExecutionOutcome notFound = client.reviewAndExecuteDeviceProposal(
                rpc, state, fillProposal, (title, detail, approveLabel, cancelLabel, onDecision) -> {
                    Assert.assertEquals("Fill screen field?", title);
                    Assert.assertEquals("Fill", approveLabel);
                    onDecision.accept(true);
                }
            ).get(5, TimeUnit.SECONDS);
            Assert.assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.NOT_FOUND, notFound);
            Assert.assertEquals(2, receipts.size());
            JSONObject receipt2 = new JSONObject(receipts.get(1)).getJSONObject("receipt");
            Assert.assertEquals("failed", receipt2.getString("outcome"));
            Assert.assertEquals("not_found", receipt2.getJSONObject("result").getString("status"));
        } finally {
            client.close();
        }
    }

    @Test
    public void parsesConversationHistorySortedNewestFirstAndMessagesByRole() throws Exception {
        JSONObject listing = new JSONObject().put("conversations", new JSONArray()
            .put(new JSONObject().put("id", "c-old").put("roomId", "r-1").put("title", "Morning plan").put("updatedAt", 1000L))
            .put(new JSONObject().put("id", "c-new").put("roomId", "r-2").put("title", "").put("updatedAt", 3000L))
            .put(new JSONObject().put("id", "").put("title", "Ignored"))
        );
        List<AlphaOverlayChatClient.ConversationSummary> list = AlphaOverlayChatClient.parseConversationList(listing);
        Assert.assertEquals(2, list.size());
        Assert.assertEquals("c-new", list.get(0).id());
        Assert.assertEquals("Ask Alpha", list.get(0).title());
        Assert.assertEquals("c-old", list.get(1).id());
        Assert.assertEquals("Morning plan", list.get(1).title());

        JSONObject msgPayload = new JSONObject().put("messages", new JSONArray()
            .put(new JSONObject().put("id", "m1").put("role", "user").put("text", "Open Notes"))
            .put(new JSONObject().put("id", "m2").put("role", "assistant").put("content", "Opened Notes."))
            .put(new JSONObject().put("id", "m3").put("role", "user").put("text", "   "))
        );
        List<AlphaOverlayChatClient.StoredMessage> messages = AlphaOverlayChatClient.parseConversationMessages(msgPayload);
        Assert.assertEquals(2, messages.size());
        Assert.assertTrue(messages.get(0).user());
        Assert.assertEquals("Open Notes", messages.get(0).text());
        Assert.assertFalse(messages.get(1).user());
        Assert.assertEquals("Opened Notes.", messages.get(1).text());
    }

    @Test
    public void coreManifestRemovesSlackDeepLinkFilterToPreventChooserCollision() throws Exception {
        File coreManifest = new File("manifests/core/AndroidManifest.xml");
        if (!coreManifest.isFile()) {
            coreManifest = new File("app/manifests/core/AndroidManifest.xml");
        }
        Assert.assertTrue(coreManifest.isFile());
        String xml = new String(Files.readAllBytes(coreManifest.toPath()), StandardCharsets.UTF_8);
        Assert.assertTrue(xml.contains("android:name=\".AlphaSlackReturn\"") && xml.contains("tools:node=\"remove\""));
        Assert.assertTrue(xml.contains("android:name=\".AlphaSlackReturnActivity\" tools:node=\"remove\""));
        Assert.assertFalse(xml.contains("android:scheme=\"slack\""));
    }
}
