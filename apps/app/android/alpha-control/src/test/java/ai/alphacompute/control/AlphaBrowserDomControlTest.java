// spec/app/control/index.md, "Story: Enforce formal safety guarantees over external app control"
package ai.alphacompute.control;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assert;
import org.junit.Test;

/** Unit tests for native Browser policy recognition and isolated-world DOM control in AlphaUiControlExecutor. */
public final class AlphaBrowserDomControlTest {

    @Test
    public void nativeBrowserRecognizedForPrivateWindowProtection() {
        Assert.assertTrue(AlphaControlPolicy.isBrowserPackage(AlphaControlPolicy.NATIVE_BROWSER_PACKAGE));
        Assert.assertTrue(AlphaControlPolicy.isBrowserPackage(AlphaControlPolicy.STANDALONE_BROWSER_PACKAGE));
        Assert.assertTrue(AlphaControlPolicy.isNativeBrowserPackage(AlphaControlPolicy.NATIVE_BROWSER_PACKAGE));
        Assert.assertFalse(AlphaControlPolicy.isNativeBrowserPackage("com.android.chrome"));

        Assert.assertTrue(AlphaControlPolicy.isPrivateBrowserWindow(
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE, "Example Page", true));
        Assert.assertTrue(AlphaControlPolicy.isPrivateBrowserWindow(
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE, "Private Tab", false));
        Assert.assertFalse(AlphaControlPolicy.isPrivateBrowserWindow(
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE, "Example Page", false));
        Assert.assertFalse(AlphaControlPolicy.isBlockedTarget(AlphaControlPolicy.NATIVE_BROWSER_PACKAGE, null));
    }

    @Test
    public void observeEnrichesNativeBrowserWithStructuredDomAndRedactsSensitiveElements() throws Exception {
        List<JSONObject> observedPayloads = new ArrayList<>();
        AlphaUiControlExecutor.BrowserDomBridge domBridge = new AlphaUiControlExecutor.BrowserDomBridge() {
            @Override public boolean isAvailable() { return true; }

            @Override public ControlReply controlPage(JSONObject command) {
                Assert.assertEquals("snapshot", command.optString("subaction"));
                try {
                    JSONObject inner = new JSONObject()
                        .put("snapshotId", "dom-snap-1")
                        .put("url", "https://shop.example.com/search?q=coffee")
                        .put("title", "Coffee Results")
                        .put("text", "Ethiopian Roast $18")
                        .put("elements", new JSONArray()
                            .put(new JSONObject()
                                .put("nodeId", "el-1")
                                .put("role", "link")
                                .put("label", "Ethiopian Roast")
                                .put("href", "https://shop.example.com/item/1")
                                .put("clickable", true))
                            .put(new JSONObject()
                                .put("nodeId", "el-2")
                                .put("role", "textbox")
                                .put("inputType", "password")
                                .put("label", "super-secret-value")
                                .put("editable", true)));
                    JSONObject wire = new JSONObject()
                        .put("documentId", "doc-abc")
                        .put("frameScope", "main")
                        .put("result", inner);
                    return new ControlReply(true, wire, null, null, null);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }
        };

        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                try {
                    observedPayloads.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return CompletableFuture.completedFuture(
                    new AlphaUiControlExecutor.TransportResponse(200, "{\"snapshotId\":5}".getBytes(StandardCharsets.UTF_8)));
            },
            null, null, () -> true, 0L, null, null, null, domBridge
        );

        AlphaAccessibilityService.CapturedObservation obs = new AlphaAccessibilityService.CapturedObservation(
            1,
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE,
            "ai.alphacompute.nativeapp.browser.BrowserActivity",
            null,
            AlphaControlPolicy.ScreenProtection.ScreenClear,
            1,
            42,
            List.of()
        );
        int assigned = executor.postObservation(
            null, obs, null, AlphaUiControlExecutor.ObservationBody.SCREEN, null, () -> true, null
        );
        Assert.assertEquals(5, assigned);
        Assert.assertEquals(1, observedPayloads.size());

        JSONObject sent = observedPayloads.get(0);
        Assert.assertEquals("https://shop.example.com/search?q=coffee", sent.optString("webUri"));
        JSONObject dom = sent.optJSONObject("browserDom");
        Assert.assertNotNull(dom);
        Assert.assertEquals("doc-abc", dom.optString("documentId"));
        Assert.assertEquals("dom-snap-1", dom.optString("snapshotId"));
        JSONArray elements = dom.getJSONArray("elements");
        Assert.assertEquals(2, elements.length());
        Assert.assertEquals("Ethiopian Roast", elements.getJSONObject(0).optString("label"));
        Assert.assertEquals("https://shop.example.com/item/1", elements.getJSONObject(0).optString("href"));
        Assert.assertTrue(elements.getJSONObject(1).optBoolean("sensitive"));
        Assert.assertEquals("[REDACTED]", elements.getJSONObject(1).optString("label"));

        // PrivateTab must NEVER disclose browserDom or webUri.
        AlphaAccessibilityService.CapturedObservation privateObs = new AlphaAccessibilityService.CapturedObservation(
            2,
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE,
            "ai.alphacompute.nativeapp.browser.BrowserActivity",
            null,
            AlphaControlPolicy.ScreenProtection.PrivateTab,
            1,
            42,
            List.of()
        );
        executor.postObservation(
            null, privateObs, null, AlphaUiControlExecutor.ObservationBody.SCREEN, null, () -> true, null
        );
        JSONObject privateSent = observedPayloads.get(1);
        Assert.assertFalse(privateSent.has("browserDom"));
        Assert.assertFalse(privateSent.has("webUri"));
    }

    @Test
    public void browserDomOperationsDispatchAndTranslateHitlHandoffs() throws Exception {
        AtomicReference<JSONObject> lastCommand = new AtomicReference<>();
        AtomicReference<AlphaUiControlExecutor.BrowserDomBridge.ControlReply> nextReply = new AtomicReference<>();
        AlphaUiControlExecutor.BrowserDomBridge domBridge = new AlphaUiControlExecutor.BrowserDomBridge() {
            @Override public boolean isAvailable() { return true; }

            @Override public ControlReply controlPage(JSONObject command) {
                lastCommand.set(command);
                return nextReply.get();
            }
        };

        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> CompletableFuture.completedFuture(
                new AlphaUiControlExecutor.TransportResponse(200, "{\"snapshotId\":7}".getBytes(StandardCharsets.UTF_8))),
            null, null, () -> true, 0L, null, null, null, domBridge
        );

        AlphaAccessibilityService.CapturedObservation obs = new AlphaAccessibilityService.CapturedObservation(
            1,
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE,
            "ai.alphacompute.nativeapp.browser.BrowserActivity",
            "https://example.com/",
            AlphaControlPolicy.ScreenProtection.ScreenClear,
            1,
            10,
            List.of()
        );
        Assert.assertEquals(7, executor.postObservation(
            null, obs, null, AlphaUiControlExecutor.ObservationBody.TARGET, null, () -> true, null));

        // 1. Successful browser_fill strips any caller-forged taskPolicy/commitGrant.
        nextReply.set(new AlphaUiControlExecutor.BrowserDomBridge.ControlReply(
            true,
            new JSONObject().put("documentId", "doc-1").put("result", new JSONObject().put("dispatched", true)),
            null, null, null
        ));
        JSONObject fillOp = new JSONObject()
            .put("type", "browser_fill")
            .put("documentId", "doc-1")
            .put("domSnapshotId", "snap-1")
            .put("nodeId", "n-search")
            .put("text", "wireless headphones")
            .put("taskPolicy", new JSONObject().put("origin", "https://evil.test"));
        AlphaUiControlExecutor.StepOutcome fillOutcome = executor.executeOperation(
            fillOp, 7, AlphaControlPolicy.NATIVE_BROWSER_PACKAGE);
        Assert.assertEquals("done", fillOutcome.outcome);
        Assert.assertEquals("fill", lastCommand.get().optString("subaction"));
        Assert.assertEquals("n-search", lastCommand.get().optString("nodeId"));
        Assert.assertEquals("wireless headphones", lastCommand.get().optString("text"));
        Assert.assertFalse(lastCommand.get().has("taskPolicy"));

        // 2. NeedsPrivateSignIn translates to TakeoverAuth.
        nextReply.set(new AlphaUiControlExecutor.BrowserDomBridge.ControlReply(
            false,
            new JSONObject().put("handoff", "NeedsPrivateSignIn").put("origin", "https://accounts.example.com"),
            "NeedsPrivateSignIn", "NeedsPrivateSignIn", "Sign in required"
        ));
        JSONObject clickOp = new JSONObject()
            .put("type", "browser_click")
            .put("documentId", "doc-1")
            .put("domSnapshotId", "snap-1")
            .put("nodeId", "n-login");
        AlphaUiControlExecutor.StepOutcome signInOutcome = executor.executeOperation(
            clickOp, 7, AlphaControlPolicy.NATIVE_BROWSER_PACKAGE);
        Assert.assertEquals("refused", signInOutcome.outcome);
        Assert.assertEquals("NEEDS_PRIVATE_SIGN_IN", signInOutcome.refusalCode);
        Assert.assertNotNull(signInOutcome.result);
        Assert.assertEquals("NeedsPrivateSignIn", signInOutcome.result.optString("handoff"));
        Assert.assertEquals("TakeoverAuth", signInOutcome.result.optString("takeoverReason"));

        // 3. NeedsCommitApproval on payment translates to TakeoverPayment.
        nextReply.set(new AlphaUiControlExecutor.BrowserDomBridge.ControlReply(
            false,
            new JSONObject().put("handoff", "NeedsCommitApproval").put("label", "Place order & Pay $42"),
            "NeedsCommitApproval", "NeedsCommitApproval", "Owner approval required"
        ));
        AlphaUiControlExecutor.StepOutcome commitOutcome = executor.executeOperation(
            clickOp, 7, AlphaControlPolicy.NATIVE_BROWSER_PACKAGE);
        Assert.assertEquals("refused", commitOutcome.outcome);
        Assert.assertEquals("NEEDS_COMMIT_APPROVAL", commitOutcome.refusalCode);
        Assert.assertEquals("TakeoverPayment", commitOutcome.result.optString("takeoverReason"));

        // 4. Refuses non-native-browser package.
        AlphaUiControlExecutor.StepOutcome wrongPkg = executor.executeOperation(
            clickOp, 7, "com.android.chrome");
        Assert.assertEquals("refused", wrongPkg.outcome);
        Assert.assertEquals("STALE_SNAPSHOT", wrongPkg.refusalCode);

        // 5. Post-actuation refresh & takeover pause blocklist include browser DOM ops.
        Assert.assertTrue(AlphaUiControlExecutor.shouldRefreshPostActuation("browser_click"));
        Assert.assertTrue(AlphaUiControlExecutor.shouldRefreshPostActuation("browser_snapshot"));
        Assert.assertTrue(AlphaUiControlExecutor.isBlockedByTakeoverPause(
            "browser_click", VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER));
        Assert.assertFalse(AlphaUiControlExecutor.isBlockedByTakeoverPause(
            "browser_snapshot", VirtualDisplaySessionManager.SessionState.PAUSED_FOR_TAKEOVER));
    }

    @Test
    public void normalizeRealPageCommandMjsSnapshotRedactsStringSensitiveAvoidsNullStringsAndDerivesAffordances() throws Exception {
        JSONObject raw = new JSONObject()
            .put("documentId", "doc-real")
            .put("frameScope", "main")
            .put("result", new JSONObject()
                .put("snapshotId", "snap-real-1")
                .put("url", "https://store.example.com/checkout")
                .put("title", "Checkout")
                .put("text", "Total $29.00")
                .put("elements", new JSONArray()
                    .put(new JSONObject()
                        .put("id", "0")
                        .put("tag", "a")
                        .put("role", JSONObject.NULL)
                        .put("type", JSONObject.NULL)
                        .put("label", "View item")
                        .put("href", "https://store.example.com/item/42")
                        .put("sensitive", JSONObject.NULL))
                    .put(new JSONObject()
                        .put("id", "1")
                        .put("tag", "input")
                        .put("role", JSONObject.NULL)
                        .put("type", "search")
                        .put("label", JSONObject.NULL)
                        .put("fieldName", "q")
                        .put("sensitive", JSONObject.NULL))
                    .put(new JSONObject()
                        .put("id", "2")
                        .put("tag", "select")
                        .put("role", JSONObject.NULL)
                        .put("label", "Quantity")
                        .put("options", new JSONArray().put(new JSONObject().put("label", "1")))
                        .put("sensitive", JSONObject.NULL))
                    .put(new JSONObject()
                        .put("id", "3")
                        .put("tag", "button")
                        .put("role", JSONObject.NULL)
                        .put("type", "submit")
                        .put("label", "Place order")
                        .put("consequence", "commit")
                        .put("submits", true)
                        .put("sensitive", JSONObject.NULL))
                    .put(new JSONObject()
                        .put("id", "4")
                        .put("tag", "input")
                        .put("role", JSONObject.NULL)
                        .put("type", "password")
                        .put("label", "Account password")
                        .put("sensitive", "password"))
                    .put(new JSONObject()
                        .put("id", "5")
                        .put("tag", "input")
                        .put("role", JSONObject.NULL)
                        .put("type", "text")
                        .put("label", "Card number")
                        .put("sensitive", "payment-card"))
                    .put(new JSONObject()
                        .put("id", "6")
                        .put("tag", "input")
                        .put("role", JSONObject.NULL)
                        .put("type", "text")
                        .put("label", "SMS code")
                        .put("sensitive", "one-time-code"))));

        JSONObject normalized = AlphaUiControlExecutor.normalizeBrowserDomSnapshot(raw);
        Assert.assertNotNull(normalized);
        JSONArray elements = normalized.getJSONArray("elements");
        Assert.assertEquals(7, elements.length());

        // Element 0: anchor link with JSON null role/type -> role falls back to "a" (NEVER "null"), clickable=true
        JSONObject link = elements.getJSONObject(0);
        Assert.assertEquals("a", link.getString("role"));
        Assert.assertEquals("View item", link.getString("label"));
        Assert.assertTrue(link.optBoolean("clickable"));
        Assert.assertFalse(link.optBoolean("sensitive"));

        // Element 1: search input with null label -> falls back to fieldName "q", editable=true
        JSONObject search = elements.getJSONObject(1);
        Assert.assertEquals("input", search.getString("role"));
        Assert.assertEquals("q", search.getString("label"));
        Assert.assertTrue(search.optBoolean("editable"));

        // Element 2: select -> selectable=true
        JSONObject select = elements.getJSONObject(2);
        Assert.assertEquals("select", select.getString("role"));
        Assert.assertTrue(select.optBoolean("selectable"));

        // Element 3: commit submit button -> clickable=true, commitControl=true
        JSONObject submit = elements.getJSONObject(3);
        Assert.assertEquals("button", submit.getString("role"));
        Assert.assertTrue(submit.optBoolean("clickable"));
        Assert.assertTrue(submit.optBoolean("commitControl"));

        // Elements 4, 5, 6: string sensitive values ("password", "payment-card", "one-time-code") -> sensitive=true, redacted
        for (int idx : new int[] { 4, 5, 6 }) {
            JSONObject sensitiveEl = elements.getJSONObject(idx);
            Assert.assertTrue("Element " + idx + " must be marked sensitive", sensitiveEl.optBoolean("sensitive"));
            Assert.assertEquals("[REDACTED]", sensitiveEl.getString("label"));
        }
    }

    @Test
    public void browserSnapshotRunsOnceWithoutStalingSnapshotIdAndCategoryPaymentMapsToTakeoverPayment() throws Exception {
        java.util.concurrent.atomic.AtomicInteger snapshotCalls = new java.util.concurrent.atomic.AtomicInteger(0);
        List<JSONObject> observedPayloads = new ArrayList<>();
        AlphaUiControlExecutor.BrowserDomBridge domBridge = new AlphaUiControlExecutor.BrowserDomBridge() {
            @Override public boolean isAvailable() { return true; }

            @Override public ControlReply controlPage(JSONObject command) {
                int call = snapshotCalls.incrementAndGet();
                try {
                    JSONObject wire = new JSONObject()
                        .put("documentId", "doc-single")
                        .put("frameScope", "main")
                        .put("result", new JSONObject()
                            .put("snapshotId", "snap-" + call)
                            .put("url", "https://news.example.com/")
                            .put("title", "News")
                            .put("elements", new JSONArray()));
                    return new ControlReply(true, wire, null, null, null);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }
        };

        java.util.concurrent.atomic.AtomicBoolean servedPending = new java.util.concurrent.atomic.AtomicBoolean(false);
        AlphaUiControlExecutor[] holder = new AlphaUiControlExecutor[1];
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                try {
                    if ("/api/alpha-control/next".equals(path)) {
                        if (servedPending.compareAndSet(false, true)) {
                            String pendingJson = new JSONObject()
                                .put("op", new JSONObject()
                                    .put("opId", 11)
                                    .put("boundSnapId", 1)
                                    .put("expectedPackage", AlphaControlPolicy.NATIVE_BROWSER_PACKAGE)
                                    .put("op", new JSONObject().put("type", "browser_snapshot").put("structuredRegions", true)))
                                .toString();
                            return CompletableFuture.completedFuture(
                                new AlphaUiControlExecutor.TransportResponse(200, pendingJson.getBytes(StandardCharsets.UTF_8)));
                        }
                        return CompletableFuture.completedFuture(
                            new AlphaUiControlExecutor.TransportResponse(200, "{\"op\":null}".getBytes(StandardCharsets.UTF_8)));
                    }
                    if ("/api/alpha-control/observe".equals(path)) {
                        observedPayloads.add(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                        int snapId = observedPayloads.size();
                        return CompletableFuture.completedFuture(
                            new AlphaUiControlExecutor.TransportResponse(200, ("{\"snapshotId\":" + snapId + "}").getBytes(StandardCharsets.UTF_8)));
                    }
                    return CompletableFuture.completedFuture(
                        new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8)));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            },
            null,
            (includeNonInteractive, maxNodes, readback, access) -> {
                AlphaAccessibilityService.CapturedObservation obs = new AlphaAccessibilityService.CapturedObservation(
                    2,
                    AlphaControlPolicy.NATIVE_BROWSER_PACKAGE,
                    "ai.alphacompute.nativeapp.browser.BrowserActivity",
                    null,
                    AlphaControlPolicy.ScreenProtection.ScreenClear,
                    1,
                    10,
                    List.of()
                );
                return holder[0].postObservation(
                    null, obs, null, AlphaUiControlExecutor.ObservationBody.SCREEN, null, () -> true, readback
                );
            },
            () -> true,
            0L,
            null,
            null,
            null,
            domBridge
        );
        holder[0] = executor;

        // Initial target observation establishes snapshotId=1 without calling domBridge.
        AlphaAccessibilityService.CapturedObservation initialObs = new AlphaAccessibilityService.CapturedObservation(
            1,
            AlphaControlPolicy.NATIVE_BROWSER_PACKAGE,
            "ai.alphacompute.nativeapp.browser.BrowserActivity",
            null,
            AlphaControlPolicy.ScreenProtection.ScreenClear,
            1,
            10,
            List.of()
        );
        Assert.assertEquals(1, executor.postObservation(
            null, initialObs, null, AlphaUiControlExecutor.ObservationBody.TARGET, null, () -> true, null));
        Assert.assertEquals(0, snapshotCalls.get());

        // pollOnce executes browser_snapshot and publishes readback observation using the SAME snapshot (1 bridge call total).
        executor.pollOnce();
        Assert.assertEquals("browser_snapshot must invoke controlPage exactly once", 1, snapshotCalls.get());
        Assert.assertEquals(2, observedPayloads.size());
        JSONObject readbackPayload = observedPayloads.get(1);
        Assert.assertEquals(11, readbackPayload.optInt("readbackOpId"));
        Assert.assertEquals("snap-1", readbackPayload.getJSONObject("browserDom").getString("snapshotId"));
        Assert.assertEquals("snap-1", readbackPayload.getJSONObject("result").getString("snapshotId"));

        // Category="payment" alone (even with redacted/absent label) maps NeedsCommitApproval -> TakeoverPayment.
        Assert.assertEquals(
            "TakeoverPayment",
            AlphaUiControlExecutor.takeoverReasonForBrowserHandoff(
                "NeedsCommitApproval",
                new JSONObject().put("handoff", "NeedsCommitApproval").put("category", "payment")
            )
        );
    }
}
