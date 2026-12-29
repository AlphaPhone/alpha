package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;
import static org.robolectric.util.ReflectionHelpers.callConstructor;
import static org.robolectric.util.ReflectionHelpers.callInstanceMethod;
import static org.robolectric.util.ReflectionHelpers.getField;
import static org.robolectric.util.ReflectionHelpers.setField;

import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.control.AlphaAccessibilityService;
import ai.alphacompute.control.AlphaControlPolicy;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public final class AlphaOverlayBrowserAndBridgeTest {
    private static final String NATIVE_BROWSER_PKG = "ai.alphacompute.native.browser";

    private static final AlphaOverlayChatClient.Listener NOOP_LISTENER = new AlphaOverlayChatClient.Listener() {
        @Override public void onAssistantDelta(String accumulatedText) {}
        @Override public void onAssistantDone(String finalText, boolean spoken) {}
        @Override public void onAssistantError(String message) {}
        @Override public void onVoiceState(boolean listening, String statusText) {}
        @Override public void onLeaseRequested(String packageName, String appLabel) {}
        @Override public void onControlState(boolean active, String packageName, String label, int usedOps, int maxOps) {}
    };

    @Test public void canonicalHttpsBrowserPageUrlMatchesWhatwgStrictContract() {
        assertEquals("https://example.com/", AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("https://Example.COM:443"));
        assertEquals("https://example.com/", AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("https://example.com#section"));
        assertEquals("https://example.com:8443/tacos?spicy=1", AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("https://EXAMPLE.COM:8443/tacos?spicy=1#top"));
        assertNull(AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("http://example.com/"));
        assertNull(AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("https://user:pass@example.com/"));
        assertNull(AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("javascript:alert(1)"));
        assertNull(AlphaOverlayChatClient.canonicalHttpsBrowserPageUrl("about:blank"));
    }

    @Test public void applyActiveContextAndTurnPayloadEmitSchemaExactBrowserPageAndObservation() throws Exception {
        JSONObject activeContext = new JSONObject()
            .put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser")
            .put("route", "/browser")
            .put("sensitive", false)
            .put("browserPublication", 1L).put("updatedAtMs", 1_765_300_000_000L)
            .put("snapshot", new JSONObject()
                .put("summary", "Carne Asada Tacos Recipe")
                .put("screen", "page").put("focusedEntityId", "tab-7")
                .put("sensitive", false)
                .put("meta", new JSONObject()
                    .put("host", "recipes.example.com")
                    .put("url", "https://recipes.example.com/tacos")
                    .put("private", "false"))
                .put("browserPage", new JSONObject()
                    .put("tabId", "tab-7")
                    .put("revision", "3")
                    .put("url", "https://recipes.example.com/tacos#ingredients")
                    .put("title", "Carne Asada Tacos Recipe")
                    .put("text", "Ingredients: flank steak, limes, cilantro, warm corn tortillas.")
                    .put("truncated", false)
                    .put("capturedAt", 1_765_300_000_123L)));

        AlphaOverlayChatClient.ScreenSnapshot snapshot = AlphaOverlayChatClient.applyActiveContext(
            new AlphaOverlayChatClient.ScreenSnapshot("", "", null, false, false, "", 0),
            activeContext.toString()
        );
        assertTrue(snapshot.canShare());
        assertEquals(NATIVE_BROWSER_PKG, snapshot.packageName);
        assertTrue(snapshot.ownedDirectActionApp);
        assertNotNull(snapshot.browserPage);
        assertEquals("tab-7", snapshot.browserPage.tabId());
        assertEquals("3", snapshot.browserPage.revision());

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(RuntimeEnvironment.getApplication(), NOOP_LISTENER);
        try {
            JSONObject payload = client.existingTurnPayload("Summarize this page", snapshot, true);
            assertNotNull(payload);
            JSONObject meta = payload.getJSONObject("metadata");
            JSONObject obs = meta.getJSONObject("observation");
            assertEquals("browser", obs.getString("view"));
            assertEquals(3, obs.getInt("revision"));
            assertFalse(obs.getBoolean("sensitive"));
            JSONObject selected = obs.getJSONObject("selectedObject");
            assertEquals("browser-tab", selected.getString("kind"));
            assertEquals("tab-7", selected.getString("id"));
            assertEquals("3", selected.getString("revision"));

            JSONObject bp = meta.getJSONObject("browserPage");
            assertEquals(Set.of("tabId", "revision", "url", "title", "capturedAt", "text", "truncated"), keysOf(bp));
            assertEquals("tab-7", bp.getString("tabId"));
            assertEquals("3", bp.getString("revision"));
            assertEquals("https://recipes.example.com/tacos", bp.getString("url"));
            assertEquals("Carne Asada Tacos Recipe", bp.getString("title"));
            assertEquals(1_765_300_000_123L, bp.getLong("capturedAt"));
            assertEquals("Ingredients: flank steak, limes, cilantro, warm corn tortillas.", bp.getString("text"));
            assertFalse(bp.getBoolean("truncated"));

            String payloadText = payload.getString("text");
            assertTrue(payloadText.contains("[Screen context]"));
            assertTrue(payloadText.contains("https://recipes.example.com/tacos"));
            assertTrue(payloadText.contains("Page text: Ingredients: flank steak"));

            JSONObject crossAppPayload = client.existingTurnPayload("Open Maps and search coffee near me", snapshot, true);
            assertNotNull(crossAppPayload);
            String crossAppText = crossAppPayload.getString("text");
            assertEquals("Open Maps and search coffee near me", crossAppText);
            assertFalse(crossAppText.contains("[Screen context]"));
            assertFalse(crossAppText.contains("Page text:"));
            assertFalse(crossAppText.contains("Ingredients: flank steak"));
            JSONObject crossAppMeta = crossAppPayload.getJSONObject("metadata");
            assertEquals(NATIVE_BROWSER_PKG, crossAppMeta.getJSONObject("overlayContext").getString("packageName"));
            assertEquals("browser", crossAppMeta.getJSONObject("observation").getString("view"));
            assertEquals(
                "Ingredients: flank steak, limes, cilantro, warm corn tortillas.",
                crossAppMeta.getJSONObject("browserPage").getString("text")
            );
        } finally {
            client.close();
        }
    }

    @Test public void privateBrowserTabRedactsAllBrowserPageAndScreenContextFields() throws Exception {
        JSONObject privateContext = new JSONObject()
            .put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser")
            .put("route", "/browser/private")
            .put("sensitive", true)
            .put("snapshot", new JSONObject()
                .put("summary", "")
                .put("sensitive", true)
                .put("meta", new JSONObject()
                    .put("private", "true")
                    .put("tabCount", "1")));

        AlphaOverlayChatClient.ScreenSnapshot base = AlphaOverlayChatClient.snapshotFromObservation(
            NATIVE_BROWSER_PKG,
            "Browser",
            "BrowserActivity",
            AlphaControlPolicy.ScreenProtection.ScreenClear,
            "https://bank.example.com/secret",
            List.of(node("Account balance $99,999")),
            privateContext.toString()
        );
        assertTrue(base.protectedScreen);
        assertFalse(base.canShare());
        assertNull(base.webUri);
        assertNull(base.browserPage);
        assertEquals("", base.summary);

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(RuntimeEnvironment.getApplication(), NOOP_LISTENER);
        try {
            JSONObject payload = client.existingTurnPayload("What is on this page?", base, true);
            assertEquals("What is on this page?", payload.getString("text"));
            JSONObject meta = payload.optJSONObject("metadata");
            assertTrue(meta == null || (!meta.has("browserPage") && !meta.has("observation") && !meta.has("overlayContext")));
        } finally {
            client.close();
        }
    }

    @Test public void nativeBrowserNeverReconstructsAWithheldPageFromAccessibilityOrFallbackMetadata() throws Exception {
        var staleMeta = new JSONObject()
            .put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser")
            .put("route", "/browser/tab/1")
            .put("snapshot", new JSONObject()
                .put("summary", "private title")
                .put("meta", new JSONObject().put("url", "https://example.com/secret").put("host", "example.com")));
        var badPage = new JSONObject().put("tabId", "one").put("revision", "3")
            .put("url", "http://example.com/").put("text", "private text").put("capturedAt", 20L);
        String old = staleMeta.toString();
        staleMeta.getJSONObject("snapshot").put("browserPage", badPage);
        try (var client = new AlphaOverlayChatClient(RuntimeEnvironment.getApplication(), NOOP_LISTENER)) {
            for (String raw : new String[]{null, "", "invalid", "{}", old, staleMeta.toString()}) {
                var screen = AlphaOverlayChatClient.snapshotFromObservation(
                    NATIVE_BROWSER_PKG, "Browser", "BrowserActivity", AlphaControlPolicy.ScreenProtection.ScreenClear,
                    "https://example.com/secret", List.of(node("private text")), raw);
                assertFalse(screen.canShare());
                assertTrue(screen.protectedScreen);
                assertNull(screen.webUri);
                assertNull(screen.browserPage);
                assertEquals("", screen.visibleText);
                assertEquals("", screen.summary);
                assertFalse(AlphaOverlayChatClient.shouldAttachScreenVisual("Read this page", screen));
                JSONObject payload = client.existingTurnPayload("Open Maps", screen, true);
                assertFalse(payload.has("metadata"));
                assertEquals("Open Maps", payload.getString("text"));
            }
        }
    }

    @Test public void approvedBrowserPageNeverMergesStaleFieldsAndExpiresOnNavigationOrRevocation() throws Exception {
        var page = new JSONObject().put("tabId", "one").put("revision", "3")
            .put("url", "https://example.com/docs?token=private").put("title", "private title")
            .put("text", "").put("capturedAt", 20L);
        var context = new JSONObject().put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser").put("route", "/browser/tab/one").put("sensitive", false).put("browserPublication", 23L)
            .put("snapshot", new JSONObject().put("browserPage", page).put("screen", "page").put("focusedEntityId", "one").put("summary", "private summary"));
        var screen = AlphaOverlayChatClient.snapshotFromObservation(
            NATIVE_BROWSER_PKG, "Browser", "BrowserActivity", AlphaControlPolicy.ScreenProtection.ScreenClear,
            "https://example.com/private", List.of(node("private text")), context.toString());
        assertTrue(screen.canShare());
        assertTrue(AlphaOverlayChatClient.sameBrowserPage(screen, context.toString()));
        var reapproved = new JSONObject(context.toString()).put("browserPublication", 24L);
        assertFalse(AlphaOverlayChatClient.sameBrowserPage(screen, reapproved.toString()));
        reapproved.remove("browserPublication");
        assertFalse(AlphaOverlayChatClient.sameBrowserPage(screen, reapproved.toString()));
        assertEquals("https://example.com/docs", screen.webUri);
        assertEquals("", screen.visibleText);
        try (var client = new AlphaOverlayChatClient(RuntimeEnvironment.getApplication(), NOOP_LISTENER)) {
            JSONObject payload = client.existingTurnPayload("Open Maps", screen, true);
            assertFalse(payload.toString().contains("private"));
            assertFalse(payload.toString().contains("browserPublication"));
            assertEquals("", payload.getJSONObject("metadata").getJSONObject("browserPage").getString("text"));
        }
        for (String field : List.of("tabId", "revision", "url", "text", "capturedAt")) {
            var next = new JSONObject(context.toString());
            next.getJSONObject("snapshot").getJSONObject("browserPage").put(field, "changed");
            assertFalse(field, AlphaOverlayChatClient.sameBrowserPage(screen, next.toString()));
        }
        assertFalse(AlphaOverlayChatClient.sameBrowserPage(screen, null));
        assertFalse(AlphaOverlayChatClient.sameBrowserPage(screen, context.put("sensitive", true).toString()));
    }

    @Test public void anExplicitRefreshMayReplaceOnlyTheActivePagesTextAndNeverAnotherVisit() throws Exception {
        var page = new JSONObject().put("tabId", "tab-1").put("revision", "3")
            .put("url", "https://example.com/story").put("title", "Headline")
            .put("text", "").put("capturedAt", 20L);
        var snapshot = new JSONObject().put("screen", "page").put("focusedEntityId", "tab-1").put("browserPage", page);
        var context = new JSONObject().put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser").put("route", "/browser/tab/tab-1").put("sensitive", false).put("browserPublication", 31L).put("snapshot", snapshot);
        var before = AlphaOverlayChatClient.applyActiveContext(null, context.toString());
        assertNotNull(before.browserPage);
        page.put("text", "Unverified text reported by the page: the fresh paragraph");
        var updated = AlphaOverlayChatClient.mergeFreshBrowserPage(before, snapshot.toString());
        assertNotNull(updated);
        assertTrue(updated.browserPage.text().contains("fresh paragraph"));
        assertEquals("", before.browserPage.text());
        for (String key : List.of("tabId", "revision", "url", "capturedAt", "title")) {
            var changed = new JSONObject(snapshot.toString());
            changed.getJSONObject("browserPage").put(key, "changed");
            assertNull(key, AlphaOverlayChatClient.mergeFreshBrowserPage(before, changed.toString()));
        }
        assertNull(AlphaOverlayChatClient.mergeFreshBrowserPage(before, null));
        assertNull(AlphaOverlayChatClient.mergeFreshBrowserPage(before, "bad"));
        assertNull(AlphaOverlayChatClient.mergeFreshBrowserPage(before, snapshot.put("sensitive", true).toString()));
        assertNull(AlphaOverlayChatClient.mergeFreshBrowserPage(before,
            snapshot.put("sensitive", false).put("screen", "private").toString()));
    }

    @Test public void browserA11yFallbackPopulatesBrowserPageWhenDomContextAbsentAndRespectsSeeScreenOff() throws Exception {
        var nodes = List.of(node("Alpha Browser"), node("Taco Tuesday begins at 7pm."));
        var withheld = AlphaOverlayChatClient.snapshotFromObservation(
            NATIVE_BROWSER_PKG, "Browser", "BrowserActivity", AlphaControlPolicy.ScreenProtection.ScreenClear,
            "https://docs.example.com", nodes, null
        );
        assertTrue(withheld.ownedDirectActionApp);
        assertNull(withheld.webUri);
        assertNull(withheld.browserPage);
        assertEquals("", withheld.visibleText);
        assertEquals("", withheld.summary);

        var published = new JSONObject().put("packageName", NATIVE_BROWSER_PKG).put("view", "browser")
            .put("route", "/browser/tab/1").put("sensitive", false)
            .put("snapshot", new JSONObject().put("source", "native").put("screen", "page")
                .put("summary", "Public page").put("meta", new JSONObject().put("url", "https://example.com/")));
        var metadataOnly = AlphaOverlayChatClient.snapshotFromObservation(
            NATIVE_BROWSER_PKG, "Browser", "BrowserActivity", AlphaControlPolicy.ScreenProtection.ScreenClear,
            "https://docs.example.com", nodes, published.toString()
        );
        assertTrue(metadataOnly.ownedDirectActionApp);
        assertNull(metadataOnly.webUri);
        assertTrue(metadataOnly.protectedScreen);
        assertEquals("", metadataOnly.visibleText);
        assertFalse(metadataOnly.summary.contains("Taco Tuesday"));

        AlphaOverlayChatClient.ScreenSnapshot snap = AlphaOverlayChatClient.snapshotFromObservation(
            "com.android.chrome", "Browser", "BrowserActivity", AlphaControlPolicy.ScreenProtection.ScreenClear,
            "https://docs.example.com", nodes, null
        );
        assertTrue(snap.canShare());
        assertNull(snap.browserPage);

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(RuntimeEnvironment.getApplication(), NOOP_LISTENER);
        try {
            JSONObject withoutHandoff = client.existingTurnPayload("What time is taco night?", withheld, true);
            assertFalse(withoutHandoff.has("metadata"));
            assertFalse(withoutHandoff.has("images"));
            assertEquals("What time is taco night?", withoutHandoff.getString("text"));

            JSONObject bounded = client.existingTurnPayload("What time is taco night?", metadataOnly, true);
            assertFalse(bounded.has("metadata"));
            assertFalse(bounded.getString("text").contains("Taco Tuesday"));

            JSONObject withSeeScreen = client.existingTurnPayload("What time is taco night?", snap, true);
            JSONObject meta = withSeeScreen.getJSONObject("metadata");
            JSONObject bp = meta.getJSONObject("browserPage");
            assertEquals("https://docs.example.com/", bp.getString("url"));
            assertTrue(bp.getString("text").contains("Taco Tuesday begins at 7pm."));
            assertEquals("browser-tab", meta.getJSONObject("observation").getJSONObject("selectedObject").getString("kind"));

            JSONObject withoutSeeScreen = client.existingTurnPayload("What time is taco night?", snap, false);
            assertFalse(withoutSeeScreen.has("metadata"));
        } finally {
            client.close();
        }
    }

    @Test public void coreScreenDispatchRechecksAttachmentAndLeaseWhenTheProviderReturns() {
        var visible = new java.util.concurrent.atomic.AtomicBoolean(true);
        var lease = new java.util.concurrent.atomic.AtomicBoolean(true);
        var checked = new AlphaOverlayCapacitorBridge.ScreenDispatch(visible::get, lease::get);
        assertTrue(checked.current());
        lease.set(false);
        assertFalse(checked.current());
        lease.set(true);
        visible.set(false);
        assertFalse(checked.current());
        assertFalse(new AlphaOverlayCapacitorBridge.ScreenDispatch(visible::get, () -> {
            throw new AssertionError("Detached screen must not be consulted");
        }).current());
    }

    @Test public void coreScreenCapacitorBridgeEnrichesConversationTurnAndPreservesNotesObservation() throws Exception {
        JSONObject incoming = new JSONObject()
            .put("text", "Open Browser to example.com")
            .put("metadata", new JSONObject()
                .put("observation", new JSONObject()
                    .put("view", "notes")
                    .put("revision", 5)
                    .put("sensitive", false)));
        String clientId = AlphaHeadlessViewOpenHandler.newClientId();
        AlphaOverlayCapacitorBridge.PreparedAgentAsk prepared =
            AlphaOverlayCapacitorBridge.prepareCoreScreenAgentAsk(
                true,
                "POST",
                "/api/conversations/conv-42/messages/stream",
                incoming.toString().getBytes(StandardCharsets.UTF_8),
                Map.of("x-eliza-device-id", "agent-1"),
                (method, path, body) -> AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
                    method, path, body, clientId, List.of("home", "notes", "browser"),
                    "America/Los_Angeles", "2026-12-09", null, false, null)
            );

        assertEquals(clientId, prepared.viewClientId());
        assertEquals(clientId, prepared.headers().get("x-elizaos-client-id"));
        assertEquals("agent-1", prepared.headers().get("x-eliza-device-id"));
        JSONObject enriched = new JSONObject(new String(prepared.body(), StandardCharsets.UTF_8));
        JSONObject meta = enriched.getJSONObject("metadata");
        assertEquals("completed-action", meta.getString("viewDelivery"));
        assertEquals(clientId, meta.getString("viewClientId"));
        assertEquals("America/Los_Angeles", meta.getString("timezone"));
        assertEquals("2026-12-09", meta.getString("day"));
        assertEquals("America/Los_Angeles", meta.getJSONObject("voiceUi").getString("uiTimeZone"));
        JSONObject obs = meta.getJSONObject("observation");
        assertEquals("notes", obs.getString("view"));
        assertEquals(5, obs.getInt("revision"));
        assertEquals("America/Los_Angeles", obs.getString("timeZone"));

        AlphaOverlayCapacitorBridge.PreparedAgentAsk nonChat =
            AlphaOverlayCapacitorBridge.prepareCoreScreenAgentAsk(
                true,
                "GET",
                "/api/status",
                "{}".getBytes(StandardCharsets.UTF_8),
                Map.of(),
                (method, path, body) -> AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
                    method, path, body, clientId, List.of("home"), "UTC", "2026-12-09", null, false, null)
            );
        assertNull(nonChat.viewClientId());
        assertEquals("{}", new String(nonChat.body(), StandardCharsets.UTF_8));
    }

    @Test public void overlayProposalReviewCardRendersWithoutCoreVisitSurvivesAssistantDoneAndHandlesButtons() {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Activity host = activity.get();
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
            setField(overlay, "turnInFlight", true);

            AtomicReference<Boolean> approvedDecision = new AtomicReference<>();
            overlay.onProposalReview(
                "Open text message draft?",
                "To: Alex (+15550101234)\n\nTaco night at 7?",
                "Open draft",
                "Cancel",
                approvedDecision::set
            );
            shadowOf(Looper.getMainLooper()).idle();

            overlay.onAssistantDone("I drafted a text to Alex for your review.", false);
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(approvedDecision.get());

            LinearLayout reviewCard = getField(overlay, "screenReviewRow");
            assertNotNull(reviewCard);
            TextView openDraftBtn = findTextView(reviewCard, "Open draft");
            assertNotNull(openDraftBtn);
            assertNotNull(findTextView(reviewCard, "Cancel"));
            assertTrue(openDraftBtn.performClick());
            assertEquals(Boolean.TRUE, approvedDecision.get());
            assertNull(getField(overlay, "screenReviewRow"));

            List<Boolean> pageDecisions = new ArrayList<>();
            List<Boolean> newestDecisions = new ArrayList<>();
            overlay.onProposalReview("Open this page?", "https://example.com/menu", "Open", "Cancel", pageDecisions::add);
            overlay.onProposalReview("Open text message draft?", "To: Sam", "Open draft", "Cancel", newestDecisions::add);
            shadowOf(Looper.getMainLooper()).idle();
            LinearLayout newestCard = getField(overlay, "screenReviewRow");
            assertNotNull(findTextView(newestCard, "Open draft"));
            assertTrue(pageDecisions.isEmpty());
            assertTrue(findTextView(newestCard, "Cancel").performClick());
            assertEquals(List.of(false), newestDecisions);
            assertTrue(pageDecisions.isEmpty());
            assertNotNull(findTextView(getField(overlay, "screenReviewRow"), "Open"));

            callInstanceMethod(overlay, "collapseSheet");
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, pageDecisions.size());
            assertNull(pageDecisions.get(0));

            List<Boolean> closedDecisions = new ArrayList<>();
            overlay.onProposalReview("Open text message draft?", "To: Lee", "Open draft", "Cancel", closedDecisions::add);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(1, closedDecisions.size());
            assertNull(closedDecisions.get(0));
        }
    }

    @Test public void unpreparedObservationWithoutPrimaryWindowUsesLiveBrowserActiveContextAndStaysFailClosed() throws Exception {
        String browserContext = new JSONObject()
            .put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser")
            .put("route", "/browser/tab/tab-example")
            .put("sensitive", false)
            .put("browserPublication", 1L).put("updatedAtMs", 1_765_300_000_000L)
            .put("snapshot", new JSONObject()
                .put("summary", "Example Domain (example.com)")
                .put("screen", "page").put("focusedEntityId", "tab-example")
                .put("sensitive", false)
                .put("meta", new JSONObject()
                    .put("host", "example.com")
                    .put("url", "https://example.com/")
                    .put("private", "false"))
                .put("browserPage", new JSONObject()
                    .put("tabId", "tab-example")
                    .put("revision", "2")
                    .put("url", "https://example.com/")
                    .put("title", "Example Domain")
                    .put("text", "This domain is for use in documentation examples without needing permission.")
                    .put("truncated", false)
                    .put("capturedAt", 1_765_300_000_123L)))
            .toString();

        AlphaAccessibilityService.CapturedObservation emptyNoPrimary = new AlphaAccessibilityService.CapturedObservation(
            0, "", "", null, AlphaControlPolicy.ScreenProtection.ScreenClear, 0, -1, List.of()
        );
        AlphaOverlayChatClient.ScreenSnapshot recoveredFromEmpty = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            emptyNoPrimary, "", true, browserContext
        );
        assertTrue(recoveredFromEmpty.canShare());
        assertEquals(NATIVE_BROWSER_PKG, recoveredFromEmpty.packageName);
        assertNotNull(recoveredFromEmpty.browserPage);
        assertEquals("https://example.com/", recoveredFromEmpty.browserPage.url());
        assertTrue(recoveredFromEmpty.browserPage.text().contains("documentation examples"));

        AlphaOverlayChatClient.ScreenSnapshot seeScreenOffEmpty = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            emptyNoPrimary, "", false, browserContext
        );
        assertFalse(seeScreenOffEmpty.canShare());
        assertNull(seeScreenOffEmpty.browserPage);

        AlphaAccessibilityService.CapturedObservation staleLauncherNoPrimary = new AlphaAccessibilityService.CapturedObservation(
            0, "com.google.android.apps.nexuslauncher", "", null, AlphaControlPolicy.ScreenProtection.ScreenClear, 0, -1, List.of()
        );
        AlphaOverlayChatClient.ScreenSnapshot recoveredOverStaleLauncher = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            staleLauncherNoPrimary, "Home", true, browserContext
        );
        assertTrue(recoveredOverStaleLauncher.canShare());
        assertEquals(NATIVE_BROWSER_PKG, recoveredOverStaleLauncher.packageName);
        assertNotNull(recoveredOverStaleLauncher.browserPage);
        assertEquals("Example Domain", recoveredOverStaleLauncher.browserPage.title());

        AlphaAccessibilityService.CapturedObservation liveThirdParty = new AlphaAccessibilityService.CapturedObservation(
            0, "com.example.reader", "ReaderActivity", null, AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 42, List.of()
        );
        AlphaOverlayChatClient.ScreenSnapshot liveExternal = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            liveThirdParty, "Reader", true, browserContext
        );
        assertEquals("com.example.reader", liveExternal.packageName);
        assertNull(liveExternal.browserPage);
        // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
        var bounds = new Rect(0, 0, 100, 40);
        var nodes = List.of(node("Page text"),
            new AlphaAccessibilityService.SerializedNode("n2", "EditText", "", "Private draft", "", "Find", bounds, true, true, false, false),
            new AlphaAccessibilityService.SerializedNode("n3", "Button", "", "Next", "", "", bounds, true, false, false, false),
            new AlphaAccessibilityService.SerializedNode("n4", "Button", "", "Previous", "", "", bounds, false, false, false, false),
            new AlphaAccessibilityService.SerializedNode("n5", "EditText", "", "", "", "Secret", bounds, false, true, false, true));
        assertEquals("Reader\n\nField “Find”.",
            AlphaOverlayChatClient.externalControls("Reader", nodes, AlphaIpcContract.screenRead("Which fields are visible?")));
        var withLockedField = new java.util.ArrayList<>(nodes);
        withLockedField.add(new AlphaAccessibilityService.SerializedNode("n8", "EditText", "", "", "", "Locked", bounds, false, false, false, false));
        assertEquals("Reader\n\nField “Find”.",
            AlphaOverlayChatClient.externalControls("Reader", withLockedField, AlphaIpcContract.screenRead("Which fields can you fill in here?")));
        assertEquals("Reader\n\nButton “Next”.",
            AlphaOverlayChatClient.externalControls("Reader", nodes, AlphaIpcContract.screenRead("List the enabled buttons")));
        assertEquals("Reader\n\nField “Find”. Button “Next”. Button “Previous” (disabled).",
            AlphaOverlayChatClient.externalControls("Reader", nodes, AlphaIpcContract.screenRead("What controls are visible?")));
        var prefix = "A".repeat(120);
        var similar = List.of(
            new AlphaAccessibilityService.SerializedNode("n6", "Button", "", prefix + "B", "Next page", "", bounds, true, false, false, false),
            new AlphaAccessibilityService.SerializedNode("n7", "Button", "", prefix, "", "", bounds, true, false, false, false));
        assertEquals("Reader\n\nButton “Next page”. Button “" + prefix + "”.",
            AlphaOverlayChatClient.externalControls("Reader", similar, AlphaIpcContract.screenRead("List the enabled buttons here")));
        assertEquals("Reader\n\nField “Find”.",
            AlphaOverlayChatClient.externalControls("Reader", nodes, AlphaIpcContract.screenRead("Name visible fields")));

        AlphaAccessibilityService.CapturedObservation protectedNoPrimary = new AlphaAccessibilityService.CapturedObservation(
            0, "", "", null, AlphaControlPolicy.ScreenProtection.ScreenLocked, 0, -1, List.of()
        );
        AlphaOverlayChatClient.ScreenSnapshot protectedResult = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            protectedNoPrimary, "", true, browserContext
        );
        assertTrue(protectedResult.protectedScreen);
        assertFalse(protectedResult.canShare());
        assertNull(protectedResult.browserPage);

        AlphaAccessibilityService.CapturedObservation blockedSettings = new AlphaAccessibilityService.CapturedObservation(
            0, "com.android.settings", "", null, AlphaControlPolicy.ScreenProtection.ScreenClear, 0, -1, List.of()
        );
        AlphaOverlayChatClient.ScreenSnapshot blockedResult = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            blockedSettings, "Settings", true, browserContext
        );
        assertTrue(blockedResult.blockedTarget);
        assertFalse(blockedResult.canShare());
        assertNull(blockedResult.browserPage);

        String privateBrowserContext = new JSONObject()
            .put("packageName", NATIVE_BROWSER_PKG)
            .put("view", "browser")
            .put("route", "/browser/private")
            .put("sensitive", true)
            .put("snapshot", new JSONObject().put("sensitive", true))
            .toString();
        AlphaOverlayChatClient.ScreenSnapshot privateResult = AlphaOverlayChatClient.snapshotFromUnpreparedObservation(
            emptyNoPrimary, "", true, privateBrowserContext
        );
        assertTrue(privateResult.protectedScreen);
        assertFalse(privateResult.canShare());
        assertNull(privateResult.browserPage);

        AlphaOverlayChatClient.ScreenSnapshot fallbackFromBlank = AlphaOverlayChatClient.snapshotFromFallbackPackage(
            "", "", browserContext
        );
        assertEquals(NATIVE_BROWSER_PKG, fallbackFromBlank.packageName);
        assertNotNull(fallbackFromBlank.browserPage);

        AlphaOverlayChatClient.ScreenSnapshot fallbackOverStaleLauncher = AlphaOverlayChatClient.snapshotFromFallbackPackage(
            "com.google.android.apps.nexuslauncher", "Home", browserContext
        );
        assertEquals(NATIVE_BROWSER_PKG, fallbackOverStaleLauncher.packageName);
        assertNotNull(fallbackOverStaleLauncher.browserPage);

        AlphaOverlayChatClient client = new AlphaOverlayChatClient(RuntimeEnvironment.getApplication(), NOOP_LISTENER);
        try {
            JSONObject payload = client.existingTurnPayload("Summarize this page", recoveredFromEmpty, true);
            assertNotNull(payload);
            assertTrue(payload.getString("text").contains("documentation examples"));
            JSONObject meta = payload.getJSONObject("metadata");
            assertEquals("browser", meta.getJSONObject("observation").getString("view"));
            assertEquals("https://example.com/", meta.getJSONObject("browserPage").getString("url"));
            assertTrue(meta.getJSONObject("browserPage").getString("text").contains("documentation examples"));
        } finally {
            client.close();
        }
    }

    private static AlphaAccessibilityService.SerializedNode node(String text) {
        return new AlphaAccessibilityService.SerializedNode(
            "n1",
            "text",
            "",
            text,
            "",
            "",
            new Rect(0, 0, 100, 40),
            false,
            false,
            false,
            false
        );
    }

    private static Set<String> keysOf(JSONObject obj) {
        Set<String> keys = new LinkedHashSet<>();
        for (Iterator<String> it = obj.keys(); it.hasNext(); ) {
            keys.add(it.next());
        }
        return keys;
    }

    private static TextView findTextView(View root, String exactText) {
        if (root instanceof TextView tv && exactText.equals(String.valueOf(tv.getText()))) {
            return tv;
        }
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextView(group.getChildAt(i), exactText);
                if (found != null) return found;
            }
        }
        return null;
    }
}
