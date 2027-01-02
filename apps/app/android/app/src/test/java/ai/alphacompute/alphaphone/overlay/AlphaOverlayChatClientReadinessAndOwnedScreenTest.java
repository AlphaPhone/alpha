package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.SuiteScreenObservation;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy;
import android.app.DirectAction;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Rect;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaOverlayChatClientReadinessAndOwnedScreenTest {

    private Context app;

    private static class RecordingListener implements AlphaOverlayChatClient.Listener {
        final List<String> replies = new CopyOnWriteArrayList<>();
        final List<String> errors = new CopyOnWriteArrayList<>();
        final List<AlphaOverlayChatClient.TurnError> failures = new CopyOnWriteArrayList<>();
        final List<String> leases = new CopyOnWriteArrayList<>();
        final CountDownLatch settled = new CountDownLatch(1);
        final AtomicReference<CountDownLatch> nextSettled = new AtomicReference<>(settled);

        @Override public void onAssistantDelta(String accumulatedText) {}

        @Override public void onAssistantDone(String finalText, boolean spoken) {
            replies.add(finalText);
            nextSettled.get().countDown();
        }

        @Override public void onAssistantError(AlphaOverlayChatClient.TurnError error) {
            failures.add(error);
            onAssistantError(error.message());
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

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void localAdviceRequiresCurrentProofForBothStreamedAndOwnedFailures() throws Exception {
        var listener = new RecordingListener();
        var none = AlphaOverlayChatClient.ErrorAction.NONE;
        String advice = "Local AI couldn’t reply. Check the selected model in Alpha Settings under Local AI.";
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            for (String kind : List.of("provider_issue", "no_provider", "missing_capability")) {
                var expected = new AlphaOverlayChatClient.TurnError(advice, "provider_issue".equals(kind), none);
                var result = new AlphaCoreScreenTurn.Result(AlphaCoreScreenTurn.End.FAILED, "", kind, -1L);
                var event = new JSONObject().put("type", "done").put("failureKind", kind).put("message", "private");
                var reply = new AlphaOverlayChatClient.StreamedReply("Hello");
                reply.localInference = () -> true;
                assertTrue(client.consumeEventObject(event, reply, null, false));
                assertEquals(List.of(expected), listener.failures);
                assertEquals(expected, AlphaOverlayChatClient.coreScreenFailure(result, reply.localInference));
                listener.failures.clear();

                var stale = new AlphaOverlayChatClient.StreamedReply("Hello");
                stale.localInference = () -> false;
                assertTrue(client.consumeEventObject(event, stale, null, false));
                var changed = AlphaOverlayChatClient.coreScreenFailure(result, stale.localInference);
                assertEquals(List.of(changed), listener.failures);
                assertFalse(changed.message().contains("Local AI"));
                assertFalse(changed.retryable());
                assertEquals(none, changed.action());
                listener.failures.clear();
            }
            for (var event : List.of(
                new JSONObject().put("type", "done").put("failureKind", "provider_issue").put("cutOffEffect", "applied"),
                new JSONObject().put("type", "done").put("failureKind", "provider_issue").put("cloudCode", "allowance_exhausted"),
                new JSONObject().put("type", "error").put("failureKind", "provider_issue"),
                new JSONObject().put("type", "done").put("failureKind", "timeout"),
                new JSONObject().put("type", "done").put("failureKind", "aborted"))) {
                var reply = new AlphaOverlayChatClient.StreamedReply("Hello");
                reply.localInference = () -> { throw new AssertionError("Outcome must take precedence"); };
                assertTrue(client.consumeEventObject(event, reply, null, false));
                assertEquals(List.of(AlphaOverlayChatClient.classifyTurnFailure(event)), listener.failures);
                listener.failures.clear();
            }
        }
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
        JSONObject doneLeaseRequired = new JSONObject()
            .put("type", "done")
            .put("fullText", "Allow Phone Use")
            .put("actionResults", new JSONArray().put(new JSONObject()
                .put("action", "DEVICE_CONTROL")
                .put("data", new JSONObject()
                    .put("code", "LEASE_REQUIRED")
                    .put("leaseRequest", new JSONObject()
                        .put("packageName", "com.example.reader")
                        .put("requestedOp", "ui_click")
                        .put("requestedAt", 1_700_000_000_000L)))));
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
                AlphaOverlayChatClient.StreamedReply ownedReply = new AlphaOverlayChatClient.StreamedReply("Press Send");
                client.consumeEventObject(doneLeaseRequired, ownedReply, owned, false);
                assertNull(ownedReply.leaseRequest);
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
            AlphaOverlayChatClient.StreamedReply thirdPartyReply = new AlphaOverlayChatClient.StreamedReply("Press Send");
            client.consumeEventObject(doneLeaseRequired, thirdPartyReply, thirdParty, false);
            assertNotNull(thirdPartyReply.leaseRequest);
        }
    }

    private record BrowserArticle(Object active, String snapshotJson, AlphaOverlayChatClient.NotesReader offer) {}

    static Object browserContext(String route, String snapshotJson, boolean sensitive, long updatedAt, long expiresAt) throws Exception {
        return ReflectionHelpers.callConstructor(
            Class.forName(AlphaContextRegistryService.class.getName() + "$ActiveContext"),
            ReflectionHelpers.ClassParameter.from(String.class, AlphaIpcContract.NATIVE_BROWSER_PACKAGE),
            ReflectionHelpers.ClassParameter.from(String.class, "browser"),
            ReflectionHelpers.ClassParameter.from(String.class, route),
            ReflectionHelpers.ClassParameter.from(String.class, snapshotJson),
            ReflectionHelpers.ClassParameter.from(boolean.class, sensitive),
            ReflectionHelpers.ClassParameter.from(long.class, updatedAt),
            ReflectionHelpers.ClassParameter.from(long.class, expiresAt)
        );
    }

    private BrowserArticle browserArticle() throws Exception {
        var users = org.robolectric.Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        String snapshotJson = new JSONObject()
            .put("screen", "page").put("focusedEntityId", "tab-1")
            .put("summary", "Example Article")
            .put("sensitive", false)
            .put("browserPage", new JSONObject()
                .put("tabId", "tab-1")
                .put("revision", "2")
                .put("url", "https://example.com/article")
                .put("title", "Example Article")
                .put("capturedAt", 1_700_000_000_000L)
                .put("text", "Private article body"))
            .toString();
        long now = System.currentTimeMillis();
        Object active = browserContext("/browser/tab/1", snapshotJson, false, now, now + 60_000L);
        var metadata = new JSONObject("""
            {"observation":{"view":"browser","revision":91,"sensitive":false},
             "screen":{"view":"browser","layer":"browser-page","revision":91,
                       "controls":[{"role":"button","label":"Edit address"}]}}
            """);
        return new BrowserArticle(active, snapshotJson, (current, reply) ->
            reply.accept(new AlphaNativeScreen.Description(metadata, "Browser", current)));
    }

    // spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void captureUnderlyingScreenWithSeeScreenOffDropsActiveContext() throws Exception {
        var article = browserArticle();
        var active = article.active();
        var snapshotJson = article.snapshotJson();
        Object previous = ReflectionHelpers.getStaticField(AlphaContextRegistryService.class, "currentContext");
        ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", active);
        RecordingListener listener = new RecordingListener();
        var owner = new AlphaAgentService.Session(1L, "owner");
        try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, () -> owner)) {
            AlphaOverlayChatClient.ScreenSnapshot hidden = client.captureUnderlyingScreen(false);
            assertEquals("", hidden.packageName);
            assertEquals("", hidden.summary);
            assertEquals(0, hidden.readableNodes);
            assertNull(hidden.webUri);
            assertNull(hidden.browserPage);
            assertEquals("", hidden.visibleText);

            AlphaOverlayChatClient.ScreenSnapshot shared = client.captureUnderlyingScreen(true);
            assertEquals("ai.alphacompute.native.browser", shared.packageName);
            assertNotNull(shared.browserPage);
            assertEquals("https://example.com/article", shared.browserPage.url());
            var requests = new CopyOnWriteArrayList<JSONObject>();
            client.setPageReaderForTest(source -> AlphaOverlayChatClient.mergeFreshBrowserPage(source,
                snapshotJson.replace("Private article body", "Fresh article body")));
            var channel = newTestChannel("Article summary", requests);
            assertTrue(channel.open(1L, "browser-token", Path.of("/tmp/browser.sock")));
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 3_000L, 30L);
            var offer = article.offer();
            var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                turn -> turn.end(AlphaCoreScreenTurn.End.FAILED, ""), () -> null);
            client.sendPrompt("Summarize this page", shared, true, false, offer, access, () -> true, null);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("Article summary"), listener.replies);
            assertEquals("Fresh article body", requests.get(0).getJSONObject("metadata").getJSONObject("browserPage").getString("text"));
            assertEquals("browser-page", requests.get(0).getJSONObject("metadata").getJSONObject("screen").getString("layer"));

            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", null);
            var stopped = new CountDownLatch(1);
            listener.nextSettled.set(stopped);
            client.sendPrompt("Summarize this page", shared, true, false, offer, access, () -> true, null);
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            assertEquals(1, requests.size());
            assertTrue(listener.errors.isEmpty());

            // When signed BrowserPage context is live on a non-sheet page, null DirectActions
            // (shown == null) still permits page Q&A, while an explicit non-page layer still refuses.
            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", active);
            var nullOfferLatch = new CountDownLatch(1);
            listener.nextSettled.set(nullOfferLatch);
            AlphaOverlayChatClient.NotesReader missingOffer = (current, reply) -> reply.accept(null);
            client.sendPrompt("Summarize this page", shared, true, false, missingOffer, access, () -> true, null);
            assertTrue(nullOfferLatch.await(5, TimeUnit.SECONDS));
            assertEquals(2, requests.size());
            assertEquals("Fresh article body", requests.get(1).getJSONObject("metadata").getJSONObject("browserPage").getString("text"));

            var menuOfferLatch = new CountDownLatch(1);
            listener.nextSettled.set(menuOfferLatch);
            var menuMeta = new JSONObject("""
                {"observation":{"view":"browser","revision":3,"sensitive":false},
                 "screen":{"view":"browser","layer":"browser-menu","revision":3,
                           "controls":[{"role":"button","label":"Find in page"}]}}
                """);
            AlphaOverlayChatClient.NotesReader menuOffer = (current, reply) -> reply.accept(
                new AlphaNativeScreen.Description(menuMeta, "Browser menu", current));
            client.sendPrompt("Summarize this page", shared, true, false, menuOffer, access, () -> true, null);
            assertTrue(menuOfferLatch.await(5, TimeUnit.SECONDS));
            assertEquals(2, requests.size());

            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", null);
            var noWindow = client.captureUnderlyingScreen(true);
            assertEquals("", noWindow.packageName);
            String prompt = "How can I search this document?";
            for (boolean admitted : List.of(false, true)) {
                var menuAccess = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> admitted, () -> false,
                    turn -> turn.end(AlphaCoreScreenTurn.End.FINISHED, "Suite Browser"), () -> null);
                var done = new CountDownLatch(1);
                listener.nextSettled.set(done);
                listener.replies.clear();
                client.sendPrompt(prompt, noWindow, true, false, menuOffer, menuAccess);
                assertTrue(done.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(admitted ? "Suite Browser" : "Article summary"), listener.replies);
                assertEquals(3, requests.size());
            }
            var sent = requests.get(2);
            assertEquals(prompt, sent.getString("text"));
            var context = sent.getJSONObject("metadata");
            assertEquals("browser-menu", context.getJSONObject("screen").getString("layer"));
            assertEquals(3, context.getJSONObject("observation").getInt("revision"));
            assertFalse(context.has("browserPage"));
            assertFalse(sent.has("images"));
            assertTrue(listener.errors.isEmpty());
        } finally {
            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", previous);
        }
    }

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    // spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"
    @Test
    public void ordinaryBrowserChatsCarryTheFreshPageAlongsideControlsAndChosenImages() throws Exception {
        var article = browserArticle();
        var owner = new AlphaAgentService.Session(1L, "owner");
        var listener = new RecordingListener();
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Article answer", requests);
        assertTrue(channel.open(1L, "browser", Path.of("/tmp/browser-chat.sock")));
        Object previous = ReflectionHelpers.getStaticField(AlphaContextRegistryService.class, "currentContext");
        ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", article.active());
        try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, () -> owner)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 3_000L, 30L);
            client.toggleSpeakerMuted();
            var shared = client.captureUnderlyingScreen(true);
            var readings = new AtomicInteger();
            client.setPageReaderForTest(source -> AlphaOverlayChatClient.mergeFreshBrowserPage(source,
                article.snapshotJson().replace("Private article body", "Fresh paragraph " + readings.incrementAndGet())));
            var image = new AlphaOverlayAttachments.AttachmentItem("chosen", "screenshot.jpg", "image/jpeg", "YWJj", true);
            var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                turn -> { throw new AssertionError("Browser controls stay local"); }, () -> null);
            record Chat(String prompt, boolean spoken, boolean attachment, boolean controls) {}
            for (var chat : List.of(new Chat("Is it worth the trip?", false, false, true),
                new Chat("Would you go in June?", true, false, true),
                new Chat("Compare this page with my screenshot", false, true, true),
                new Chat("What about July?", false, false, false))) {
                int before = requests.size();
                var done = new CountDownLatch(1);
                listener.nextSettled.set(done);
                client.sendPrompt(chat.prompt(), shared, true, chat.spoken(), chat.controls() ? article.offer() : null,
                    chat.controls() ? access : null, chat.attachment() ? List.of(image) : List.of(), "", () -> true, null);
                assertTrue(done.await(5, TimeUnit.SECONDS));
                assertEquals(before + 1, requests.size());
                var sent = requests.get(before);
                assertEquals(chat.prompt(), sent.getString("text"));
                assertFalse(sent.toString().contains("Private article body"));
                assertEquals(chat.attachment(), sent.has("images"));
                if (chat.attachment()) {
                    assertEquals(1, sent.getJSONArray("images").length());
                    assertEquals("YWJj", sent.getJSONArray("images").getJSONObject(0).getString("data"));
                }
                var context = sent.getJSONObject("metadata");
                var page = context.getJSONObject("browserPage");
                assertEquals("Fresh paragraph " + (before + 1), page.getString("text"));
                var observation = context.getJSONObject("observation");
                var selected = observation.getJSONObject("selectedObject");
                assertEquals("tab-1", selected.getString("id"));
                assertEquals("2", selected.getString("revision"));
                assertEquals(chat.controls(), context.has("screen"));
                if (chat.controls()) {
                    assertEquals(91, observation.getInt("revision"));
                    assertEquals(91, context.getJSONObject("screen").getInt("revision"));
                    assertEquals("Edit address", context.getJSONObject("screen").getJSONArray("controls").getJSONObject(0).getString("label"));
                }
            }
            assertTrue(listener.errors.isEmpty());
        } finally {
            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", previous);
            channel.retire(1);
        }
    }

    // spec/app/browser/reading.md, "Story: Ask Alpha about the page"
    // spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser"
    @Test
    public void aWithheldBrowserPageNeverTravelsWithAnOrdinaryChatOrItsAttachment() throws Exception {
        var article = browserArticle();
        var image = new AlphaOverlayAttachments.AttachmentItem("chosen", "screenshot.jpg", "image/jpeg", "YWJj", true);
        var menu = new JSONObject("""
            {"observation":{"view":"browser","revision":92,"sensitive":false},
             "screen":{"view":"browser","layer":"browser-menu","revision":92,
                       "controls":[{"role":"button","label":"Find in page"}]}}
            """);
        AlphaOverlayChatClient.NotesReader menuOffer = (current, reply) ->
            reply.accept(new AlphaNativeScreen.Description(menu, "Browser menu", current));
        for (String scenario : List.of("menu", "blocked", "unsupported", "withheld", "revoked", "owner")) {
            var owner = new AtomicReference<>(new AlphaAgentService.Session(1L, "owner"));
            var listener = new RecordingListener();
            var requests = new CopyOnWriteArrayList<JSONObject>();
            var channel = scenario.equals("unsupported")
                ? newTestChannel("Chat", requests, null, null, new AgentStatus(200, "{}")) : newTestChannel("Chat", requests);
            assertTrue(channel.open(1L, "browser", Path.of("/tmp/browser-no-page.sock")));
            Object previous = ReflectionHelpers.getStaticField(AlphaContextRegistryService.class, "currentContext");
            ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", article.active());
            try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, owner::get)) {
                client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 3_000L, 30L);
                var shared = client.captureUnderlyingScreen(true);
                client.setPageReaderForTest(source -> switch (scenario) {
                    case "withheld" -> null;
                    case "revoked", "owner" -> AlphaOverlayChatClient.mergeFreshBrowserPage(source, article.snapshotJson());
                    default -> throw new AssertionError("Read covered or disallowed page: " + scenario);
                });
                client.setAskBeforeActingSupplierForTest(() -> {
                    if (scenario.equals("revoked")) ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", null);
                    if (scenario.equals("owner")) owner.set(new AlphaAgentService.Session(1L, "other"));
                    return true;
                });
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                    turn -> { throw new AssertionError("No remote actions"); }, () -> null,
                    () -> scenario.equals("blocked") ? AlphaScreenContextActivity.Access.BLOCKED : AlphaScreenContextActivity.Access.GRANTED,
                    "browser");
                client.sendPrompt("Compare the prices", shared, true, false, scenario.equals("menu") ? menuOffer : article.offer(),
                    access, List.of(image), "", () -> true, null);
                assertTrue(scenario, listener.settled.await(5, TimeUnit.SECONDS));
                if (scenario.equals("owner")) {
                    assertTrue(requests.isEmpty());
                    assertEquals(1, listener.errors.size());
                    continue;
                }
                assertEquals(scenario, 1, requests.size());
                var sent = requests.get(0);
                assertEquals("Compare the prices", sent.getString("text"));
                assertEquals("YWJj", sent.getJSONArray("images").getJSONObject(0).getString("data"));
                var context = sent.getJSONObject("metadata");
                assertFalse(scenario, context.has("browserPage"));
                assertFalse(scenario, context.has("overlayContext"));
                assertFalse(scenario, sent.toString().contains("Private article body"));
                assertFalse(scenario, sent.toString().contains("example.com/article"));
                switch (scenario) {
                    case "menu" -> assertEquals("browser-menu", context.getJSONObject("screen").getString("layer"));
                    case "withheld" -> {
                        assertEquals("browser-page", context.getJSONObject("screen").getString("layer"));
                        assertFalse(context.getJSONObject("observation").has("selectedObject"));
                    }
                    default -> assertFalse(scenario, context.has("screen"));
                }
            } finally {
                ReflectionHelpers.setStaticField(AlphaContextRegistryService.class, "currentContext", previous);
                channel.retire(1);
            }
        }
    }

    @Test
    public void contextDiagnosticsDistinguishOtherOwnersWithoutPrintingTheirContents() {
        String pkg = "ai.alphacompute.native.files";
        String raw = "{\"packageName\":\"" + pkg + "\",\"snapshot\":{\"sensitive\":true,\"text\":\"hidden\"}}";
        var flags = AlphaOverlayChatClient.contextFlags(raw, "other.app");
        assertTrue(flags.present());
        assertTrue(flags.sensitive());
        assertFalse(flags.matched());
        assertFalse(flags.toString().contains(pkg));
        assertFalse(flags.toString().contains("hidden"));
        assertTrue(AlphaOverlayChatClient.contextFlags(raw, pkg).matched());
        assertFalse(AlphaOverlayChatClient.contextFlags(null, pkg).present());
        assertFalse(AlphaOverlayChatClient.contextFlags("{", pkg).matched());
        assertFalse(AlphaOverlayChatClient.contextFlags("{}", "").matched());
        assertTrue(AlphaOverlayChatClient.contextFlags("{\"route\":\"/browser/private\"}", pkg).sensitive());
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
            "ai.alphacompute.native.files",
            "com.android.vending",
            "com.google.android.gms",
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

    // spec/app/control/index.md, "No operation is ever active over a blocked package, and snapshot-bound operations only run over an allowed foreground app"
    @Test
    public void driveBlocksScreenReadsBeforeSignInAndRetiresFilesCaptureInTheSameWindow() throws Exception {
        String pkg = "ai.alphacompute.native.files";
        var files = new AlphaAccessibilityService.CapturedObservation(1, pkg, "ai.alphacompute.nativeapp.files.FilesActivity",
            null, AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 31, Collections.emptyList());
        var drive = new AlphaAccessibilityService.CapturedObservation(2, pkg, "ai.alphacompute.nativeapp.files.drive.DriveActivity",
            null, AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 31, Collections.emptyList());
        var source = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(files, "Files", true, "");
        var blocked = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(drive, "Drive", true, "");
        assertTrue(source.canShare());
        assertTrue(blocked.blockedTarget);
        assertFalse(blocked.canShare());
        assertTrue(blocked.primaryWindowId < 0);

        var unknown = new AlphaAccessibilityService.CapturedObservation(3, pkg, "", null,
            AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 31, Collections.emptyList());
        assertFalse(AlphaOverlayChatClient.snapshotFromUnpreparedObservation(unknown, "Files", true, "").canShare());
        var visible = new AtomicReference<>(drive);
        var captures = new AtomicInteger();
        try (var client = new AlphaOverlayChatClient(app, new RecordingListener(), null, visible::get, (owner, window) -> {
            captures.incrementAndGet();
            visible.set(drive);
            return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
        })) {
            assertNull(chooseScreen(client, source));
            visible.set(unknown);
            assertNull(chooseScreen(client, source));
            assertEquals(0, captures.get());
            visible.set(files);
            assertNull(chooseScreen(client, source));
            assertEquals(1, captures.get());
        }
    }

    @Test
    public void explicitScreenshotAttachmentOnOwnedAppIncludesImageWithoutAutoCapture() throws Exception {
        AtomicInteger captureCalls = new AtomicInteger();
        var clear = captureTarget("ai.alphacompute.native.notes", AlphaControlPolicy.ScreenProtection.ScreenClear);
        var notesClear = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(clear, "Notes", true, "");
        assertTrue(notesClear.ownedDirectActionApp);
        assertEquals(clear.primaryWindowId, notesClear.primaryWindowId);
        assertEquals(0, notesClear.readableNodes);
        assertEquals("", notesClear.summary);
        AtomicReference<AlphaAccessibilityService.CapturedObservation> visible = new AtomicReference<>(clear);
        AtomicReference<AlphaAccessibilityService.CapturedObservation> atRead = new AtomicReference<>(clear);
        AtomicReference<AlphaAccessibilityService.CapturedObservation> afterRead = new AtomicReference<>(clear);
        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(
            app, new RecordingListener(), null, visible::get,
            (packageName, windowId) -> {
                captureCalls.incrementAndGet();
                var target = atRead.get();
                visible.set(afterRead.get());
                if (!target.packageName.equals(packageName) || target.primaryWindowId != windowId) return null;
                return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
            }
        )) {
            var withheld = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(clear, "Notes", false, "");
            assertNull(chooseScreen(client, withheld));
            assertEquals(0, captureCalls.get());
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

            var otherApp = captureTarget("com.example.other", AlphaControlPolicy.ScreenProtection.ScreenClear);
            var otherWindow = new AlphaAccessibilityService.CapturedObservation(1, clear.packageName, "", null,
                clear.protection, 1, clear.primaryWindowId + 1, Collections.emptyList());
            for (var switched : List.of(otherApp, otherWindow)) {
                atRead.set(switched);
                assertNull(chooseScreen(client, notesClear));
            }
            assertEquals(3, captureCalls.get());
            atRead.set(clear);
            assertNotNull(chooseScreen(client, notesClear));
            for (AlphaAccessibilityService.CapturedObservation unavailable : java.util.Arrays.asList(
                null, captureTarget("", AlphaControlPolicy.ScreenProtection.ScreenClear),
                otherApp, otherWindow,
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

    // spec/app/assistant/context.md, "The Android overlay attaches a picture of an Alpha app only when the owner chooses Screen and the same app stays clear"
    @Test
    public void sameWindowKeepsTheActivitySeenWhenThePictureWasChosen() throws Exception {
        String pkg = "ai.alphacompute.native.notes";
        var clear = AlphaControlPolicy.ScreenProtection.ScreenClear;
        var notes = new AlphaAccessibilityService.CapturedObservation(1, pkg, "NotesActivity", null,
            clear, 1, 11, Collections.emptyList());
        var source = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(notes, "Notes", true, "");
        for (String activity : List.of("EditorActivity", "")) {
            var other = new AlphaAccessibilityService.CapturedObservation(2, pkg, activity, null,
                clear, 1, 11, Collections.emptyList());
            var visible = new AtomicReference<>(other);
            var calls = new AtomicInteger();
            try (var client = new AlphaOverlayChatClient(app, new RecordingListener(), null, visible::get, (owner, window) -> {
                calls.incrementAndGet();
                visible.set(other);
                return new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, (byte) 0xFF, (byte) 0xD9};
            })) {
                assertNull(chooseScreen(client, source));
                assertEquals(0, calls.get());
                visible.set(notes);
                assertNull(chooseScreen(client, source));
                assertEquals(1, calls.get());
            }
        }
    }

    private static AlphaAccessibilityService.CapturedObservation captureTarget(String pkg, AlphaControlPolicy.ScreenProtection protection) {
        return new AlphaAccessibilityService.CapturedObservation(1, pkg, "", null, protection, 1, 1, Collections.emptyList());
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
    public void signedOutUnconfiguredDeviceFailsFastWithNoAiProviderError() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud"));
        assertFalse(AlphaOverlayChatClient.hasConfiguredAiEngine(app));
        AgentChannel closedChannel = newTestChannel("Never reached.");
        AtomicInteger startCalls = new AtomicInteger();
        RecordingListener listener = new RecordingListener();

        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(
                () -> closedChannel,
                startCalls::incrementAndGet,
                cb -> () -> {},
                15_000L,
                200L
            );
            client.setAiEngineConfiguredSupplierForTest(null);

            client.sendPrompt("Open notes", null, false, false, null, null);
            assertTrue(listener.settled.await(2, TimeUnit.SECONDS));

            assertEquals(0, startCalls.get());
            assertTrue(listener.replies.isEmpty());
            assertEquals(List.of(AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR), listener.errors);
            assertEquals(
                AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_AI,
                AlphaOverlayChatClient.classifyErrorMessage(AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR).action()
            );
        }
    }

    // spec/app/account/provider.md, "Only removing the text key in use clears the provider choice in Account"
    @Test
    public void timingOutAnOverlayProbeReleasesOnlyItsOwnAdmission() throws Exception {
        var policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER,
            new JSONArray().put(new JSONObject().put("method", "GET").put("path", "/api/status")
                .put("stream", false)).toString()));
        var release = new CountDownLatch(1);
        var channel = new AgentChannel(policy, new AgentSocketClient(path -> new AgentSocketClient.Link() {
            @Override public OutputStream output() { return new ByteArrayOutputStream(); }
            @Override public InputStream input() throws IOException {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                throw new IOException("Silent resident closed");
            }
            @Override public void close() { release.countDown(); }
        }, System::nanoTime));
        assertTrue(channel.open(1L, "test", Path.of("/tmp/timeout.sock")));
        try {
            assertTrue(policy.subscribe("overlay", "watch", ChannelPolicy.Topic.VOICE).allowed());
            org.junit.Assert.assertThrows(java.util.concurrent.TimeoutException.class, () ->
                AlphaOverlayChatClient.residentRequest(channel, 1L, "GET", "/api/status", null,
                    java.util.Map.of(), () -> false, 25L));
            assertEquals(1, policy.pending().size());
            assertEquals("watch", policy.pending().get(0).id());
            assertNull(AlphaOverlayChatClient.residentRequest(channel, 2L, "GET", "/api/status", null,
                java.util.Map.of(), () -> false, 25L));
        } finally {
            release.countDown();
            channel.retire(1L);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    // spec/app/assistant/reply.md, "Story: Know what my agent changed"
    @Test
    public void ownedScreenChatKeepsSafeFailureGuidanceWithoutPostingAgain() throws Exception {
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Unexpected second turn", requests);
        var listener = new RecordingListener();
        var metadata = new JSONObject().put("screen", new JSONObject().put("view", "notes")
            .put("controls", new JSONArray().put(new JSONObject().put("role", "button").put("label", "Edit"))));
        AlphaOverlayChatClient.NotesReader offer = (current, reply) -> reply.accept(
            new AlphaNativeScreen.Description(metadata, "Notes", current));
        var mode = AlphaIpcContract.KEY_LLM_MODE;
        String previous = AlphaPreferencesProvider.readForCore(app, mode);
        assertTrue(channel.open(1, "owned", Path.of("/tmp/owned.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            var calls = new AtomicInteger();
            var none = AlphaOverlayChatClient.ErrorAction.NONE;
            var account = AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_ACCOUNT;
            record Example(String mode, String kind, String message, boolean retry, AlphaOverlayChatClient.ErrorAction action) {}
            for (var example : List.of(
                new Example("local", "provider_issue", AlphaOverlayChatClient.PROVIDER_ISSUE_ERROR, true, none),
                new Example("cloud", "no_provider", AlphaOverlayChatClient.NO_AI_PROVIDER_ERROR, true, AlphaOverlayChatClient.ErrorAction.OPEN_SETTINGS_AI),
                new Example("cloud", "credential_invalid", AlphaOverlayChatClient.AUTH_REQUIRED_ERROR, true, account),
                new Example("cloud", "insufficient_credits", AlphaOverlayChatClient.OUT_OF_CREDITS_ERROR, true, account),
                new Example("cloud", "rate_limited", "Too many requests right now. Try again in about 6s.", true, none),
                new Example("cloud", "applied", "Done · reply cut off", false, none),
                new Example("cloud", "unconfirmed", "Alpha couldn’t confirm the result. Check the conversation before sending again.", false, none),
                new Example("cloud", "private diagnostic", "Alpha couldn’t confirm the result. Check the conversation before sending again.", false, none)
            )) {
                assertTrue(AlphaPreferencesProvider.writeForCore(app, mode, example.mode()));
                var settled = new CountDownLatch(1);
                listener.nextSettled.set(settled);
                var failure = new JSONObject().put("kind", "failed").put("failureKind", example.kind())
                    .put("text", "private text").put("message", "private detail").put("retryAfterMs", 5_500L);
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false, turn -> {
                    calls.incrementAndGet();
                    turn.reply(failure);
                    turn.end(AlphaCoreScreenTurn.End.UNAVAILABLE, "");
                }, () -> null);
                client.sendPrompt("Reply with the word peach only", null, true, false, offer, access);
                assertTrue(settled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(new AlphaOverlayChatClient.TurnError(example.message(), example.retry(), example.action())), listener.failures);
                listener.failures.clear();
                assertEquals(listener.errors.size(), calls.get());
                assertTrue(listener.replies.isEmpty());
                assertTrue(requests.isEmpty());
            }
        } finally {
            channel.retire(1);
            if (previous == null) AlphaPreferencesProvider.removeForCore(app, mode);
            else AlphaPreferencesProvider.writeForCore(app, mode, previous);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void unconfirmedAgentSupportStopsNamedActionsButLeavesLocalScreenReadsAvailable() throws Exception {
        var users = org.robolectric.Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(app));
        var requests = new CopyOnWriteArrayList<JSONObject>();
        String unconfirmed = "Alpha couldn’t confirm that the agent supports screen context.";
        for (var status : List.of(new AgentStatus(503, "private detail"), new AgentStatus(200, "{}"))) {
            var channel = newTestChannel("Unexpected replay", requests, null, null, status);
            assertTrue(channel.open(1, "owned-status", Path.of("/tmp/owned-status.sock")));
            var listener = new RecordingListener();
            try (var client = new AlphaOverlayChatClient(app, listener)) {
                client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
                AlphaOverlayChatClient.NotesReader offer = (current, reply) -> reply.accept(
                    new AlphaNativeScreen.Description(new JSONObject(), "Edit address", current));
                record Step(String prompt, AlphaScreenContextActivity.Access permission) {}
                for (var step : List.of(
                    new Step("Press Clear address", AlphaScreenContextActivity.Access.HIDDEN),
                    new Step("Fill Address with Sunflowers", AlphaScreenContextActivity.Access.GRANTED),
                    new Step("Can you please enter London in the Search cities field", AlphaScreenContextActivity.Access.GRANTED),
                    new Step("What controls are visible?", AlphaScreenContextActivity.Access.GRANTED),
                    new Step("Press Clear address", AlphaScreenContextActivity.Access.BLOCKED)
                )) {
                    var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                        turn -> { throw new AssertionError("A command without agent support cannot run"); }, () -> null, step::permission, null);
                    var settled = new CountDownLatch(1);
                    listener.nextSettled.set(settled);
                    client.sendPrompt(step.prompt(), null, true, false, offer, access);
                    assertTrue(settled.await(5, TimeUnit.SECONDS));
                }
                assertEquals(List.of(unconfirmed, unconfirmed, unconfirmed, "Edit address",
                    "Screen access is off. Check Android’s digital assistant settings."), listener.replies);
                assertTrue(listener.errors.isEmpty());
                assertTrue(requests.isEmpty());
            } finally {
                channel.retire(1);
            }
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    public void aVisibleLoadingPageCanBeReadWithoutOfferingBrowserActions() throws Exception {
        var users = org.robolectric.Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        var browser = new ComponentName("ai.alphacompute.browser", AlphaSuitePolicy.SUITE_ACTIVITY);
        var extras = new Bundle();
        extras.putString(SuiteScreenObservation.OFFER, """
            {"protocol":"ai.alphacompute.screen.v1","view":"browser","layer":"browser-loading","revision":1,"controls":[]}
            """);
        var action = new DirectAction.Builder(SuiteScreenObservation.APP_ACTION).setExtras(extras).build();
        var offer = AlphaNativeScreen.Offer.parse(browser, List.of(action), 1);
        assertNotNull(offer);
        var metadata = AlphaNativeScreen.metadata(offer, null, null, 0L);
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Unexpected turn", requests);
        var listener = new RecordingListener();
        assertTrue(channel.open(1, "loading-page", Path.of("/tmp/loading-page.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            var granted = AlphaScreenContextActivity.Access.GRANTED;
            String press = "Press Edit address";
            String unavailable = "I couldn’t find that available control on the current app screen.";
            String unseen = "I couldn’t see the active app screen. Reopen Ask Alpha and try again.";
            enum Evidence { LIVE, EXPIRES, MISSING }
            record Step(String prompt, AlphaScreenContextActivity.Access permission, Evidence evidence, String expected) {}
            for (var step : List.of(
                new Step(press, granted, Evidence.LIVE, unavailable),
                new Step("Fill Address with Sunflowers", AlphaScreenContextActivity.Access.HIDDEN, Evidence.LIVE, unavailable),
                new Step("What controls are visible?", granted, Evidence.LIVE, "Loading page"),
                new Step(press, granted, Evidence.EXPIRES, unseen),
                new Step(press, granted, Evidence.MISSING, unseen),
                new Step(press, AlphaScreenContextActivity.Access.BLOCKED, Evidence.LIVE,
                    "Screen access is off. Check Android’s digital assistant settings.")
            )) {
                var visible = new AtomicBoolean(true);
                AlphaOverlayChatClient.NotesReader read = (current, reply) -> reply.accept(step.evidence() == Evidence.MISSING
                    ? null : new AlphaNativeScreen.Description(metadata, offer.summary(), () -> current.getAsBoolean() && visible.get()));
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                    turn -> { throw new AssertionError("A heading cannot authorize a screen action"); }, () -> null, () -> {
                        if (step.evidence() == Evidence.EXPIRES) visible.set(false);
                        return step.permission();
                    }, null);
                var settled = new CountDownLatch(1);
                listener.nextSettled.set(settled);
                client.sendPrompt(step.prompt(), null, true, false, read, access);
                assertTrue(settled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(step.expected()), listener.replies);
                listener.replies.clear();
                assertTrue(listener.errors.isEmpty());
                assertTrue(requests.isEmpty());
            }
        } finally {
            channel.retire(1);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/assistant/composer.md, "A quoted message goes with the next send, until the owner removes the quote"
    @Test
    public void ownedScreenKeepsTheQuoteAndConsumesTheForkOnThisTurnEvenOnPreflightFallback() throws Exception {
        var metadata = new JSONObject().put("screen", new JSONObject().put("view", "notes")
            .put("controls", new JSONArray().put(new JSONObject().put("role", "button").put("label", "Edit"))));
        String expected = "[Prior conversation context]\nEarlier\n[/Prior conversation context]\n\n"
            + "[Replying to]\nQuoted\n[/Replying to]\n\nExplain";
        enum Outcome { FINISHED, UNAVAILABLE, EXPIRED_BEFORE_SEND }
        for (var outcome : Outcome.values()) {
            boolean refused = outcome != Outcome.FINISHED;
            var visible = new AtomicBoolean(true);
            AlphaOverlayChatClient.NotesReader offer = (current, reply) -> reply.accept(
                new AlphaNativeScreen.Description(metadata, "Notes", () -> current.getAsBoolean() && visible.get()));
            var requests = new CopyOnWriteArrayList<JSONObject>();
            var handed = new CopyOnWriteArrayList<String>();
            var channel = newTestChannel("Ordinary", requests);
            var listener = new RecordingListener();
            assertTrue(channel.open(1, "owned-quote", Path.of("/tmp/owned-quote.sock")));
            var owner = new AlphaAgentService.Session(1L, "owner");
            try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, () -> owner)) {
                client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false, turn -> {
                    handed.add(turn.input().optString("text"));
                    if (outcome == Outcome.EXPIRED_BEFORE_SEND) visible.set(false);
                    turn.end(refused ? AlphaCoreScreenTurn.End.UNAVAILABLE : AlphaCoreScreenTurn.End.FINISHED, "Owned");
                }, () -> null);
                client.resetConversationForFork("Earlier");
                client.sendPrompt("Explain", null, true, false, offer, access, List.of(), "Quoted");
                assertTrue(listener.settled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(expected), handed);
                assertEquals(List.of(refused ? "Ordinary" : "Owned"), listener.replies);
                assertFalse(client.draftRoute().forked());
                assertEquals(refused ? 1 : 0, requests.size());
                if (refused) {
                    assertEquals(expected, requests.get(0).getString("text"));
                    assertEquals("Quoted", requests.get(0).getJSONObject("metadata").getString("quote"));
                    assertEquals(visible.get(), requests.get(0).getJSONObject("metadata").has("screen"));
                }
                var next = new CountDownLatch(1);
                listener.nextSettled.set(next);
                client.sendPrompt("Next", null, false, false, null, null);
                assertTrue(next.await(5, TimeUnit.SECONDS));
                assertEquals("Next", requests.get(requests.size() - 1).getString("text"));
                var image = new AlphaOverlayAttachments.AttachmentItem("chosen", "screenshot.jpg", "image/jpeg", "YWJj", true);
                var currentScreen = new JSONObject(metadata.toString()).put("observation", new JSONObject()
                    .put("view", "notes").put("revision", 7).put("sensitive", false));
                currentScreen.getJSONObject("screen").put("layer", "notes-editor").put("revision", 7);
                record Send(String prompt, boolean enabled, boolean current) {}
                for (var send : List.of(new Send("Explain", true, true), new Send("What's on screen?", true, true),
                    new Send("What's on screen?", false, true), new Send("Explain", true, false))) {
                    var done = new CountDownLatch(1);
                    listener.nextSettled.set(done);
                    int before = requests.size();
                    client.sendPrompt(send.prompt(), null, send.enabled(), false, (current, reply) ->
                        reply.accept(new AlphaNativeScreen.Description(currentScreen, "Notes", () -> current.getAsBoolean() && send.current())),
                        access, List.of(image), "Quoted");
                    assertTrue(done.await(5, TimeUnit.SECONDS));
                    assertEquals(before + 1, requests.size());
                    assertEquals(List.of(expected), handed);
                    var sent = requests.get(before);
                    assertEquals("[Replying to]\nQuoted\n[/Replying to]\n\n" + send.prompt(), sent.getString("text"));
                    assertEquals(1, sent.getJSONArray("images").length());
                    assertEquals("YWJj", sent.getJSONArray("images").getJSONObject(0).getString("data"));
                    var context = sent.getJSONObject("metadata");
                    assertEquals("Quoted", context.getString("quote"));
                    if (send.enabled() && send.current()) {
                        assertEquals("notes-editor", context.getJSONObject("screen").getString("layer"));
                        assertEquals(7, context.getJSONObject("observation").getInt("revision"));
                    } else {
                        assertFalse(context.has("screen"));
                        var observation = context.optJSONObject("observation");
                        assertTrue(observation == null || observation.optInt("revision") != 7);
                    }
                }
                assertTrue(listener.errors.isEmpty());
            } finally {
                channel.retire(1);
            }
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/assistant/composer.md, "Story: Write in the conversation showing"
    @Test
    public void ownedCommandsRequireTheirOfferWhileCommandsWithAnImageReachOrdinaryChatOnce() throws Exception {
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Image received", requests);
        var listener = new RecordingListener();
        var image = new AlphaOverlayAttachments.AttachmentItem("chosen", "screenshot.jpg", "image/jpeg", "YWJj", true);
        var clock = new JSONObject("""
            {"observation":{"view":"clock","revision":7,"sensitive":false},
             "screen":{"view":"clock","layer":"clock-timer","revision":7,
                       "controls":[{"role":"button","label":"New timer"}]}}
            """);
        assertTrue(channel.open(1, "image-command", Path.of("/tmp/image-command.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            String type = "Type London into the Search cities field";
            for (var prompt : List.of(type, type + ".", "Please enter London in Search cities field", "Could you type London into the Search cities field",
                "Would you please enter New  York in the Search cities field", "Press New timer")) {
                var admitted = new AtomicBoolean(true);
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, admitted::get, () -> false,
                    turn -> { throw new AssertionError("A retired app cannot receive a control request"); }, () -> null);
                var done = new CountDownLatch(1);
                listener.nextSettled.set(done);
                client.sendPrompt(prompt, null, true, false, (current, reply) -> {
                    admitted.set(false);
                    reply.accept(null);
                }, access);
                assertTrue(done.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("I couldn’t see the active app screen. Reopen Ask Alpha and try again."), listener.replies);
                listener.replies.clear();
                assertTrue(requests.isEmpty());
            }
            record Send(String text, boolean home, boolean enabled) {}
            for (var send : List.of(new Send(type, false, true), new Send("Press New timer", false, true), new Send("Press New timer", false, false),
                new Send("Press Apps list", true, true), new Send("Fill Search apps with Calendar", true, true))) {
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> !send.home(), send::home,
                    turn -> { throw new AssertionError("An image cannot authorize a direct action"); }, () -> null);
                var done = new CountDownLatch(1);
                listener.nextSettled.set(done);
                int before = requests.size();
                client.sendPrompt(send.text(), null, send.enabled(), false, (current, reply) -> reply.accept(send.home()
                    ? null : new AlphaNativeScreen.Description(clock, "Timers", current)), access, List.of(image), "");
                assertTrue(done.await(5, TimeUnit.SECONDS));
                assertEquals(before + 1, requests.size());
                assertEquals(List.of("Image received"), listener.replies);
                listener.replies.clear();
                var sent = requests.get(before);
                assertEquals(send.text(), sent.getString("text"));
                assertEquals(1, sent.getJSONArray("images").length());
                assertEquals("YWJj", sent.getJSONArray("images").getJSONObject(0).getString("data"));
                var metadata = sent.optJSONObject("metadata");
                if (!send.home() && send.enabled()) {
                    assertNotNull(metadata);
                    assertEquals("clock-timer", metadata.getJSONObject("screen").getString("layer"));
                } else assertTrue(metadata == null || !metadata.has("screen"));
            }
            assertTrue(listener.errors.isEmpty());
            assertTrue(listener.leases.isEmpty());
        } finally {
            channel.retire(1);
        }
    }

    // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
    @Test
    public void lostOwnedScreenReceiptKeepsSettledWordsWithoutResendingOrOfferingReplay() throws Exception {
        var metadata = new JSONObject().put("screen", new JSONObject().put("view", "notes")
            .put("controls", new JSONArray().put(new JSONObject().put("role", "button").put("label", "Edit"))));
        AlphaOverlayChatClient.NotesReader offer = (current, reply) -> reply.accept(
            new AlphaNativeScreen.Description(metadata, "Notes", current));
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Unexpected replay", requests);
        var listener = new RecordingListener();
        assertTrue(channel.open(1, "owned-lost", Path.of("/tmp/owned-lost.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            for (String lost : List.of("deadline", "unavailable", "exception", "press", "noPreview", "applied", "refused")) {
                var settled = new CountDownLatch(1);
                listener.nextSettled.set(settled);
                var preview = new JSONObject().put("kind", "preview").put("text", "Settled.");
                var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false, turn -> {
                    if (!lost.equals("noPreview")) turn.reply(preview);
                    switch (lost) {
                        case "deadline" -> org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(turn.remainingMillis() + 1));
                        case "unavailable" -> turn.end(AlphaCoreScreenTurn.End.UNAVAILABLE, "");
                        case "press", "noPreview", "applied", "refused" -> {
                            assertTrue(turn.beginAction());
                            assertFalse(turn.beginAction());
                            if (lost.equals("applied") || lost.equals("refused")) turn.settleAction(lost.equals("applied"));
                            if (lost.equals("noPreview")) turn.end(AlphaCoreScreenTurn.End.UNAVAILABLE, "");
                            else org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(turn.remainingMillis() + 1));
                        }
                        default -> throw new IllegalStateException("lost bridge");
                    }
                }, () -> null);
                client.sendPrompt("Check my note", null, true, false, offer, access);
                assertTrue(settled.await(5, TimeUnit.SECONDS));
                String expected = switch (lost) {
                    case "press" -> "Settled.\n\nI couldn’t confirm that action. Check the app before trying again.";
                    case "noPreview" -> "I couldn’t confirm that action. Check the app before trying again.";
                    case "applied" -> "Settled.\n\nDone · reply cut off";
                    case "refused" -> "Alpha couldn’t start that action.";
                    default -> "Settled.\n\nAlpha couldn’t confirm the result. Check the conversation before sending again.";
                };
                assertEquals(List.of(new AlphaOverlayChatClient.TurnError(expected, false, AlphaOverlayChatClient.ErrorAction.NONE)), listener.failures);
                listener.failures.clear();
                assertTrue(listener.replies.isEmpty());
                assertTrue(requests.isEmpty());
            }
        } finally {
            channel.retire(1);
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    // spec/app/assistant/index.md, "A restart or a reload ends the turn in flight as losing the agent does, and posts nothing again"
    // spec/app/assistant/index.md, "Story: Stop a reply"
    @Test
    public void replacedScreenTurnsCannotFinishOrFailTheNextPrompt() throws Exception {
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Fresh answer", requests);
        var listener = new RecordingListener();
        var metadata = new JSONObject().put("screen", new JSONObject().put("view", "notes")
            .put("controls", new JSONArray().put(new JSONObject().put("role", "button").put("label", "Edit"))));
        AlphaOverlayChatClient.NotesReader offer = (current, reply) -> reply.accept(
            new AlphaNativeScreen.Description(metadata, "Notes", current));
        assertTrue(channel.open(1, "first", Path.of("/tmp/first.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            var started = new CompletableFuture<AlphaCoreScreenTurn>();
            var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false,
                started::complete, () -> null);
            var delayed = new CompletableFuture<Consumer<AlphaNativeScreen.Description>>();
            client.sendPrompt("Describe the screen", null, true, false, (current, reply) -> delayed.complete(reply), access);
            var lateReply = delayed.get(5, TimeUnit.SECONDS);
            client.sendPrompt("Edit the note", null, true, false, offer, access);
            var previous = started.get(5, TimeUnit.SECONDS);
            lateReply.accept(new AlphaNativeScreen.Description(metadata, "Previous note", () -> true));
            assertTrue(previous.current());
            client.sendPrompt("Tell me a story", null, false, false, null, null);
            assertFalse(previous.current());
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));
            assertTrue(listener.errors.isEmpty());
            assertEquals(List.of("Fresh answer"), listener.replies);
            assertEquals(1, requests.size());

            var restarted = new CountDownLatch(1);
            listener.nextSettled.set(restarted);
            var replacing = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false, turn -> {
                channel.retire(1);
                channel.open(2, "second", Path.of("/tmp/second.sock"));
                turn.end(AlphaCoreScreenTurn.End.FINISHED, "Old answer");
            }, () -> null);
            client.sendPrompt("Edit the note again", null, true, false, offer, replacing);
            assertTrue(restarted.await(5, TimeUnit.SECONDS));
            assertEquals(2L, channel.policy().servingEpoch());
            assertEquals(List.of("Fresh answer"), listener.replies);
            assertEquals(1, listener.errors.size());
            assertEquals(1, requests.size());

            var afterPress = new CountDownLatch(1);
            listener.nextSettled.set(afterPress);
            var preview = new JSONObject().put("kind", "preview").put("text", "Previous account");
            var dispatched = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false, turn -> {
                turn.reply(preview);
                assertTrue(turn.beginAction());
                channel.retire(2);
                channel.open(3, "third", Path.of("/tmp/third.sock"));
                turn.end(AlphaCoreScreenTurn.End.UNAVAILABLE, "");
            }, () -> null);
            client.sendPrompt("Press Edit", null, true, false, offer, dispatched);
            assertTrue(afterPress.await(5, TimeUnit.SECONDS));
            assertEquals(3L, channel.policy().servingEpoch());
            assertEquals(List.of("Fresh answer"), listener.replies);
            assertEquals(2, listener.errors.size());
            assertEquals("I couldn’t confirm that action. Check the app before trying again.", listener.errors.get(1));
            assertEquals(1, requests.size());
        } finally {
            channel.retire(channel.policy().servingEpoch());
        }
    }

    // spec/app/assistant/index.md, "A restart or a reload ends the turn in flight as losing the agent does, and posts nothing again"
    @Test
    public void replacementAfterChoosingAConversationRequiresANewPrompt() throws Exception {
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var channel = newTestChannel("Ready again", requests);
        var listener = new RecordingListener();
        assertTrue(channel.open(1L, "first", Path.of("/tmp/first.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            client.setAskBeforeActingSupplierForTest(() -> {
                if (channel.retire(1L)) channel.open(2L, "second", Path.of("/tmp/second.sock"));
                return false;
            });
            client.sendPrompt("For the first account", null, false, false, null, null);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));
            assertEquals(2L, channel.policy().servingEpoch());
            assertEquals(1, listener.errors.size());
            assertTrue(requests.isEmpty());
            var second = new CountDownLatch(1);
            listener.nextSettled.set(second);
            client.sendPrompt("For the second account", null, false, false, null, null);
            assertTrue(second.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("Ready again"), listener.replies);
            assertEquals(1, requests.size());
            assertEquals("For the second account", requests.get(0).getString("text"));
        } finally {
            channel.retire(2L);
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

            client.startNewConversation();
            client.sendPrompt("Ping after restart", null, false, false, null, null);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));

            assertEquals(List.of(AlphaOverlayChatClient.AGENT_STARTING_UP), listener.errors);
            assertTrue(listener.replies.isEmpty());
            assertEquals(1, attempt.get());
        }
    }

    @Test
    public void cancelDuringReadinessWaitAbortsImmediatelyWithoutBlockingNextTurn() throws Exception {
        var requests = new CopyOnWriteArrayList<JSONObject>();
        AgentChannel channel = newTestChannel("Second turn succeeded.", requests);
        RecordingListener listener = new RecordingListener();
        CountDownLatch released = new CountDownLatch(1);

        try (AlphaOverlayChatClient client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(
                () -> channel,
                () -> {},
                cb -> released::countDown,
                10_000L,
                10_000L // A polling wake-up must not satisfy the two-second cancellation deadline.
            );

            client.sendPrompt("First prompt while booting", null, false, false, null, null);
            AlphaOverlayChatClientTestWait.untilCancellable(client, System.nanoTime() + TimeUnit.SECONDS.toNanos(5));
            client.cancelActiveTurn();

            assertTrue(channel.open(1L, "fast-token", Path.of("/tmp/fast.sock")));
            CountDownLatch secondDone = new CountDownLatch(1);
            listener.nextSettled.set(secondDone);
            long started = System.nanoTime();
            client.sendPrompt("Second prompt", null, false, false, null, null);
            assertTrue("second turn blocked after cancellation", secondDone.await(2, TimeUnit.SECONDS));
            assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(2));

            assertEquals("cancelled turn left a readiness subscription", 0L, released.getCount());
            assertEquals(1, requests.size());
            assertEquals("Second prompt", requests.get(0).getString("text"));
            assertEquals(List.of("Second turn succeeded."), listener.replies);
            assertTrue(listener.errors.isEmpty());
        } finally {
            channel.retire(1L);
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
    public void queryAskBeforeActingEnabledReadsCoresAskFirstChoice() {
        String key = AlphaIpcContract.KEY_PREFERENCES;
        AlphaPreferencesProvider.removeForCore(app, key);
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "{\"askFirst\":false,\"images\":true,\"shares\":[]}"));
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "{\"askFirst\":true,\"images\":false,\"shares\":[]}"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "{\"images\":true}"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "[false]"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "{askFirst"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, key));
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

            client.startNewConversation();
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
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            assertNotNull(secondMeta);
            var first = java.util.UUID.fromString(firstMeta.getString("driveReviewTurn"));
            var second = java.util.UUID.fromString(secondMeta.getString("driveReviewTurn"));
            assertEquals(4, first.version());
            assertEquals(4, second.version());
            assertFalse(first.equals(second));
        } else {
            assertFalse(firstMeta.has("driveReviewTurn"));
            assertFalse(secondMeta != null && secondMeta.has("driveReviewTurn"));
        }
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test public void freshCoreScreenEnrollsOnceBeforeHandoffWithOrdinaryCapabilities() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var requests = new CopyOnWriteArrayList<JSONObject>();
        var registrations = new CopyOnWriteArrayList<String>();
        var channel = newTestChannel("Ordinary", requests, registrations);
        var listener = new RecordingListener();
        var metadata = new JSONObject().put("screen", new JSONObject().put("view", "notes")
            .put("controls", new JSONArray().put(new JSONObject().put("role", "button").put("label", "Edit"))));
        AlphaOverlayChatClient.NotesReader offer = (current, reply) -> reply.accept(
            new AlphaNativeScreen.Description(metadata, "Notes", current));
        assertTrue(channel.open(1, "fresh-screen", Path.of("/tmp/owned-first.sock")));
        try (var client = new AlphaOverlayChatClient(app, listener)) {
            client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
            var device = new AlphaHeadlessDeviceActionClient(slot -> "a".repeat(64), query -> null,
                new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                    @Override public boolean isAppInstalled(String app) { return "notes".equals(app); }
                    @Override public boolean supportsSystemControls() { return true; }
                    @Override public boolean openComposeDraft(String number, String name, String text) { return false; }
                }, java.util.concurrent.Executors.newSingleThreadExecutor());
            client.setDeviceActionClientForTest(device);
            var visits = new AtomicInteger();
            var access = new AlphaOverlayChatClient.CoreScreenAccess(() -> true, () -> true, () -> false, turn -> {
                assertEquals(List.of("[\"notes.organize.v1\",\"system.controls.v1\",\"screen.control.v1\"]"), registrations);
                assertTrue(turn.admitsAgentRoute("/api/client-devices/context"));
                assertFalse(turn.admitsAgentRoute("/api/client-devices/register"));
                assertFalse(turn.admitsAgentRoute("/api/client-devices/revoke"));
                visits.incrementAndGet();
                turn.end(AlphaCoreScreenTurn.End.FINISHED, "Owned");
            }, () -> null);
            client.sendPrompt("Explain", null, true, false, offer, access);
            assertTrue(listener.settled.await(5, TimeUnit.SECONDS));
            assertEquals(1, visits.get());
            assertTrue(requests.isEmpty());
            var next = new CountDownLatch(1);
            listener.nextSettled.set(next);
            client.sendPrompt("Next", null, false, false, null, null);
            assertTrue(next.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("Owned", "Ordinary"), listener.replies);
            assertEquals(1, registrations.size());
            assertEquals(1, requests.size());
            assertEquals("notes.organize.v1,system.controls.v1",
                device.prepareTurnHeaders(channel).get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
        } finally {
            channel.retire(1);
        }
    }

    @Implements(AudioManager.class)
    public static class AlarmVolume {
        int level = 6;
        int max = 10;
        int minimum;
        int writes;
        int expectedStream = AudioManager.STREAM_ALARM;
        int ringer = AudioManager.RINGER_MODE_NORMAL;
        boolean zeroMutes = true;

        @Implementation protected int getStreamMaxVolume(int stream) { return max; }
        @Implementation protected int getStreamMinVolume(int stream) { return 0; }
        @Implementation protected int getStreamVolume(int stream) { return level; }
        @Implementation protected int getRingerMode() { return ringer; }
        @Implementation protected void setRingerMode(int mode) { ringer = mode; }
        @Implementation protected boolean isStreamMute(int stream) {
            return stream == AudioManager.STREAM_RING ? ringer == AudioManager.RINGER_MODE_SILENT : zeroMutes && level == 0;
        }
        @Implementation(minSdk = 33)
        protected List<AudioDeviceInfo> getAudioDevicesForAttributes(AudioAttributes attributes) { return List.of(); }
        @Implementation protected void adjustStreamVolume(int stream, int adjustment, int flags) {
            assertEquals(AudioManager.STREAM_ALARM, stream);
            assertEquals(AudioManager.ADJUST_MUTE, adjustment);
        }
        @Implementation protected void setStreamVolume(int stream, int requested, int flags) {
            assertEquals(expectedStream, stream);
            writes++;
            level = Math.max(minimum, requested);
        }
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test
    @Config(shadows = AlarmVolume.class)
    public void anUnconfirmedMuteKeepsTheLastConfirmedVolumeForRestoration() {
        AlarmVolume audio = Shadow.extract(app.getSystemService(Context.AUDIO_SERVICE));
        var mute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "mute", null);
        var unmute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "unmute", null);
        assertTrue(AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, mute).muted());
        audio.level = 4;
        audio.minimum = 1;
        var clamped = AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, mute);
        assertEquals(new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, "alarm", 10, false), clamped);
        assertEquals(2, audio.writes);
        audio.minimum = 0;
        audio.level = 0;
        var restored = AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, unmute);
        assertEquals(new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, "alarm", 60, false), restored);
        assertEquals(3, audio.writes);
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test
    @Config(shadows = AlarmVolume.class)
    public void volumeStepsAndDefaultRestorationUseTheSelectedStreamsOwnRange() {
        AlarmVolume audio = Shadow.extract(app.getSystemService(Context.AUDIO_SERVICE));
        audio.level = 0;
        audio.max = 25;
        var unmute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "unmute", null);
        assertEquals(52, AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, unmute).percent());
        assertEquals(13, audio.level);
        audio.max = 13;
        var down = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "down", null);
        var up = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "up", null);
        AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, down);
        assertEquals(12, audio.level);
        AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, up);
        assertEquals(13, audio.level);
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test
    @Config(shadows = AlarmVolume.class)
    public void zeroAlarmIndexWithoutConfirmedSilenceDoesNotReplaceTheKeptLevel() {
        AlarmVolume audio = Shadow.extract(app.getSystemService(Context.AUDIO_SERVICE));
        var mute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "mute", null);
        assertTrue(AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, mute).muted());
        audio.level = 4;
        audio.zeroMutes = false;
        assertEquals(new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, "alarm", 40, false),
            AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, mute));
        assertEquals(4, audio.level);
        audio.level = 0;
        audio.zeroMutes = true;
        var unmute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "unmute", null);
        assertEquals(60, AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, unmute).percent());
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test
    @Config(shadows = AlarmVolume.class)
    public void ringerMuteUsesSilentModeAndUnmuteReturnsToNormal() {
        AlarmVolume audio = Shadow.extract(app.getSystemService(Context.AUDIO_SERVICE));
        audio.expectedStream = AudioManager.STREAM_RING;
        var mute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("ring", "mute", null);
        var unmute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("ring", "unmute", null);
        assertTrue(AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, mute).muted());
        assertEquals(AudioManager.RINGER_MODE_SILENT, audio.ringer);
        assertEquals(0, audio.writes);
        assertEquals(new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, "ring", 60, false),
            AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, unmute));
        assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.ringer);
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test
    @Config(shadows = AlarmVolume.class)
    public void percentageRoundsExactHalfLevelsUp() {
        AlarmVolume audio = Shadow.extract(app.getSystemService(Context.AUDIO_SERVICE));
        audio.max = 50;
        var request = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", null, 53);
        assertEquals(54, AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, request).percent());
        assertEquals(27, audio.level);
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test
    @Config(shadows = AlarmVolume.class)
    public void unmuteLeavesAnAlreadyAudibleVolumeAlone() {
        AlarmVolume audio = Shadow.extract(app.getSystemService(Context.AUDIO_SERVICE));
        var unmute = new AlphaHeadlessDeviceActionClient.SystemVolumeOperation("alarm", "unmute", null);
        var result = AlphaHeadlessDeviceActionClient.applyAndroidSystemVolume(app, unmute);
        assertEquals(new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, "alarm", 60, false), result);
        assertEquals(0, audio.writes);
    }

    // spec/app/settings/facts.md, "Story: Ask Alpha to change a volume"
    @Test public void systemOnlyTurnNeedsTheSameUnlockedOwnerAndHonorsReviewWithoutFiles() throws Exception {
        org.junit.Assume.assumeTrue(BuildConfig.ALPHA_CORE_HEADLESS);
        var lock = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.KeyguardManager.class));
        for (String scenario : List.of("direct", "ask-first", "sensitive", "owner", "restart", "lock")) {
            var session = new AtomicReference<>(new AlphaAgentService.Session(1, "owner"));
            var events = new CopyOnWriteArrayList<String>();
            var polled = new CountDownLatch(1);
            var channel = newTestChannel("Turning it down", new ArrayList<>(), new ArrayList<>(), polled);
            assertTrue(channel.open(1, "system-only", Path.of("/tmp/system-only.sock")));
            var listener = new RecordingListener() {
                @Override public void onAssistantDone(String text, boolean spoken) {
                    switch (scenario) {
                        case "owner" -> session.set(new AlphaAgentService.Session(1, "other"));
                        case "restart" -> session.set(new AlphaAgentService.Session(2, "owner"));
                        case "lock" -> lock.setIsDeviceLocked(true);
                    }
                    super.onAssistantDone(text, spoken);
                }
                @Override public void onProposalReview(String title, String detail, String approve, String cancel,
                    java.util.function.Consumer<Boolean> choose) {
                    events.add("review");
                    choose.accept(true);
                }
            };
            var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
            try (var client = new AlphaOverlayChatClient(app, listener, null, null, null, session::get)) {
                client.configureAgentForTest(() -> channel, () -> {}, cb -> () -> {}, 2_000L, 20L);
                boolean ask = scenario.equals("ask-first");
                client.setAskBeforeActingSupplierForTest(() -> ask);
                var device = new AlphaHeadlessDeviceActionClient(slot -> "a".repeat(64), query -> null,
                    new AlphaHeadlessDeviceActionClient.DeviceActionExecutor() {
                        @Override public boolean isAppInstalled(String name) { return false; }
                        @Override public boolean supportsSystemControls() { return true; }
                        @Override public boolean openComposeDraft(String number, String name, String text) { return false; }
                        @Override public AlphaHeadlessDeviceActionClient.SystemVolumeResult applySystemVolume(
                            AlphaHeadlessDeviceActionClient.SystemVolumeOperation op) {
                            events.add(op.stream() + "-" + op.change());
                            return new AlphaHeadlessDeviceActionClient.SystemVolumeResult(true, op.stream(), 30, false);
                        }
                    }, executor, () -> ask);
                client.setDeviceActionClientForTest(device);
                var screen = new AlphaOverlayChatClient.ScreenSnapshot("viewer", "Viewer", null,
                    scenario.equals("sensitive"), false, "", 0);
                client.sendPrompt("Lower media volume", screen, false, false, null, null);
                assertTrue(scenario, polled.await(5, TimeUnit.SECONDS));
                var afterPoll = executor.submit(() -> executor.submit(() -> List.copyOf(events)));
                var observed = afterPoll.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
                assertEquals("system.controls.v1", device.prepareTurnHeaders(channel)
                    .get(AlphaHeadlessDeviceActionClient.HEADER_DEVICE_CAPABILITIES));
                assertEquals(scenario, switch (scenario) {
                    case "direct" -> List.of("media-down");
                    case "ask-first" -> List.of("review", "media-down");
                    default -> List.of();
                }, observed);
            } finally {
                executor.shutdownNow();
                lock.setIsDeviceLocked(false);
                channel.retire(1);
            }
        }
    }

    private static AgentChannel newTestChannel(String replyText) {
        return newTestChannel(replyText, new ArrayList<>());
    }

    static AgentChannel newTestChannel(String replyText, List<JSONObject> requests) {
        return newTestChannel(replyText, requests, null);
    }

    private static AgentChannel newTestChannel(String replyText, List<JSONObject> requests, List<String> registrations) {
        return newTestChannel(replyText, requests, registrations, null);
    }

    private static AgentChannel newTestChannel(String replyText, List<JSONObject> requests, List<String> registrations,
        CountDownLatch volumePoll) {
        return newTestChannel(replyText, requests, registrations, volumePoll, new AgentStatus(200, "{\"serverInstanceId\":\"test-agent\"}"));
    }

    private record AgentStatus(int code, String body) {}

    private static AgentChannel newTestChannel(String replyText, List<JSONObject> requests, List<String> registrations,
        CountDownLatch volumePoll, AgentStatus status) {
        ChannelPolicy policy = new ChannelPolicy();
        assertTrue(policy.loadRouteTable(
            ChannelPolicy.CallerKind.RENDERER,
            "[{\"method\":\"GET\",\"path\":\"/api/status\",\"stream\":false},"
                + (registrations == null ? "" :
                    "{\"method\":\"GET\",\"path\":\"/api/client-devices/capabilities\",\"stream\":false},"
                    + "{\"method\":\"GET\",\"path\":\"/api/client-devices/context\",\"stream\":false},"
                    + "{\"method\":\"POST\",\"path\":\"/api/client-devices/register\",\"stream\":false},")
                + (volumePoll == null ? "" :
                    "{\"method\":\"GET\",\"path\":\"/api/client-devices/proposals\",\"stream\":false},"
                    + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/control/decision\",\"stream\":false},"
                    + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/control/claim\",\"stream\":false},"
                    + "{\"method\":\"POST\",\"path\":\"/api/client-devices/proposals/control/receipt\",\"stream\":false},")
                + "{\"method\":\"POST\",\"path\":\"/api/conversations\",\"stream\":false},"
                + "{\"method\":\"GET\",\"path\":\"/api/conversations\",\"stream\":false},"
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
                    if (registrations != null && reqPath.startsWith("/api/client-devices/")) {
                        JSONObject result = new JSONObject().put("status", 200);
                        switch (reqPath) {
                            case "/api/client-devices/capabilities" -> result.put("body", """
                                {"agentId":"agent","identityId":"owner","deviceActions":{"protocol":1,"capabilities":[
                                "screen.control.v1","system.controls.v1","notes.organize.v1","sms.send.v1"]}}
                                """);
                            case "/api/client-devices/context" -> result.put("status", 401).put("body", "{}");
                            case "/api/client-devices/register" -> {
                                String encoded = req.getJSONObject("payload").getString("bodyBase64");
                                var sent = new JSONObject(new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
                                registrations.add(sent.getJSONArray("capabilities").toString());
                                result.put("body", "{\"installationId\":\"agent\",\"enrollmentId\":\"registered\"}");
                            }
                            case "/api/client-devices/proposals" -> {
                                result.put("body", """
                                    {"proposals":[{"id":"control","digest":"%s","state":"pending","expiresAt":"%s",
                                      "payload":{"action":"device_action","version":1,"installationId":"agent",
                                        "enrollmentId":"registered","requestMessageId":"request",
                                        "operation":{"type":"system_volume","stream":"media","change":"down"}}}]}
                                    """.formatted("d".repeat(64), java.time.Instant.now().plusSeconds(60)));
                                volumePoll.countDown();
                            }
                            case "/api/client-devices/proposals/control/claim" -> result.put("body", "{\"attemptId\":\"attempt\"}");
                            case "/api/client-devices/proposals/control/decision", "/api/client-devices/proposals/control/receipt" ->
                                result.put("body", "{}");
                            default -> throw new IOException("Unexpected device request");
                        }
                        String frame = new JSONObject().put("id", id).put("ok", true).put("result", result) + "\n";
                        return new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8));
                    }
                    if ("/api/conversations".equals(reqPath) || "/api/status".equals(reqPath)) {
                        boolean checkingStatus = "/api/status".equals(reqPath);
                        String body = checkingStatus ? status.body()
                            : "GET".equals(req.getJSONObject("payload").getString("method")) ? "{\"conversations\":[]}"
                            : "{\"conversation\":{\"id\":\"conv-boot\",\"roomId\":\"room-boot\"}}";
                        JSONObject result = new JSONObject()
                            .put("status", checkingStatus ? status.code() : 200)
                            .put("bodyBase64", Base64.getEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)));
                        String frame = new JSONObject()
                            .put("id", id)
                            .put("ok", true)
                            .put("result", result)
                            + "\n";
                        return new ByteArrayInputStream(frame.getBytes(StandardCharsets.UTF_8));
                    }
                    String body = req.getJSONObject("payload").getString("bodyBase64");
                    requests.add(new JSONObject(new String(Base64.getDecoder().decode(body), StandardCharsets.UTF_8)));
                    var terminal = new JSONObject().put("type", "done").put("fullText", replyText);
                    if (volumePoll != null) terminal.put("userMessageId", "request").put("actionResults", new JSONArray("""
                        [{"action":"PROPOSE_DEVICE_ACTION","data":{"proposalId":"control","state":"pending",
                          "executed":false,"approvalRequired":false,"directRequest":true,"awaitingDeviceExecution":true}}]
                        """));
                    String sse = "data: " + terminal + "\n\n";
                    String frames = new JSONObject().put("id", id).put("stream", "response").put("status", 200)
                        .put("headers", new JSONObject().put("content-type", "text/event-stream")) + "\n"
                        + new JSONObject().put("id", id).put("stream", "chunk")
                            .put("dataBase64", Base64.getEncoder().encodeToString(sse.getBytes(StandardCharsets.UTF_8))) + "\n"
                        + new JSONObject().put("id", id).put("stream", "complete") + "\n";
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
