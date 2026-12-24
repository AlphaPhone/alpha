package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.eliza.os.agent.AgentSocketClient;
import android.app.Application;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowSettings;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaCoreSheetTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
    }

    @Test
    public void cameraPickerRequestsRuntimeCameraPermissionBeforeLaunchingCapture() {
        org.robolectric.shadows.ShadowApplication shadowApp = org.robolectric.Shadows.shadowOf(app);
        shadowApp.denyPermissions(android.Manifest.permission.CAMERA);
        String token = AlphaOverlayAttachments.registerPickerSession(2, items -> {});
        android.content.Intent intent = AlphaOverlayMediaPickerActivity.createIntent(
            app,
            AlphaOverlayMediaPickerActivity.MODE_CAMERA,
            token,
            2
        );
        try (org.robolectric.android.controller.ActivityController<AlphaOverlayMediaPickerActivity> controller =
                 org.robolectric.Robolectric.buildActivity(AlphaOverlayMediaPickerActivity.class, intent)) {
            AlphaOverlayMediaPickerActivity activity = controller.create().get();
            assertFalse(activity.isFinishing());
            org.robolectric.shadows.ShadowActivity.PermissionsRequest request =
                org.robolectric.Shadows.shadowOf(activity).getLastRequestedPermission();
            assertNotNull(request);
            assertEquals(1, request.requestedPermissions.length);
            assertEquals(android.Manifest.permission.CAMERA, request.requestedPermissions[0]);
        } finally {
            AlphaOverlayAttachments.completePickerSession(token, List.of());
        }
    }

    private static void drainFrame() {
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
    }

    private static void advanceAnimFrames(int frames) {
        for (int i = 0; i < frames; i++) {
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(16));
        }
    }

    private static View findByContentDescription(View root, String description) {
        if (root == null || description == null) return null;
        CharSequence cd = root.getContentDescription();
        if (cd != null && description.contentEquals(cd)) return root;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByContentDescription(group.getChildAt(i), description);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<TextView> collectTextViews(View root) {
        List<TextView> out = new ArrayList<>();
        if (root instanceof TextView tv) {
            out.add(tv);
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                out.addAll(collectTextViews(group.getChildAt(i)));
            }
        }
        return out;
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void sheetDragPhysicsHandlesHalfFullCollapseCornerMorphAndVelocityFlicks() {
        AlphaOverlaySheetPhysics.SheetBounds bounds = AlphaOverlaySheetPhysics.computeBounds(2400, 3f);
        assertEquals(2400, bounds.fullPx());
        assertEquals(1440, bounds.halfPx());
        assertEquals(600, bounds.minPx());

        assertEquals(90, AlphaOverlaySheetPhysics.computeTopCornerRadiusPx(bounds.halfPx(), bounds, 3f));
        assertEquals(0, AlphaOverlaySheetPhysics.computeTopCornerRadiusPx(bounds.fullPx(), bounds, 3f));
        assertTrue(AlphaOverlaySheetPhysics.computeTopCornerRadiusPx(bounds.fullPx() - 72, bounds, 3f) > 0);

        int draggedUp = AlphaOverlaySheetPhysics.computeDragHeightPx(bounds.halfPx(), -500f, bounds);
        assertEquals(1940, draggedUp);
        int draggedDown = AlphaOverlaySheetPhysics.computeDragHeightPx(bounds.halfPx(), 900f, bounds);
        assertEquals(540, draggedDown);

        AlphaOverlaySheetPhysics.Landing flickUp = AlphaOverlaySheetPhysics.resolveLanding(
            AlphaOverlaySheetPhysics.SheetDetent.HALF,
            bounds.halfPx(),
            -3500f,
            270,
            bounds,
            3f
        );
        assertEquals(AlphaOverlaySheetPhysics.SheetDetent.FULL, flickUp.detent());
        assertEquals(bounds.fullPx(), flickUp.targetHeightPx());

        AlphaOverlaySheetPhysics.Landing flickDownHalf = AlphaOverlaySheetPhysics.resolveLanding(
            AlphaOverlaySheetPhysics.SheetDetent.HALF,
            bounds.halfPx(),
            3500f,
            270,
            bounds,
            3f
        );
        assertEquals(AlphaOverlaySheetPhysics.SheetDetent.COLLAPSED, flickDownHalf.detent());

        AlphaOverlaySheetPhysics.Landing flickDownFull = AlphaOverlaySheetPhysics.resolveLanding(
            AlphaOverlaySheetPhysics.SheetDetent.FULL,
            bounds.fullPx() - 100,
            3500f,
            270,
            bounds,
            3f
        );
        assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, flickDownFull.detent());

        AlphaOverlaySheetPhysics.Landing slowMid = AlphaOverlaySheetPhysics.resolveLanding(
            AlphaOverlaySheetPhysics.SheetDetent.HALF,
            1700,
            0f,
            270,
            bounds,
            3f
        );
        assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, slowMid.detent());
        assertEquals(1700, slowMid.targetHeightPx());
        assertTrue(slowMid.keptShare() > 0.6f && slowMid.keptShare() < 0.8f);
        assertEquals(1700, AlphaOverlaySheetPhysics.restingHeightPx(slowMid.keptShare(), bounds));

        AlphaOverlaySheetPhysics.Landing slowLow = AlphaOverlaySheetPhysics.resolveLanding(
            AlphaOverlaySheetPhysics.SheetDetent.HALF,
            400,
            0f,
            270,
            bounds,
            3f
        );
        assertEquals(AlphaOverlaySheetPhysics.SheetDetent.COLLAPSED, slowLow.detent());

        assertTrue(AlphaOverlaySheetPhysics.computeDragAlpha(200, 270, bounds, 3f) < 0.5f);
        assertEquals(1f, AlphaOverlaySheetPhysics.computeDragAlpha(bounds.halfPx(), 270, bounds, 3f), 0.001f);
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void mountedSheetExpandsShrinksAndCollapsesOnFlick() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            View expandBtn = root.findViewById(R.id.alpha_overlay_expand);
            View grabber = root.findViewById(R.id.alpha_overlay_grabber);
            assertNotNull(expandBtn);
            assertNotNull(grabber);
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());

            expandBtn.performClick();
            drainFrame();
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.FULL, controller.currentSheetDetent());
            assertEquals("Shrink chat", expandBtn.getContentDescription());

            expandBtn.performClick();
            drainFrame();
            assertEquals(AlphaOverlaySheetPhysics.SheetDetent.HALF, controller.currentSheetDetent());
            assertEquals("Expand chat", expandBtn.getContentDescription());

            long downTime = 1000L;
            MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 200f, 300f, 0);
            down.offsetLocation(0f, -280f);
            MotionEvent move = MotionEvent.obtain(downTime, downTime + 10L, MotionEvent.ACTION_MOVE, 200f, 335f, 0);
            move.offsetLocation(0f, -315f);
            MotionEvent up = MotionEvent.obtain(downTime, downTime + 20L, MotionEvent.ACTION_UP, 200f, 360f, 0);
            up.offsetLocation(0f, -340f);
            assertEquals(20f, down.getY(), 0.01f);
            assertEquals(20f, move.getY(), 0.01f);
            assertEquals(20f, up.getY(), 0.01f);
            grabber.dispatchTouchEvent(down);
            grabber.dispatchTouchEvent(move);
            grabber.dispatchTouchEvent(up);
            down.recycle();
            move.recycle();
            up.recycle();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
        } finally {
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent know where I am when I allow it"
    @Test
    public void screenAccessHonorsStoredEnabledAndDisabledValues() {
        assertTrue(AlphaFloatingOverlayController.parseSeeScreenEnabled(null, true));
        assertTrue(AlphaFloatingOverlayController.parseSeeScreenEnabled("1", false));
        assertTrue(AlphaFloatingOverlayController.parseSeeScreenEnabled("true", false));
        assertFalse(AlphaFloatingOverlayController.parseSeeScreenEnabled("0", true));
        assertFalse(AlphaFloatingOverlayController.parseSeeScreenEnabled("false", true));
        assertFalse(AlphaFloatingOverlayController.parseSeeScreenEnabled("off", true));
    }

    // spec/app/assistant/context.md, "Story: Let my agent know where I am when I allow it"
    @Test
    public void cleanHeaderHidesTitleAndSeeScreenChipAndSyncsSeeScreenPreference() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            View sheet = root.findViewById(R.id.alpha_floating_sheet);
            assertNull(root.findViewById(R.id.alpha_overlay_see_screen));

            View privacyBadge = root.findViewById(R.id.alpha_overlay_privacy_badge);
            assertNotNull(privacyBadge);
            assertEquals(View.GONE, privacyBadge.getVisibility());

            boolean foundAskAlphaTitle = false;
            for (TextView tv : collectTextViews(sheet)) {
                if ("Ask Alpha".contentEquals(tv.getText())) {
                    foundAskAlphaTitle = true;
                }
            }
            assertFalse(foundAskAlphaTitle);
            assertFalse("An unavailable settings provider cannot grant access", controller.isSeeScreenEnabled());
            controller.setSeeScreenEnabledForTest(true);
            assertTrue(controller.isSeeScreenEnabled());

            controller.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "ai.alphacompute.native.browser",
                "Browser",
                null,
                true,
                false,
                "Private tab",
                1
            ));
            assertEquals(View.VISIBLE, privacyBadge.getVisibility());

            controller.setSeeScreenEnabledForTest(false);
            assertFalse(controller.isSeeScreenEnabled());
        } finally {
            controller.setSeeScreenEnabledForTest(true);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    @Test
    public void attachmentPipelineEnforcesLimitsNormalizesAndSerializesTurnPayload() throws Exception {
        assertTrue(AlphaOverlayAttachments.isSupportedMimeType("image/jpeg"));
        assertTrue(AlphaOverlayAttachments.isSupportedMimeType("application/pdf"));
        assertTrue(AlphaOverlayAttachments.isSupportedMimeType("text/markdown"));
        assertFalse(AlphaOverlayAttachments.isSupportedMimeType("video/mp4"));
        assertFalse(AlphaOverlayAttachments.isSupportedMimeType("audio/mpeg"));

        byte[] docBytes = "Quarterly roadmap summary".getBytes(StandardCharsets.UTF_8);
        List<AlphaOverlayAttachments.AttachmentItem> batch = new ArrayList<>();
        for (int i = 0; i < AlphaOverlayAttachments.MAX_ATTACHMENTS; i++) {
            AlphaOverlayAttachments.AttachmentItem item =
                AlphaOverlayAttachments.fromDocumentBytes(docBytes, "notes_" + i + ".md", "text/markdown");
            assertNotNull(item);
            assertTrue(AlphaOverlayAttachments.canAddToBatch(batch, item));
            batch.add(item);
        }
        AlphaOverlayAttachments.AttachmentItem fifth =
            AlphaOverlayAttachments.fromDocumentBytes(docBytes, "fifth.md", "text/markdown");
        assertNotNull(fifth);
        assertFalse(AlphaOverlayAttachments.canAddToBatch(batch, fifth));

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, new AlphaOverlayChatClient.Listener() {
            @Override public void onAssistantDelta(String accumulatedText) {}
            @Override public void onAssistantDone(String finalText, boolean spoken) {}
            @Override public void onAssistantError(String message) {}
            @Override public void onVoiceState(boolean listening, String statusText) {}
            @Override public void onVoiceTranscript(String transcript) {}
            @Override public void onLeaseRequested(String packageName, String appLabel) {}
            @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
        });
        try {
            AlphaOverlayChatClient.ScreenSnapshot snap = new AlphaOverlayChatClient.ScreenSnapshot(
                "com.example.app",
                "Example",
                null,
                false,
                false,
                "Visible screen",
                1
            );
            JSONObject payload = client.existingTurnPayload(
                "Summarize these files",
                snap,
                true,
                batch.subList(0, 2),
                "Earlier answer from Alpha"
            );
            JSONArray images = payload.optJSONArray("images");
            assertNotNull(images);
            assertEquals(2, images.length());
            assertEquals("text/markdown", images.getJSONObject(0).getString("mimeType"));
            assertEquals("notes_0.md", images.getJSONObject(0).getString("name"));
            assertTrue(payload.getString("text").contains("Earlier answer from Alpha"));
            assertEquals("Earlier answer from Alpha", payload.getJSONObject("metadata").getString("quote"));

            AlphaOverlayAttachments.AttachmentItem largest = AlphaOverlayAttachments.fromDocumentBytes(
                new byte[AlphaOverlayAttachments.FILE_BASE64_CAP / 4 * 3], "report.pdf", "application/pdf");
            assertTrue(AlphaOverlayAttachments.canAddToBatch(List.of(), largest));
            assertFalse(AlphaOverlayAttachments.canAddToBatch(List.of(largest), fifth));
            var slashes = new AlphaOverlayAttachments.AttachmentItem(
                "slashes", "report.pdf", "application/pdf", "ABCDEFG/".repeat(AlphaOverlayAttachments.BATCH_BASE64_CAP / 8), false);
            byte[] body = client.existingTurnPayload("Read this", snap, true, List.of(slashes), "")
                .toString().getBytes(StandardCharsets.UTF_8);
            assertTrue(AlphaOverlayAttachments.estimateBase64Size(body.length) < AgentSocketClient.FRAME_LIMIT);
        } finally {
            client.close();
        }
    }

    // spec/app/assistant/attachments.md, "Each file is checked against its limits: an image is made to fit, audio and video never go, and the message's files fit together"
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aLargePhotoMadeToFitKeepsTheTurnItsCameraRecorded() {
        Bitmap landscape = Bitmap.createBitmap(3000, 1000, Bitmap.Config.ARGB_8888);
        landscape.eraseColor(Color.BLUE);
        new Canvas(landscape).drawRect(0, 0, 1500, 1000, redPaint());
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        landscape.compress(Bitmap.CompressFormat.JPEG, 90, encoded);
        byte[] jpeg = encoded.toByteArray();
        byte[] turnedRight = ByteBuffer.allocate(jpeg.length + 36)
            .put(jpeg, 0, 2)
            .putShort((short) 0xffe1).putShort((short) 34)
            .put("Exif".getBytes(StandardCharsets.US_ASCII)).putShort((short) 0)
            .putShort((short) 0x4d4d).putShort((short) 42).putInt(8)
            .putShort((short) 1).putShort((short) 0x0112).putShort((short) 3).putInt(1)
            .putShort((short) 6).putShort((short) 0).putInt(0)
            .put(jpeg, 2, jpeg.length - 2).array();

        byte[] sent = AlphaOverlayAttachments.normalizeImageBytes(turnedRight, "image/jpeg");
        Bitmap shown = BitmapFactory.decodeByteArray(sent, 0, sent.length);
        assertEquals(2048, shown.getHeight());
        assertTrue(shown.getWidth() < shown.getHeight());
        int top = shown.getPixel(shown.getWidth() / 2, 200);
        assertTrue(Color.red(top) > Color.blue(top));
    }

    private static Paint redPaint() {
        Paint paint = new Paint();
        paint.setColor(Color.RED);
        return paint;
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    @Test
    public void attachmentTrayHonorsScreenPrivacyAndLetsTheOwnerRemoveAFile() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            View attachBtn = root.findViewById(R.id.alpha_overlay_attach);
            View attachSheet = root.findViewById(R.id.alpha_overlay_attach_sheet);
            View strip = root.findViewById(R.id.alpha_overlay_attachments_strip);
            View actionBtn = root.findViewById(R.id.alpha_overlay_send);
            assertNotNull(attachBtn);
            assertEquals(View.GONE, attachSheet.getVisibility());
            assertEquals(View.GONE, strip.getVisibility());
            assertEquals("Talk", actionBtn.getContentDescription());

            attachBtn.performClick();
            assertEquals(View.VISIBLE, attachSheet.getVisibility());
            assertNotNull(findByContentDescription(attachSheet, "Photo library"));
            assertNotNull(findByContentDescription(attachSheet, "Take photo"));
            assertNotNull(findByContentDescription(attachSheet, "Files"));
            assertNotNull(findByContentDescription(attachSheet, "Search chat"));
            for (TextView tv : collectTextViews(attachSheet)) {
                assertFalse(tv.getText().toString().contains("attachments"));
            }
            View screenshotTile = findByContentDescription(attachSheet, "Capture screenshot");
            assertNotNull(screenshotTile);

            controller.setSeeScreenEnabledForTest(true);
            controller.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "com.example.notes",
                "Notes",
                null,
                false,
                false,
                "Visible note",
                1,
                7
            ));
            assertTrue(screenshotTile.isEnabled());
            assertEquals(1f, screenshotTile.getAlpha(), 0.01f);

            controller.setSeeScreenEnabledForTest(false);
            assertFalse(screenshotTile.isEnabled());
            assertTrue(screenshotTile.getAlpha() < 0.6f);
            screenshotTile.performClick();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(100));
            assertEquals(0, controller.pendingAttachmentCount());
            assertTrue(controller.isRootVisible());

            controller.setSeeScreenEnabledForTest(true);
            controller.setCapturedScreenForTest(new AlphaOverlayChatClient.ScreenSnapshot(
                "ai.alphacompute.native.browser",
                "Browser",
                null,
                true,
                false,
                "Private tab",
                1
            ));
            assertFalse(screenshotTile.isEnabled());
            assertTrue(screenshotTile.getAlpha() < 0.6f);

            attachBtn.performClick();
            assertEquals(View.GONE, attachSheet.getVisibility());

            AlphaOverlayAttachments.AttachmentItem doc =
                AlphaOverlayAttachments.fromDocumentBytes("Quarterly roadmap summary".getBytes(StandardCharsets.UTF_8), "brief.txt", "text/plain");
            controller.addPendingAttachmentForTest(doc);
            assertEquals(1, controller.pendingAttachmentCount());
            assertEquals(View.VISIBLE, strip.getVisibility());
            assertEquals("Send", actionBtn.getContentDescription());

            View removeBtn = findByContentDescription(strip, "Remove brief.txt");
            assertNotNull(removeBtn);
            removeBtn.performClick();
            assertEquals(0, controller.pendingAttachmentCount());
            assertEquals(View.GONE, strip.getVisibility());
            assertEquals("Talk", actionBtn.getContentDescription());
        } finally {
            controller.setSeeScreenEnabledForTest(true);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void reopeningTalkShowsOnlyTheLatestUnsentWordsForThisScreenAndOwner() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var serving = new java.util.concurrent.atomic.AtomicReference<>(new AlphaAgentService.Session(1L, "owner"));
        var controller = new AlphaFloatingOverlayController(app, serving::get);
        try {
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            controller.onVoiceState(true, "Listening...");
            controller.onVoicePartialTranscript("first");
            assertTalkPreview(controller, "first");
            controller.onVoicePartialTranscript("newer");
            assertTalkPreview(controller, "newer");
            controller.onVoicePartialTranscript("");
            assertTalkPreview(controller, null);
            controller.onVoicePartialTranscript("different screen");
            controller.onForegroundWindowChanged("com.example.notes", "Notes", false, false);
            drainFrame();
            assertTalkPreview(controller, null);
            controller.onVoicePartialTranscript("different owner");
            serving.set(new AlphaAgentService.Session(1L, "other"));
            assertTalkPreview(controller, null);
            controller.onVoicePartialTranscript("finished");
            controller.onVoiceState(false, "Transcribing...");
            assertTalkPreview(controller, null);
        } finally {
            controller.onVoiceState(false, "");
            controller.collapseToPill();
            controller.detachFallbackService(app);
            drainFrame();
            controller.chatClientForTest().close();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    private void assertTalkPreview(AlphaFloatingOverlayController controller, String expected) {
        controller.expandFromAssist("launcher", "", false);
        drainFrame();
        assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
        View root = controller.debugRootView();
        ViewGroup messages = (ViewGroup) ((ViewGroup) root.findViewById(R.id.alpha_overlay_messages)).getChildAt(0);
        assertEquals(expected == null ? List.of() : List.of(expected),
            collectTextViews(messages).stream().map(view -> view.getText().toString()).toList());
        assertEquals("", ((EditText) root.findViewById(R.id.alpha_overlay_input)).getText().toString());
        assertFalse(controller.isTurnInFlight());
        controller.collapseSheet();
        drainFrame();
        assertFalse(controller.currentMode() == AlphaFloatingOverlayController.Mode.SHEET);
    }

    @Test
    public void dynamicComposerMorphsBetweenTalkSendStopAndInlineVoiceStripWithInterimBubble() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View actionBtn = root.findViewById(R.id.alpha_overlay_send);
            View voiceStrip = root.findViewById(R.id.alpha_overlay_voice_strip);
            View voiceWave = root.findViewById(R.id.alpha_overlay_voice_waveform);
            View voiceMute = root.findViewById(R.id.alpha_overlay_voice_mute);
            View voicePause = root.findViewById(R.id.alpha_overlay_voice_pause);
            View voiceStop = root.findViewById(R.id.alpha_overlay_voice_stop);
            LinearLayout messagesList = (LinearLayout) ((ViewGroup) root.findViewById(R.id.alpha_overlay_messages)).getChildAt(0);

            assertEquals("Talk", actionBtn.getContentDescription());
            assertNull(findByContentDescription(root, "Voice dictation"));
            assertEquals(View.GONE, voiceStrip.getVisibility());

            input.setText("Hello Alpha");
            assertEquals("Send", actionBtn.getContentDescription());
            input.setText("");
            assertEquals("Talk", actionBtn.getContentDescription());

            controller.onVoiceState(true, "Starting microphone...");
            drainFrame();
            TextView phase = org.robolectric.util.ReflectionHelpers.getField(controller, "sheetVoiceLabel");
            assertTrue(phase.isShown());
            assertEquals("Connecting", phase.getText().toString());
            assertFalse(voiceWave.isClickable());
            controller.onVoiceState(true, "Listening...");
            drainFrame();
            assertEquals("Listening", phase.getText().toString());
            assertEquals(View.VISIBLE, voiceStrip.getVisibility());
            assertNotNull(voiceWave);
            assertNotNull(voiceMute);
            assertNotNull(voicePause);
            assertNotNull(voiceStop);
            assertEquals(View.GONE, ((View) input.getParent()).getVisibility());

            controller.onVoicePartialTranscript("What is the weather in Tokyo");
            drainFrame();
            assertEquals("", input.getText().toString());
            boolean foundInterim = false;
            for (TextView tv : collectTextViews(messagesList)) {
                if ("What is the weather in Tokyo".contentEquals(tv.getText())) {
                    foundInterim = true;
                }
            }
            assertTrue(foundInterim);
            assertEquals("Finish speaking and send", voiceWave.getContentDescription());
            assertNotNull(voiceWave.getForeground());
            assertTrue(voiceWave.getLayoutParams().height >= Math.round(48f * app.getResources().getDisplayMetrics().density));
            controller.onVoiceState(false, "Transcribing...");
            controller.onVoicePartialTranscript("late partial");
            drainFrame();
            assertEquals("Transcribing", phase.getText().toString());
            for (TextView label : collectTextViews(messagesList)) {
                assertFalse("late partial".contentEquals(label.getText()));
                assertFalse("What is the weather in Tokyo".contentEquals(label.getText()));
            }
            assertEquals("", input.getText().toString());
            voiceStop.performClick();
            controller.onVoiceState(false, "");
            drainFrame();
            assertEquals(View.GONE, voiceStrip.getVisibility());
            assertEquals(View.VISIBLE, ((View) input.getParent()).getVisibility());
            assertFalse(voiceWave.isClickable());
            assertEquals("", phase.getText().toString());
            assertNull(voiceWave.getForeground());
            assertEquals("", input.getText().toString());
            controller.onVoicePlaybackState(true);
            drainFrame();
            assertEquals("Speaking", phase.getText().toString());
            assertEquals("Interrupt reply and listen", voiceWave.getContentDescription());
            assertTrue(voiceWave.isEnabled());
            assertNull(voiceWave.getForeground());
            controller.onVoicePlaybackState(false);
            drainFrame();
        } finally {
            controller.onVoiceState(false, "");
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    // spec/app/assistant/index.md, "Story: Ask Alpha something"
    @Test
    public void anUnfocusedFallbackOpeningExpiresButAnAdmittedSheetCanTemporarilyLoseFocus() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        var controller = new AlphaFloatingOverlayController(app, () -> new AlphaAgentService.Session(1L, "owner"));
        try {
            controller.chatClientForTest().configureAgentForTest(() -> null, () -> {}, ready -> () -> {}, 15_000L, 200L);
            controller.attachFallbackService(app);
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();
            var windowLimit = Duration.ofMillis(AlphaFloatingOverlayController.PENDING_EXPAND_TTL_MS);
            controller.expandFromAssist("gesture", null, false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            assertFalse(controller.debugSheetWindowRoot().hasWindowFocus());
            ShadowLooper.shadowMainLooper().idleFor(windowLimit);
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.isTurnInFlight());

            controller.expandFromAssist("gesture", null, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(windowLimit.dividedBy(2));
            controller.expandFromAssist("gesture", null, false);
            drainFrame();
            assertTrue(controller.isSheetExpanded());
            ShadowLooper.shadowMainLooper().idleFor(windowLimit.dividedBy(2));
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.isTurnInFlight());

            controller.expandFromAssist("gesture", null, false);
            drainFrame();
            EditText input = controller.debugSheetWindowRoot().findViewById(R.id.alpha_overlay_input);
            input.setText("Unsent while waiting for focus");
            ShadowLooper.shadowMainLooper().idleFor(windowLimit);
            assertTrue(controller.isSheetExpanded());
            assertEquals("Unsent while waiting for focus", input.getText().toString());
            controller.collapseToPill();
            drainFrame();
            controller.expandFromAssist("gesture", null, false);
            drainFrame();
            ShadowLooper.shadowMainLooper().idleFor(windowLimit);
            assertTrue(controller.isSheetExpanded());
            assertEquals("Unsent while waiting for focus", input.getText().toString());
            input.setText("");
            controller.collapseToPill();
            drainFrame();

            controller.expandFromAssist("gesture", null, false);
            drainFrame();
            var sheet = controller.debugSheetWindowRoot();
            Object host = org.robolectric.util.ReflectionHelpers.callInstanceMethod(sheet, "getViewRootImpl");
            org.robolectric.shadows.ShadowViewRootImpl window = org.robolectric.shadow.api.Shadow.extract(host);
            window.callWindowFocusChanged(true);
            drainFrame();
            assertTrue(sheet.hasWindowFocus());
            window.callWindowFocusChanged(false);
            drainFrame();
            assertFalse(sheet.hasWindowFocus());
            ShadowLooper.shadowMainLooper().idleFor(windowLimit);
            assertTrue(controller.isSheetExpanded());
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

    @Test
    public void messageTapActionsSupportReplyCopyEditReadAloudAndNewChatFromHere() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        List<String> speechMethods = new ArrayList<>();
        controller.setSpeechDispatchForTest((plugin, method, callId, options, resolve, reject) -> {
            speechMethods.add(method);
            return true;
        });
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "Explain quantum dots", false);
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            EditText input = root.findViewById(R.id.alpha_overlay_input);
            View actionBtn = root.findViewById(R.id.alpha_overlay_send);
            View quoteBar = root.findViewById(R.id.alpha_overlay_quote_bar);
            View voiceStrip = root.findViewById(R.id.alpha_overlay_voice_strip);
            LinearLayout messagesList = (LinearLayout) ((ViewGroup) root.findViewById(R.id.alpha_overlay_messages)).getChildAt(0);

            assertEquals("Explain quantum dots", input.getText().toString());
            assertEquals("Send", actionBtn.getContentDescription());
            controller.chatClientForTest().configureAgentForTest(() -> null, () -> {}, ready -> () -> {}, 15_000L, 200L);
            actionBtn.performClick();
            assertTrue(controller.isTurnInFlight());
            controller.cancelChatClientTurnForTest();
            controller.onAssistantDone("Quantum dots are nanoscale semiconductors.", false);
            drainFrame();
            assertEquals(2, messagesList.getChildCount());

            TextView userBubble = null;
            TextView assistantBubble = null;
            for (TextView tv : collectTextViews(messagesList)) {
                if ("Explain quantum dots".contentEquals(tv.getText())) userBubble = tv;
                if ("Quantum dots are nanoscale semiconductors.".contentEquals(tv.getText())) assistantBubble = tv;
            }
            assertNotNull(userBubble);
            assertNotNull(assistantBubble);

            // This test attaches a window directly, without an Activity to send window focus.
            Object host = org.robolectric.util.ReflectionHelpers.callInstanceMethod(input, "getViewRootImpl");
            org.robolectric.shadows.ShadowViewRootImpl window = org.robolectric.shadow.api.Shadow.extract(host);
            window.callWindowFocusChanged(true);
            drainFrame();
            assertTrue("Attached window received focus", input.hasWindowFocus());
            userBubble.performClick();
            View copyBtn = findByContentDescription(messagesList, "Copy");
            View editBtn = findByContentDescription(messagesList, "Edit and resend");
            View replyBtn = findByContentDescription(messagesList, "Reply");
            View forkBtn = findByContentDescription(messagesList, "New chat from here");
            assertNotNull(copyBtn);
            assertNotNull(editBtn);
            assertNotNull(replyBtn);
            assertNull(forkBtn);

            copyBtn.performClick();
            ClipboardManager clipboard = app.getSystemService(ClipboardManager.class);
            assertNotNull(clipboard);
            assertNotNull(clipboard.getPrimaryClip());
            assertEquals("Explain quantum dots", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            assertEquals("Copied", copyBtn.getContentDescription());
            assertFalse(copyBtn.isEnabled());
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1_300));
            assertNull(findByContentDescription(messagesList, "Copied"));

            assertEquals(0, input.length());
            assertTrue("Composer received input focus", input.requestFocus());
            assertTrue("Empty input offered Paste on hold", input.performLongClick());
            View paste = collectTextViews(root).stream()
                .filter(label -> app.getString(android.R.string.paste).contentEquals(label.getText()))
                .findFirst().orElseThrow();
            assertEquals("", input.getText().toString());
            paste.performClick();
            assertEquals("Explain quantum dots", input.getText().toString());
            assertEquals(2, messagesList.getChildCount());
            assertFalse(controller.isTurnInFlight());
            input.setText("new draft");
            paste.performClick();
            assertEquals("new draft", input.getText().toString());
            input.setSelection(0, 3);
            boolean offered = org.robolectric.util.ReflectionHelpers.callInstanceMethod(controller, "showEditActions",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(EditText.class, input));
            assertTrue(offered);
            collectTextViews(root).stream()
                .filter(label -> app.getString(android.R.string.paste).contentEquals(label.getText()))
                .findFirst().orElseThrow().performClick();
            assertEquals("Explain quantum dots draft", input.getText().toString());
            assertFalse(controller.isTurnInFlight());
            input.setText("");

            assistantBubble.performClick();
            View retired = findByContentDescription(messagesList, "Copy");
            assertNotNull(retired);
            window.callWindowFocusChanged(false);
            drainFrame();
            assertFalse(input.hasWindowFocus());
            retired.performClick();
            assertNull(findByContentDescription(messagesList, "Copy"));
            window.callWindowFocusChanged(true);
            drainFrame();
            assertTrue(input.hasWindowFocus());
            retired.performClick();
            assertEquals("Explain quantum dots", clipboard.getPrimaryClip().getItemAt(0).getText().toString());

            // A delayed copy confirmation must never dismiss another message or overwrite a later copy.
            assistantBubble.performClick();
            View copyAnswer = findByContentDescription(messagesList, "Copy");
            assertNotNull(copyAnswer);
            messagesList.setVisibility(View.INVISIBLE);
            copyAnswer.performClick();
            messagesList.setVisibility(View.VISIBLE);
            assertEquals("Explain quantum dots", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            copyAnswer.performClick();
            assertEquals("Copied", copyAnswer.getContentDescription());
            assertEquals("Quantum dots are nanoscale semiconductors.", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
            userBubble.performClick();
            ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(1_300));
            assertNotNull(findByContentDescription(messagesList, "Copy"));
            input.setText("unsent words");
            findByContentDescription(messagesList, "Edit and resend").performClick();
            assertEquals("unsent words", input.getText().toString());
            assertEquals("", controller.currentEditingMessageId());
            input.setText("");
            findByContentDescription(messagesList, "Edit and resend").performClick();
            assertEquals("Explain quantum dots", input.getText().toString());
            assertEquals(View.VISIBLE, quoteBar.getVisibility());
            assertFalse(controller.currentEditingMessageId().isEmpty());

            View clearEditBtn = findByContentDescription(quoteBar, "Clear reply or edit");
            assertNotNull(clearEditBtn);
            clearEditBtn.performClick();
            assertEquals("Explain quantum dots", input.getText().toString());
            assertEquals("", controller.currentEditingMessageId());
            assertEquals(View.GONE, quoteBar.getVisibility());

            input.setText("");
            userBubble.performClick();
            findByContentDescription(messagesList, "Edit and resend").performClick();
            input.setText("Explain quantum dots simply");
            actionBtn.performClick();
            assertTrue(controller.isTurnInFlight());
            controller.cancelChatClientTurnForTest();
            controller.onAssistantDone("Tiny crystals that emit pure color.", false);
            drainFrame();
            assertEquals(2, messagesList.getChildCount());

            TextView editedUserBubble = null;
            TextView editedAssistantBubble = null;
            for (TextView tv : collectTextViews(messagesList)) {
                if ("Explain quantum dots simply".contentEquals(tv.getText())) editedUserBubble = tv;
                if ("Tiny crystals that emit pure color.".contentEquals(tv.getText())) editedAssistantBubble = tv;
            }
            assertNotNull(editedUserBubble);
            assertNotNull(editedAssistantBubble);

            editedAssistantBubble.performClick();
            View assistantReplyBtn = findByContentDescription(messagesList, "Reply");
            View readAloudBtn = findByContentDescription(messagesList, "Read aloud");
            assertNotNull(assistantReplyBtn);
            assertNotNull(readAloudBtn);
            assertNull(findByContentDescription(messagesList, "New chat from here"));

            assistantReplyBtn.performClick();
            assertEquals("Tiny crystals that emit pure color.", controller.currentQuotedText());
            assertEquals(View.VISIBLE, quoteBar.getVisibility());

            editedAssistantBubble.performClick();
            findByContentDescription(messagesList, "Read aloud").performClick();
            drainFrame();
            assertFalse(controller.currentReadingAloudMessageId().isEmpty());
            assertTrue(speechMethods.contains("synthesizeLocal"));
            assertEquals(View.GONE, voiceStrip.getVisibility());
            View stopReadingBtn = findByContentDescription(messagesList, "Stop reading");
            assertNotNull(stopReadingBtn);
            stopReadingBtn.performClick();
            drainFrame();
            assertEquals("", controller.currentReadingAloudMessageId());
            assertTrue(speechMethods.contains("stopPlayback"));

            controller.setSpeechDispatchForTest((plugin, method, callId, options, resolve, reject) -> {
                speechMethods.add(method);
                if ("synthesizeLocal".equals(method)) {
                    try {
                        resolve.accept(new JSONObject().put("playbackId", "play-reject-test"));
                    } catch (Exception ignored) {
                    }
                    return true;
                }
                if ("play".equals(method)) {
                    return false;
                }
                return true;
            });
            findByContentDescription(messagesList, "Read aloud").performClick();
            drainFrame();
            assertEquals("", controller.currentReadingAloudMessageId());
            assertNotNull(findByContentDescription(messagesList, "Read aloud"));

            View attachBtn = root.findViewById(R.id.alpha_overlay_attach);
            View attachSheet = root.findViewById(R.id.alpha_overlay_attach_sheet);
            View searchBar = root.findViewById(R.id.alpha_overlay_search_bar);
            EditText searchInput = root.findViewById(R.id.alpha_overlay_search_input);
            TextView searchCount = root.findViewById(R.id.alpha_overlay_search_count);
            View searchNext = root.findViewById(R.id.alpha_overlay_search_next);
            View searchPrev = root.findViewById(R.id.alpha_overlay_search_prev);
            View searchClose = root.findViewById(R.id.alpha_overlay_search_close);

            attachBtn.performClick();
            findByContentDescription(attachSheet, "Search chat").performClick();
            assertEquals(View.VISIBLE, searchBar.getVisibility());
            assertTrue(controller.isSheetSearchOpen());

            searchInput.setText("quantum");
            assertEquals(1, controller.sheetSearchMatchCount());
            assertEquals("1 of 1", searchCount.getText().toString());

            searchInput.setText("crystals");
            assertEquals(1, controller.sheetSearchMatchCount());
            assertEquals("1 of 1", searchCount.getText().toString());
            searchNext.performClick();
            searchPrev.performClick();

            searchInput.setText("no-such-match-xyz");
            assertEquals(0, controller.sheetSearchMatchCount());
            assertEquals("0 of 0", searchCount.getText().toString());

            searchClose.performClick();
            assertEquals(View.GONE, searchBar.getVisibility());
            assertFalse(controller.isSheetSearchOpen());
        } finally {
            controller.cancelChatClientTurnForTest();
            controller.chatClientForTest().configureAgentForTest(null, null, null, 15_000L, 200L);
            controller.setSpeechDispatchForTest(null);
            controller.onAssistantDone("", false);
            controller.onVoicePlaybackState(false);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }

    @Test
    public void dragAllTheWayDownAndMidFlickDismissInSingleMotionWithoutSnapBack() {
        Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        ShadowSettings.setCanDrawOverlays(true);
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(app);
        try {
            controller.resetCustomPosition();
            controller.attachFallbackService(app);
            drainFrame();
            controller.onForegroundWindowChanged("com.android.launcher3", "Launcher", false, false);
            drainFrame();

            controller.expandFromAssist("launcher", "", false);
            advanceAnimFrames(25);
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            View root = controller.debugRootView();
            View sheetCard = root.findViewById(R.id.alpha_floating_sheet);
            View grabber = root.findViewById(R.id.alpha_overlay_grabber);
            View minimizeBtn = root.findViewById(R.id.alpha_overlay_minimize);
            View messagesScroll = root.findViewById(R.id.alpha_overlay_messages);
            View footer = controller.debugSheetFooterContainer();
            assertNotNull(sheetCard);
            assertNotNull(footer);
            assertTrue(sheetCard.getTranslationY() > 0f);
            assertEquals(-sheetCard.getTranslationY(), footer.getTranslationY(), 1f);
            assertEquals(1f, sheetCard.getAlpha(), 0.05f);

            int layoutUpdatesBeforeDrag = controller.debugSheetLayoutParamsUpdateCount();
            int initialLayoutH = sheetCard.getLayoutParams().height;
            long t1 = 2000L;
            MotionEvent d1 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 200f, 200f, 0);
            MotionEvent m1 = MotionEvent.obtain(t1, t1 + 40L, MotionEvent.ACTION_MOVE, 200f, 800f, 0);
            grabber.dispatchTouchEvent(d1);
            grabber.dispatchTouchEvent(m1);
            assertEquals(0, controller.currentSheetHeightPx());
            assertEquals(initialLayoutH, sheetCard.getLayoutParams().height);
            assertEquals(layoutUpdatesBeforeDrag, controller.debugSheetLayoutParamsUpdateCount());
            assertTrue(sheetCard.getTranslationY() >= controller.debugSheetFullHeightPx() - 1f);
            assertEquals(1f, sheetCard.getAlpha(), 0.01f);

            MotionEvent u1 = MotionEvent.obtain(t1, t1 + 80L, MotionEvent.ACTION_UP, 200f, 820f, 0);
            grabber.dispatchTouchEvent(u1);
            d1.recycle();
            m1.recycle();
            u1.recycle();
            drainFrame();
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.isSheetDismissing());
            assertEquals(0f, sheetCard.getTranslationY(), 0.01f);
            assertEquals(1f, sheetCard.getAlpha(), 0.01f);

            controller.expandFromAssist("launcher", "", false);
            advanceAnimFrames(25);
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertTrue(sheetCard.getTranslationY() > 0f);
            int layoutUpdatesBeforeDismiss = controller.debugSheetLayoutParamsUpdateCount();

            long t2 = 3000L;
            MotionEvent d2 = MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, 200f, 260f, 0);
            d2.offsetLocation(0f, -240f);
            MotionEvent m2 = MotionEvent.obtain(t2, t2 + 10L, MotionEvent.ACTION_MOVE, 200f, 295f, 0);
            m2.offsetLocation(0f, -275f);
            MotionEvent u2 = MotionEvent.obtain(t2, t2 + 20L, MotionEvent.ACTION_UP, 200f, 320f, 0);
            u2.offsetLocation(0f, -300f);
            grabber.dispatchTouchEvent(d2);
            grabber.dispatchTouchEvent(m2);
            grabber.dispatchTouchEvent(u2);
            d2.recycle();
            m2.recycle();
            u2.recycle();

            assertTrue(controller.isSheetDismissing());
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            float initialY = sheetCard.getTranslationY();

            advanceAnimFrames(4);
            float midY = sheetCard.getTranslationY();
            assertTrue(midY > initialY);
            assertEquals(1f, sheetCard.getAlpha(), 0.01f);
            assertEquals(layoutUpdatesBeforeDismiss, controller.debugSheetLayoutParamsUpdateCount());

            minimizeBtn.performClick();
            assertTrue(sheetCard.getTranslationY() >= midY);

            advanceAnimFrames(25);
            assertEquals(AlphaFloatingOverlayController.Mode.PILL, controller.currentMode());
            assertFalse(controller.isSheetDismissing());
            assertEquals(0f, sheetCard.getTranslationY(), 0.01f);
            assertEquals(1f, sheetCard.getAlpha(), 0.01f);
            assertEquals(layoutUpdatesBeforeDismiss, controller.debugSheetLayoutParamsUpdateCount());

            controller.expandFromAssist("launcher", "", false);
            advanceAnimFrames(25);
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            int heightBeforeScrollDrag = controller.currentSheetHeightPx();

            long t3 = 4000L;
            MotionEvent d3 = MotionEvent.obtain(t3, t3, MotionEvent.ACTION_DOWN, 200f, 260f, 0);
            MotionEvent m3 = MotionEvent.obtain(t3, t3 + 12L, MotionEvent.ACTION_MOVE, 200f, 340f, 0);
            MotionEvent u3 = MotionEvent.obtain(t3, t3 + 24L, MotionEvent.ACTION_UP, 200f, 430f, 0);
            messagesScroll.dispatchTouchEvent(d3);
            messagesScroll.dispatchTouchEvent(m3);
            messagesScroll.dispatchTouchEvent(u3);
            d3.recycle();
            m3.recycle();
            u3.recycle();
            advanceAnimFrames(25);
            assertEquals(AlphaFloatingOverlayController.Mode.SHEET, controller.currentMode());
            assertFalse(controller.isSheetDismissing());
            assertEquals(heightBeforeScrollDrag, controller.currentSheetHeightPx());
        } finally {
            Settings.Global.putFloat(app.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 0f);
            controller.collapseToPill();
            controller.resetCustomPosition();
            controller.detachFallbackService(app);
            drainFrame();
            ShadowSettings.setCanDrawOverlays(false);
            ShadowChoreographer.reset();
        }
    }
}
