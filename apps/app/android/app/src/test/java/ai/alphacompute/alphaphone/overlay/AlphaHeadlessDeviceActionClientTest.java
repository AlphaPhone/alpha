package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class AlphaHeadlessDeviceActionClientTest {
    private static final String TEST_AGENT_ID = "agent-12345";
    private static final String TEST_IDENTITY_ID = "owner-999";
    private static final String TEST_ENROLLMENT_ID = "enroll-abc";
    private static final String TEST_KEY = "a".repeat(64);
    private static final String TEST_DIGEST = "b".repeat(64);

    private ExecutorService testExecutor;

    private record RecordedRpc(String method, String path, String body, Map<String, Object> headers) {}

    private static final class RecordingLauncher implements AlphaHeadlessDeviceActionClient.ComposeLauncher {
        boolean installed = true;
        boolean allowOpen = true;
        final List<String> opened = new ArrayList<>();

        @Override public boolean isMessagesInstalled() {
            return installed;
        }

        @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
            if (!allowOpen) return false;
            opened.add(phoneNumber + "|" + recipientName + "|" + body);
            return true;
        }
    }

    @Before public void setUp() {
        testExecutor = Executors.newSingleThreadExecutor();
    }

    @After public void tearDown() {
        testExecutor.shutdownNow();
    }

    @Test public void slotForDeviceMatchesMediaReviewSha256ContractWithoutEscapingSlashes() throws Exception {
        String expectedJson = "[\"https://device.alpha.invalid\",\"" + TEST_AGENT_ID + "\",\"" + TEST_AGENT_ID + "\"]";
        assertEquals(
            expectedJson,
            AlphaHeadlessDeviceActionClient.formatJsStringArray("https://device.alpha.invalid", TEST_AGENT_ID, TEST_AGENT_ID)
        );
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(expectedJson.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(64);
        for (byte b : hash) {
            hex.append(Character.forDigit((b & 0xff) >>> 4, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        assertEquals("device:" + hex, AlphaHeadlessDeviceActionClient.slotForDevice(TEST_AGENT_ID));
    }

    @Test public void ensureEnrolledRegistersAndCachesSmsComposeHeadersWithoutSmsSendOrBrowserOpen() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2", "sms.send.v1", "screen.control.v1", "browser.open-new-tab.v1"));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return statusJson(401, new JSONObject().put("error", "device_unauthorized"));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    return okJson(new JSONObject()
                        .put("installationId", TEST_AGENT_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(rpc, 7L);
        assertNotNull(state);
        assertEquals(TEST_AGENT_ID, state.agentId());
        assertEquals(TEST_ENROLLMENT_ID, state.enrollmentId());
        assertEquals(TEST_AGENT_ID, state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_ID));
        assertEquals(TEST_KEY, state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_KEY));
        assertEquals("sms.compose.v1,sms.compose.v2", state.headers().get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));

        assertEquals(3, calls.size());
        RecordedRpc registerCall = calls.get(2);
        assertEquals(AlphaHeadlessDeviceActionClient.ROUTE_REGISTER, registerCall.path());
        JSONObject regJson = new JSONObject(registerCall.body());
        assertEquals("Alpha Phone", regJson.getString("label"));
        JSONArray caps = regJson.getJSONArray("capabilities");
        List<String> registered = new ArrayList<>();
        for (int i = 0; i < caps.length(); i++) {
            registered.add(caps.getString(i));
        }
        assertTrue(registered.contains("sms.compose.v1"));
        assertTrue(registered.contains("sms.compose.v2"));
        assertTrue(registered.contains("screen.control.v1"));
        assertFalse(registered.contains("sms.send.v1"));
        assertFalse(registered.contains("browser.open-new-tab.v1"));

        AlphaHeadlessDeviceActionClient.EnrollmentState cached = client.ensureEnrolled(rpc, 7L);
        assertEquals(state, cached);
        assertEquals(3, calls.size());
    }

    @Test public void ensureEnrolledReusesExistingContextWithoutReRegistering() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<String> paths = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            paths.add(method + " " + path);
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID));
                }
                return statusJson(500, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(rpc, 1L);
        assertNotNull(state);
        assertEquals(List.of("GET /api/client-devices/capabilities", "GET /api/client-devices/context"), paths);
    }

    @Test public void ensureEnrolledSkipsWhenNativeMessagesNotInstalled() {
        RecordingLauncher launcher = new RecordingLauncher();
        launcher.installed = false;
        List<String> calls = new ArrayList<>();
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );
        AlphaHeadlessDeviceActionClient.EnrollmentState state = client.ensureEnrolled(
            (m, p, b, h) -> {
                calls.add(p);
                return CompletableFuture.completedFuture(new AgentChannel.Response(200, new byte[0]));
            },
            1L
        );
        assertNull(state);
        assertTrue(calls.isEmpty());
    }

    @Test public void smsComposeProposalNeverAutoApprovesAndExecutesDraftOnlyAfterExplicitOwnerApproval() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-taco-1";
        JSONObject proposalObj = smsProposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex"))
                .put("body", "Taco night at 7?")
                .put("draft", true)
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(proposalObj)));
                }
                if ("POST".equals(method) && path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                if ("POST".equals(method) && path.endsWith("/claim")) {
                    return okJson(new JSONObject()
                        .put("digest", TEST_DIGEST)
                        .put("proposal", new JSONObject()
                            .put("execution", new JSONObject().put("attemptId", "attempt-42"))));
                }
                if ("POST".equals(method) && path.endsWith("/receipt")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> "Alex".equals(query)
                ? new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex Rivera", "+15550101234", false)
                : null,
            launcher,
            testExecutor
        );

        AtomicReference<String> capturedTitle = new AtomicReference<>();
        AtomicReference<String> capturedDetail = new AtomicReference<>();
        AtomicReference<String> capturedApprove = new AtomicReference<>();
        AtomicReference<String> capturedCancel = new AtomicReference<>();
        AtomicReference<Consumer<Boolean>> capturedCallback = new AtomicReference<>();

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) -> {
                capturedTitle.set(title);
                capturedDetail.set(detail);
                capturedApprove.set(approveLabel);
                capturedCancel.set(cancelLabel);
                capturedCallback.set(choose);
            });

        assertEquals(1, pending.size());
        assertFalse(pending.get(0).isDone());
        assertEquals("Open text message draft?", capturedTitle.get());
        assertEquals("To: Alex Rivera (+15550101234)\n\nTaco night at 7?", capturedDetail.get());
        assertEquals("Open draft", capturedApprove.get());
        assertEquals("Cancel", capturedCancel.get());
        assertTrue(launcher.opened.isEmpty());
        assertEquals(3, calls.size());

        capturedCallback.get().accept(true);
        AlphaHeadlessDeviceActionClient.ExecutionOutcome outcome = pending.get(0).get(5, TimeUnit.SECONDS);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome);
        assertEquals(List.of("+15550101234|Alex Rivera|Taco night at 7?"), launcher.opened);

        assertEquals(6, calls.size());
        RecordedRpc decisionCall = calls.get(3);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/decision", decisionCall.path());
        JSONObject decisionBody = new JSONObject(decisionCall.body());
        assertEquals(TEST_DIGEST, decisionBody.getString("digest"));
        assertEquals("approve", decisionBody.getString("decision"));

        RecordedRpc claimCall = calls.get(4);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/claim", claimCall.path());
        assertEquals(TEST_DIGEST, new JSONObject(claimCall.body()).getString("digest"));

        RecordedRpc receiptCall = calls.get(5);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/receipt", receiptCall.path());
        JSONObject receiptBody = new JSONObject(receiptCall.body());
        assertEquals(TEST_DIGEST, receiptBody.getString("digest"));
        assertEquals("attempt-42", receiptBody.getString("attemptId"));
        JSONObject receipt = receiptBody.getJSONObject("receipt");
        assertEquals("applied", receipt.getString("outcome"));
        assertEquals(proposalId, receipt.getString("operationId"));
        assertEquals("sms-compose", receipt.getJSONObject("result").getString("kind"));
        assertEquals("drafted", receipt.getJSONObject("result").getString("status"));

        assertEquals(
            "alpha://messages/compose?to=%2B15550101234&name=Alex%20Rivera&body=Taco%20night%20at%207%3F",
            AlphaHeadlessDeviceActionClient.buildMessagesComposeUri("+15550101234", "Alex Rivera", "Taco night at 7?")
        );
    }

    @Test public void ownerCancellingSmsComposeProposalRejectsWithoutClaimOrLaunch() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-cancel-1";
        JSONObject proposalObj = smsProposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("query", "Alex")
                .put("body", "Bring salsa")
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(proposalObj)));
                }
                if (path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                return statusJson(500, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };

        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex", "+15550101234", false),
            launcher,
            testExecutor
        );

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) ->
                choose.accept(false)
            );
        assertEquals(1, pending.size());
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, pending.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(launcher.opened.isEmpty());
        assertEquals(4, calls.size());
        RecordedRpc decisionCall = calls.get(3);
        assertEquals("/api/client-devices/proposals/" + proposalId + "/decision", decisionCall.path());
        assertEquals("reject", new JSONObject(decisionCall.body()).getString("decision"));
    }

    @Test public void closedSheetLeavesTwoPendingSmsProposalsUndecidedAndRetriesThemOnNextPoll() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        JSONArray proposals = new JSONArray();
        for (String id : List.of("prop-closed-1", "prop-closed-2")) {
            proposals.put(smsProposalJson(
                id,
                TEST_DIGEST,
                TEST_ENROLLMENT_ID,
                "pending",
                Instant.now().plusSeconds(300).toString(),
                new JSONObject().put("type", "sms_compose").put("query", "Alex").put("body", "Bring salsa")
            ));
        }
        AlphaHeadlessDeviceActionClient.Rpc rpc = (method, path, body, headers) -> {
            calls.add(new RecordedRpc(method, path, body == null ? "" : new String(body, StandardCharsets.UTF_8), headers));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", proposals));
                }
                return okJson(new JSONObject().put("digest", TEST_DIGEST));
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("Alex", "+15550101234", false),
            launcher,
            testExecutor
        );
        List<String> presented = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.ProposalReviewer closedSheet = (title, detail, approveLabel, cancelLabel, choose) -> {
            presented.add(detail);
            choose.accept(null);
        };

        for (int poll = 0; poll < 2; poll++) {
            List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
                client.pollAndReviewPendingProposals(rpc, 1L, closedSheet);
            assertEquals(2, pending.size());
            for (CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome> outcome : pending) {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome.get(5, TimeUnit.SECONDS));
            }
        }
        assertEquals(4, presented.size());
        assertTrue(launcher.opened.isEmpty());
        assertTrue(calls.stream().noneMatch(call -> call.path().endsWith("/decision") || call.path().endsWith("/claim")));
    }

    @Test public void smsComposeOpenOnlyConversationUsesOpenedReceiptStatus() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-open-only";
        JSONObject proposalObj = smsProposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "number").put("number", "+15550199999"))
                .put("draft", true)
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = standardApproveRpc(calls, proposalObj);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        AtomicReference<String> approveText = new AtomicReference<>();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) -> {
                approveText.set(approveLabel);
                choose.accept(true);
            });
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, pending.get(0).get(5, TimeUnit.SECONDS));
        assertEquals("Open Messages", approveText.get());
        assertEquals(List.of("+15550199999|+15550199999|"), launcher.opened);

        RecordedRpc receiptCall = calls.get(calls.size() - 1);
        JSONObject receipt = new JSONObject(receiptCall.body()).getJSONObject("receipt");
        assertEquals("applied", receipt.getString("outcome"));
        assertEquals("opened", receipt.getJSONObject("result").getString("status"));
    }

    @Test public void smsComposeMissingContactReportsNotFoundReceiptWithoutLaunching() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-missing-contact";
        JSONObject proposalObj = smsProposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Nobody"))
                .put("body", "Hello")
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = standardApproveRpc(calls, proposalObj);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            launcher,
            testExecutor
        );

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) ->
                choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.NOT_FOUND, pending.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(launcher.opened.isEmpty());

        JSONObject receipt = new JSONObject(calls.get(calls.size() - 1).body()).getJSONObject("receipt");
        assertEquals("failed", receipt.getString("outcome"));
        assertEquals(proposalId, receipt.getString("operationId"));
        assertEquals("not-found", receipt.getJSONObject("result").getString("status"));
    }

    @Test public void smsComposeAmbiguousContactFailsClosedWithoutLaunching() throws Exception {
        RecordingLauncher launcher = new RecordingLauncher();
        List<RecordedRpc> calls = new ArrayList<>();
        String proposalId = "prop-ambiguous";
        JSONObject proposalObj = smsProposalJson(
            proposalId,
            TEST_DIGEST,
            TEST_ENROLLMENT_ID,
            "pending",
            Instant.now().plusSeconds(300).toString(),
            new JSONObject()
                .put("type", "sms_compose")
                .put("target", new JSONObject().put("kind", "contact").put("query", "Alex"))
                .put("body", "See you at 7")
        );

        AlphaHeadlessDeviceActionClient.Rpc rpc = standardApproveRpc(calls, proposalObj);
        AlphaHeadlessDeviceActionClient client = new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> new AlphaHeadlessDeviceActionClient.ResolvedContact("", "", true),
            launcher,
            testExecutor
        );

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> pending =
            client.pollAndReviewPendingProposals(rpc, 1L, (title, detail, approveLabel, cancelLabel, choose) ->
                choose.accept(true)
            );
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.AMBIGUOUS, pending.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(launcher.opened.isEmpty());

        JSONObject receipt = new JSONObject(calls.get(calls.size() - 1).body()).getJSONObject("receipt");
        assertEquals("failed", receipt.getString("outcome"));
        assertEquals(AlphaHeadlessDeviceActionClient.NOT_DISPATCHED_CODE, receipt.getString("code"));
        assertFalse(receipt.has("result"));
    }

    @Test public void parsePendingSmsProposalsFiltersExpiredNonPendingAndWrongEnrollment() throws Exception {
        Instant now = Instant.parse("2026-12-09T18:00:00Z");
        JSONObject validOp = new JSONObject()
            .put("type", "sms_compose")
            .put("query", "Alex")
            .put("body", "Hi");
        JSONArray array = new JSONArray()
            .put(smsProposalJson("p-approved", TEST_DIGEST, TEST_ENROLLMENT_ID, "approved", "2026-12-09T19:00:00Z", validOp))
            .put(smsProposalJson("p-expired", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T17:59:00Z", validOp))
            .put(smsProposalJson("p-other-enroll", TEST_DIGEST, "other-enroll", "pending", "2026-12-09T19:00:00Z", validOp))
            .put(smsProposalJson("p-bad-digest", "not-hex", TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", validOp))
            .put(smsProposalJson("p-sms-send", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z",
                new JSONObject().put("type", "sms_send").put("body", "Blocked")))
            .put(smsProposalJson("p-valid", TEST_DIGEST, TEST_ENROLLMENT_ID, "pending", "2026-12-09T19:00:00Z", validOp));

        List<AlphaHeadlessDeviceActionClient.PendingSmsProposal> parsed =
            AlphaHeadlessDeviceActionClient.parsePendingSmsProposals(array, TEST_ENROLLMENT_ID, now);
        assertEquals(1, parsed.size());
        assertEquals("p-valid", parsed.get(0).id());
        assertEquals("Alex", parsed.get(0).operation().targetValue());
        assertEquals("Hi", parsed.get(0).operation().body());
    }

    private static AlphaHeadlessDeviceActionClient.Rpc standardApproveRpc(List<RecordedRpc> calls, JSONObject proposalObj) {
        return (method, path, body, headers) -> {
            String text = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            calls.add(new RecordedRpc(method, path, text, new LinkedHashMap<>(headers)));
            try {
                if (AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    return okJson(capabilitiesJson("sms.compose.v1", "sms.compose.v2"));
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    return okJson(contextJson());
                }
                if (AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    return okJson(new JSONObject().put("proposals", new JSONArray().put(proposalObj)));
                }
                if (path.endsWith("/decision")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                if (path.endsWith("/claim")) {
                    return okJson(new JSONObject()
                        .put("digest", TEST_DIGEST)
                        .put("proposal", new JSONObject()
                            .put("execution", new JSONObject().put("attemptId", "attempt-1"))));
                }
                if (path.endsWith("/receipt")) {
                    return okJson(new JSONObject().put("digest", TEST_DIGEST));
                }
                return statusJson(404, new JSONObject());
            } catch (Exception failed) {
                throw new RuntimeException(failed);
            }
        };
    }

    private static JSONObject capabilitiesJson(String... caps) throws Exception {
        JSONArray array = new JSONArray();
        for (String cap : caps) {
            array.put(cap);
        }
        return new JSONObject()
            .put("protocol", 1)
            .put("agentId", TEST_AGENT_ID)
            .put("identityId", TEST_IDENTITY_ID)
            .put("deviceActions", new JSONObject()
                .put("protocol", 1)
                .put("capabilities", array));
    }

    private static JSONObject contextJson() throws Exception {
        return new JSONObject()
            .put("agentId", TEST_AGENT_ID)
            .put("installationId", TEST_AGENT_ID)
            .put("subjectUserId", TEST_IDENTITY_ID)
            .put("enrollmentId", TEST_ENROLLMENT_ID);
    }

    private static JSONObject smsProposalJson(
        String id,
        String digest,
        String enrollmentId,
        String state,
        String expiresAt,
        JSONObject operation
    ) throws Exception {
        return new JSONObject()
            .put("id", id)
            .put("digest", digest)
            .put("state", state)
            .put("expiresAt", expiresAt)
            .put("payload", new JSONObject()
                .put("action", "device_action")
                .put("version", 1)
                .put("installationId", TEST_AGENT_ID)
                .put("enrollmentId", enrollmentId)
                .put("operation", operation));
    }

    private static CompletableFuture<AgentChannel.Response> okJson(JSONObject obj) {
        return statusJson(200, obj);
    }

    private static CompletableFuture<AgentChannel.Response> statusJson(int status, JSONObject obj) {
        return CompletableFuture.completedFuture(
            new AgentChannel.Response(status, obj.toString().getBytes(StandardCharsets.UTF_8))
        );
    }
}
