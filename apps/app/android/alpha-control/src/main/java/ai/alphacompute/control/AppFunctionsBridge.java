// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
package ai.alphacompute.control;

import android.app.appfunctions.AppFunctionException;
import android.app.appfunctions.AppFunctionManager;
import android.app.appfunctions.ExecuteAppFunctionRequest;
import android.app.appfunctions.ExecuteAppFunctionResponse;
import android.app.appsearch.AppSearchManager;
import android.app.appsearch.AppSearchResult;
import android.app.appsearch.GenericDocument;
import android.app.appsearch.GlobalSearchSession;
import android.app.appsearch.SearchResult;
import android.app.appsearch.SearchResults;
import android.app.appsearch.SearchSpec;
import android.content.Context;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OutcomeReceiver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Typed bridge for Android 16+/17 (API 36/37) {@link AppFunctionManager} and {@link AppSearchManager}
 * schema discovery and structured tool execution, with safe API &lt; 36 fallback and strict per-app
 * anti-bloat schema scoping.
 */
public final class AppFunctionsBridge {
    /** Minimum Android API level that ships AppFunctionManager. */
    public static final int MIN_APP_FUNCTIONS_API = 36;

    /** Maximum functions returned per app to keep prompt schemas compact. */
    public static final int MAX_FUNCTIONS_PER_APP = 16;

    /** Maximum description characters kept per discovered AppFunction. */
    public static final int MAX_DESCRIPTION_CHARS = 120;

    /** Maximum parameter entries accepted or reported for a single AppFunction. */
    public static final int MAX_PARAMETERS_PER_FUNCTION = 16;

    private static final long DEFAULT_TIMEOUT_MS = 10_000L;
    private static final int DISCOVERY_PAGE_SIZE = MAX_FUNCTIONS_PER_APP * 2;
    private static final int MAX_RESULT_ARRAY_ITEMS = 64;
    private static final Pattern FUNCTION_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_.:/-]{1,160}$");
    private static final String SYSTEM_METADATA_PACKAGE = "android";
    private static final String STATIC_METADATA_SCHEMA = "AppFunctionStaticMetadata";

    /** Compact schema descriptor for a discovered Android AppFunction. */
    public static final class FunctionSchema {
        public final String functionId;
        public final String packageName;
        public final String displayName;
        public final String description;
        public final String schemaCategory;
        public final String schemaName;
        public final boolean enabled;
        public final List<String> parameterNames;

        public FunctionSchema(
            String functionId,
            String packageName,
            String displayName,
            String description,
            String schemaCategory,
            String schemaName,
            boolean enabled,
            List<String> parameterNames
        ) {
            this.functionId = functionId;
            this.packageName = packageName;
            this.displayName = displayName;
            this.description = description;
            this.schemaCategory = schemaCategory;
            this.schemaName = schemaName;
            this.enabled = enabled;
            this.parameterNames = parameterNames == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(parameterNames));
        }

        /** Serialize into a compact JSON representation suitable for the resident agent. */
        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("functionId", functionId);
            obj.put("packageName", packageName);
            if (!displayName.isEmpty()) obj.put("displayName", displayName);
            if (!description.isEmpty()) obj.put("description", description);
            if (!schemaCategory.isEmpty()) obj.put("schemaCategory", schemaCategory);
            if (!schemaName.isEmpty()) obj.put("schemaName", schemaName);
            obj.put("enabled", enabled);
            obj.put("parameters", new JSONArray(parameterNames));
            return obj;
        }
    }

    /** Structured discovery outcome returned to AlphaUiControlExecutor. */
    public static final class DiscoveryOutcome {
        public final boolean ok;
        public final String refusalCode;
        public final int apiLevel;
        public final String packageName;
        public final List<FunctionSchema> functions;

        private DiscoveryOutcome(
            boolean ok,
            String refusalCode,
            int apiLevel,
            String packageName,
            List<FunctionSchema> functions
        ) {
            this.ok = ok;
            this.refusalCode = refusalCode;
            this.apiLevel = apiLevel;
            this.packageName = packageName;
            this.functions = functions == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(functions));
        }

        public static DiscoveryOutcome success(int apiLevel, String packageName, List<FunctionSchema> functions) {
            return new DiscoveryOutcome(true, null, apiLevel, packageName, functions);
        }

        public static DiscoveryOutcome refused(String refusalCode, int apiLevel, String packageName) {
            return new DiscoveryOutcome(false, refusalCode, apiLevel, packageName, Collections.emptyList());
        }

        /** Convert into a compact JSON payload for native receipts. */
        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("apiLevel", apiLevel);
            obj.put("packageName", packageName);
            JSONArray array = new JSONArray();
            for (FunctionSchema fn : functions) {
                array.put(fn.toJson());
            }
            obj.put("functions", array);
            return obj;
        }
    }

    /** Structured execution outcome returned to AlphaUiControlExecutor. */
    public static final class ExecutionOutcome {
        public final boolean ok;
        public final String refusalCode;
        public final JSONObject result;

        private ExecutionOutcome(boolean ok, String refusalCode, JSONObject result) {
            this.ok = ok;
            this.refusalCode = refusalCode;
            this.result = result;
        }

        public static ExecutionOutcome success(JSONObject result) {
            return new ExecutionOutcome(true, null, result);
        }

        public static ExecutionOutcome refused(String refusalCode) {
            return new ExecutionOutcome(false, refusalCode, null);
        }
    }

    /** Pluggable backend seam so API 36/37 calls work live while remaining unit-testable on JVM. */
    public interface Backend {
        int apiLevel();
        boolean isAvailable();
        List<Map<String, Object>> queryMetadataDocuments(String targetPackage) throws Exception;
        CompletableFuture<Boolean> checkFunctionEnabledAsync(String targetPackage, String functionId);
        ExecutionOutcome executeFunction(
            String targetPackage,
            String functionId,
            Map<String, Object> parameters,
            long timeoutMs
        );
    }

    private final Backend backend;
    private final long timeoutMs;

    /** Construct a live AppFunctionsBridge bound to the Android application context. */
    public AppFunctionsBridge(Context context) {
        this(createPlatformBackend(context), DEFAULT_TIMEOUT_MS);
    }

    /** Construct an AppFunctionsBridge backed by an explicit backend (for JVM testing). */
    public AppFunctionsBridge(Backend backend, long timeoutMs) {
        this.backend = backend;
        this.timeoutMs = Math.max(250L, timeoutMs);
    }

    /** Whether Android 16+/17 AppFunctionManager is live on this runtime. */
    public boolean isAvailable() {
        try {
            return backend != null && backend.apiLevel() >= MIN_APP_FUNCTIONS_API && backend.isAvailable();
        } catch (LinkageError missingPlatformApi) {
            return false;
        }
    }

    /** Discover enabled, compact AppFunction schemas for a single non-blocked package. */
    public DiscoveryOutcome discover(String packageName) {
        int api = backend == null ? 0 : backend.apiLevel();
        String pkg = packageName == null ? "" : packageName.trim();
        if (!isAvailable()) {
            return DiscoveryOutcome.refused("APP_FUNCTIONS_UNAVAILABLE", api, pkg);
        }
        if (!pkg.isEmpty()) {
            if (!AlphaControlPolicy.isValidPackageName(pkg) || AlphaControlPolicy.isBlockedTarget(pkg, null)) {
                return DiscoveryOutcome.refused("BLOCKED_PACKAGE", api, pkg);
            }
        }
        try {
            List<Map<String, Object>> docs = backend.queryMetadataDocuments(pkg);
            if (docs == null) return DiscoveryOutcome.refused("APP_FUNCTIONS_FAILED", api, pkg);
            Map<FunctionSchema, CompletableFuture<Boolean>> checks = new LinkedHashMap<>();
            for (Map<String, Object> doc : docs) {
                if (checks.size() >= DISCOVERY_PAGE_SIZE) break;
                FunctionSchema schema = parseMetadataRecord(doc, pkg);
                if (schema == null || AlphaControlPolicy.isBlockedTarget(schema.packageName, null)) continue;
                checks.put(schema, backend.checkFunctionEnabledAsync(schema.packageName, schema.functionId));
            }
            CompletableFuture.allOf(checks.values().toArray(new CompletableFuture<?>[0]))
                .get(Math.min(timeoutMs, 2_000L), TimeUnit.MILLISECONDS);
            List<FunctionSchema> parsed = new ArrayList<>();
            boolean unknown = docs.size() > DISCOVERY_PAGE_SIZE;
            for (Map.Entry<FunctionSchema, CompletableFuture<Boolean>> check : checks.entrySet()) {
                Boolean enabled = check.getValue().getNow(null);
                if (enabled == null) unknown = true;
                if (!Boolean.TRUE.equals(enabled)) continue;
                FunctionSchema schema = check.getKey();
                parsed.add(new FunctionSchema(
                    schema.functionId,
                    schema.packageName,
                    schema.displayName,
                    schema.description,
                    schema.schemaCategory,
                    schema.schemaName,
                    true,
                    schema.parameterNames
                ));
                if (parsed.size() == MAX_FUNCTIONS_PER_APP) break;
            }
            if (unknown && parsed.isEmpty()) return DiscoveryOutcome.refused("APP_FUNCTIONS_FAILED", api, pkg);
            return DiscoveryOutcome.success(api, pkg, parsed);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return DiscoveryOutcome.refused("APP_FUNCTIONS_FAILED", api, pkg);
        } catch (SecurityException denied) {
            return DiscoveryOutcome.refused("APP_FUNCTIONS_DENIED", api, pkg);
        } catch (Exception | LinkageError failed) {
            return DiscoveryOutcome.refused("APP_FUNCTIONS_FAILED", api, pkg);
        }
    }

    /** Validate and execute a single typed AppFunction call on a non-blocked target package. */
    public ExecutionOutcome execute(String packageName, String functionId, JSONObject rawParameters) {
        return execute(packageName, functionId, rawParameters, () -> true);
    }

    // spec/app/control/index.md, "The agent dispatches one operation at a time only under an active reconciled lease on a clear unblocked screen with no takeover pause, binding the exact live snapshot for every UI operation"
    ExecutionOutcome execute(String packageName, String functionId, JSONObject rawParameters, BooleanSupplier current) {
        if (!isAvailable()) {
            return ExecutionOutcome.refused("APP_FUNCTIONS_UNAVAILABLE");
        }
        String pkg = packageName == null ? "" : packageName.trim();
        if (!AlphaControlPolicy.isValidPackageName(pkg) || AlphaControlPolicy.isBlockedTarget(pkg, null)) {
            return ExecutionOutcome.refused("BLOCKED_PACKAGE");
        }
        String fnId = functionId == null ? "" : functionId.trim();
        if (!isValidFunctionId(fnId)) {
            return ExecutionOutcome.refused("INVALID_FUNCTION_ID");
        }
        Map<String, Object> validatedParams = parsePrimitiveParameters(rawParameters);
        if (validatedParams == null) {
            return ExecutionOutcome.refused("INVALID_PARAMETERS");
        }
        try {
            Boolean enabled = backend.checkFunctionEnabledAsync(pkg, fnId)
                .get(Math.min(timeoutMs, 2_000L), TimeUnit.MILLISECONDS);
            if (enabled == null) return ExecutionOutcome.refused("APP_FUNCTIONS_FAILED");
            if (!enabled) return ExecutionOutcome.refused("APP_FUNCTION_DISABLED");
            if (Thread.currentThread().isInterrupted()) return ExecutionOutcome.refused("APP_FUNCTION_CANCELLED");
            if (!current.getAsBoolean()) return ExecutionOutcome.refused("STALE_SNAPSHOT");
            if (Thread.currentThread().isInterrupted()) return ExecutionOutcome.refused("APP_FUNCTION_CANCELLED");
            return backend.executeFunction(pkg, fnId, validatedParams, timeoutMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return ExecutionOutcome.refused("APP_FUNCTION_CANCELLED");
        } catch (java.util.concurrent.ExecutionException | TimeoutException unavailable) {
            return ExecutionOutcome.refused("APP_FUNCTIONS_FAILED");
        } catch (SecurityException denied) {
            return ExecutionOutcome.refused("APP_FUNCTION_DENIED");
        } catch (RuntimeException | LinkageError failed) {
            return ExecutionOutcome.refused("APP_FUNCTION_EXECUTION_FAILED");
        }
    }

    /** Validate an AppFunction identifier against safe character and length rules. */
    public static boolean isValidFunctionId(String functionId) {
        return functionId != null && FUNCTION_ID_PATTERN.matcher(functionId.trim()).matches();
    }

    /** Extract and validate bounded primitive parameters from a JSON object. */
    public static Map<String, Object> parsePrimitiveParameters(JSONObject rawParameters) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (rawParameters == null) return out;
        Iterator<String> keys = rawParameters.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key == null || key.isEmpty() || key.length() > 80 || out.size() >= MAX_PARAMETERS_PER_FUNCTION) {
                return null;
            }
            Object value = rawParameters.opt(key);
            if (value == null || JSONObject.NULL.equals(value)) {
                return null;
            }
            if (value instanceof String str) {
                if (str.length() > 1024 || str.indexOf('\0') >= 0) return null;
                out.put(key, str);
            } else if (value instanceof Boolean bool) {
                out.put(key, bool);
            } else if (value instanceof Integer || value instanceof Long) {
                out.put(key, ((Number) value).longValue());
            } else if (value instanceof Number num) {
                double d = num.doubleValue();
                if (!Double.isFinite(d)) return null;
                out.put(key, d);
            } else {
                return null;
            }
        }
        return out;
    }

    /** Parse a raw AppSearch metadata property map into a compact {@link FunctionSchema}. */
    public static FunctionSchema parseMetadataRecord(Map<String, Object> record, String packageFilter) {
        if (record == null || record.isEmpty()) return null;
        String pkg = firstNonEmptyString(record, "packageName", "package");
        String functionId = firstNonEmptyString(record, "functionId", "id");
        if (pkg.isEmpty() && functionId.contains("/")) {
            int slash = functionId.indexOf('/');
            pkg = functionId.substring(0, slash);
            functionId = functionId.substring(slash + 1);
        }
        if (!AlphaControlPolicy.isValidPackageName(pkg) || !isValidFunctionId(functionId)) {
            return null;
        }
        if (packageFilter != null && !packageFilter.isEmpty() && !packageFilter.equals(pkg)) {
            return null;
        }
        String displayName = truncate(firstNonEmptyString(record, "displayName", "title", "schemaName"), 64);
        String description = truncate(firstNonEmptyString(record, "description", "summary"), MAX_DESCRIPTION_CHARS);
        String schemaCategory = truncate(firstNonEmptyString(record, "schemaCategory", "category"), 48);
        String schemaName = truncate(firstNonEmptyString(record, "schemaName", "name"), 64);
        boolean enabledByDefault = readBoolean(record.get("enabledByDefault"), true);
        boolean enabled = readBoolean(record.get("enabled"), enabledByDefault);
        List<String> params = readStringList(record.get("parameters"), MAX_PARAMETERS_PER_FUNCTION);
        return new FunctionSchema(
            functionId,
            pkg,
            displayName,
            description,
            schemaCategory,
            schemaName,
            enabled,
            params
        );
    }

    /** Translate an Android AppFunctionException error code into a canonical refusal code. */
    public static String mapAppFunctionErrorCode(int errorCode) {
        switch (errorCode) {
            case 1000:
                return "APP_FUNCTION_DENIED";
            case 1001:
                return "INVALID_PARAMETERS";
            case 1002:
                return "APP_FUNCTION_DISABLED";
            case 1003:
                return "APP_FUNCTION_NOT_FOUND";
            case 2000:
                return "APP_FUNCTION_SYSTEM_ERROR";
            case 2001:
                return "APP_FUNCTION_CANCELLED";
            case 2002:
                return "APP_FUNCTION_POLICY_DISALLOWED";
            default:
                return "APP_FUNCTION_EXECUTION_FAILED";
        }
    }

    private static String firstNonEmptyString(Map<String, Object> record, String... keys) {
        for (String key : keys) {
            Object val = record.get(key);
            if (val instanceof String s) {
                String trimmed = s.trim();
                if (!trimmed.isEmpty()) return trimmed;
            }
        }
        return "";
    }

    private static boolean readBoolean(Object value, boolean fallback) {
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) return Boolean.parseBoolean(s.trim());
        return fallback;
    }

    private static List<String> readStringList(Object value, int limit) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                if (out.size() >= limit) break;
                if (item instanceof String s && !s.trim().isEmpty()) {
                    out.add(truncate(s.trim(), 64));
                }
            }
        } else if (value instanceof String[] array) {
            for (String s : array) {
                if (out.size() >= limit) break;
                if (s != null && !s.trim().isEmpty()) {
                    out.add(truncate(s.trim(), 64));
                }
            }
        } else if (value instanceof String single) {
            String trimmed = single.trim();
            if (!trimmed.isEmpty() && limit > 0) {
                out.add(truncate(trimmed, 64));
            }
        }
        return out;
    }

    interface DocumentView {
        String id();
        Set<String> propertyNames();
        String[] stringArray(String prop);
        long[] longArray(String prop);
        double[] doubleArray(String prop);
        boolean[] booleanArray(String prop);
        DocumentView[] documentArray(String prop);
    }

    static Map<String, Object> extractDocumentViewMap(DocumentView doc) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", doc.id());
        Set<String> propNames = doc.propertyNames();
        if (propNames == null) return map;
        for (String prop : propNames) {
            String[] strArray = doc.stringArray(prop);
            if (strArray != null && strArray.length > 0) {
                map.put(prop, strArray.length == 1 && !"parameters".equals(prop) ? strArray[0] : strArray);
                continue;
            }
            boolean[] boolArray = doc.booleanArray(prop);
            if (boolArray != null && boolArray.length > 0) {
                map.put(prop, boolArray[0]);
                continue;
            }
            DocumentView[] subDocs = doc.documentArray(prop);
            if (subDocs != null && subDocs.length > 0 && "parameters".equals(prop)) {
                List<String> paramNames = new ArrayList<>();
                for (DocumentView sub : subDocs) {
                    if (sub == null) continue;
                    String[] names = sub.stringArray("name");
                    if (names != null && names.length > 0 && names[0] != null && !names[0].isEmpty()) {
                        paramNames.add(names[0]);
                    }
                }
                map.put("parameters", paramNames);
            }
        }
        return map;
    }

    // spec/app/control/index.md, "Android keeps at most 64 entries per AppFunction result property and rejects nonfinite numbers in that prefix"
    private static Object primitiveResult(int count, IntFunction<Object> read) throws JSONException {
        if (count == 1) return checkedPrimitive(read.apply(0));
        JSONArray items = new JSONArray();
        for (int i = 0; i < Math.min(count, MAX_RESULT_ARRAY_ITEMS); i++) {
            items.put(checkedPrimitive(read.apply(i)));
        }
        return items;
    }

    private static Object checkedPrimitive(Object value) throws JSONException {
        if (value instanceof Double number && !Double.isFinite(number)) {
            throw new JSONException("Invalid AppFunction number");
        }
        return value;
    }

    static <T> DocumentView[] wrapDocuments(T[] raw, Function<T, DocumentView> wrap) {
        if (raw == null) return null;
        DocumentView[] documents = new DocumentView[Math.min(raw.length, MAX_RESULT_ARRAY_ITEMS)];
        for (int i = 0; i < documents.length; i++) {
            if (raw[i] != null) documents[i] = wrap.apply(raw[i]);
        }
        return documents;
    }

    static JSONObject documentViewToJson(DocumentView doc, int depth) throws JSONException {
        JSONObject obj = new JSONObject();
        if (doc == null || depth > 3) return obj;
        Set<String> propNames = doc.propertyNames();
        if (propNames == null) return obj;
        for (String prop : propNames) {
            String[] strings = doc.stringArray(prop);
            if (strings != null && strings.length > 0) {
                if (strings.length == 1) {
                    obj.put(prop, truncate(strings[0], 1024));
                } else {
                    JSONArray arr = new JSONArray();
                    int limit = Math.min(strings.length, MAX_RESULT_ARRAY_ITEMS);
                    for (int i = 0; i < limit; i++) {
                        if (strings[i] != null) arr.put(truncate(strings[i], 1024));
                    }
                    obj.put(prop, arr);
                }
                continue;
            }
            long[] longs = doc.longArray(prop);
            if (longs != null && longs.length > 0) {
                obj.put(prop, primitiveResult(longs.length, i -> longs[i]));
                continue;
            }
            double[] doubles = doc.doubleArray(prop);
            if (doubles != null && doubles.length > 0) {
                obj.put(prop, primitiveResult(doubles.length, i -> doubles[i]));
                continue;
            }
            boolean[] bools = doc.booleanArray(prop);
            if (bools != null && bools.length > 0) {
                obj.put(prop, primitiveResult(bools.length, i -> bools[i]));
                continue;
            }
            DocumentView[] nestedDocs = doc.documentArray(prop);
            if (nestedDocs != null && nestedDocs.length > 0) {
                if (nestedDocs.length == 1) {
                    if (nestedDocs[0] != null) {
                        obj.put(prop, documentViewToJson(nestedDocs[0], depth + 1));
                    }
                } else {
                    JSONArray arr = new JSONArray();
                    int limit = Math.min(nestedDocs.length, MAX_RESULT_ARRAY_ITEMS);
                    for (int i = 0; i < limit; i++) {
                        if (nestedDocs[i] != null) {
                            arr.put(documentViewToJson(nestedDocs[i], depth + 1));
                        }
                    }
                    obj.put(prop, arr);
                }
            }
        }
        return obj;
    }

    private static String truncate(String text, int maxLen) {
        if (text == null) return "";
        return text.length() <= maxLen ? text : text.substring(0, maxLen);
    }

    private static Backend createPlatformBackend(Context context) {
        if (context == null || Build.VERSION.SDK_INT < MIN_APP_FUNCTIONS_API) {
            return new UnavailableBackend(Build.VERSION.SDK_INT);
        }
        try {
            return new Api36Backend(context.getApplicationContext());
        } catch (LinkageError missingPlatformApi) {
            return new UnavailableBackend(Build.VERSION.SDK_INT);
        }
    }

    private static final class UnavailableBackend implements Backend {
        private final int sdkInt;

        UnavailableBackend(int sdkInt) {
            this.sdkInt = sdkInt;
        }

        @Override
        public int apiLevel() {
            return sdkInt;
        }

        @Override
        public boolean isAvailable() {
            return false;
        }

        @Override
        public List<Map<String, Object>> queryMetadataDocuments(String targetPackage) {
            return Collections.emptyList();
        }

        @Override
        public CompletableFuture<Boolean> checkFunctionEnabledAsync(String targetPackage, String functionId) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public ExecutionOutcome executeFunction(
            String targetPackage,
            String functionId,
            Map<String, Object> parameters,
            long timeoutMs
        ) {
            return ExecutionOutcome.refused("APP_FUNCTIONS_UNAVAILABLE");
        }
    }

    static <T> T awaitSession(CompletableFuture<T> future, long timeoutMs, Consumer<T> close) throws Exception {
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException abandoned) {
            future.thenAccept(session -> {
                if (session != null) close.accept(session);
            });
            throw abandoned;
        }
    }

    /**
     * Real Android 16+/17 (API 36/37) backend isolated in a nested class so API &lt; 36 runtimes
     * never load API 36 classes.
     */
    @android.annotation.TargetApi(MIN_APP_FUNCTIONS_API)
    private static final class Api36Backend implements Backend {
        private final Context appContext;
        private static final ExecutorService CALLBACKS = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "alpha-appfunctions");
            thread.setDaemon(true);
            return thread;
        });

        Api36Backend(Context appContext) {
            this.appContext = appContext;
        }

        @Override
        public int apiLevel() {
            return Build.VERSION.SDK_INT;
        }

        @Override
        public boolean isAvailable() {
            try {
                return appContext.getSystemService(AppFunctionManager.class) != null;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        @Override
        public List<Map<String, Object>> queryMetadataDocuments(String targetPackage) throws Exception {
            AppSearchManager searchManager = appContext.getSystemService(AppSearchManager.class);
            if (searchManager == null) {
                throw new IllegalStateException("AppSearch unavailable");
            }
            CompletableFuture<GlobalSearchSession> sessionFuture = new CompletableFuture<>();
            searchManager.createGlobalSearchSession(CALLBACKS, (AppSearchResult<GlobalSearchSession> res) -> {
                if (res != null && res.isSuccess() && res.getResultValue() != null) {
                    sessionFuture.complete(res.getResultValue());
                } else {
                    sessionFuture.completeExceptionally(new IllegalStateException("AppSearch session unavailable"));
                }
            });
            GlobalSearchSession session = awaitSession(sessionFuture, 5_000L, GlobalSearchSession::close);
            try {
                SearchSpec.Builder specBuilder = new SearchSpec.Builder()
                    .addFilterPackageNames(SYSTEM_METADATA_PACKAGE)
                    .setResultCountPerPage(DISCOVERY_PAGE_SIZE);
                if (targetPackage != null && !targetPackage.isEmpty()) {
                    specBuilder.addFilterSchemas(
                        STATIC_METADATA_SCHEMA,
                        STATIC_METADATA_SCHEMA + "-" + targetPackage
                    );
                } else {
                    specBuilder.addFilterSchemas(STATIC_METADATA_SCHEMA);
                }
                SearchResults results = session.search("", specBuilder.build());
                try {
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    List<Map<String, Object>> records = new ArrayList<>();
                    while (records.size() <= DISCOVERY_PAGE_SIZE) {
                        CompletableFuture<List<SearchResult>> pageFuture = new CompletableFuture<>();
                        results.getNextPage(CALLBACKS, (AppSearchResult<List<SearchResult>> page) -> {
                            if (page != null && page.isSuccess() && page.getResultValue() != null) {
                                pageFuture.complete(page.getResultValue());
                            } else {
                                pageFuture.completeExceptionally(new IllegalStateException("AppSearch page unavailable"));
                            }
                        });
                        List<SearchResult> rows = pageFuture.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                        if (rows.isEmpty()) break;
                        for (SearchResult row : rows) {
                            records.add(extractDocumentMap(row.getGenericDocument()));
                            if (records.size() > DISCOVERY_PAGE_SIZE) break;
                        }
                    }
                    return records;
                } finally {
                    results.close();
                }
            } finally {
                session.close();
            }
        }

        @Override
        public CompletableFuture<Boolean> checkFunctionEnabledAsync(String targetPackage, String functionId) {
            AppFunctionManager manager = appContext.getSystemService(AppFunctionManager.class);
            if (manager == null) return CompletableFuture.completedFuture(null);
            CompletableFuture<Boolean> future = new CompletableFuture<>();
            try {
                manager.isAppFunctionEnabled(
                    functionId,
                    targetPackage,
                    CALLBACKS,
                    new OutcomeReceiver<Boolean, Exception>() {
                        @Override
                        public void onResult(Boolean result) {
                            future.complete(result);
                        }

                        @Override
                        public void onError(Exception error) {
                            future.complete(null);
                        }
                    }
                );
            } catch (RuntimeException unavailable) {
                future.complete(null);
            }
            return future;
        }

        @Override
        public ExecutionOutcome executeFunction(
            String targetPackage,
            String functionId,
            Map<String, Object> parameters,
            long timeoutMs
        ) {
            AppFunctionManager manager = appContext.getSystemService(AppFunctionManager.class);
            if (manager == null) {
                return ExecutionOutcome.refused("APP_FUNCTIONS_UNAVAILABLE");
            }
            GenericDocument paramsDoc = buildParametersDocument(parameters);
            ExecuteAppFunctionRequest request = new ExecuteAppFunctionRequest.Builder(targetPackage, functionId)
                .setParameters(paramsDoc)
                .build();
            CancellationSignal signal = new CancellationSignal();
            CompletableFuture<ExecutionOutcome> future = new CompletableFuture<>();
            manager.executeAppFunction(
                request,
                CALLBACKS,
                signal,
                new OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>() {
                    @Override
                    public void onResult(ExecuteAppFunctionResponse response) {
                        try {
                            JSONObject out = new JSONObject();
                            out.put("packageName", targetPackage);
                            out.put("functionId", functionId);
                            GenericDocument resultDoc = response == null ? null : response.getResultDocument();
                            if (resultDoc != null) {
                                out.put("result", documentToJson(resultDoc, 0));
                            }
                            future.complete(ExecutionOutcome.success(out));
                        } catch (JSONException failed) {
                            future.complete(ExecutionOutcome.refused("APP_FUNCTION_RESPONSE_INVALID"));
                        }
                    }

                    @Override
                    public void onError(AppFunctionException error) {
                        String code = error == null
                            ? "APP_FUNCTION_EXECUTION_FAILED"
                            : mapAppFunctionErrorCode(error.getErrorCode());
                        future.complete(ExecutionOutcome.refused(code));
                    }
                }
            );
            try {
                return future.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timedOut) {
                signal.cancel();
                return ExecutionOutcome.refused("APP_FUNCTION_TIMEOUT");
            } catch (InterruptedException interrupted) {
                signal.cancel();
                Thread.currentThread().interrupt();
                return ExecutionOutcome.refused("APP_FUNCTION_CANCELLED");
            } catch (Exception failed) {
                signal.cancel();
                return ExecutionOutcome.refused("APP_FUNCTION_EXECUTION_FAILED");
            }
        }

        private static GenericDocument buildParametersDocument(Map<String, Object> parameters) {
            @SuppressWarnings("rawtypes")
            GenericDocument.Builder<?> builder = new GenericDocument.Builder<>("", "", "AppFunctionParameters");
            for (Map.Entry<String, Object> entry : parameters.entrySet()) {
                String key = entry.getKey();
                Object value = entry.getValue();
                if (value instanceof String s) {
                    builder.setPropertyString(key, s);
                } else if (value instanceof Boolean b) {
                    builder.setPropertyBoolean(key, b);
                } else if (value instanceof Long l) {
                    builder.setPropertyLong(key, l);
                } else if (value instanceof Double d) {
                    builder.setPropertyDouble(key, d);
                }
            }
            return builder.build();
        }

        private static DocumentView wrapGenericDocument(GenericDocument doc) {
            return new DocumentView() {
                @Override
                public String id() {
                    return doc.getId();
                }

                @Override
                public Set<String> propertyNames() {
                    return doc.getPropertyNames();
                }

                @Override
                public String[] stringArray(String prop) {
                    return doc.getPropertyStringArray(prop);
                }

                @Override
                public long[] longArray(String prop) {
                    return doc.getPropertyLongArray(prop);
                }

                @Override
                public double[] doubleArray(String prop) {
                    return doc.getPropertyDoubleArray(prop);
                }

                @Override
                public boolean[] booleanArray(String prop) {
                    return doc.getPropertyBooleanArray(prop);
                }

                @Override
                public DocumentView[] documentArray(String prop) {
                    return wrapDocuments(doc.getPropertyDocumentArray(prop), Api36Backend::wrapGenericDocument);
                }
            };
        }

        private static Map<String, Object> extractDocumentMap(GenericDocument doc) {
            return extractDocumentViewMap(wrapGenericDocument(doc));
        }

        private static JSONObject documentToJson(GenericDocument doc, int depth) throws JSONException {
            return documentViewToJson(wrapGenericDocument(doc), depth);
        }
    }
}
