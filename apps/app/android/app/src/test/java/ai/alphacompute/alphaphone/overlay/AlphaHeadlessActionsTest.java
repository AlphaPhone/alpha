package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt;
import ai.eliza.os.agent.AgentChannel;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class AlphaHeadlessActionsTest {
    private static final String TEST_AGENT_ID = "agent-headless-actions";
    private static final String TEST_IDENTITY_ID = "owner-headless-actions";
    private static final String TEST_ENROLLMENT_ID = "enroll-headless-actions";
    private static final String TEST_KEY = "c".repeat(64);
    private static final String TEST_DIGEST = "d".repeat(64);

    private ExecutorService testExecutor;

    private record RecordedRpc(String method, String path, String body) {}

    private static final class RecordingExecutor implements AlphaHeadlessDeviceActionClient.DeviceActionExecutor {
        final Set<String> installedApps = new LinkedHashSet<>(List.of(
            "camera", "files", "photos", "notes"
        ));
        boolean systemControls = true;
        final List<String> calls = new ArrayList<>();
        ActionOpenReceipt cameraResult = new ActionOpenReceipt(true,
            "{\"mediaId\":\"media-42\",\"width\":1920,\"height\":1080,\"mime\":\"image/jpeg\"}", null);
        boolean allowFiles = true;
        boolean listingLive = true;
        AlphaHeadlessDeviceActionClient.ExecutionOutcome filesResult = AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED;
        ActionOpenReceipt openResult = new ActionOpenReceipt(true, "{\"count\":7}", null);

        @Override public boolean isAppInstalled(String appKey) {
            return installedApps.contains(appKey);
        }

        @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
            return false;
        }

        @Override public boolean supportsSystemControls() {
            return systemControls;
        }

        @Override public ActionOpenReceipt capturePhoto(String lens, long servingEpoch) {
            calls.add("camera_capture:" + lens + ":" + servingEpoch);
            return cameraResult;
        }

        @Override public AlphaHeadlessDeviceActionClient.FilesAction prepareFiles(
            AlphaHeadlessDeviceActionClient.DeviceOperation operation, long epoch, boolean reviewed
        ) {
            if (!allowFiles) return null;
            return new AlphaHeadlessDeviceActionClient.FilesAction() {
                @Override public boolean current() { return listingLive; }

                @Override public AlphaHeadlessDeviceActionClient.ExecutionOutcome execute() {
                    if (operation instanceof AlphaHeadlessDeviceActionClient.FilesFilterOperation op) {
                        calls.add("files_filter:" + op.text() + ":" + op.kind() + ":" + op.folder());
                    } else if (operation instanceof AlphaHeadlessDeviceActionClient.FilesOpenOperation op) {
                        calls.add("files_open:" + op.path() + ":" + op.shown());
                    } else if (operation instanceof AlphaHeadlessDeviceActionClient.FilesFolderCreateOperation op) {
                        calls.add("files_folder_create:" + op.parent() + ":" + op.name());
                    }
                    return filesResult;
                }
            };
        }

        @Override public ActionOpenReceipt filterPhotos(
            AlphaHeadlessDeviceActionClient.PhotosFilterOperation op
        ) {
            calls.add("photos_filter:" + op.text() + ":" + op.kind());
            return openResult;
        }

        @Override public ActionOpenReceipt openPhoto(AlphaHeadlessDeviceActionClient.PhotosOpenOperation op) {
            calls.add("photos_open:" + op.newest() + ":" + op.kind() + ":" + op.id());
            return openResult;
        }

        @Override public ActionOpenReceipt createNotesFolder(AlphaHeadlessDeviceActionClient.NotesFolderCreateOperation op) {
            calls.add("notes_folder_create:" + op.name());
            return openResult;
        }

        @Override public ActionOpenReceipt moveNote(AlphaHeadlessDeviceActionClient.NotesMoveOperation op) {
            calls.add("notes_move:" + op.noteId() + ":" + op.title() + ":" + op.folder());
            return openResult;
        }

        @Override public ActionOpenReceipt restoreNote(AlphaHeadlessDeviceActionClient.NotesRestoreOperation op) {
            calls.add("notes_restore:" + op.noteId() + ":" + op.title());
            return openResult;
        }

        @Override public AlphaHeadlessDeviceActionClient.SystemVolumeResult applySystemVolume(
            AlphaHeadlessDeviceActionClient.SystemVolumeOperation op
        ) {
            calls.add("system_volume:" + op.stream() + ":" + op.change() + ":" + op.percent());
            int pct = op.percent() != null ? op.percent() : ("mute".equals(op.change()) ? 0 : 75);
            return new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, op.stream(), pct, pct == 0);
        }

        @Override public AlphaHeadlessDeviceActionClient.SystemAppearanceResult applySystemAppearance(
            AlphaHeadlessDeviceActionClient.SystemAppearanceOperation op, long epoch, java.util.function.BooleanSupplier current
        ) {
            calls.add("system_appearance:" + op.theme());
            return new AlphaHeadlessDeviceActionClient.SystemAppearanceResult(true, op.theme());
        }

        @Override public AlphaHeadlessDeviceActionClient.SystemTextSizeResult applySystemTextSize(
            AlphaHeadlessDeviceActionClient.SystemTextSizeOperation op, long epoch, java.util.function.BooleanSupplier current
        ) {
            calls.add("system_text_size:" + op.change() + ":" + op.percent());
            int pct = op.percent() != null ? op.percent() : ("larger".equals(op.change()) ? 115 : 85);
            return new AlphaHeadlessDeviceActionClient.SystemTextSizeResult(true, pct);
        }
    }

    @Before public void setUp() {
        testExecutor = Executors.newSingleThreadExecutor();
    }

    @After public void tearDown() {
        testExecutor.shutdownNow();
    }

    private AlphaHeadlessDeviceActionClient newClient(RecordingExecutor exec, boolean askFirst) {
        return new AlphaHeadlessDeviceActionClient(
            slot -> TEST_KEY,
            query -> null,
            exec,
            testExecutor,
            () -> askFirst
        );
    }

    private AlphaHeadlessDeviceActionClient.Rpc createRpc(
        List<RecordedRpc> recorded,
        JSONArray proposalsResponse
    ) {
        return (method, path, body, headers) -> {
            String bodyText = body == null ? "" : new String(body, StandardCharsets.UTF_8);
            recorded.add(new RecordedRpc(method, path, bodyText));
            try {
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CAPABILITIES.equals(path)) {
                    JSONObject resp = new JSONObject()
                        .put("protocol", 1)
                        .put("agentId", TEST_AGENT_ID)
                        .put("identityId", TEST_IDENTITY_ID)
                        .put("deviceActions", new JSONObject()
                            .put("protocol", 1)
                            .put("capabilities", new JSONArray(List.of(
                                AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_PHOTO_V1,
                                AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_LENS_V1,
                                AlphaHeadlessDeviceActionClient.CAP_FILES_BROWSER_V1,
                                AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_V1,
                                AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_NEWEST_V1,
                                AlphaHeadlessDeviceActionClient.CAP_NOTES_ORGANIZE_V1,
                                AlphaHeadlessDeviceActionClient.CAP_SYSTEM_CONTROLS_V1
                            ))));
                    return CompletableFuture.completedFuture(jsonResponse(200, resp));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_CONTEXT.equals(path)) {
                    JSONObject resp = new JSONObject()
                        .put("agentId", TEST_AGENT_ID)
                        .put("installationId", TEST_AGENT_ID)
                        .put("subjectUserId", TEST_IDENTITY_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID);
                    return CompletableFuture.completedFuture(jsonResponse(200, resp));
                }
                if ("POST".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_REGISTER.equals(path)) {
                    JSONObject resp = new JSONObject()
                        .put("installationId", TEST_AGENT_ID)
                        .put("enrollmentId", TEST_ENROLLMENT_ID);
                    return CompletableFuture.completedFuture(jsonResponse(200, resp));
                }
                if ("GET".equals(method) && AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS.equals(path)) {
                    JSONObject resp = new JSONObject().put("proposals", proposalsResponse);
                    return CompletableFuture.completedFuture(jsonResponse(200, resp));
                }
                if ("POST".equals(method) && path.endsWith("/decision")) {
                    return CompletableFuture.completedFuture(jsonResponse(200, new JSONObject().put("digest", TEST_DIGEST)));
                }
                if ("POST".equals(method) && path.endsWith("/claim")) {
                    JSONObject resp = new JSONObject()
                        .put("digest", TEST_DIGEST)
                        .put("proposal", new JSONObject()
                            .put("execution", new JSONObject().put("attemptId", "attempt-headless-1")));
                    return CompletableFuture.completedFuture(jsonResponse(200, resp));
                }
                if ("POST".equals(method) && path.endsWith("/receipt")) {
                    return CompletableFuture.completedFuture(jsonResponse(200, new JSONObject().put("digest", TEST_DIGEST)));
                }
            } catch (Exception err) {
                throw new RuntimeException(err);
            }
            return CompletableFuture.completedFuture(new AgentChannel.Response(404, new byte[0]));
        };
    }

    private static AgentChannel.Response jsonResponse(int status, JSONObject json) {
        return new AgentChannel.Response(status, json.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static JSONObject proposal(String id, JSONObject operation) throws Exception {
        return new JSONObject()
            .put("id", id)
            .put("digest", TEST_DIGEST)
            .put("state", "pending")
            .put("expiresAt", Instant.now().plusSeconds(300).toString())
            .put("payload", new JSONObject()
                .put("action", "device_action")
                .put("version", 1)
                .put("installationId", TEST_AGENT_ID)
                .put("enrollmentId", TEST_ENROLLMENT_ID)
                .put("requestMessageId", "current-user-message")
                .put("operation", operation));
    }

    private static JSONObject terminalAction(String id, boolean direct) throws Exception {
        var data = new JSONObject().put("proposalId", id).put("state", "pending").put("executed", false)
            .put("approvalRequired", !direct);
        if (direct) data.put("directRequest", true).put("awaitingDeviceExecution", true);
        else data.put("awaitingUserInput", true);
        return new JSONObject().put("action", "PROPOSE_DEVICE_ACTION").put("data", data);
    }

    private static JSONObject terminal(String message, JSONArray actions) throws Exception {
        return new JSONObject().put("type", "done").put("kind", new JSONObject().put("tag", "Answered"))
            .put("userMessageId", message).put("actionResults", actions);
    }

    private static AlphaHeadlessDeviceActionClient.FilesTurn filesTurn(JSONArray proposals) throws Exception {
        return filesTurn(proposals, "current-user-message", () -> true, id -> {});
    }

    private static AlphaHeadlessDeviceActionClient.FilesTurn filesTurn(JSONArray proposals, String message,
        BooleanSupplier current, Consumer<String> dismiss) throws Exception {
        var actions = new JSONArray();
        for (int i = 0; i < proposals.length(); i++) actions.put(terminalAction(proposals.getJSONObject(i).getString("id"), false));
        return new AlphaHeadlessDeviceActionClient.FilesTurn(AlphaFilesReply.from(terminal(message, actions)),
            AlphaFilesReply.Mode.TYPED, current, () -> true, null, dismiss);
    }

    private static JSONObject findReceiptBody(List<RecordedRpc> recorded, String proposalId) throws Exception {
        String target = AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS + "/" + proposalId + "/receipt";
        for (RecordedRpc rpc : recorded) {
            if ("POST".equals(rpc.method()) && target.equals(rpc.path())) {
                return new JSONObject(rpc.body()).getJSONObject("receipt");
            }
        }
        return null;
    }

    @Test public void negotiatesAllCapabilitiesGatedByInstalledApps() {
        RecordingExecutor exec = new RecordingExecutor();
        AlphaHeadlessDeviceActionClient client = newClient(exec, true);
        Set<String> offered = Set.of(
            AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_PHOTO_V1,
            AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_LENS_V1,
            AlphaHeadlessDeviceActionClient.CAP_FILES_BROWSER_V1,
            AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_V1,
            AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_NEWEST_V1,
            AlphaHeadlessDeviceActionClient.CAP_NOTES_ORGANIZE_V1,
            AlphaHeadlessDeviceActionClient.CAP_SYSTEM_CONTROLS_V1
        );

        List<String> full = client.computeNegotiatedCapabilities(offered);
        assertEquals(7, full.size());
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_PHOTO_V1));
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_LENS_V1));
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_FILES_BROWSER_V1));
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_V1));
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_NEWEST_V1));
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_NOTES_ORGANIZE_V1));
        assertTrue(full.contains(AlphaHeadlessDeviceActionClient.CAP_SYSTEM_CONTROLS_V1));

        exec.installedApps.remove("camera");
        exec.installedApps.remove("files");
        exec.systemControls = false;
        List<String> reduced = client.computeNegotiatedCapabilities(offered);
        assertFalse(reduced.contains(AlphaHeadlessDeviceActionClient.CAP_CAMERA_CAPTURE_PHOTO_V1));
        assertFalse(reduced.contains(AlphaHeadlessDeviceActionClient.CAP_FILES_BROWSER_V1));
        assertFalse(reduced.contains(AlphaHeadlessDeviceActionClient.CAP_SYSTEM_CONTROLS_V1));
        assertTrue(reduced.contains(AlphaHeadlessDeviceActionClient.CAP_PHOTOS_VIEW_NEWEST_V1));
        assertTrue(reduced.contains(AlphaHeadlessDeviceActionClient.CAP_NOTES_ORGANIZE_V1));
    }

    @Test public void cameraCapturePhotoParsesLensAndPostsStructuredReceipt() throws Exception {
        RecordingExecutor exec = new RecordingExecutor();
        AlphaHeadlessDeviceActionClient client = newClient(exec, false);
        List<RecordedRpc> recorded = new ArrayList<>();
        JSONArray proposals = new JSONArray()
            .put(proposal("prop-cam-1", new JSONObject().put("type", "camera_capture_photo").put("lens", "front")))
            .put(proposal("prop-cam-2", new JSONObject().put("type", "camera_capture_photo").put("lens", "rear")));

        AtomicInteger reviewCount = new AtomicInteger();
        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> futures =
            client.pollAndReviewPendingProposals(
                createRpc(recorded, proposals),
                1L,
                (title, detail, approveLabel, cancelLabel, choose) -> {
                    reviewCount.incrementAndGet();
                    choose.accept(true);
                }
            );

        assertEquals(2, futures.size());
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, futures.get(0).get(5, TimeUnit.SECONDS));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, futures.get(1).get(5, TimeUnit.SECONDS));
        assertEquals(List.of("camera_capture:front:1", "camera_capture:back:1"), exec.calls);
        assertEquals(2, reviewCount.get());

        JSONObject receipt = findReceiptBody(recorded, "prop-cam-1");
        assertNotNull(receipt);
        assertEquals("applied", receipt.getString("outcome"));
        JSONObject result = receipt.getJSONObject("result");
        assertEquals(1, result.getInt("version"));
        assertEquals("camera_capture_photo", result.getString("kind"));
        assertEquals("attempt-headless-1", result.getString("operationId"));
        assertEquals("media-42", result.getString("mediaId"));
        assertEquals(1920, result.getInt("width"));
        assertEquals(1080, result.getInt("height"));
        assertEquals("image/jpeg", result.getString("mime"));
    }

    // spec/app/camera/index.md, "Alpha's agent is told once how each request ended, why, and the photo taken"
    @Test public void cameraDeclineAndMissingResultsDoNotClaimSuccessfulOrRepeatableShots() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, false);
        for (String code : List.of("Declined", "PermissionDenied", "NotReady", "Timeout", "Stale", "Unconfirmed", "Malformed")) {
            exec.cameraResult = "Malformed".equals(code)
                ? new ActionOpenReceipt(true, "{\"mediaId\":\"incomplete\"}", null)
                : new ActionOpenReceipt(false, null, code);
            var recorded = new ArrayList<RecordedRpc>();
            String id = "prop-camera-" + code;
            var proposals = new JSONArray().put(proposal(id, new JSONObject().put("type", "camera_capture_photo")));
            var outcomes = client.pollAndReviewPendingProposals(createRpc(recorded, proposals), 17L,
                (title, detail, approve, cancel, choose) -> {
                    assertEquals("Open Camera", approve);
                    choose.accept(true);
                    choose.accept(true);
                });
            var outcome = outcomes.get(0).get(5, TimeUnit.SECONDS);
            var receipt = findReceiptBody(recorded, id);
            if (Set.of("Declined", "PermissionDenied", "NotReady").contains(code)) {
                assertEquals("Declined".equals(code) ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER
                    : AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, outcome);
                assertEquals(AlphaHeadlessDeviceActionClient.NOT_DISPATCHED_CODE, receipt.getString("code"));
            } else {
                assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, outcome);
                assertEquals("unknown", receipt.getString("outcome"));
                assertFalse(receipt.has("code"));
            }
            assertFalse(receipt.has("result"));
            assertEquals(List.of("camera_capture:null:17"), exec.calls);
            exec.calls.clear();
        }
    }

    @Test public void filesPhotosNotesAndSystemOperationsExecuteAndPostExpectedReceipts() throws Exception {
        RecordingExecutor exec = new RecordingExecutor();
        AlphaHeadlessDeviceActionClient client = newClient(exec, false);
        List<RecordedRpc> recorded = new ArrayList<>();
        JSONArray proposals = new JSONArray()
            .put(proposal("prop-f-filter", new JSONObject().put("type", "files_filter").put("text", "tax").put("kind", "pdf").put("folder", "Downloads")))
            .put(proposal("prop-f-open", new JSONObject().put("type", "files_open").put("shown", 2)))
            .put(proposal("prop-f-mkdir", new JSONObject().put("type", "files_folder_create").put("parent", "Documents").put("name", "Receipts")))
            .put(proposal("prop-p-filter", new JSONObject().put("type", "photos_filter").put("text", "beach").put("kind", "video")))
            .put(proposal("prop-p-open", new JSONObject().put("type", "photos_open").put("newest", true).put("kind", "video")))
            .put(proposal("prop-n-mkdir", new JSONObject().put("type", "notes_folder_create").put("name", "Work")))
            .put(proposal("prop-n-move", new JSONObject().put("type", "notes_move").put("title", "Grocery List").put("folder", "Work")))
            .put(proposal("prop-n-restore", new JSONObject().put("type", "notes_restore").put("title", "Old Note")))
            .put(proposal("prop-s-vol", new JSONObject().put("type", "system_volume").put("stream", "media").put("percent", 40)))
            .put(proposal("prop-s-theme", new JSONObject().put("type", "system_appearance").put("theme", "dark")))
            .put(proposal("prop-s-text", new JSONObject().put("type", "system_text_size").put("change", "larger")));

        List<CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome>> futures =
            client.pollAndReviewPendingProposals(
                createRpc(recorded, proposals),
                1L,
                (id, kind, title, detail, approveLabel, cancelLabel, choose) -> choose.accept(true),
                filesTurn(proposals)
            );

        assertEquals(11, futures.size());
        for (CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome> future : futures) {
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, future.get(5, TimeUnit.SECONDS));
        }

        assertTrue(exec.calls.contains("files_filter:tax:pdf:Downloads"));
        assertTrue(exec.calls.contains("files_open:null:2"));
        assertTrue(exec.calls.contains("files_folder_create:Documents:Receipts"));
        assertTrue(exec.calls.contains("photos_filter:beach:video"));
        assertTrue(exec.calls.contains("photos_open:true:video:null"));
        assertTrue(exec.calls.contains("notes_folder_create:Work"));
        assertTrue(exec.calls.contains("notes_move:null:Grocery List:Work"));
        assertTrue(exec.calls.contains("notes_restore:null:Old Note"));
        assertTrue(exec.calls.contains("system_volume:media:null:40"));
        assertTrue(exec.calls.contains("system_appearance:dark"));
        assertTrue(exec.calls.contains("system_text_size:larger:null"));

        JSONObject photosFilterReceipt = findReceiptBody(recorded, "prop-p-filter");
        assertNotNull(photosFilterReceipt);
        assertEquals(7, photosFilterReceipt.getJSONObject("result").getInt("shown"));
        assertFalse(photosFilterReceipt.getJSONObject("result").getBoolean("more"));

        JSONObject photosOpenReceipt = findReceiptBody(recorded, "prop-p-open");
        assertNotNull(photosOpenReceipt);
        assertTrue(photosOpenReceipt.getJSONObject("result").getBoolean("opened"));

        JSONObject volumeReceipt = findReceiptBody(recorded, "prop-s-vol");
        assertNotNull(volumeReceipt);
        assertEquals("system_volume", volumeReceipt.getJSONObject("result").getString("kind"));
        assertEquals("media", volumeReceipt.getJSONObject("result").getString("stream"));
        assertEquals(40, volumeReceipt.getJSONObject("result").getInt("percent"));
        assertFalse(volumeReceipt.getJSONObject("result").getBoolean("muted"));

        JSONObject themeReceipt = findReceiptBody(recorded, "prop-s-theme");
        assertNotNull(themeReceipt);
        assertEquals("dark", themeReceipt.getJSONObject("result").getString("theme"));

        JSONObject textSizeReceipt = findReceiptBody(recorded, "prop-s-text");
        assertNotNull(textSizeReceipt);
        assertEquals(115, textSizeReceipt.getJSONObject("result").getInt("percent"));

        for (String code : List.of("Timeout", "NotFound")) {
            exec.openResult = new ActionOpenReceipt(false, null, code);
            var unapplied = new JSONArray()
                .put(proposal("photo-" + code, new JSONObject().put("type", "photos_open").put("newest", true)))
                .put(proposal("folder-" + code, new JSONObject().put("type", "notes_folder_create").put("name", "Work")))
                .put(proposal("move-" + code, new JSONObject().put("type", "notes_move").put("title", "Grocery List").put("folder", "Work")))
                .put(proposal("restore-" + code, new JSONObject().put("type", "notes_restore").put("title", "Old Note")));
            for (var future : client.pollAndReviewPendingProposals(createRpc(recorded, unapplied), 1L,
                (id, kind, title, detail, approveLabel, cancelLabel, choose) -> choose.accept(true), filesTurn(unapplied))) {
                future.get(5, TimeUnit.SECONDS);
            }
            for (String id : List.of("photo-", "folder-", "move-", "restore-")) {
                var receipt = findReceiptBody(recorded, id + code);
                assertEquals(code.equals("Timeout") ? "unknown" : "failed", receipt.getString("outcome"));
                assertEquals(code.equals("Timeout") ? "" : "DEVICE_NOT_DISPATCHED", receipt.optString("code"));
            }
        }
    }

    // spec/app/settings/preferences.md, "The owner changes a preference, the agent only the appearance and the text size, and the phone none"
    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test public void onlyTheCurrentDirectSystemControlProposalMaySkipOwnerReview() throws Exception {
        for (var operation : List.of(new JSONObject().put("type", "system_appearance").put("theme", "light"),
            new JSONObject().put("type", "system_text_size").put("change", "larger"),
            new JSONObject().put("type", "system_volume").put("stream", "media").put("change", "down"))) {
            String controlId = operation.getString("type");
            for (String scenario : List.of("direct", "unary-direct", "ask-first", "review", "review-with-message",
                "unbound", "earlier", "other-proposal", "multiple", "no-message", "no-installation", "malformed", "workflow")) {
                var exec = new RecordingExecutor();
                boolean askFirst = scenario.equals("ask-first");
                var client = newClient(exec, askFirst);
                var recorded = new ArrayList<RecordedRpc>();
                var request = proposal(controlId, operation);
                var payload = request.getJSONObject("payload");
                var actions = new JSONArray().put(terminalAction(controlId, !scenario.startsWith("review")));
                switch (scenario) {
                    case "earlier" -> payload.put("requestMessageId", "previous-message");
                    case "other-proposal" -> actions = new JSONArray().put(terminalAction("other", true));
                    case "multiple" -> actions.put(terminalAction("other", true));
                    case "no-message", "review" -> payload.remove("requestMessageId");
                    case "no-installation" -> payload.remove("installationId");
                    case "malformed" -> payload.put("version", "1");
                    case "workflow" -> payload.put("workflow", new JSONObject());
                }
                var reply = AlphaFilesReply.from(scenario.equals("unary-direct")
                    ? new JSONObject().put("userMessageId", "current-user-message").put("actionResults", actions)
                    : terminal("current-user-message", actions));
                var turn = scenario.equals("unbound") ? null : new AlphaHeadlessDeviceActionClient.FilesTurn(
                    reply, AlphaFilesReply.Mode.REVIEW, () -> true, () -> false, null, ignored -> {});
                var reviews = new ArrayList<String>();
                var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, new JSONArray().put(request)), 1L,
                    (id, kind, title, detail, approve, cancel, choose) -> {
                        assertTrue(exec.calls.isEmpty());
                        reviews.add(id);
                        choose.accept(askFirst);
                    }, turn).get(0).get(5, TimeUnit.SECONDS);
                boolean direct = scenario.equals("direct") || scenario.equals("unary-direct");
                boolean applied = askFirst || direct;
                assertEquals(controlId + " " + scenario, direct ? 0 : 1, reviews.size());
                assertEquals(scenario, applied ? AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED
                    : AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, outcome);
                assertEquals(scenario, applied ? 1 : 0, exec.calls.size());
                assertEquals(scenario, applied, recorded.stream().anyMatch(call -> call.path().endsWith("/claim")));
                assertEquals(scenario, applied, findReceiptBody(recorded, controlId) != null);
            }
        }
    }

    @Test public void aReviewedPathMustBeResolvedBeforeApprovalAndADirectPositionRequiresTheOriginalListing() {
        var path = new AlphaHeadlessDeviceActionClient.FilesOpenOperation("Documents/report.pdf", null);
        var shown = new AlphaHeadlessDeviceActionClient.FilesOpenOperation(null, 2);
        var folder = new AlphaHeadlessDeviceActionClient.FilesFolderCreateOperation("Documents", "Reports");
        assertFalse(AlphaHeadlessDeviceActionClient.requiresFilesListing(path, false));
        assertTrue(AlphaHeadlessDeviceActionClient.requiresFilesListing(path, true));
        for (boolean reviewed : List.of(false, true)) {
            assertTrue(AlphaHeadlessDeviceActionClient.requiresFilesListing(shown, reviewed));
            assertTrue(AlphaHeadlessDeviceActionClient.requiresFilesListing(folder, reviewed));
        }
    }

    @Test public void appliedRequiresExactContentFreeFilesReceipt() {
        var applied = AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED;
        var missing = AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE;
        var uncertain = AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN;
        for (String action : List.of("filter", "open", "mkdir")) {
            var success = new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt(
                true, "{\"view\":\"files\",\"action\":\"" + action + "\"}", null);
            assertEquals(applied, AlphaFilesAction.outcome(action, success));
            assertEquals(uncertain, AlphaFilesAction.outcome("other", success));
        }
        assertEquals(uncertain, AlphaFilesAction.outcome("filter",
            new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt(true, null, null)));
        assertEquals(uncertain, AlphaFilesAction.outcome("mkdir",
            new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "Timeout")));
        assertEquals(missing, AlphaFilesAction.outcome("open",
            new ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler.ActionOpenReceipt(false, null, "NotFound")));
    }

    @Test public void missingAndReplacedListingsNeverExecuteEvenWithAnApprovalCallback() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, false);
        var recorded = new ArrayList<RecordedRpc>();
        var op = new JSONObject().put("type", "files_folder_create").put("name", "Receipts").put("parent", "Documents");
        var requests = new JSONArray().put(proposal("prop-for-folder", op));
        exec.allowFiles = false;
        var away = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                assertEquals(AlphaHeadlessDeviceActionClient.FILES_NOTICE, kind);
                assertEquals("", approve);
                assertFalse(detail.contains("Documents"));
                choose.accept(true);
            }, filesTurn(requests));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, away.get(0).get(5, TimeUnit.SECONDS));
        exec.allowFiles = true;
        var stale = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                assertFalse(detail.contains("Documents"));
                exec.listingLive = false;
                choose.accept(true);
            }, filesTurn(requests));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, stale.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(exec.calls.isEmpty());
        assertFalse(recorded.stream().anyMatch(call -> call.path().endsWith("/claim")));
    }

    @Test public void uncertainWriteReportsUnknownOnceAndIsNeverRedispatched() throws Exception {
        var exec = new RecordingExecutor();
        exec.filesResult = AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN;
        var client = newClient(exec, false);
        var recorded = new ArrayList<RecordedRpc>();
        var op = new JSONObject().put("type", "files_folder_create").put("name", "Receipts").put("parent", "Documents");
        var requests = new JSONArray().put(proposal("prop-one-write", op));
        var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> { choose.accept(true); choose.accept(true); }, filesTurn(requests));
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, outcome.get(0).get(5, TimeUnit.SECONDS));
        assertEquals("unknown", findReceiptBody(recorded, "prop-one-write").getString("outcome"));
        assertTrue(client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> choose.accept(true), filesTurn(requests)).isEmpty());
        assertEquals(List.of("files_folder_create:Documents:Receipts"), exec.calls);
    }

    @Test public void showsOneFreshFolderCardAfterASettledListingAndRechecksBeforeApproval() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, false);
        var recorded = new ArrayList<RecordedRpc>();
        var op = new JSONObject().put("type", "files_folder_create").put("name", "Receipts").put("parent", "Documents");
        var requests = new JSONArray().put(proposal("prop-refresh", op));
        var events = new ArrayList<String>();
        var turn = filesTurn(requests, "current-user-message", () -> true, id -> events.add("dismiss"));
        exec.allowFiles = false;
        var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                events.add(kind);
                if (!approve.isBlank()) choose.accept(true);
            }, turn).get(0);
        assertEquals(List.of("files_notice"), events);
        assertFalse(outcome.isDone());
        exec.allowFiles = true;
        client.onFilesListing();
        client.onFilesListing();
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome.get(5, TimeUnit.SECONDS));
        assertEquals(List.of("files_notice", "dismiss", "device_action"), events);
        assertEquals(List.of("files_folder_create:Documents:Receipts"), exec.calls);
        assertEquals(2, recorded.stream().filter(call ->
            call.method().equals("GET") && call.path().equals(AlphaHeadlessDeviceActionClient.ROUTE_PROPOSALS)).count());
    }

    @Test public void aChangedDigestExpiryOwnerConversationOrMessageCannotRefreshTheNotice() throws Exception {
        for (String change : List.of("digest", "expiresAt", "requestMessageId", "enrollmentId", "owner", "closed")) {
            var exec = new RecordingExecutor();
            var client = newClient(exec, true);
            var recorded = new ArrayList<RecordedRpc>();
            var op = new JSONObject().put("type", "files_folder_create").put("name", "Receipts").put("parent", "Documents");
            var proposal = proposal("prop-stale", op);
            var requests = new JSONArray().put(proposal);
            var current = new AtomicBoolean(true);
            var turn = filesTurn(requests, "current-user-message", current::get, id -> {});
            var cards = new ArrayList<String>();
            exec.allowFiles = false;
            var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
                (id, kind, title, detail, approve, cancel, choose) -> cards.add(kind), turn).get(0);
            exec.allowFiles = true;
            switch (change) {
                case "digest" -> proposal.put(change, "f".repeat(64));
                case "expiresAt" -> proposal.put(change, Instant.EPOCH.toString());
                case "owner" -> current.set(false);
                case "closed" -> proposal.put("state", "executed");
                default -> proposal.getJSONObject("payload").put(change, "replacement");
            }
            client.onFilesListing();
            assertEquals(change, AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("files_notice"), cards);
            assertTrue(exec.calls.isEmpty());
            assertFalse(recorded.stream().anyMatch(call -> call.path().endsWith("/claim")));
        }
    }

    @Test public void noFilesOfferSurvivesAnUnknownOrStaleTurnOrARetiredApproval() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, true);
        var recorded = new ArrayList<RecordedRpc>();
        var op = new JSONObject().put("type", "files_open").put("path", "Documents/report.pdf");
        var requests = new JSONArray().put(proposal("prop-open", op));
        var rpc = createRpc(recorded, requests);
        var current = new AtomicBoolean(true);
        for (String message : List.of("", "stale")) {
            var turn = filesTurn(requests, message, current::get, ignored -> {});
            assertTrue(client.pollAndReviewPendingProposals(rpc, 1L,
                (id, kind, title, detail, approve, cancel, choose) -> { throw new AssertionError("stale offer"); }, turn).isEmpty());
        }
        var turn = filesTurn(requests, "current-user-message", current::get, ignored -> {});
        var outcome = client.pollAndReviewPendingProposals(rpc, 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                current.set(false);
                choose.accept(true);
            }, turn).get(0);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, outcome.get(5, TimeUnit.SECONDS));
        assertTrue(exec.calls.isEmpty());
        assertFalse(recorded.stream().anyMatch(call -> call.path().endsWith("/decision")));
    }

    @Test public void filesNegotiationIsPerTurnAndNeverAuthorizesOtherFamiliesOrAttachedDocuments() throws Exception {
        var voice = new JSONObject().put("viewDelivery", "completed-action").put("uiClientId", "alpha-headless-123");
        var metadata = new JSONObject().put("voiceUi", voice);
        var headers = java.util.Map.<String, Object>of("x-eliza-device-capabilities", "views.telephony.v1,files.browser.v1");
        assertEquals(AlphaFilesReply.Mode.TYPED, AlphaFilesReply.negotiate(metadata, headers, false, false, true));
        assertEquals("direct-files-v1", voice.getString("agentActionMode"));
        assertEquals(AlphaFilesReply.Mode.SPOKEN, AlphaFilesReply.negotiate(metadata, headers, false, true, true));
        assertEquals("direct-files-only-v1", voice.getString("agentActionMode"));
        assertEquals(AlphaFilesReply.Mode.NONE, AlphaFilesReply.negotiate(metadata, headers, true, false, true));
        assertFalse(voice.has("agentActionMode"));
        assertEquals(AlphaFilesReply.Mode.NONE, AlphaFilesReply.negotiate(metadata, headers, false, true, false));
        assertEquals(AlphaFilesReply.Mode.REVIEW, AlphaFilesReply.negotiate(metadata, headers, false, false, false));
        assertEquals(AlphaFilesReply.Mode.NONE, AlphaFilesReply.negotiate(metadata,
            java.util.Map.of("x-eliza-device-capabilities", "files.browser.v11"), false, false, true));
        metadata.put("askBeforeActing", true);
        assertEquals(AlphaFilesReply.Mode.REVIEW, AlphaFilesReply.negotiate(metadata, headers, false, false, true));
        metadata.remove("askBeforeActing");
        metadata.put("quote", "untrusted");
        assertEquals(AlphaFilesReply.Mode.REVIEW, AlphaFilesReply.negotiate(metadata, headers, false, false, true));
        assertFalse(voice.has("agentActionMode"));
    }

    @Test public void aReviewTerminalWithoutRequestMessageIsNeverPromotedToDirect() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, false);
        var recorded = new ArrayList<RecordedRpc>();
        var request = proposal("reviewed", new JSONObject().put("type", "files_open").put("path", "Documents/report.pdf"));
        request.getJSONObject("payload").remove("requestMessageId");
        var requests = new JSONArray().put(request);
        var reviews = new AtomicInteger();
        var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                assertFalse(detail.contains("Documents/"));
                reviews.incrementAndGet();
                choose.accept(false);
            }, filesTurn(requests)).get(0);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.REJECTED_BY_OWNER, outcome.get(5, TimeUnit.SECONDS));
        assertEquals(1, reviews.get());
        assertTrue(exec.calls.isEmpty());
        assertFalse(recorded.stream().anyMatch(call -> call.path().endsWith("/claim")));
    }

    @Test public void onlyAnExactLiveDirectTerminalMayOpenAPathFromAnotherWindow() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, false);
        var recorded = new ArrayList<RecordedRpc>();
        var id = "direct";
        var actions = new JSONArray().put(terminalAction(id, true));
        var terminal = terminal("current-user-message", actions);
        var reply = AlphaFilesReply.from(terminal);
        var request = proposal(id, new JSONObject().put("type", "files_open").put("path", "Documents/report.pdf"));
        var requests = new JSONArray().put(request);
        var rpc = createRpc(recorded, requests);
        AtomicBoolean live = new AtomicBoolean(false);
        var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(reply, AlphaFilesReply.Mode.TYPED,
            () -> true, live::get, null, ignored -> {});
        AlphaHeadlessDeviceActionClient.TrackedProposalReviewer never = (key, kind, title, detail, approve, cancel, choose) -> {
            throw new AssertionError("no card expected");
        };
        assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
        live.set(true);
        var payload = request.getJSONObject("payload");
        for (String field : List.of("installationId", "enrollmentId", "requestMessageId")) {
            Object saved = payload.remove(field);
            assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
            payload.put(field, "another-owner");
            assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
            payload.put(field, saved);
        }
        var original = payload.remove("operation");
        payload.put("operation", new JSONObject().put("type", "files_open").put("shown", 1));
        assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
        payload.put("operation", new JSONObject().put("type", "files_folder_create").put("name", "Trips").put("parent", ""));
        assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
        payload.put("operation", original);
        payload.put("workflow", new JSONObject());
        assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
        payload.remove("workflow");
        assertTrue(exec.calls.isEmpty());
        var outcome = client.pollAndReviewPendingProposals(rpc, 1, never, turn).get(0);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome.get(5, TimeUnit.SECONDS));
        assertTrue(client.pollAndReviewPendingProposals(rpc, 1, never, turn).isEmpty());
        assertEquals(List.of("files_open:Documents/report.pdf:null"), exec.calls);
    }

    @Test public void ambiguousFailedOrIncompleteTerminalsGrantNoAuthority() throws Exception {
        for (String invalid : List.of("conflict", "executed", "coerced", "wrongAction", "wrongProposal", "earlier",
            "failed", "aborted", "noMessage", "noActions", "notPending", "noApproval")) {
            var exec = new RecordingExecutor();
            var client = newClient(exec, false);
            var proposal = proposal("test", new JSONObject().put("type", "files_filter").put("text", "report"));
            var action = terminalAction("test", true);
            var data = action.getJSONObject("data");
            var actions = new JSONArray().put(action);
            var terminal = terminal("current-user-message", actions);
            switch (invalid) {
                case "conflict" -> actions.put(terminalAction("test", false));
                case "executed" -> data.put("executed", true);
                case "coerced" -> data.put("executed", "false");
                case "wrongAction" -> action.put("action", "VIEWS");
                case "wrongProposal" -> data.put("proposalId", "other");
                case "earlier" -> terminal.put("type", "reply_ready");
                case "failed" -> terminal.put("failureKind", "timeout");
                case "aborted" -> terminal.getJSONObject("kind").put("tag", "Aborted");
                case "noMessage" -> terminal.remove("userMessageId");
                case "noActions" -> terminal.remove("actionResults");
                case "notPending" -> data.put("state", "approved");
                case "noApproval" -> data.remove("approvalRequired");
            }
            var turn = new AlphaHeadlessDeviceActionClient.FilesTurn(AlphaFilesReply.from(terminal), AlphaFilesReply.Mode.TYPED,
                () -> true, () -> true, null, ignored -> {});
            assertTrue(invalid, client.pollAndReviewPendingProposals(createRpc(new ArrayList<>(), new JSONArray().put(proposal)), 1,
                (id, kind, title, detail, approve, cancel, choose) -> { throw new AssertionError(invalid); }, turn).isEmpty());
            assertTrue(exec.calls.isEmpty());
        }
    }

    @Test public void uriBuildersFormatCanonicalAlphaDeepLinks() {
        assertEquals(
            "alpha://camera/capture?lens=front",
            AlphaHeadlessDeviceActionClient.buildCameraCaptureUri("front")
        );
        assertEquals(
            "alpha://camera/capture",
            AlphaHeadlessDeviceActionClient.buildCameraCaptureUri(null)
        );
        assertEquals(
            "alpha://files/downloads?q=invoice&kind=pdf",
            AlphaHeadlessDeviceActionClient.buildFilesFilterUri(
                new AlphaHeadlessDeviceActionClient.FilesFilterOperation("invoice", "pdf", "Downloads")
            )
        );
        assertEquals(
            "alpha://files/open?shown=3",
            AlphaHeadlessDeviceActionClient.buildFilesOpenUri(
                new AlphaHeadlessDeviceActionClient.FilesOpenOperation(null, 3)
            )
        );
        assertEquals(
            "alpha://files/browse?folder=Documents%2FDownloads",
            AlphaHeadlessDeviceActionClient.buildFilesFilterUri(
                new AlphaHeadlessDeviceActionClient.FilesFilterOperation(null, null, "Documents/Downloads")
            )
        );
        assertEquals(
            "alpha://photos/videos?q=surf",
            AlphaHeadlessDeviceActionClient.buildPhotosFilterUri(
                new AlphaHeadlessDeviceActionClient.PhotosFilterOperation("surf", "video")
            )
        );
        assertEquals(
            "alpha://photos/newest?kind=image",
            AlphaHeadlessDeviceActionClient.buildPhotosOpenUri(
                new AlphaHeadlessDeviceActionClient.PhotosOpenOperation(true, "image", null)
            )
        );
        assertEquals(
            "alpha://notes/move?title=Grocery%20List&folder=Home",
            AlphaHeadlessDeviceActionClient.buildNotesMoveUri(
                new AlphaHeadlessDeviceActionClient.NotesMoveOperation(null, "Grocery List", "Home")
            )
        );
        assertEquals(
            "alpha://notes/restore?title=Deleted%20Idea",
            AlphaHeadlessDeviceActionClient.buildNotesRestoreUri(
                new AlphaHeadlessDeviceActionClient.NotesRestoreOperation(null, "Deleted Idea")
            )
        );
    }

    @Test public void reviewedPathOpenAwayFromFilesShowsNoticeRefreshesAndNeverBlackholesRetry() throws Exception {
        var exec = new RecordingExecutor();
        var client = newClient(exec, true);
        var recorded = new ArrayList<RecordedRpc>();
        var op = new JSONObject().put("type", "files_open").put("path", "alpha_qa_demo.txt");
        var requests = new JSONArray().put(proposal("prop-d34-open", op));
        var events = new ArrayList<String>();
        var turn = filesTurn(requests, "current-user-message", () -> true, id -> events.add("dismiss"));
        exec.allowFiles = false;
        var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                events.add(kind);
                if (!approve.isBlank()) choose.accept(true);
            }, turn).get(0);
        assertEquals(List.of(AlphaHeadlessDeviceActionClient.FILES_NOTICE), events);
        assertFalse(outcome.isDone());
        exec.allowFiles = true;
        client.onFilesListing();
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, outcome.get(5, TimeUnit.SECONDS));
        assertEquals(List.of(AlphaHeadlessDeviceActionClient.FILES_NOTICE, "dismiss",
            AlphaHeadlessDeviceActionClient.TRACKED_REVIEW_KIND), events);
        assertEquals(List.of("files_open:alpha_qa_demo.txt:null"), exec.calls);

        // Shown-position opens away from Files must NOT show a waiting notice (spec/app/files/index.md),
        // and returning UNAVAILABLE must NOT permanently trap the proposal id in handledProposalIds.
        var shownOp = new JSONObject().put("type", "files_open").put("shown", 1);
        var shownRequests = new JSONArray().put(proposal("prop-d34-shown", shownOp));
        var shownEvents = new ArrayList<String>();
        exec.allowFiles = false;
        var first = client.pollAndReviewPendingProposals(createRpc(recorded, shownRequests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> shownEvents.add(kind),
            filesTurn(shownRequests)).get(0);
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNAVAILABLE, first.get(5, TimeUnit.SECONDS));
        assertTrue(shownEvents.isEmpty());
        exec.allowFiles = true;
        var retry = client.pollAndReviewPendingProposals(createRpc(recorded, shownRequests), 1L,
            (id, kind, title, detail, approve, cancel, choose) -> {
                shownEvents.add(kind);
                choose.accept(true);
            }, filesTurn(shownRequests));
        assertEquals(1, retry.size());
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, retry.get(0).get(5, TimeUnit.SECONDS));
        assertEquals(List.of(AlphaHeadlessDeviceActionClient.TRACKED_REVIEW_KIND), shownEvents);
        assertTrue(exec.calls.contains("files_open:null:1"));
    }
}
