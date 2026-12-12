package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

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
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class AlphaHeadlessOgParityActionsTest {
    private static final String TEST_AGENT_ID = "agent-og-parity";
    private static final String TEST_IDENTITY_ID = "owner-og-parity";
    private static final String TEST_ENROLLMENT_ID = "enroll-og-parity";
    private static final String TEST_KEY = "c".repeat(64);
    private static final String TEST_DIGEST = "d".repeat(64);

    private ExecutorService testExecutor;

    private record RecordedRpc(String method, String path, String body) {}

    private static final class ParityExecutor implements AlphaHeadlessDeviceActionClient.DeviceActionExecutor {
        final Set<String> installedApps = new LinkedHashSet<>(List.of(
            "camera", "files", "photos", "notes"
        ));
        boolean systemControls = true;
        final List<String> calls = new ArrayList<>();
        AlphaHeadlessDeviceActionClient.CameraCaptureResult cameraResult =
            new AlphaHeadlessDeviceActionClient.CameraCaptureResult(true, "media-42", 1920, 1080);
        AlphaHeadlessDeviceActionClient.PhotosFilterResult photosFilterResult =
            new AlphaHeadlessDeviceActionClient.PhotosFilterResult(true, 7, false);
        boolean allowFiles = true;
        boolean listingLive = true;
        AlphaHeadlessDeviceActionClient.ExecutionOutcome filesResult = AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED;
        boolean allowPhotosOpen = true;
        boolean allowNotes = true;

        @Override public boolean isAppInstalled(String appKey) {
            return installedApps.contains(appKey);
        }

        @Override public boolean openComposeDraft(String phoneNumber, String recipientName, String body) {
            return false;
        }

        @Override public boolean supportsSystemControls() {
            return systemControls;
        }

        @Override public AlphaHeadlessDeviceActionClient.CameraCaptureResult capturePhoto(String lens) {
            calls.add("camera_capture:" + lens);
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

        @Override public AlphaHeadlessDeviceActionClient.PhotosFilterResult filterPhotos(
            AlphaHeadlessDeviceActionClient.PhotosFilterOperation op
        ) {
            calls.add("photos_filter:" + op.text() + ":" + op.kind());
            return photosFilterResult;
        }

        @Override public boolean openPhoto(AlphaHeadlessDeviceActionClient.PhotosOpenOperation op) {
            calls.add("photos_open:" + op.newest() + ":" + op.kind() + ":" + op.id());
            return allowPhotosOpen;
        }

        @Override public boolean createNotesFolder(AlphaHeadlessDeviceActionClient.NotesFolderCreateOperation op) {
            calls.add("notes_folder_create:" + op.name());
            return allowNotes;
        }

        @Override public boolean moveNote(AlphaHeadlessDeviceActionClient.NotesMoveOperation op) {
            calls.add("notes_move:" + op.noteId() + ":" + op.title() + ":" + op.folder());
            return allowNotes;
        }

        @Override public boolean restoreNote(AlphaHeadlessDeviceActionClient.NotesRestoreOperation op) {
            calls.add("notes_restore:" + op.noteId() + ":" + op.title());
            return allowNotes;
        }

        @Override public AlphaHeadlessDeviceActionClient.SystemVolumeResult applySystemVolume(
            AlphaHeadlessDeviceActionClient.SystemVolumeOperation op
        ) {
            calls.add("system_volume:" + op.stream() + ":" + op.change() + ":" + op.percent());
            int pct = op.percent() != null ? op.percent() : ("mute".equals(op.change()) ? 0 : 75);
            return new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, op.stream(), pct, pct == 0);
        }

        @Override public AlphaHeadlessDeviceActionClient.SystemAppearanceResult applySystemAppearance(
            AlphaHeadlessDeviceActionClient.SystemAppearanceOperation op
        ) {
            calls.add("system_appearance:" + op.theme());
            return new AlphaHeadlessDeviceActionClient.SystemAppearanceResult(true, op.theme());
        }

        @Override public AlphaHeadlessDeviceActionClient.SystemTextSizeResult applySystemTextSize(
            AlphaHeadlessDeviceActionClient.SystemTextSizeOperation op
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

    private AlphaHeadlessDeviceActionClient newClient(ParityExecutor exec, boolean askFirst) {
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
                            .put("execution", new JSONObject().put("attemptId", "attempt-og-1")));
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
                .put("operation", operation));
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

    @Test public void negotiatesAllOgParityCapabilitiesGatedByInstalledApps() {
        ParityExecutor exec = new ParityExecutor();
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
        ParityExecutor exec = new ParityExecutor();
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
        assertEquals(List.of("camera_capture:front", "camera_capture:back"), exec.calls);
        assertEquals(2, reviewCount.get());

        JSONObject receipt = findReceiptBody(recorded, "prop-cam-1");
        assertNotNull(receipt);
        assertEquals("applied", receipt.getString("outcome"));
        JSONObject result = receipt.getJSONObject("result");
        assertEquals(1, result.getInt("version"));
        assertEquals("camera_capture_photo", result.getString("kind"));
        assertEquals("attempt-og-1", result.getString("operationId"));
        assertEquals("media-42", result.getString("mediaId"));
        assertEquals(1920, result.getInt("width"));
        assertEquals(1080, result.getInt("height"));
        assertEquals("image/jpeg", result.getString("mime"));
    }

    @Test public void filesPhotosNotesAndSystemOperationsExecuteAndPostExpectedReceipts() throws Exception {
        ParityExecutor exec = new ParityExecutor();
        AlphaHeadlessDeviceActionClient client = newClient(exec, false);
        List<RecordedRpc> recorded = new ArrayList<>();
        JSONArray proposals = new JSONArray()
            .put(proposal("prop-f-filter", new JSONObject().put("type", "files_filter").put("text", "tax").put("kind", "pdf").put("folder", "Downloads")))
            .put(proposal("prop-f-open", new JSONObject().put("type", "files_open").put("shown", 2)))
            .put(proposal("prop-f-mkdir", new JSONObject().put("type", "files_folder_create").put("parent", "Documents").put("name", "Receipts")))
            .put(proposal("prop-p-filter", new JSONObject().put("type", "photos_filter").put("text", "beach").put("kind", "image")))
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
                (title, detail, approveLabel, cancelLabel, choose) -> choose.accept(true)
            );

        assertEquals(11, futures.size());
        for (CompletableFuture<AlphaHeadlessDeviceActionClient.ExecutionOutcome> future : futures) {
            assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.APPLIED, future.get(5, TimeUnit.SECONDS));
        }

        assertTrue(exec.calls.contains("files_filter:tax:pdf:Downloads"));
        assertTrue(exec.calls.contains("files_open:null:2"));
        assertTrue(exec.calls.contains("files_folder_create:Documents:Receipts"));
        assertTrue(exec.calls.contains("photos_filter:beach:image"));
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
        var exec = new ParityExecutor();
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
            });
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, away.get(0).get(5, TimeUnit.SECONDS));
        exec.allowFiles = true;
        var stale = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (title, detail, approve, cancel, choose) -> {
                assertFalse(detail.contains("Documents"));
                exec.listingLive = false;
                choose.accept(true);
            });
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNREVIEWED, stale.get(0).get(5, TimeUnit.SECONDS));
        assertTrue(exec.calls.isEmpty());
        assertFalse(recorded.stream().anyMatch(call -> call.path().endsWith("/claim")));
    }

    @Test public void uncertainWriteReportsUnknownOnceAndIsNeverRedispatched() throws Exception {
        var exec = new ParityExecutor();
        exec.filesResult = AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN;
        var client = newClient(exec, false);
        var recorded = new ArrayList<RecordedRpc>();
        var op = new JSONObject().put("type", "files_folder_create").put("name", "Receipts").put("parent", "Documents");
        var requests = new JSONArray().put(proposal("prop-one-write", op));
        var outcome = client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (title, detail, approve, cancel, choose) -> { choose.accept(true); choose.accept(true); });
        assertEquals(AlphaHeadlessDeviceActionClient.ExecutionOutcome.UNKNOWN, outcome.get(0).get(5, TimeUnit.SECONDS));
        assertEquals("unknown", findReceiptBody(recorded, "prop-one-write").getString("outcome"));
        assertTrue(client.pollAndReviewPendingProposals(createRpc(recorded, requests), 1L,
            (title, detail, approve, cancel, choose) -> choose.accept(true)).isEmpty());
        assertEquals(List.of("files_folder_create:Documents:Receipts"), exec.calls);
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
}
