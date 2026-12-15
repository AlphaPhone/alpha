// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
package ai.alphacompute.control;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** JUnit tests covering Android 16+/17 AppFunctions schema parsing, filtering, fallback, and execution routing. */
public final class AppFunctionsBridgeTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static class FakeBackend implements AppFunctionsBridge.Backend {
        int apiLevel = 36;
        boolean available = true;
        final List<Map<String, Object>> docs = new ArrayList<>();
        final Map<String, Boolean> enabledOverrides = new HashMap<>();
        String lastExecutedPackage;
        String lastExecutedFunction;
        Map<String, Object> lastExecutedParams;
        AppFunctionsBridge.ExecutionOutcome nextOutcome = AppFunctionsBridge.ExecutionOutcome.success(
            new JSONObject(Map.of("ok", true, "tabId", "t-42"))
        );

        @Override
        public int apiLevel() {
            return apiLevel;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public List<Map<String, Object>> queryMetadataDocuments(String targetPackage) {
            return docs;
        }

        @Override
        public CompletableFuture<Boolean> checkFunctionEnabledAsync(String targetPackage, String functionId) {
            return CompletableFuture.completedFuture(enabledOverrides.get(targetPackage + "/" + functionId));
        }

        @Override
        public AppFunctionsBridge.ExecutionOutcome executeFunction(
            String targetPackage,
            String functionId,
            Map<String, Object> parameters,
            long timeoutMs
        ) {
            this.lastExecutedPackage = targetPackage;
            this.lastExecutedFunction = functionId;
            this.lastExecutedParams = new LinkedHashMap<>(parameters);
            return nextOutcome;
        }
    }

    @Test
    public void testApiBelow36SafeFallback() {
        FakeBackend backend = new FakeBackend();
        backend.apiLevel = 35;
        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 2_000L);
        check(!bridge.isAvailable(), "API 35 must report AppFunctions unavailable");

        AppFunctionsBridge.DiscoveryOutcome disc = bridge.discover("org.mozilla.firefox");
        check(!disc.ok && "APP_FUNCTIONS_UNAVAILABLE".equals(disc.refusalCode), "API 35 discovery refuses cleanly");

        AppFunctionsBridge.ExecutionOutcome exec = bridge.execute("org.mozilla.firefox", "browser.openTab", new JSONObject());
        check(!exec.ok && "APP_FUNCTIONS_UNAVAILABLE".equals(exec.refusalCode), "API 35 execution refuses cleanly");
    }

    @Test
    public void testMissingAppFunctionsRuntimeRefusesBeforeDispatch() {
        FakeBackend absent = new FakeBackend() {
            @Override
            public boolean isAvailable() {
                throw new NoClassDefFoundError("AppFunctionManager");
            }
        };
        String pkg = "org.mozilla.firefox";
        String fn = "browser.openTab";
        AppFunctionsBridge bridge = new AppFunctionsBridge(absent, 2_000L);
        check(!bridge.isAvailable(), "An incomplete API 36 runtime is unavailable");
        check("APP_FUNCTIONS_UNAVAILABLE".equals(bridge.discover(pkg).refusalCode), "Missing discovery service");
        check("APP_FUNCTIONS_UNAVAILABLE".equals(bridge.execute(pkg, fn, new JSONObject()).refusalCode), "Missing executor");
        check(absent.lastExecutedFunction == null, "Do not dispatch to a missing service");

        FakeBackend partial = new FakeBackend() {
            @Override
            public List<Map<String, Object>> queryMetadataDocuments(String targetPackage) {
                throw new NoSuchMethodError("query");
            }

            @Override
            public CompletableFuture<Boolean> checkFunctionEnabledAsync(String targetPackage, String functionId) {
                throw new NoSuchMethodError("isAppFunctionEnabled");
            }
        };
        bridge = new AppFunctionsBridge(partial, 2_000L);
        check("APP_FUNCTIONS_FAILED".equals(bridge.discover(pkg).refusalCode), "Refuse missing metadata query");
        check("APP_FUNCTION_EXECUTION_FAILED".equals(bridge.execute(pkg, fn, new JSONObject()).refusalCode), "Missing preflight");
        check(partial.lastExecutedFunction == null, "Never execute an unconfirmed function");
    }

    @Test
    public void testDiscoveryFilteringCompactScopingAndBlockedPackages() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.apiLevel = 37;
        backend.enabledOverrides.put("org.mozilla.firefox/browser.openTab", true);
        backend.enabledOverrides.put("com.spotify.music/media.play", true);

        Map<String, Object> enabledFirefox = new LinkedHashMap<>();
        enabledFirefox.put("packageName", "org.mozilla.firefox");
        enabledFirefox.put("functionId", "browser.openTab");
        enabledFirefox.put("displayName", "Open Tab");
        enabledFirefox.put("description", "x".repeat(200));
        enabledFirefox.put("schemaCategory", "browser");
        enabledFirefox.put("parameters", List.of("url", "pinned"));

        Map<String, Object> disabledFirefox = new LinkedHashMap<>();
        disabledFirefox.put("packageName", "org.mozilla.firefox");
        disabledFirefox.put("functionId", "browser.clearHistory");
        disabledFirefox.put("enabledByDefault", true);
        backend.enabledOverrides.put("org.mozilla.firefox/browser.clearHistory", Boolean.FALSE);

        Map<String, Object> otherApp = new LinkedHashMap<>();
        otherApp.put("packageName", "com.spotify.music");
        otherApp.put("functionId", "media.play");

        Map<String, Object> blockedApp = new LinkedHashMap<>();
        blockedApp.put("packageName", "com.android.settings");
        blockedApp.put("functionId", "settings.reset");

        backend.docs.add(enabledFirefox);
        backend.docs.add(disabledFirefox);
        backend.docs.add(otherApp);
        backend.docs.add(blockedApp);

        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 2_000L);
        check(bridge.isAvailable(), "API 37 reports AppFunctions live");

        AppFunctionsBridge.DiscoveryOutcome scoped = bridge.discover("org.mozilla.firefox");
        check(scoped.ok && scoped.apiLevel == 37, "scoped discovery succeeds on API 37");
        check(scoped.functions.size() == 1, "only enabled functions matching foreground app are returned");
        AppFunctionsBridge.FunctionSchema fn = scoped.functions.get(0);
        check("browser.openTab".equals(fn.functionId), "functionId preserved");
        check(fn.description.length() == AppFunctionsBridge.MAX_DESCRIPTION_CHARS, "description compactly capped");
        check(fn.parameterNames.equals(List.of("url", "pinned")), "parameter names preserved");

        AppFunctionsBridge.DiscoveryOutcome all = bridge.discover("");
        check(all.ok && all.functions.size() == 2, "unscoped discovery still excludes blocked packages and disabled functions");

        AppFunctionsBridge.DiscoveryOutcome blocked = bridge.discover("com.android.settings");
        check(!blocked.ok && "BLOCKED_PACKAGE".equals(blocked.refusalCode), "blocked package discovery refused");
    }

    @Test
    public void discoveryDistinguishesEmptyDisabledAndUnconfirmedMetadata() {
        FakeBackend backend = new FakeBackend();
        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 2_000L);
        AppFunctionsBridge.DiscoveryOutcome empty = bridge.discover("");
        check(empty.ok && empty.functions.isEmpty(), "empty metadata is a successful read");
        backend.docs.add(Map.of(
            "packageName", "org.mozilla.firefox", "functionId", "tab", "enabledByDefault", true
        ));
        AppFunctionsBridge.DiscoveryOutcome unknown = bridge.discover("");
        check(!unknown.ok && unknown.functions.isEmpty(), "default metadata cannot confirm a live action");
        backend.enabledOverrides.put("org.mozilla.firefox/tab", false);
        AppFunctionsBridge.DiscoveryOutcome disabled = bridge.discover("");
        check(disabled.ok && disabled.functions.isEmpty(), "confirmed disabled actions produce an empty read");
        for (int i = 1; i <= 32; i++) {
            String id = "tab" + i;
            backend.docs.add(Map.of("packageName", "org.mozilla.firefox", "functionId", id));
            backend.enabledOverrides.put("org.mozilla.firefox/" + id, i == 32);
        }
        AppFunctionsBridge.DiscoveryOutcome truncated = bridge.discover("");
        check(!truncated.ok && truncated.functions.isEmpty(), "unchecked actions cannot confirm an empty search");
        backend.enabledOverrides.put("org.mozilla.firefox/tab", true);
        AppFunctionsBridge.DiscoveryOutcome partial = bridge.discover("");
        check(partial.ok && partial.functions.size() == 1 && "tab".equals(partial.functions.get(0).functionId),
            "only a confirmed action can be offered from a limited search");
    }

    @Test
    public void discoveryStartsAllEnabledChecksBeforeWaitingAndOnlyPublishesConfirmedActions() {
        CompletableFuture<Boolean> first = new CompletableFuture<>();
        FakeBackend backend = new FakeBackend() {
            @Override
            public CompletableFuture<Boolean> checkFunctionEnabledAsync(String pkg, String id) {
                if ("first".equals(id)) return first;
                first.complete(true);
                return CompletableFuture.completedFuture(null);
            }
        };
        backend.docs.add(Map.of("packageName", "org.mozilla.firefox", "functionId", "first", "enabledByDefault", false));
        backend.docs.add(Map.of("packageName", "org.mozilla.firefox", "functionId", "second", "enabledByDefault", true));
        AppFunctionsBridge.DiscoveryOutcome result = new AppFunctionsBridge(backend, 250L).discover("org.mozilla.firefox");
        check(result.ok && result.functions.size() == 1, "only one action is confirmed");
        check("first".equals(result.functions.get(0).functionId) && result.functions.get(0).enabled,
            "live confirmation overrides disabled metadata");
    }

    @Test
    public void sessionArrivingAfterDeadlineIsClosedExactlyOnce() throws Exception {
        AtomicInteger closes = new AtomicInteger();
        CompletableFuture<Object> late = new CompletableFuture<>();
        try {
            AppFunctionsBridge.awaitSession(late, 0L, session -> closes.incrementAndGet());
            throw new AssertionError("an incomplete session must time out");
        } catch (TimeoutException expected) {
            check(closes.get() == 0, "there is no session to close yet");
        }
        late.complete(new Object());
        check(closes.get() == 1, "the abandoned session is closed on arrival");
        Object ready = new Object();
        Object owned = AppFunctionsBridge.awaitSession(
            CompletableFuture.completedFuture(ready), 0L, session -> closes.incrementAndGet()
        );
        check(owned == ready && closes.get() == 1, "an on-time session remains owned by the caller");
    }

    @Test
    public void executionRequiresFreshConfirmationEvenAfterDiscovery() {
        FakeBackend backend = new FakeBackend();
        String pkg = "org.mozilla.firefox";
        String fn = "browser.openTab";
        backend.docs.add(Map.of("packageName", pkg, "functionId", fn));
        backend.enabledOverrides.put(pkg + "/" + fn, true);
        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 250L);
        check(bridge.discover(pkg).functions.size() == 1, "discovery confirmed the action");
        backend.enabledOverrides.clear();
        check("APP_FUNCTIONS_FAILED".equals(bridge.execute(pkg, fn, new JSONObject()).refusalCode),
            "an unknown live status cannot authorize a previously discovered action");
        check(backend.lastExecutedPackage == null, "no dispatch without fresh confirmation");
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    @Test
    public void appFunctionNeedsTheOriginalSnapshotAfterEnabledConfirmation() throws Exception {
        String pkg = "org.mozilla.firefox";
        var changes = new java.util.ArrayDeque<Runnable>();
        FakeBackend backend = new FakeBackend() {
            @Override
            public CompletableFuture<Boolean> checkFunctionEnabledAsync(String target, String id) {
                changes.remove().run();
                return CompletableFuture.completedFuture(true);
            }
        };
        var bridge = new AppFunctionsBridge(backend, 250L);
        var executor = new AlphaUiControlExecutor(null, (method, path, body) -> CompletableFuture.completedFuture(
            new AlphaUiControlExecutor.TransportResponse(200, "{\"snapshotId\":9}".getBytes(StandardCharsets.UTF_8))
        ), null, null, () -> true, 0L, bridge, null, null);
        var screen = new AlphaAccessibilityService.CapturedObservation(7, pkg, "Browser", null,
            AlphaControlPolicy.ScreenProtection.ScreenClear, 1, 4, List.of());
        Runnable observe = () -> check(executor.postObservation(null, screen, null,
            AlphaUiControlExecutor.ObservationBody.TARGET, null, () -> true, null) == 9, "target acknowledged");
        var op = new JSONObject().put("type", "app_function_execute").put("expectedPackage", pkg)
            .put("snapshotId", 9).put("functionId", "browser.openTab");
        changes.add(() -> executor.onPhysicalPreemption(pkg));
        changes.add(executor::onScreenOff);
        changes.add(() -> executor.onServiceStateChanged(false));
        changes.add(observe);
        for (int i = 0; i < 4; i++) {
            observe.run();
            var outcome = executor.executeOperation(op, 9, pkg);
            check("refused".equals(outcome.outcome) && "STALE_SNAPSHOT".equals(outcome.refusalCode),
                "revocation or replacement during confirmation retires the operation");
            check(backend.lastExecutedPackage == null, "a late enabled reply cannot dispatch");
        }
        check(changes.isEmpty(), "each interruption occurred during the enabled check");
        changes.add(() -> {});
        check(bridge.execute(pkg, "browser.openTab", new JSONObject(), changes::isEmpty).ok
            && pkg.equals(backend.lastExecutedPackage), "a still-current action dispatches after confirmation");
    }

    @Test
    public void timedOutOrInterruptedChecksNeverDispatchOnLateConfirmation() {
        CompletableFuture<Boolean> late = new CompletableFuture<>();
        FakeBackend backend = new FakeBackend() {
            @Override
            public CompletableFuture<Boolean> checkFunctionEnabledAsync(String pkg, String id) {
                return late;
            }
        };
        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 250L);
        check("APP_FUNCTIONS_FAILED".equals(bridge.execute("org.mozilla.firefox", "tab", new JSONObject()).refusalCode),
            "confirmation must arrive before the deadline");
        Thread.currentThread().interrupt();
        try {
            check("APP_FUNCTION_CANCELLED".equals(bridge.execute("org.mozilla.firefox", "tab", new JSONObject()).refusalCode),
                "a stopped worker cannot dispatch");
            check(Thread.currentThread().isInterrupted(), "preserve interrupt status");
        } finally {
            Thread.interrupted();
        }
        late.complete(true);
        check(backend.lastExecutedPackage == null, "no late dispatch");
    }

    @Test
    public void testExecutionValidationRoutingAndExecutorWiring() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.apiLevel = 36;
        backend.enabledOverrides.put("org.mozilla.firefox/browser.openTab", true);
        backend.enabledOverrides.put("org.mozilla.firefox/browser.disabled", Boolean.FALSE);

        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 2_000L);

        check(
            "BLOCKED_PACKAGE".equals(bridge.execute("com.android.permissioncontroller", "perm.grant", new JSONObject()).refusalCode),
            "blocked package execution refused"
        );
        check(
            "INVALID_FUNCTION_ID".equals(bridge.execute("org.mozilla.firefox", "bad id!", new JSONObject()).refusalCode),
            "invalid function id refused"
        );
        check(
            "APP_FUNCTION_DISABLED".equals(bridge.execute("org.mozilla.firefox", "browser.disabled", new JSONObject()).refusalCode),
            "disabled app function refused before dispatch"
        );

        JSONObject badParams = new JSONObject().put("nested", new JSONObject().put("a", 1));
        check(
            "INVALID_PARAMETERS".equals(bridge.execute("org.mozilla.firefox", "browser.openTab", badParams).refusalCode),
            "non-primitive parameter refused"
        );

        JSONObject goodParams = new JSONObject()
            .put("url", "https://example.org")
            .put("pinned", true)
            .put("count", 2);
        AppFunctionsBridge.ExecutionOutcome ok = bridge.execute("org.mozilla.firefox", "browser.openTab", goodParams);
        check(ok.ok && "t-42".equals(ok.result.getString("tabId")), "valid execution returns structured result");
        check("org.mozilla.firefox".equals(backend.lastExecutedPackage), "routed to target package");
        check("browser.openTab".equals(backend.lastExecutedFunction), "routed to function id");
        check(Long.valueOf(2L).equals(backend.lastExecutedParams.get("count")), "int parameter widened to Long for AppSearch");

        check("APP_FUNCTION_DENIED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(1000)), "error code 1000 maps to DENIED");
        check("INVALID_PARAMETERS".equals(AppFunctionsBridge.mapAppFunctionErrorCode(1001)), "error code 1001 maps to INVALID_PARAMETERS");
        check("APP_FUNCTION_DISABLED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(1002)), "error code 1002 maps to DISABLED");
        check("APP_FUNCTION_NOT_FOUND".equals(AppFunctionsBridge.mapAppFunctionErrorCode(1003)), "error code 1003 maps to NOT_FOUND");
        check("APP_FUNCTION_SYSTEM_ERROR".equals(AppFunctionsBridge.mapAppFunctionErrorCode(2000)), "error code 2000 maps to SYSTEM_ERROR");
        check("APP_FUNCTION_CANCELLED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(2001)), "error code 2001 maps to CANCELLED");
        check("APP_FUNCTION_POLICY_DISALLOWED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(2002)), "error code 2002 maps to POLICY_DISALLOWED");
        check("APP_FUNCTION_EXECUTION_FAILED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(3000)), "error code 3000 maps to EXECUTION_FAILED");

        backend.docs.add(Map.of(
            "packageName", "org.mozilla.firefox",
            "functionId", "browser.openTab",
            "displayName", "Open Tab",
            "parameters", Collections.singletonList("url")
        ));
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> CompletableFuture.completedFuture(
                new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8))
            ),
            null,
            null,
            () -> false,
            0L,
            bridge,
            null,
            null
        );
        AlphaUiControlExecutor.StepOutcome discovered = executor.executeOperation(
            new JSONObject().put("type", "app_functions_discover").put("packageName", "org.mozilla.firefox"),
            0,
            "org.mozilla.firefox"
        );
        check("done".equals(discovered.outcome), "executor app_functions_discover routes through AppFunctionsBridge");
        JSONArray fns = discovered.result.getJSONArray("functions");
        check(fns.length() == 1 && "browser.openTab".equals(fns.getJSONObject(0).getString("functionId")), "executor returns real discovered functions");

        AlphaUiControlExecutor.StepOutcome discoverMismatch = executor.executeOperation(
            new JSONObject().put("type", "app_functions_discover").put("packageName", "com.spotify.music"),
            0,
            "org.mozilla.firefox"
        );
        check(
            "refused".equals(discoverMismatch.outcome) && "PACKAGE_MISMATCH".equals(discoverMismatch.refusalCode),
            "executor app_functions_discover refuses mismatched package against active lease"
        );
    }

    @Test
    public void testAppFunctionExecuteTriggersPostActuationReadbackReceipt() throws Exception {
        check(
            AlphaUiControlExecutor.shouldRefreshPostActuation("app_function_execute"),
            "app_function_execute must trigger a post-actuation readback that completes it"
        );
        check(
            !AlphaUiControlExecutor.shouldRefreshPostActuation("app_functions_discover"),
            "read-only app_functions_discover does not require post-actuation refresh"
        );

        FakeBackend backend = new FakeBackend();
        backend.apiLevel = 36;
        backend.enabledOverrides.put("org.mozilla.firefox/browser.openTab", true);
        backend.nextOutcome = AppFunctionsBridge.ExecutionOutcome.success(
            new JSONObject(Map.of("ok", true, "tabId", "t-99"))
        );
        AppFunctionsBridge bridge = new AppFunctionsBridge(backend, 2_000L);

        JSONObject pendingEnvelope = new JSONObject()
            .put("op", new JSONObject()
                .put("opId", 7)
                .put("boundSnapId", 3)
                .put("expectedPackage", "org.mozilla.firefox")
                .put("op", new JSONObject()
                    .put("type", "app_function_execute")
                    .put("functionId", "browser.openTab")
                    .put("parameters", new JSONObject().put("url", "https://example.org"))));

        java.util.concurrent.atomic.AtomicReference<JSONObject> postedReceipt = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<AlphaUiControlExecutor.Readback> readBack = new java.util.concurrent.atomic.AtomicReference<>();
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> {
                if ("GET".equals(method) && "/api/alpha-control/next".equals(path)) {
                    return CompletableFuture.completedFuture(
                        new AlphaUiControlExecutor.TransportResponse(
                            200,
                            pendingEnvelope.toString().getBytes(StandardCharsets.UTF_8)
                        )
                    );
                }
                if ("POST".equals(method) && "/api/alpha-control/receipt".equals(path) && body != null) {
                    try {
                        postedReceipt.set(new JSONObject(new String(body, StandardCharsets.UTF_8)));
                    } catch (Exception ignored) {
                        postedReceipt.set(null);
                    }
                }
                return CompletableFuture.completedFuture(
                    new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8))
                );
            },
            (op, boundSnapId, expectedPackage) -> {
                AppFunctionsBridge.ExecutionOutcome out = bridge.execute(
                    expectedPackage,
                    op.optString("functionId", ""),
                    op.optJSONObject("parameters")
                );
                return out.ok
                    ? new AlphaUiControlExecutor.StepOutcome("done", null, out.result)
                    : new AlphaUiControlExecutor.StepOutcome("refused", out.refusalCode, null);
            },
            (includeNonInteractive, maxNodes, readback, share) -> {
                readBack.set(readback);
                return 4;
            },
            () -> true,
            0L,
            bridge,
            null,
            null
        );

        executor.pollOnce();
        AlphaUiControlExecutor.Readback readback = readBack.get();
        check(readback != null && readback.opId() == 7, "the post-actuation observation reads back op 7");
        check("t-99".equals(readback.result().getString("tabId")), "the readback carries the AppFunction's structured result");
        check(postedReceipt.get() == null, "an operation completed by its readback posts no second receipt");
    }

    private static final class MapDocumentView implements AppFunctionsBridge.DocumentView {
        private final String docId;
        private final Map<String, Object> props;

        MapDocumentView(String docId, Map<String, Object> props) {
            this.docId = docId;
            this.props = props;
        }

        @Override
        public String id() {
            return docId;
        }

        @Override
        public java.util.Set<String> propertyNames() {
            return props.keySet();
        }

        @Override
        public String[] stringArray(String prop) {
            Object val = props.get(prop);
            return val instanceof String[] arr ? arr : null;
        }

        @Override
        public long[] longArray(String prop) {
            Object val = props.get(prop);
            return val instanceof long[] arr ? arr : null;
        }

        @Override
        public double[] doubleArray(String prop) {
            Object val = props.get(prop);
            return val instanceof double[] arr ? arr : null;
        }

        @Override
        public boolean[] booleanArray(String prop) {
            Object val = props.get(prop);
            return val instanceof boolean[] arr ? arr : null;
        }

        @Override
        public AppFunctionsBridge.DocumentView[] documentArray(String prop) {
            Object val = props.get(prop);
            return val instanceof AppFunctionsBridge.DocumentView[] arr ? arr : null;
        }
    }

    // spec/app/control/index.md, "Android keeps at most 64 entries per AppFunction result property and rejects nonfinite numbers in that prefix"
    @Test
    public void appFunctionReadbackBoundsPrimitiveAndDocumentArraysBeforeCopying() throws Exception {
        long[] ids = new long[4096];
        double[] scores = new double[65];
        boolean[] flags = new boolean[65];
        ids[63] = Long.MAX_VALUE;
        scores[63] = -0.25;
        scores[64] = Double.NaN;
        flags[63] = true;
        var sample = new MapDocumentView("sample", Map.of("ids", ids, "scores", scores, "flags", flags));
        var doc = new MapDocumentView("response", Map.of(
            "nested", new AppFunctionsBridge.DocumentView[] { sample },
            "id", new long[] { 12 }, "score", new double[] { 0.5 }, "flag", new boolean[] { false }
        ));
        JSONObject out = AppFunctionsBridge.documentViewToJson(doc, 0);
        check(out.getLong("id") == 12L && out.getDouble("score") == 0.5 && !out.getBoolean("flag"),
            "one value remains a scalar");
        JSONObject nested = out.getJSONObject("nested");
        for (String field : List.of("ids", "scores", "flags")) {
            check(nested.getJSONArray(field).length() == 64, "only the first 64 entries of " + field + " travel");
        }
        check(nested.getJSONArray("ids").getLong(63) == Long.MAX_VALUE
                && nested.getJSONArray("scores").getDouble(63) == -0.25 && nested.getJSONArray("flags").getBoolean(63),
            "preserve the last retained element and ignore the tail");

        var children = new String[65];
        java.util.Arrays.fill(children, "child");
        var wrapped = new AtomicInteger();
        var views = AppFunctionsBridge.wrapDocuments(children, id -> {
            wrapped.incrementAndGet();
            return new MapDocumentView(id, Map.of());
        });
        check(views.length == 64 && wrapped.get() == 64, "no wrapper allocated for a discarded child");
    }

    // spec/app/control/index.md, "Android keeps at most 64 entries per AppFunction result property and rejects nonfinite numbers in that prefix"
    @Test
    public void appFunctionReadbackRejectsNonfiniteScalarsAndRetainedArrayItems() {
        for (double bad : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
            double[] scores = new double[65];
            scores[63] = bad;
            for (double[] values : List.of(new double[] { bad }, scores)) {
                var inner = new MapDocumentView("item", Map.of("values", values));
                var doc = new MapDocumentView("reply", Map.of("items", new AppFunctionsBridge.DocumentView[] { inner }));
                org.junit.Assert.assertThrows(org.json.JSONException.class, () -> AppFunctionsBridge.documentViewToJson(doc, 0));
            }
        }
    }

    @Test
    public void testDocumentViewPreservesStringAndNestedDocumentArrays() throws Exception {
        Map<String, Object> metaProps = new LinkedHashMap<>();
        metaProps.put("packageName", new String[] { "org.mozilla.firefox" });
        metaProps.put("functionId", new String[] { "browser.searchTabs" });
        metaProps.put("parameters", new String[] { "query", "limit" });
        metaProps.put("enabledByDefault", new boolean[] { true });
        Map<String, Object> extracted = AppFunctionsBridge.extractDocumentViewMap(new MapDocumentView("meta-1", metaProps));
        AppFunctionsBridge.FunctionSchema parsed = AppFunctionsBridge.parseMetadataRecord(extracted, "org.mozilla.firefox");
        check(parsed != null, "metadata record with string array parameters parses cleanly");
        check(List.of("query", "limit").equals(parsed.parameterNames), "all string array parameters are preserved");

        Map<String, Object> singleParamProps = new LinkedHashMap<>();
        singleParamProps.put("packageName", new String[] { "org.mozilla.firefox" });
        singleParamProps.put("functionId", new String[] { "browser.openTab" });
        singleParamProps.put("parameters", new String[] { "url" });
        AppFunctionsBridge.FunctionSchema singleParsed = AppFunctionsBridge.parseMetadataRecord(
            AppFunctionsBridge.extractDocumentViewMap(new MapDocumentView("meta-2", singleParamProps)),
            "org.mozilla.firefox"
        );
        check(singleParsed != null && List.of("url").equals(singleParsed.parameterNames), "single string array parameter is preserved");

        MapDocumentView item1 = new MapDocumentView("item-1", Map.of("title", new String[] { "First" }, "rank", new long[] { 1L }));
        MapDocumentView item2 = new MapDocumentView("item-2", Map.of("title", new String[] { "Second" }, "rank", new long[] { 2L }));
        Map<String, Object> resultProps = new LinkedHashMap<>();
        resultProps.put("summary", new String[] { "Found 2 tabs" });
        resultProps.put("tags", new String[] { "alpha", "beta", "gamma" });
        resultProps.put("items", new AppFunctionsBridge.DocumentView[] { item1, item2 });

        JSONObject serialized = AppFunctionsBridge.documentViewToJson(new MapDocumentView("res-1", resultProps), 0);
        check("Found 2 tabs".equals(serialized.getString("summary")), "single-element string remains scalar");
        JSONArray tags = serialized.getJSONArray("tags");
        check(tags.length() == 3 && "alpha".equals(tags.getString(0)) && "gamma".equals(tags.getString(2)), "multi-element string array preserved");
        JSONArray items = serialized.getJSONArray("items");
        check(items.length() == 2, "multi-element nested document array preserved");
        check("First".equals(items.getJSONObject(0).getString("title")), "first nested document preserved");
        check("Second".equals(items.getJSONObject(1).getString("title")) && items.getJSONObject(1).getLong("rank") == 2L, "second nested document preserved");
    }
}
