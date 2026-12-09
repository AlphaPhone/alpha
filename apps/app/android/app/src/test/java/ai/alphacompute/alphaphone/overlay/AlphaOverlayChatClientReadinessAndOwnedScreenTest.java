package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Rect;
import android.net.Uri;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayChatClientReadinessAndOwnedScreenTest {

    private Context app;

    private static final class RecordingListener implements AlphaOverlayChatClient.Listener {
        final List<String> replies = new CopyOnWriteArrayList<>();
        final List<String> errors = new CopyOnWriteArrayList<>();
        final List<String> leases = new CopyOnWriteArrayList<>();
        final CountDownLatch settled = new CountDownLatch(1);
        final AtomicReference<CountDownLatch> nextSettled = new AtomicReference<>(settled);

        @Override public void onAssistantDelta(String accumulatedText) {}

        @Override public void onAssistantDone(String finalText, boolean spoken) {
            replies.add(finalText);
            nextSettled.get().countDown();
        }

        @Override public void onAssistantError(String message) {
            errors.add(message);
            nextSettled.get().countDown();
        }

        @Override public void onVoiceState(boolean listening, String statusText) {}
        @Override public void onLeaseRequested(String packageName, String appLabel) {
            leases.add(packageName);
        }
        @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
    }

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
    }

    @Test
    public void ownedDirectActionAppsAllowScreenCaptureWhenScreenClearWithoutScrapingNodes() {
        List<AlphaAccessibilityService.SerializedNode> sampleNodes = List.of(
            new AlphaAccessibilityService.SerializedNode(
                "n1",
                "text",
                "title",
                "Grocery list",
                "",
                "",
                new Rect(0, 0, 100, 40),
                false,
                false,
                false,
                false
            )
        );
        for (String pkg : List.of(
            "ai.alphacompute.native.notes",
            "ai.alphacompute.native.phone",
            "ai.alphacompute.native.messages"
        )) {
            AlphaOverlayChatClient.ScreenSnapshot snap = AlphaOverlayChatClient.snapshotFromObservation(
                pkg,
                "App",
                pkg + ".MainActivity",
                AlphaControlPolicy.ScreenProtection.ScreenClear,
                null,
                sampleNodes,
                ""
            );
            assertTrue(snap.canShare());
            assertTrue(snap.ownedDirectActionApp);
            assertFalse(snap.blockedTarget);
            assertFalse(snap.protectedScreen);
            assertEquals("", snap.summary);
            assertEquals(0, snap.readableNodes);
            assertTrue(AlphaOverlayChatClient.canCaptureForegroundScreen(snap, pkg));

            AlphaOverlayChatClient.ScreenSnapshot fallback = AlphaOverlayChatClient.snapshotFromFallbackPackage(
                pkg,
                "App",
                ""
            );
            assertTrue(fallback.canShare());
            assertTrue(fallback.ownedDirectActionApp);
            assertFalse(fallback.blockedTarget);
            assertEquals("", fallback.summary);
        }
    }

    @Test
    public void leaseRequiredOffersNoAccessibilityLeaseOverOwnedDirectActionApps() throws Exception {
        RecordingListener listener = new RecordingListener();
        JSONObject leaseRequired = new JSONObject().put("type", "error_hint").put("code", "LEASE_REQUIRED");
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            for (String pkg : List.of(
                "ai.alphacompute.native.notes",
                "ai.alphacompute.native.phone",
                "ai.alphacompute.native.messages"
            )) {
                AlphaOverlayChatClient.ScreenSnapshot owned = AlphaOverlayChatClient.snapshotFromObservation(
                    pkg,
                    "App",
                    pkg + ".MainActivity",
                    AlphaControlPolicy.ScreenProtection.ScreenClear,
                    null,
                    Collections.emptyList(),
                    ""
                );
                assertTrue(owned.canShare());
                client.consumeEventObject(leaseRequired, new AlphaOverlayChatClient.StreamedReply("Press Send"), owned, false);
            }
            assertTrue(listener.leases.isEmpty());

            AlphaOverlayChatClient.ScreenSnapshot thirdParty = AlphaOverlayChatClient.snapshotFromObservation(
                "com.example.reader",
                "Reader",
                "ReaderActivity",
                AlphaControlPolicy.ScreenProtection.ScreenClear,
                null,
                Collections.emptyList(),
                ""
            );
            client.consumeEventObject(leaseRequired, new AlphaOverlayChatClient.StreamedReply("Press Send"), thirdParty, false);
            assertEquals(List.of("com.example.reader"), listener.leases);
        }
    }

    @Test
    public void protectedAndBlockedAppsRemainStrictlyFailClosed() {
        for (AlphaControlPolicy.ScreenProtection protection : List.of(
            AlphaControlPolicy.ScreenProtection.SecureFlag,
            AlphaControlPolicy.ScreenProtection.ScreenLocked,
            AlphaControlPolicy.ScreenProtection.PrivateTab,
            AlphaControlPolicy.ScreenProtection.SensitiveView
        )) {
            AlphaOverlayChatClient.ScreenSnapshot protectedNotes = AlphaOverlayChatClient.snapshotFromObservation(
                "ai.alphacompute.native.notes",
                "Notes",
                "NotesActivity",
                protection,
                null,
                Collections.emptyList(),
                ""
            );
            assertFalse(protectedNotes.canShare());
            assertTrue(protectedNotes.protectedScreen);
            assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(
                protectedNotes,
                "ai.alphacompute.native.notes"
            ));
        }

        for (String blockedPkg : List.of(
            "ai.alphacompute.os.settings",
            "com.android.settings",
            "ai.alphacompute.native.assistant",
            "ai.alphacompute.native.wallet",
            "ai.alphacompute.os.overlay",
            "com.android.packageinstaller",
            "com.onepassword.android"
        )) {
            AlphaOverlayChatClient.ScreenSnapshot blocked = AlphaOverlayChatClient.snapshotFromObservation(
                blockedPkg,
                "Blocked",
                "",
                AlphaControlPolicy.ScreenProtection.ScreenClear,
                null,
                Collections.emptyList(),
                ""
            );
            assertFalse(blocked.canShare());
            assertTrue(blocked.blockedTarget);
            assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(blocked, blockedPkg));

            AlphaOverlayChatClient.ScreenSnapshot blockedFallback =
                AlphaOverlayChatClient.snapshotFromFallbackPackage(blockedPkg, "Blocked", "");
            assertFalse(blockedFallback.canShare());
            assertTrue(blockedFallback.blockedTarget);
        }

        AlphaOverlayChatClient.ScreenSnapshot notesClear = AlphaOverlayChatClient.snapshotFromObservation(
            "ai.alphacompute.native.notes",
            "Notes",
            "NotesActivity",
            AlphaControlPolicy.ScreenProtection.ScreenClear,
            null,
            Collections.emptyList(),
            ""
        );
        assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(notesClear, "ai.alphacompute.os.settings"));
        assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(notesClear, "ai.alphacompute.native.assistant"));
        assertFalse(AlphaOverlayChatClient.canCaptureForegroundScreen(notesClear, "com.example.bank"));
    }

    @Test
    public void explicitScreenshotAttachmentOnOwnedAppIncludesImageWithoutAutoCapture() throws Exception {
        AtomicInteger captureCalls = new AtomicInteger();
        AlphaOverlayChatClient.ScreenSnapshot notesClear = AlphaOverlayChatClient.snapshotFromObservation(
            "ai.alphacompute.native.notes",
            "Notes",
            "NotesActivity",
            AlphaControlPolicy.ScreenProtection.ScreenClear,
            null,
            Collections.emptyList(),
            ""
        );
        AlphaAccessibilityService.CapturedObservation clear = captureTarget(notesClear.packageName, AlphaControlPolicy.ScreenProtection.ScreenClear);
        AtomicReference<AlphaAccessibilityService.CapturedObservation> visible = new AtomicReference<>(clear);
        AtomicReference<AlphaAccessibilityService.CapturedObservation> afterRead = new AtomicReference<>(clear);
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(
            app, new RecordingListener(), null, visible::get,
            () -> {
                captureCalls.incrementAndGet();
                visible.set(afterRead.get());
                return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
            }
        )) {
            AlphaOverlayAttachments.AttachmentItem explicitShot = chooseScreen(client, notesClear);
            assertNotNull(explicitShot);
            assertEquals(1, captureCalls.get());
            JSONObject withAttachment = client.existingTurnPayload(
                "What is on my screen right now?",
                notesClear,
                true,
                true,
                List.of(explicitShot),
                "",
                ""
            );
            assertNotNull(withAttachment);
            JSONArray images = withAttachment.optJSONArray("images");
            assertNotNull(images);
            assertEquals(1, images.length());
            assertEquals("screenshot.jpg", images.getJSONObject(0).getString("name"));
            assertNull(withAttachment.optJSONObject("metadata"));
            assertEquals(1, captureCalls.get());

            JSONObject withoutAttachment = client.existingTurnPayload(
                "What is on my screen right now?",
                notesClear,
                true,
                true,
                List.of(),
                "",
                ""
            );
            assertNull(withoutAttachment);
            assertEquals(1, captureCalls.get());

            for (AlphaAccessibilityService.CapturedObservation unavailable : java.util.Arrays.asList(
                null, captureTarget("", AlphaControlPolicy.ScreenProtection.ScreenClear),
                captureTarget("com.example.other", AlphaControlPolicy.ScreenProtection.ScreenClear),
                captureTarget(notesClear.packageName, AlphaControlPolicy.ScreenProtection.SecureFlag)
            )) {
                visible.set(unavailable);
                int before = captureCalls.get();
                assertNull(chooseScreen(client, notesClear));
                assertEquals(before, captureCalls.get());
                visible.set(clear);
                afterRead.set(unavailable);
                assertNull(chooseScreen(client, notesClear));
                assertEquals(before + 1, captureCalls.get());
            }
        }
    }

    private static AlphaAccessibilityService.CapturedObservation captureTarget(String pkg, AlphaControlPolicy.ScreenProtection protection) {
        return new AlphaAccessibilityService.CapturedObservation(1, pkg, "", null, protection, 1, Collections.emptyList());
    }

    private static AlphaOverlayAttachments.AttachmentItem chooseScreen(AlphaOverlayChatClient client, AlphaOverlayChatClient.ScreenSnapshot selected) throws Exception {
        CompletableFuture<AlphaOverlayAttachments.AttachmentItem> result = new CompletableFuture<>();
        client.captureScreenshotAttachment(selected, result::complete);
        return result.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void coldBootReadinessWaitSucceedsWhenAgentChannelOpens() throws Exception {
        AgentChannel channel = newTestChannel("Ready after boot.");
        AtomicInteger startCalls = new AtomicInteger();
        List<Runnable> readyCallbacks = Collections.synchronizedList(new ArrayList<>());
        RecordingListener listener = new RecordingListener();

        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(
                () -> channel,
                startCalls::incrementAndGet,
                cb -> {
                    readyCallbacks.add(cb);
                    return () -> readyCallbacks.remove(cb);
                },
                3_000L,
                40L
            );

            Thread opener = new Thread(() -> {
                try {
                    Thread.sleep(100L);
                    assertTrue(channel.open(1L, "boot-token", Path.of("/tmp/boot.sock")));
                    List<Runnable> copy;
                    synchronized (readyCallbacks) {
                        copy = new ArrayList<>(readyCallbacks);
                    }
                    for (Runnable cb : copy) cb.run();
                } catch (InterruptedException ignored) {
                }
            });
            opener.start();

            client.sendPrompt("Hello Alpha", null, false, false, null, null);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));
            opener.join(1_000L);

            assertTrue(startCalls.get() >= 1);
            assertEquals(List.of("Ready after boot."), listener.replies);
            assertTrue(listener.errors.isEmpty());
        }
    }

    @Test
    public void coldBootReadinessTimeoutReportsStartingUpMessage() throws Exception {
        AgentChannel closedChannel = newTestChannel("Never reached.");
        AtomicInteger startCalls = new AtomicInteger();
        RecordingListener listener = new RecordingListener();

        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(
                () -> closedChannel,
                startCalls::incrementAndGet,
                cb -> () -> {},
                150L,
                25L
            );

            client.sendPrompt("Hello Alpha", null, false, false, null, null);
            assertTrue(listener.settled.await(3, TimeUnit.SECONDS));

            assertEquals(1, startCalls.get());
            assertTrue(listener.replies.isEmpty());
            assertEquals(List.of(AlphaOverlayChatClient.AGENT_STARTING_UP), listener.errors);
        }
    }

    @Test
    public void restartDuringConversationCreationIsFinalWithoutRetry() throws Exception {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"POST\",\"path\":\"/api/conversations\",\"stream\":false},"
                + "{\"method\":\"POST\",\"path\":\"/api/conversations/conv-restart/messages/stream\",\"stream\":true}]"
        ));
        AtomicInteger attempt = new AtomicInteger();
        AtomicReference<AgentChannel> channelRef = new AtomicReference<>();
        AgentSocketClient socket = new AgentSocketClient(path -> new AgentSocketClient.Link() {
            private final ByteArrayOutputStream request = new ByteArrayOutputStream();

            @Override public OutputStream output() {
                return request;
            }

            @Override public InputStream input() throws IOException {
                try {
                    JSONObject req = new JSONObject(request.toString(StandardCharsets.UTF_8));
                    String id = req.getString("id");
                    String reqPath = req.getJSONObject("payload").getString("path");
                    if ("/api/conversations".equals(reqPath)) {
                        if (attempt.incrementAndGet() == 1) {
                            AgentChannel ch = channelRef.get();
                            if (ch != null) ch.retire(1L);
                            throw new IOException("socket closed during restart");
                        }
                        String body = "{\"conversation\":{\"id\":\"conv-restart\",\"roomId\":\"room-r\"}}";
                        JSONObject result = new JSONObject()
                            .put("status", 200)
                            .put("bodyBase64", Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)));
                        String frame = new JSONObject()
                            .put("id", id)
                            .put("ok", true)
                            .put("result", result)
                            + "\n";
                        return new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8));
                    }
                    String sse = "data: " + new JSONObject().put("type", "done").put("fullText", "Recovered after restart.") + "\n\n";
                    String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200) + "\n"
                        + new JSONObject().put("id", id).put("stream", "chunk")
                            .put("dataBase64", Base64.getEncoder().encodeToString(sse.getBytes(StandardCharsets.UTF_8))) + "\n"
                        + new JSONObject().put("id", id).put("stream", "end") + "\n";
                    return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                } catch (JSONException invalid) {
                    throw new IOException(invalid);
                }
            }

            @Override public void close() {}
        }, System::nanoTime);

        AgentChannel channel = new AgentChannel(policy, socket);
        channelRef.set(channel);
        assertTrue(channel.open(1L, "tok-1", Path.of("/tmp/restart1.sock")));

        RecordingListener listener = new RecordingListener();
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(
                () -> channel,
                () -> {
                    if (attempt.get() >= 1 && channel.policy().servingEpoch() == 0L) {
                        channel.open(2L, "tok-2", Path.of("/tmp/restart2.sock"));
                    }
                },
                cb -> () -> {},
                3_000L,
                30L
            );

            client.sendPrompt("Ping after restart", null, false, false, null, null);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));

            assertEquals(List.of(AlphaOverlayChatClient.AGENT_STARTING_UP), listener.errors);
            assertTrue(listener.replies.isEmpty());
            assertEquals(1, attempt.get());
        }
    }

    @Test
    public void cancelDuringReadinessWaitAbortsImmediatelyWithoutBlockingNextTurn() throws Exception {
        AgentChannel channel = newTestChannel("Second turn succeeded.");
        RecordingListener listener = new RecordingListener();

        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(
                () -> channel,
                () -> {},
                cb -> () -> {},
                10_000L,
                500L
            );

            client.sendPrompt("First prompt while booting", null, false, false, null, null);
            Thread.sleep(60L);
            client.cancelActiveTurn();

            assertTrue(channel.open(1L, "fast-token", Path.of("/tmp/fast.sock")));
            CountDownLatch secondDone = new CountDownLatch(1);
            listener.nextSettled.set(secondDone);
            long startedMs = System.currentTimeMillis();
            client.sendPrompt("Second prompt", null, false, false, null, null);
            assertTrue(secondDone.await(2, TimeUnit.SECONDS));
            long elapsedMs = System.currentTimeMillis() - startedMs;

            assertTrue(elapsedMs < 2_000L);
            assertEquals(List.of("Second turn succeeded."), listener.replies);
            assertTrue(listener.errors.isEmpty());
        }
    }

    @Test
    public void isNotReadyFailureClassifiesReadinessOutcomesAccurately() {
        Exception notReady = new ExecutionException(
            new AgentChannel.Unanswered(ChannelPolicy.Outcome.failed(ChannelPolicy.FailCode.NOT_READY))
        );
        Exception restarted = new ExecutionException(
            new AgentChannel.Unanswered(ChannelPolicy.Outcome.failed(ChannelPolicy.FailCode.RESTARTED))
        );
        Exception refused = new ExecutionException(
            new AgentChannel.Unanswered(ChannelPolicy.Outcome.failed(ChannelPolicy.FailCode.ROUTE_REFUSED))
        );
        Exception broken = new ExecutionException(
            new AgentChannel.Unanswered(ChannelPolicy.Outcome.failed(ChannelPolicy.FailCode.BROKEN))
        );

        assertTrue(AlphaOverlayChatClient.isNotReadyFailure(notReady));
        assertFalse(AlphaOverlayChatClient.isNotReadyFailure(restarted));
        assertTrue(AlphaOverlayChatClient.isStartupFailure(notReady));
        assertTrue(AlphaOverlayChatClient.isStartupFailure(restarted));
        assertFalse(AlphaOverlayChatClient.isStartupFailure(refused));
        assertFalse(AlphaOverlayChatClient.isNotReadyFailure(refused));
        assertFalse(AlphaOverlayChatClient.isNotReadyFailure(broken));
        assertFalse(AlphaOverlayChatClient.isNotReadyFailure(new IOException("network error")));
        assertFalse(AlphaOverlayChatClient.isNotReadyFailure(null));
    }

    @Test
    public void parseAskBeforeActingEnabledHonorsBooleansAndFailsSafeToTrue() {
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled("1", false));
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled("true", false));
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled("ON", false));
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled("yes", false));
        assertFalse(AlphaOverlayChatClient.parseAskBeforeActingEnabled("0", true));
        assertFalse(AlphaOverlayChatClient.parseAskBeforeActingEnabled("false", true));
        assertFalse(AlphaOverlayChatClient.parseAskBeforeActingEnabled("OFF", true));
        assertFalse(AlphaOverlayChatClient.parseAskBeforeActingEnabled("no", true));
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled(null, true));
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled("", true));
        assertTrue(AlphaOverlayChatClient.parseAskBeforeActingEnabled("garbage", true));
    }

    @Test
    public void queryAskBeforeActingEnabledReadsProviderColumnAndFailsSafeWhenUnsignedOrMissing() {
        AtomicReference<Cursor> cursorRef = new AtomicReference<>();
        AtomicReference<RuntimeException> errorRef = new AtomicReference<>();
        ContentProvider stubProvider = new ContentProvider() {
            @Override public boolean onCreate() { return true; }

            @Override public Cursor query(
                Uri uri,
                String[] projection,
                String selection,
                String[] selectionArgs,
                String sortOrder
            ) {
                RuntimeException err = errorRef.get();
                if (err != null) throw err;
                return cursorRef.get();
            }

            @Override public String getType(Uri uri) { return null; }
            @Override public Uri insert(Uri uri, ContentValues values) { return null; }
            @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
            @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
        };
        ShadowContentResolver.registerProviderInternal("ai.alphacompute.os.settings.theme", stubProvider);

        MatrixCursor intOff = new MatrixCursor(new String[] { AlphaOverlayChatClient.COLUMN_ASK_BEFORE_ACTING_ENABLED });
        intOff.addRow(new Object[] { 0 });
        cursorRef.set(intOff);
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));

        MatrixCursor intOffUnsigned = new MatrixCursor(new String[] { AlphaOverlayChatClient.COLUMN_ASK_BEFORE_ACTING_ENABLED });
        intOffUnsigned.addRow(new Object[] { 0 });
        cursorRef.set(intOffUnsigned);
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> false));

        MatrixCursor intOn = new MatrixCursor(new String[] { AlphaOverlayChatClient.COLUMN_ASK_BEFORE_ACTING_ENABLED });
        intOn.addRow(new Object[] { 1 });
        cursorRef.set(intOn);
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));

        MatrixCursor strOff = new MatrixCursor(new String[] { AlphaOverlayChatClient.COLUMN_ASK_BEFORE_ACTING_ENABLED });
        strOff.addRow(new Object[] { "false" });
        cursorRef.set(strOff);
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));

        MatrixCursor missingCol = new MatrixCursor(new String[] { "see_screen_enabled" });
        missingCol.addRow(new Object[] { 0 });
        cursorRef.set(missingCol);
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));

        MatrixCursor nullVal = new MatrixCursor(new String[] { AlphaOverlayChatClient.COLUMN_ASK_BEFORE_ACTING_ENABLED });
        nullVal.addRow(new Object[] { null });
        cursorRef.set(nullVal);
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));

        cursorRef.set(null);
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));

        errorRef.set(new SecurityException("provider unavailable"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app, () -> true));
    }

    @Test
    public void attachAskBeforeActingMetadataSetsFlagWhenEnabledAndOmitsWhenDisabled() throws Exception {
        JSONObject createdMeta = new JSONObject().put("text", "Delete grocery note");
        AlphaOverlayChatClient.attachAskBeforeActingMetadata(createdMeta, true);
        assertTrue(createdMeta.getJSONObject("metadata").getBoolean("askBeforeActing"));

        AlphaOverlayChatClient.attachAskBeforeActingMetadata(createdMeta, false);
        assertFalse(createdMeta.getJSONObject("metadata").has("askBeforeActing"));

        JSONObject noMetaWhenOff = new JSONObject().put("text", "Hello");
        AlphaOverlayChatClient.attachAskBeforeActingMetadata(noMetaWhenOff, false);
        assertFalse(noMetaWhenOff.has("metadata"));
    }

    @Test
    public void sendPromptPropagatesAskBeforeActingMetadataInStreamedTurnBody() throws Exception {
        List<JSONObject> sentTurnPayloads = new CopyOnWriteArrayList<>();
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"POST\",\"path\":\"/api/conversations\",\"stream\":false},"
                + "{\"method\":\"POST\",\"path\":\"/api/conversations/conv-ask/messages/stream\",\"stream\":true}]"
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
                    if ("/api/conversations".equals(reqPath)) {
                        String body = "{\"conversation\":{\"id\":\"conv-ask\",\"roomId\":\"room-ask\"}}";
                        JSONObject result = new JSONObject()
                            .put("status", 200)
                            .put("bodyBase64", Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)));
                        String frame = new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
                        return new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8));
                    }
                    String bodyB64 = payload.optString("bodyBase64", "");
                    if (!bodyB64.isEmpty()) {
                        String decoded = new String(Base64.getDecoder().decode(bodyB64), StandardCharsets.UTF_8);
                        sentTurnPayloads.add(new JSONObject(decoded));
                    }
                    String sse = "data: " + new JSONObject().put("type", "done").put("fullText", "Ack") + "\n\n";
                    String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200) + "\n"
                        + new JSONObject().put("id", id).put("stream", "chunk")
                            .put("dataBase64", Base64.getEncoder().encodeToString(sse.getBytes(StandardCharsets.UTF_8))) + "\n"
                        + new JSONObject().put("id", id).put("stream", "end") + "\n";
                    return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                } catch (JSONException invalid) {
                    throw new IOException(invalid);
                }
            }

            @Override public void close() {}
        }, System::nanoTime);

        AgentChannel channel = new AgentChannel(policy, socket);
        assertTrue(channel.open(1L, "ask-token", Path.of("/tmp/ask.sock")));
        RecordingListener listener = new RecordingListener();
        AtomicReference<Boolean> askFirst = new AtomicReference<>(true);

        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 3_000L, 30L);
            client.setAskBeforeActingSupplierForTest(askFirst::get);

            client.sendPrompt("Delete my test note", null, false, false, null, null);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));

            CountDownLatch secondDone = new CountDownLatch(1);
            listener.nextSettled.set(secondDone);
            askFirst.set(false);
            client.sendPrompt("Delete my test note without confirmation", null, false, false, null, null);
            assertTrue(secondDone.await(5, TimeUnit.SECONDS));
        }

        assertEquals(2, sentTurnPayloads.size());
        JSONObject firstMeta = sentTurnPayloads.get(0).optJSONObject("metadata");
        assertNotNull(firstMeta);
        assertTrue(firstMeta.optBoolean("askBeforeActing", false));

        JSONObject secondMeta = sentTurnPayloads.get(1).optJSONObject("metadata");
        assertFalse(secondMeta != null && secondMeta.has("askBeforeActing"));
    }

    private static AgentChannel newTestChannel(String replyText) {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"POST\",\"path\":\"/api/conversations\",\"stream\":false},"
                + "{\"method\":\"POST\",\"path\":\"/api/conversations/conv-boot/messages/stream\",\"stream\":true}]"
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
                    String reqPath = req.getJSONObject("payload").getString("path");
                    if ("/api/conversations".equals(reqPath)) {
                        String body = "{\"conversation\":{\"id\":\"conv-boot\",\"roomId\":\"room-boot\"}}";
                        JSONObject result = new JSONObject()
                            .put("status", 200)
                            .put("bodyBase64", Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)));
                        String frame = new JSONObject()
                            .put("id", id)
                            .put("ok", true)
                            .put("result", result)
                            + "\n";
                        return new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8));
                    }
                    String sse = "data: " + new JSONObject().put("type", "done").put("fullText", replyText) + "\n\n";
                    String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200) + "\n"
                        + new JSONObject().put("id", id).put("stream", "chunk")
                            .put("dataBase64", Base64.getEncoder().encodeToString(sse.getBytes(StandardCharsets.UTF_8))) + "\n"
                        + new JSONObject().put("id", id).put("stream", "end") + "\n";
                    return new ByteArrayInputStream(frames.getBytes(StandardCharsets.UTF_8));
                } catch (JSONException invalid) {
                    throw new IOException(invalid);
                }
            }

            @Override public void close() {}
        }, System::nanoTime);
        return new AgentChannel(policy, socket);
    }
}
