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
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/** JUnit tests covering Android 16+/17 AppFunctions schema parsing, filtering, fallback, and execution routing. */
public final class AppFunctionsBridgeTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class FakeBackend implements AppFunctionsBridge.Backend {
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
        public Boolean checkFunctionEnabled(String targetPackage, String functionId) {
            return enabledOverrides.get(targetPackage + "/" + functionId);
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
    public void testDiscoveryFilteringCompactScopingAndBlockedPackages() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.apiLevel = 37;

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
    public void testExecutionValidationRoutingAndExecutorWiring() throws Exception {
        FakeBackend backend = new FakeBackend();
        backend.apiLevel = 36;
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

        check("APP_FUNCTION_DENIED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(2000)), "error code 2000 maps to DENIED");
        check("APP_FUNCTION_NOT_FOUND".equals(AppFunctionsBridge.mapAppFunctionErrorCode(1003)), "error code 1003 maps to NOT_FOUND");
        check("APP_FUNCTION_DISABLED".equals(AppFunctionsBridge.mapAppFunctionErrorCode(1002)), "error code 1002 maps to DISABLED");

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
    }
}
