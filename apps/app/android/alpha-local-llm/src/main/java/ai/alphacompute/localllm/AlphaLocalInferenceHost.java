package ai.alphacompute.localllm;

import ai.alphacompute.localllm.AlphaLocalModelManager.Activation;
import ai.alphacompute.localllm.AlphaLocalModelManager.ModelRefusedException;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/**
 * Isolated text-generation host serving {@code apps/agent} over a private owner-only
 * Unix domain socket ({@code files/ipc/local-llm.sock}, {@code 0600}), backed by
 * {@code libelizainference.so} via {@code ai.eliza.voice.VoiceNative} reflection.
 */
public final class AlphaLocalInferenceHost {
    /** Relative path inside the application's files directory for the private local-LLM socket. */
    public static final String SOCKET_RELATIVE_PATH = "ipc/local-llm.sock";
    /** Mean pooling strategy matching {@code ELIZA_POOLING_MEAN}. */
    public static final int POOLING_MEAN = 1;
    /** CLS pooling strategy matching {@code ELIZA_POOLING_CLS} (used by BGE Small EN v1.5). */
    public static final int POOLING_CLS = 2;
    /** Last-token pooling strategy matching {@code ELIZA_POOLING_LAST}. */
    public static final int POOLING_LAST = 3;
    /** Maximum prompt token count eligible for MTP speculative decoding (strictly below native {@code n_batch = 512}). */
    public static final int MTP_MAX_SAFE_PROMPT_TOKENS = 500;
    /** Non-MTP prefill chunk size matching native {@code n_batch = 512} for cooperative cancellation between batches. */
    public static final int PREFILL_CHUNK_TOKENS = 512;
    /** Stable error code returned when live available RAM is below the headroom required to open a model context. */
    public static final String ERROR_INSUFFICIENT_MEMORY = "INSUFFICIENT_MEMORY";
    /** Minimum live available RAM in MiB required before opening a cold chat model context. */
    public static final long MIN_LOAD_AVAILABLE_RAM_MB = 1_536L;
    /** Minimum live available RAM in MiB required before opening a cold embedding model context. */
    public static final long MIN_EMBEDDING_AVAILABLE_RAM_MB = 256L;
    /** Compact vision context tokens used when live available RAM is below 2.8 GiB. */
    public static final int VISION_TIGHT_CONTEXT_TOKENS = 2048;
    /** Default vision context tokens used when comfortable live RAM headroom is available. */
    public static final int VISION_DEFAULT_CONTEXT_TOKENS = 4096;
    /** Default inactivity timeout before releasing resident native model weights when no turn is active. */
    public static final long DEFAULT_IDLE_UNLOAD_MS = TimeUnit.MINUTES.toMillis(5);
    private static final int DEFAULT_MAX_TOKENS = 256;
    private static final int MAX_EXPLICIT_TOKENS = 1024;
    private static final int DEFAULT_STREAM_MAX_TOKENS = 4096;
    private static final int DEFAULT_STEP_TOKENS = 8;
    private static final int MAX_STEP_TOKENS = 256;
    private static final float LOW_TEMPERATURE_SNAP_THRESHOLD = 0.25f;
    private static final float DEFAULT_TOP_P = 0.95f;
    private static final int DEFAULT_TOP_K = 40;

    /** Exception raised when live device memory headroom is insufficient to open a model context safely. */
    public static final class InsufficientMemoryException extends IOException {
        private static final long serialVersionUID = 1L;

        /** Creates an insufficient-memory refusal with a human-readable diagnostic message. */
        public InsufficientMemoryException(String message) {
            super(message);
        }
    }

    /** Timing and throughput breakdown captured for the most recent local generation turn. */
    public record GenerationMetrics(
        long loadMs,
        long generateMs,
        long totalLatencyMs,
        double tokensPerSecond,
        boolean coldLoad,
        int promptTokens,
        int completionTokens,
        boolean mtpActive,
        int reusedPrefixTokens
    ) {
        /** Creates generation metrics with zero reused KV prefix tokens. */
        public GenerationMetrics(
            long loadMs,
            long generateMs,
            long totalLatencyMs,
            double tokensPerSecond,
            boolean coldLoad,
            int promptTokens,
            int completionTokens,
            boolean mtpActive
        ) {
            this(loadMs, generateMs, totalLatencyMs, tokensPerSecond, coldLoad, promptTokens, completionTokens, mtpActive, 0);
        }

        /** Serializes these timing metrics to JSON. */
        public JSONObject toJson() throws JSONException {
            return new JSONObject()
                .put("loadMs", loadMs)
                .put("generateMs", generateMs)
                .put("totalLatencyMs", totalLatencyMs)
                .put("tokensPerSecond", Math.round(tokensPerSecond * 100.0d) / 100.0d)
                .put("coldLoad", coldLoad)
                .put("promptTokens", promptTokens)
                .put("completionTokens", completionTokens)
                .put("mtpActive", mtpActive)
                .put("reusedPrefixTokens", reusedPrefixTokens);
        }
    }

    /** Native LLM engine abstraction isolating text, vision, and embedding contexts from speech. */
    public interface NativeLlmEngine {
        /** Returns true when the native library supports streaming LLM decode. */
        boolean isAvailable();
        /** Returns true when the native library supports mmproj vision description. */
        default boolean isVisionAvailable() { return false; }
        /** Returns true when the native library supports pooled text embeddings. */
        default boolean isEmbedAvailable() { return false; }
        /** Returns true when the native library supports ABI v22 on-device PII scanning. */
        default boolean isPiiAvailable() { return false; }
        /** Opens an isolated PII detector context (with optional router GGUF). */
        default long openPii(String detectorPath, String routerPathOrNull) { return 0L; }
        /** Destroys an isolated PII detector context. */
        default void closePii(long contextHandle) {}
        /** Runs on-device PII scan over UTF-8 text and returns native JSON output. */
        default String scanPii(long contextHandle, byte[] utf8, float routeThreshold, float nerThreshold, boolean recallFirst) { return null; }
        /** Runs batched on-device PII scan over multiple UTF-8 inputs (falls back to sequential {@code scanPii}). */
        default String[] scanPiiBatch(long contextHandle, byte[][] utf8Batch, float routeThreshold, float nerThreshold, boolean recallFirst) {
            if (utf8Batch == null) return new String[0];
            String[] results = new String[utf8Batch.length];
            for (int i = 0; i < utf8Batch.length; i++) {
                results[i] = scanPii(contextHandle, utf8Batch[i], routeThreshold, nerThreshold, recallFirst);
            }
            return results;
        }
        /** Opens a native model context anchored at {@code bundleDir}. */
        long openContext(String bundleDir);
        /** Destroys a native model context. */
        void closeContext(long contextHandle);
        /** Tokenizes UTF-8 prompt bytes with special control tokens parsed. */
        int[] tokenize(long contextHandle, byte[] promptUtf8);
        /** Configures native KV-cache context size in tokens prior to opening a text stream. */
        default void configureContextTokens(int contextTokens) {}
        /** Configures native vision context size in tokens prior to running {@link #describeImage}. */
        default void configureVisionContextTokens(int contextTokens) {}
        /** Opens a generation stream on {@code contextHandle}. */
        long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath);
        /** Prefills prompt tokens into the stream KV cache. */
        void prefill(long streamHandle, int[] tokens);
        /** Runs one bounded decode step returning JSON {@code {text, done, nout}}. */
        String nextStep(long streamHandle, int maxStepTokens);
        /** Resets KV cache state on an existing stream. */
        void resetStream(long streamHandle);
        /** Resets KV cache state and returns true when the persistent stream can be reused. */
        default boolean tryResetStream(long streamHandle) {
            resetStream(streamHandle);
            return true;
        }
        /** Resets KV cache while preserving the first {@code nKeep} tokens, returning kept count or negative on fallback. */
        default int resetStreamKeep(long streamHandle, int nKeep) { return -1; }
        /** Closes a generation stream. */
        void closeStream(long streamHandle);
        /** Prepares the image before the final cancellation check at the native boundary. */
        default byte[] prepareVisionImage(byte[] image) throws IOException { return image; }
        /** Describes raw image bytes using {@code mmprojPath} over the resident text model context. */
        default String describeImage(long contextHandle, byte[] imageBytes, String mmprojPath, String prompt) throws IOException { return null; }
        /** Computes a pooled float embedding vector for UTF-8 text on an embedding context. */
        default float[] embed(long contextHandle, byte[] textUtf8, int pooling) { return null; }
    }

    /** Callback receiving streamed text deltas during local generation. */
    public interface DeltaConsumer {
        /** Receives the next non-empty text chunk. */
        void onDelta(String delta) throws IOException;
    }

    /** Accepted client stream connection on the local inference socket. */
    public interface ClientConnection extends Closeable {
        /** Returns the client input stream. */
        InputStream inputStream() throws IOException;
        /** Returns the client output stream. */
        OutputStream outputStream() throws IOException;
    }

    /** Bound Unix domain socket server accepting local inference connections. */
    public interface SocketServer extends Closeable {
        /** Accepts the next incoming client connection. */
        ClientConnection accept() throws IOException;
    }

    /** Factory binding the Unix domain socket server (Android LocalServerSocket by default). */
    public interface SocketServerFactory {
        /** Binds a Unix domain socket server at {@code socketPath}. */
        SocketServer bind(Path socketPath) throws IOException;
    }

    private static final Object SINGLETON_LOCK = new Object();
    private static AlphaLocalInferenceHost sharedInstance;

    private static final class TextTurn {
        final boolean cancellable;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final String requestId;
        final long startedNs = System.nanoTime();
        final long budgetNs;
        GenerationMetrics metrics;

        TextTurn(boolean cancellable) {
            this(cancellable, null, 0L);
        }

        TextTurn(boolean cancellable, String requestId, long timeoutMs) {
            this.cancellable = cancellable;
            this.requestId = requestId;
            this.budgetNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        }

        long remainingNs() {
            return budgetNs - (System.nanoTime() - startedNs);
        }

        boolean expired() {
            return budgetNs > 0 && remainingNs() <= 0;
        }

        boolean stopped() {
            return cancelled.get() || expired() || Thread.currentThread().isInterrupted();
        }

        void requireActive() throws IOException {
            if (cancellable && stopped()) throw new IOException("Local request stopped");
        }
    }

    private final Path socketPath;
    private final AlphaLocalModelManager modelManager;
    private final Function<String, AlphaLocalLlmCatalog.ModelEntry> modelById;
    private final NativeLlmEngine engine;
    private final SocketServerFactory socketFactory;
    private final long idleUnloadMs;
    private final Object idleTimerLock = new Object();
    private final AtomicLong activityEpoch = new AtomicLong(0L);
    private final ReentrantLock queueLock = new ReentrantLock();
    private final Condition textTurnChanged = queueLock.newCondition();
    private final Deque<TextTurn> textQueue = new ArrayDeque<>();
    private static final int MAX_EARLY_CANCELS = 128;
    private final LinkedHashSet<String> earlyCancels = new LinkedHashSet<>();
    private final ReentrantLock embeddingLock = new ReentrantLock();
    private final ReentrantLock piiLock = new ReentrantLock();
    private static final int PII_SCAN_CACHE_MAX_ENTRIES = 2048;
    private static final int PII_BATCH_MAX_ITEMS = 256;
    private static final int PII_DEFAULT_MAX_THREADS = 4;
    private final LinkedHashMap<String, String> piiScanCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > PII_SCAN_CACHE_MAX_ENTRIES;
        }
    };
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger activeGenerations = new AtomicInteger(0);
    private final ExecutorService workers = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "AlphaLocalLlmConn");
        thread.setDaemon(true);
        return thread;
    });

    private ScheduledThreadPoolExecutor idleScheduler;
    private ScheduledFuture<?> pendingIdleUnload;
    private volatile SocketServer serverSocket;
    private record TextContext(long handle, String modelId, AlphaLocalLlmCatalog.ModelEntry entry, String stamp) {
        JSONObject receipt() throws JSONException {
            return new JSONObject().put("ok", true).put("modelId", modelId).put("loaded", true);
        }
    }

    private volatile TextContext textContext;
    private long activeStreamHandle;
    private String activeStreamBundleDir;
    private String activeStreamDrafterPath;
    private int activeStreamMaxTokens;
    private float activeStreamTemperature;
    private int[] activeStreamCachedTokens;
    private volatile int activeStreamContextTokens;
    private volatile boolean activeStreamMtp;
    private volatile GenerationMetrics lastGenerationMetrics;
    private volatile long embeddingContextHandle;
    private volatile String loadedEmbeddingBundleDir;
    private volatile String loadedEmbeddingModelId;
    private volatile long piiContextHandle;
    private volatile String loadedPiiDetectorPath;
    private volatile String loadedPiiRouterPath;

    /** Returns the process-wide shared inference host bound to {@code files/ipc/local-llm.sock}. */
    public static AlphaLocalInferenceHost shared(Context context) {
        synchronized (SINGLETON_LOCK) {
            if (sharedInstance == null) {
                Context appContext = context.getApplicationContext();
                Path socket = new File(appContext.getFilesDir(), SOCKET_RELATIVE_PATH).toPath();
                AlphaLocalModelManager manager = AlphaLocalModelManager.shared(appContext);
                sharedInstance = new AlphaLocalInferenceHost(socket, manager, new VoiceNativeReflectionEngine(manager));
            }
            return sharedInstance;
        }
    }

    /** Creates a local inference host over {@code socketPath}, {@code modelManager}, and {@code engine}. */
    public AlphaLocalInferenceHost(
        Path socketPath,
        AlphaLocalModelManager modelManager,
        NativeLlmEngine engine
    ) {
        this(socketPath, modelManager, engine, androidSocketServerFactory(), DEFAULT_IDLE_UNLOAD_MS);
    }

    /** Creates a local inference host with an explicit {@code socketFactory} for JVM tests. */
    public AlphaLocalInferenceHost(
        Path socketPath,
        AlphaLocalModelManager modelManager,
        NativeLlmEngine engine,
        SocketServerFactory socketFactory
    ) {
        this(socketPath, modelManager, engine, socketFactory, DEFAULT_IDLE_UNLOAD_MS);
    }

    /** Creates a local inference host with explicit {@code socketFactory} and bounded {@code idleUnloadMs} timeout. */
    public AlphaLocalInferenceHost(
        Path socketPath,
        AlphaLocalModelManager modelManager,
        NativeLlmEngine engine,
        SocketServerFactory socketFactory,
        long idleUnloadMs
    ) {
        this(socketPath, modelManager, engine, socketFactory, idleUnloadMs, AlphaLocalLlmCatalog::byId);
    }

    AlphaLocalInferenceHost(
        Path socketPath,
        AlphaLocalModelManager modelManager,
        NativeLlmEngine engine,
        SocketServerFactory socketFactory,
        long idleUnloadMs,
        Function<String, AlphaLocalLlmCatalog.ModelEntry> modelById
    ) {
        this.modelById = modelById;
        this.socketPath = socketPath;
        this.modelManager = modelManager;
        this.engine = engine;
        this.socketFactory = socketFactory;
        this.idleUnloadMs = Math.max(0L, idleUnloadMs);
        this.modelManager.setMemoryReleaseHook(this::releaseContexts);
    }

    /** Returns the configured inactivity timeout in milliseconds before resident weights are released (0 disables). */
    public long idleUnloadMs() {
        return idleUnloadMs;
    }

    /** Computes the minimum live available RAM in MiB required to safely open {@code entry}. */
    public static long requiredAvailableRamMb(AlphaLocalLlmCatalog.ModelEntry entry) {
        if (entry != null && "embedding".equals(entry.role())) {
            return MIN_EMBEDDING_AVAILABLE_RAM_MB;
        }
        long sizeMb = entry == null ? 0L : Math.max(0L, entry.sizeBytes() / (1024L * 1024L));
        return Math.max(MIN_LOAD_AVAILABLE_RAM_MB, sizeMb / 2L);
    }

    /** Returns the filesystem path of the private Unix domain socket. */
    public Path socketPath() {
        return socketPath;
    }

    /** Reports whether the underlying native LLM engine is linked and available. */
    public boolean isEngineAvailable() {
        return engine.isAvailable();
    }

    boolean isLoaded(String modelId) {
        return loadedContext(modelId) != null;
    }

    private TextContext loadedContext(String modelId) {
        var current = textContext;
        if (current == null || !current.modelId().equals(modelId)) return null;
        if (!Objects.equals(current.stamp(), modelManager.fileStamp(current.entry()))) return null;
        return current == textContext ? current : null;
    }

    private TextContext openTextContext(String modelId, AlphaLocalLlmCatalog.ModelEntry entry, String bundlePath) {
        String stamp = modelManager.fileStamp(entry);
        long handle = engine.openContext(bundlePath);
        if (handle == 0L) return null;
        if (!Objects.equals(stamp, modelManager.fileStamp(entry))) {
            engine.closeContext(handle);
            return null;
        }
        return new TextContext(handle, modelId, entry, stamp);
    }

    JSONObject statusJson() throws JSONException {
        return statusJson(textContext);
    }

    private JSONObject statusJson(TextContext current) throws JSONException {
        JSONObject status = modelManager.statusJson(isEngineAvailable(), isVisionAvailable(), socketPath.toString());
        return status.put("loaded", current != null && current == loadedContext(status.optString("activeModelId")));
    }

    /** Starts listening on the owner-only Unix domain socket ({@code 0600}). Idempotent. */
    public synchronized void start() throws IOException {
        if (running.get()) return;
        Path parent = socketPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(socketPath);
        SocketServer server = socketFactory.bind(socketPath);
        restrictSocketPermissions(socketPath);
        serverSocket = server;
        running.set(true);
        Thread acceptThread = new Thread(this::acceptLoop, "AlphaLocalLlmAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    /** Stops the Unix socket server, cancels in-flight generation, and frees the native text context. */
    public synchronized void stop() {
        running.set(false);
        cancelIdleUnload();
        cancel();
        SocketServer server = serverSocket;
        serverSocket = null;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
        }
        try {
            Files.deleteIfExists(socketPath);
        } catch (IOException ignored) {
        }
        unload();
        shutdownIdleScheduler();
    }

    /** Reports whether a local text generation turn is currently active. */
    public boolean isGenerating() {
        return activeGenerations.get() > 0;
    }

    /** Signals cancellation to any in-flight or queued generation turn. */
    public void cancel() {
        cancel(null);
    }

    private boolean cancel(String targetId) {
        queueLock.lock();
        try {
            boolean matched = false;
            for (TextTurn turn : textQueue) {
                if (turn.cancellable && (targetId == null || targetId.equals(turn.requestId))) {
                    turn.cancelled.set(true);
                    matched = true;
                }
            }
            if (targetId != null && !matched) {
                earlyCancels.add(targetId);
                if (earlyCancels.size() > MAX_EARLY_CANCELS) earlyCancels.remove(earlyCancels.iterator().next());
            }
            if (matched) textTurnChanged.signalAll();
            return matched;
        } finally {
            queueLock.unlock();
        }
    }

    /**
     * Cancels in-flight generation and releases both native text and embedding model contexts,
     * answering whether either was resident.
     */
    public boolean unload() {
        modelManager.advanceSelection();
        return releaseContexts();
    }

    private boolean releaseContexts() {
        cancelIdleUnload();
        cancel();
        boolean textResident;
        TextTurn unloadTurn = new TextTurn(false);
        acquireTextTurn(unloadTurn);
        try {
            textResident = closeContextLocked();
        } finally {
            releaseTextTurn(unloadTurn);
        }
        embeddingLock.lock();
        boolean embeddingResident;
        try {
            embeddingResident = closeEmbeddingContextLocked();
        } finally {
            embeddingLock.unlock();
        }
        return unloadPii() || embeddingResident || textResident;
    }

    /** Reports whether on-device PII scanning is supported by the native library. */
    public boolean isPiiAvailable() {
        return engine.isPiiAvailable();
    }

    /** Reports whether an on-device PII detector context is currently loaded. */
    public boolean isPiiLoaded() {
        return piiContextHandle != 0L;
    }

    /**
     * Loads (or reuses) the isolated on-device PII detector context (and optional router model)
     * without disturbing resident chat, vision, or embedding contexts.
     */
    public JSONObject warmPii(String detectorPath, String routerPathOrNull) throws IOException, JSONException {
        if (!engine.isPiiAvailable()) {
            throw new IOException("Native PII scanning is unavailable");
        }
        String cleanDetector = validatePiiModelPath(detectorPath, "detectorPath");
        String cleanRouter = (routerPathOrNull == null || routerPathOrNull.isBlank())
            ? null
            : validatePiiModelPath(routerPathOrNull, "routerPath");
        piiLock.lock();
        try {
            if (piiContextHandle != 0L
                && cleanDetector.equals(loadedPiiDetectorPath)
                && Objects.equals(cleanRouter, loadedPiiRouterPath)) {
                return new JSONObject()
                    .put("ok", true)
                    .put("loaded", true)
                    .put("reused", true)
                    .put("detectorPath", cleanDetector)
                    .put("routerPath", cleanRouter == null ? JSONObject.NULL : cleanRouter);
            }
            closePiiLocked();
            long opened = engine.openPii(cleanDetector, cleanRouter);
            if (opened == 0L) {
                throw new IOException("Native PII model load failed");
            }
            piiContextHandle = opened;
            loadedPiiDetectorPath = cleanDetector;
            loadedPiiRouterPath = cleanRouter;
            piiScanCache.clear();
            return new JSONObject()
                .put("ok", true)
                .put("loaded", true)
                .put("reused", false)
                .put("detectorPath", cleanDetector)
                .put("routerPath", cleanRouter == null ? JSONObject.NULL : cleanRouter);
        } finally {
            piiLock.unlock();
        }
    }

    /**
     * Scans {@code text} using the isolated resident PII context with a bounded SHA-256 result cache.
     */
    public JSONObject scanPii(String text, float routeThreshold, float nerThreshold, boolean recallFirst)
        throws IOException, JSONException {
        if (text == null) {
            throw new IOException("Text is required");
        }
        piiLock.lock();
        try {
            long handle = piiContextHandle;
            if (handle == 0L) {
                throw new IOException("PII model is not loaded");
            }
            byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
            String cacheKey = piiCacheKey(loadedPiiDetectorPath, loadedPiiRouterPath, routeThreshold, nerThreshold, recallFirst, utf8);
            String cachedRaw = piiScanCache.get(cacheKey);
            if (cachedRaw != null) return parsePiiScanResponse(cachedRaw, utf8, true);
            String raw = engine.scanPii(handle, utf8, routeThreshold, nerThreshold, recallFirst);
            JSONObject parsed = parsePiiScanResponse(raw, utf8, false);
            piiScanCache.put(cacheKey, raw);
            return parsed;
        } catch (JSONException | RuntimeException | LinkageError failure) {
            closePiiLocked();
            throw new IOException("Native PII scan failed");
        } finally {
            piiLock.unlock();
        }
    }

    /**
     * Scans a batch of texts in strict 1:1 order using the isolated resident PII context,
     * serving LRU cache hits immediately and dispatching only misses in one native batch call.
     */
    public JSONObject scanPiiBatch(List<String> texts, float routeThreshold, float nerThreshold, boolean recallFirst)
        throws IOException, JSONException {
        if (texts == null) {
            throw new IOException("Texts array is required");
        }
        if (texts.size() > PII_BATCH_MAX_ITEMS) {
            throw new IOException("PII batch exceeds maximum of " + PII_BATCH_MAX_ITEMS + " items");
        }
        if (texts.isEmpty()) {
            return new JSONObject().put("ok", true).put("results", new JSONArray());
        }
        piiLock.lock();
        try {
            long handle = piiContextHandle;
            if (handle == 0L) {
                throw new IOException("PII model is not loaded");
            }
            int count = texts.size();
            JSONObject[] ordered = new JSONObject[count];
            byte[][] utf8All = new byte[count][];
            String[] keysAll = new String[count];
            List<Integer> missIndices = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                String item = texts.get(i);
                if (item == null) {
                    throw new IOException("Batch text item is null");
                }
                byte[] utf8 = item.getBytes(StandardCharsets.UTF_8);
                utf8All[i] = utf8;
                String key = piiCacheKey(loadedPiiDetectorPath, loadedPiiRouterPath, routeThreshold, nerThreshold, recallFirst, utf8);
                keysAll[i] = key;
                String cachedRaw = piiScanCache.get(key);
                if (cachedRaw != null) {
                    ordered[i] = parsePiiScanResponse(cachedRaw, utf8, true);
                } else {
                    missIndices.add(i);
                }
            }
            if (!missIndices.isEmpty()) {
                byte[][] missUtf8 = new byte[missIndices.size()][];
                for (int m = 0; m < missIndices.size(); m++) {
                    missUtf8[m] = utf8All[missIndices.get(m)];
                }
                String[] rawBatch = engine.scanPiiBatch(handle, missUtf8, routeThreshold, nerThreshold, recallFirst);
                if (rawBatch == null || rawBatch.length != missIndices.size()) {
                    throw new JSONException("Invalid PII batch size");
                }
                for (int m = 0; m < missIndices.size(); m++) {
                    int idx = missIndices.get(m);
                    String raw = rawBatch[m];
                    JSONObject parsed = parsePiiScanResponse(raw, utf8All[idx], false);
                    piiScanCache.put(keysAll[idx], raw);
                    ordered[idx] = parsed;
                }
            }
            JSONArray out = new JSONArray();
            for (JSONObject item : ordered) {
                out.put(item);
            }
            return new JSONObject().put("ok", true).put("results", out);
        } catch (JSONException | RuntimeException | LinkageError failure) {
            closePiiLocked();
            throw new IOException("Native PII batch scan failed");
        } finally {
            piiLock.unlock();
        }
    }

    static String[] parseNativePiiBatchEnvelope(String batchJson, int expectedCount) {
        if (batchJson == null || batchJson.isEmpty() || expectedCount <= 0) return null;
        try {
            JSONObject envelope = new JSONObject(batchJson);
            if (!envelope.optBoolean("ok", false)) return null;
            JSONArray items = envelope.optJSONArray("results");
            if (items == null || items.length() != expectedCount) return null;
            String[] unpacked = new String[expectedCount];
            for (int i = 0; i < expectedCount; i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) return null;
                if (!item.has("ok")) {
                    item.put("ok", true);
                }
                unpacked[i] = item.toString();
            }
            return unpacked;
        } catch (JSONException malformed) {
            return null;
        }
    }

    static int resolvePiiThreads(String envValue, int availableProcessors) {
        int fallback = Math.min(PII_DEFAULT_MAX_THREADS, Math.max(1, availableProcessors));
        if (envValue == null || envValue.isBlank()) return fallback;
        try {
            int parsed = Integer.parseInt(envValue.trim());
            return Math.min(8, Math.max(1, parsed));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    /**
     * Unloads the isolated PII detector context and clears its scan cache without affecting
     * chat, vision, or embedding contexts.
     */
    public boolean unloadPii() {
        piiLock.lock();
        try {
            return closePiiLocked();
        } finally {
            piiLock.unlock();
        }
    }

    private boolean closePiiLocked() {
        long handle = piiContextHandle;
        piiContextHandle = 0L;
        loadedPiiDetectorPath = null;
        loadedPiiRouterPath = null;
        piiScanCache.clear();
        if (handle == 0L) return false;
        engine.closePii(handle);
        return true;
    }

    private static String validatePiiModelPath(String rawPath, String fieldName) throws IOException {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IOException(fieldName + " is required");
        }
        Path candidate = Path.of(rawPath.trim()).normalize();
        if (!candidate.isAbsolute() || !candidate.getFileName().toString().endsWith(".gguf")) {
            throw new IOException(fieldName + " must be an absolute .gguf file path");
        }
        if (!Files.isRegularFile(candidate) || !Files.isReadable(candidate)) {
            throw new IOException(fieldName + " is not a readable file");
        }
        return candidate.toString();
    }

    private static String piiCacheKey(
        String detectorPath,
        String routerPath,
        float routeThreshold,
        float nerThreshold,
        boolean recallFirst,
        byte[] utf8
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(String.valueOf(detectorPath).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(String.valueOf(routerPath).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(Float.toString(routeThreshold).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(Float.toString(nerThreshold).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update((byte) (recallFirst ? 1 : 0));
            digest.update((byte) 0);
            digest.update(utf8);
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(b & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private static boolean finiteScore(Object value) {
        return value instanceof Number score && Double.isFinite(score.doubleValue());
    }

    private static JSONObject parsePiiScanResponse(String raw, byte[] utf8, boolean cached) throws JSONException {
        if (raw == null || raw.isBlank()) throw new JSONException("Missing PII scan");
        JSONTokener input = new JSONTokener(raw);
        JSONObject parsed = new JSONObject(input);
        JSONArray spans = parsed.optJSONArray("spans");
        if (input.nextClean() != 0 || !Boolean.TRUE.equals(parsed.opt("ok"))
            || !(parsed.opt("routed") instanceof Boolean) || spans == null) {
            throw new JSONException("Invalid PII scan");
        }
        if (parsed.has("routeScores")) {
            JSONArray scores = parsed.getJSONArray("routeScores");
            for (int i = 0; i < scores.length(); i++) {
                if (!finiteScore(scores.opt(i))) throw new JSONException("Invalid PII route score");
            }
        }
        for (int i = 0; i < spans.length(); i++) {
            JSONObject span = spans.getJSONObject(i);
            if (!(span.opt("kind") instanceof String kind) || kind.isBlank()
                || !(span.opt("value") instanceof String value) || !finiteScore(span.opt("score"))
                || !(span.opt("startByte") instanceof Integer start) || !(span.opt("endByte") instanceof Integer end)
                || start < 0 || end <= start || end > utf8.length
                || (utf8[start] & 0xc0) == 0x80 || (end < utf8.length && (utf8[end] & 0xc0) == 0x80)
                || !value.equals(new String(utf8, start, end - start, StandardCharsets.UTF_8))) {
                throw new JSONException("Invalid PII span");
            }
        }
        return parsed.put("cached", cached);
    }

    /** Reports whether on-device mmproj vision description is supported by the native library. */
    public boolean isVisionAvailable() {
        return engine.isVisionAvailable();
    }

    /** Reports whether on-device text embeddings are supported by the native library. */
    public boolean isEmbedAvailable() {
        return engine.isEmbedAvailable();
    }

    /** Returns timing and throughput metrics from the most recent completed generation turn, or null before first turn. */
    public GenerationMetrics lastGenerationMetrics() {
        return lastGenerationMetrics;
    }

    /** Returns the KV-cache context token capacity of the currently open text stream, or 0 when closed. */
    public int activeContextTokens() {
        return activeStreamContextTokens;
    }

    /** Resolves target KV-cache context tokens for {@code entry} under current device memory headroom. */
    public int resolveContextTokens(AlphaLocalLlmCatalog.ModelEntry entry) {
        if (modelManager.isLowMemory()) {
            return AlphaLocalLlmCatalog.TIGHT_CONTEXT_TOKENS;
        }
        return AlphaLocalLlmCatalog.recommendedContextTokens(
            entry,
            modelManager.totalRamMb(),
            modelManager.availableRamMb(),
            activeStreamContextTokens
        );
    }

    /** Returns true when live memory headroom requires releasing the mmproj vision projector after each turn. */
    public boolean shouldReleaseVisionProjectorAfterTurn() {
        if (modelManager.isLowMemory()) return true;
        long availableMb = modelManager.availableRamMb();
        return availableMb >= 0L && availableMb < AlphaLocalLlmCatalog.COMFORTABLE_AVAILABLE_RAM_MB;
    }

    /** Resolves the native vision context cap for a single {@link #describeImage} turn. */
    public int resolveVisionContextTokens() {
        long availableMb = modelManager.availableRamMb();
        if (modelManager.isLowMemory() || (availableMb >= 0L && availableMb < AlphaLocalLlmCatalog.TIGHT_AVAILABLE_RAM_MB)) {
            return VISION_TIGHT_CONTEXT_TOKENS;
        }
        return VISION_DEFAULT_CONTEXT_TOKENS;
    }

    /** Describes {@code imageBytes} with the resident text model and its staged mmproj vision projector. */
    public String describeImage(String requestedModelId, byte[] imageBytes, String prompt) throws IOException {
        if (imageBytes == null || imageBytes.length == 0) {
            throw new IOException("Image bytes are required");
        }
        return describeImage(requestedModelId, () -> imageBytes, prompt, new TextTurn(false));
    }

    private String describeImage(String requestedModelId, Supplier<byte[]> decodeImage, String prompt, TextTurn turn)
        throws IOException {
        String modelId = requestedModelId == null || requestedModelId.isBlank()
            ? modelManager.activeModelId()
            : requestedModelId.trim();
        AlphaLocalLlmCatalog.ModelEntry entry = modelById.apply(modelId);
        if (entry == null) throw new IOException("Unknown vision model");
        String imagePrompt = AlphaLocalChatTemplate.formatImagePrompt(entry.family(), prompt);
        cancelIdleUnload();
        if (!acquireTextTurn(turn)) {
            scheduleIdleUnloadIfIdle();
            throw new IOException("Local request stopped");
        }
        try {
            cancelIdleUnload();
            turn.requireActive();
            byte[] imageBytes = decodeImage.get();
            turn.requireActive();
            if (!engine.isVisionAvailable()) {
                throw new IOException("Native libelizainference vision support is unavailable");
            }
            String mmprojPath = modelManager.verifiedOptionalPath(entry, "vision");
            if (mmprojPath.isEmpty()) {
                throw new IOException("Vision projector is missing or failed verification for " + modelId);
            }
            turn.requireActive();
            if (shouldReleaseVisionProjectorAfterTurn()) {
                closeStreamLocked();
            }
            if (!isLoaded(modelId)) {
                File bundleDir = modelManager.modelBundleDir(modelId);
                String bundlePath = bundleDir.getAbsolutePath();
                closeContextLocked();
                String memoryRefusal = memoryRefusalMessage(entry, modelId, false);
                if (memoryRefusal != null) {
                    throw new InsufficientMemoryException(memoryRefusal);
                }
                textContext = openTextContext(modelId, entry, bundlePath);
                if (textContext == null) {
                    throw new IOException("Could not open local model context for " + modelId);
                }
                if (!mmprojPath.equals(modelManager.verifiedOptionalPath(entry, "vision"))) {
                    closeContextLocked();
                    throw new IOException("Vision projector changed during model load for " + modelId);
                }
            }
            turn.requireActive();
            byte[] prepared = engine.prepareVisionImage(imageBytes);
            engine.configureVisionContextTokens(resolveVisionContextTokens());
            turn.requireActive();
            try {
                String result = engine.describeImage(textContext.handle(), prepared, mmprojPath, imagePrompt);
                turn.requireActive();
                var answer = AlphaLocalChatTemplate.parseOutput(entry.family(), result, 0, 0);
                if (answer.text().isBlank() || !answer.toolCalls().isEmpty()) {
                    throw new IOException("Local vision returned no usable description");
                }
                return answer.text();
            } finally {
                if (shouldReleaseVisionProjectorAfterTurn()) closeContextLocked();
            }
        } finally {
            releaseTextTurn(turn);
            scheduleIdleUnloadIfIdle();
        }
    }

    /** Computes a pooled float embedding vector using an isolated embedding context (default {@code bge-small-en-v1.5}). */
    public float[] embed(String requestedModelId, String text, int pooling) throws IOException {
        if (text == null) {
            throw new IOException("Text is required for embedding");
        }
        String modelId = requestedModelId == null || requestedModelId.isBlank()
            ? AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID
            : requestedModelId.trim();
        AlphaLocalLlmCatalog.ModelEntry entry = modelById.apply(modelId);
        int resolvedPooling = pooling > 0 ? pooling : POOLING_CLS;
        cancelIdleUnload();
        embeddingLock.lock();
        try {
            cancelIdleUnload();
            if (!engine.isEmbedAvailable()) {
                throw new IOException("Native libelizainference embedding support is unavailable");
            }
            File bundleDir = modelManager.modelBundleDir(modelId);
            String bundlePath = bundleDir.getAbsolutePath();
            if (embeddingContextHandle == 0L || !bundlePath.equals(loadedEmbeddingBundleDir)) {
                closeEmbeddingContextLocked();
                String memoryRefusal = memoryRefusalMessage(entry, modelId, true);
                if (memoryRefusal != null) {
                    throw new InsufficientMemoryException(memoryRefusal);
                }
                long opened = engine.openContext(bundlePath);
                if (opened == 0L) {
                    throw new IOException("Could not open local embedding context for " + modelId);
                }
                loadedEmbeddingBundleDir = bundlePath;
                loadedEmbeddingModelId = modelId;
                embeddingContextHandle = opened;
            }
            float[] vector = engine.embed(embeddingContextHandle, text.getBytes(StandardCharsets.UTF_8), resolvedPooling);
            if (vector == null || vector.length == 0) {
                throw new IOException("Native embed returned empty vector");
            }
            return vector;
        } finally {
            embeddingLock.unlock();
            scheduleIdleUnloadIfIdle();
        }
    }

    /** Releases native text memory when Android signals memory pressure. */
    public boolean onTrimMemory(int level) {
        return modelManager.onTrimMemory(level);
    }

    /** Loads the model bundle for {@code modelId} into the isolated text context. */
    public JSONObject loadModel(String modelId) throws JSONException {
        AlphaLocalLlmCatalog.ModelEntry entry = modelById.apply(modelId);
        if (entry == null) {
            return errorJson("UNKNOWN_MODEL", "Unknown model: " + modelId);
        }
        try {
            return loadModel(entry, null);
        } catch (ModelRefusedException refused) {
            return errorJson(refused.code, refused.getMessage());
        }
    }

    JSONObject activateModel(Activation attempt) throws ModelRefusedException, JSONException {
        try {
            return loadModel(attempt.entry(), attempt);
        } catch (RuntimeException | LinkageError unavailable) {
            throw new ModelRefusedException("LOAD_FAILED", "Could not load the selected model");
        }
    }

    private JSONObject loadModel(AlphaLocalLlmCatalog.ModelEntry entry, Activation attempt) throws ModelRefusedException, JSONException {
        if (!engine.isAvailable()) {
            throw new ModelRefusedException("ENGINE_UNAVAILABLE", "Native libelizainference text stream is unavailable");
        }
        if (attempt == null) {
            if (!modelManager.isInstalled(entry)) {
                modelManager.fetchSelectedWhenLocal();
                return errorJson("MODEL_NOT_INSTALLED", "Model not on the device yet: " + entry.id());
            }
            var current = loadedContext(entry.id());
            if (current != null) {
                scheduleIdleUnloadIfIdle();
                return current.receipt();
            }
        }
        cancelIdleUnload();
        TextTurn loadTurn = new TextTurn(false);
        acquireTextTurn(loadTurn);
        try {
            cancelIdleUnload();
            var candidate = loadedContext(entry.id());
            if (candidate == null) {
                String memoryRefusal = memoryRefusalMessage(entry, entry.id(), "embedding".equals(entry.role()));
                if (attempt != null) modelManager.requireCurrent(attempt);
                if (memoryRefusal != null) {
                    throw new ModelRefusedException(ERROR_INSUFFICIENT_MEMORY, memoryRefusal);
                }
                closeContextLocked();
                candidate = openTextContext(entry.id(), entry, modelManager.modelBundleDir(entry.id()).getAbsolutePath());
                if (candidate == null) {
                    if (attempt != null) modelManager.requireCurrent(attempt);
                    throw new ModelRefusedException("LOAD_FAILED", "Native context creation failed for " + entry.id());
                }
            }
            return publishContext(candidate, attempt);
        } finally {
            releaseTextTurn(loadTurn);
            scheduleIdleUnloadIfIdle();
        }
    }

    private JSONObject publishContext(TextContext candidate, Activation attempt) throws ModelRefusedException, JSONException {
        try {
            var receipt = candidate.receipt();
            if (attempt != null) {
                return modelManager.commitActivation(attempt, receipt, () -> textContext = candidate);
            }
            textContext = candidate;
            return receipt;
        } finally {
            if (textContext != candidate) engine.closeContext(candidate.handle());
        }
    }

    /** Runs one text completion directly (used by both the UDS server and {@link AlphaLocalLlmPlugin}). */
    public AlphaLocalChatTemplate.ParsedCompletion generate(
        String requestedModelId,
        List<AlphaLocalChatTemplate.ChatMessage> messages,
        List<AlphaLocalChatTemplate.ToolSpec> tools,
        int maxTokens,
        float temperature,
        DeltaConsumer deltaConsumer
    ) throws IOException {
        return generate(requestedModelId, messages, tools, maxTokens, temperature, deltaConsumer, new TextTurn(true));
    }

    private AlphaLocalChatTemplate.ParsedCompletion generate(
        String requestedModelId,
        List<AlphaLocalChatTemplate.ChatMessage> messages,
        List<AlphaLocalChatTemplate.ToolSpec> tools,
        int maxTokens,
        float temperature,
        DeltaConsumer deltaConsumer,
        TextTurn turn
    ) throws IOException {
        String modelId = requestedModelId == null || requestedModelId.isBlank()
            ? modelManager.activeModelId()
            : requestedModelId.trim();
        AlphaLocalLlmCatalog.ModelEntry entry = modelById.apply(modelId);
        String family = entry != null ? entry.family() : AlphaLocalChatTemplate.normalizeFamily(modelId);
        String prompt = AlphaLocalChatTemplate.formatPrompt(family, messages, tools);
        List<String> stops = AlphaLocalChatTemplate.stopSequences(family);
        int tokenCap = maxTokens > 0 ? Math.min(maxTokens, MAX_EXPLICIT_TOKENS) : DEFAULT_MAX_TOKENS;

        cancelIdleUnload();
        if (!acquireTextTurn(turn)) {
            scheduleIdleUnloadIfIdle();
            return AlphaLocalChatTemplate.parseOutput(family, "", 0, 0);
        }
        activeGenerations.incrementAndGet();
        boolean needsDownload = false;
        try {
            cancelIdleUnload();
            if (turn.stopped()) {
                return AlphaLocalChatTemplate.parseOutput(family, "", 0, 0);
            }
            if (!engine.isAvailable()) {
                throw new IOException("Native libelizainference text stream is unavailable");
            }
            long turnStartNs = System.nanoTime();
            long loadStartNs = turnStartNs;
            boolean coldLoad = false;
            File bundleDir = modelManager.modelBundleDir(modelId);
            String bundlePath = bundleDir.getAbsolutePath();
            if (!isLoaded(modelId)) {
                closeContextLocked();
                String memoryRefusal = memoryRefusalMessage(entry, modelId, false);
                if (memoryRefusal != null) {
                    throw new InsufficientMemoryException(memoryRefusal);
                }
                textContext = openTextContext(modelId, entry, bundlePath);
                if (textContext == null) {
                    needsDownload = true;
                    throw new IOException("Could not open local model context for " + modelId);
                }
                modelManager.noteLoaded(entry, () -> isLoaded(modelId));
                coldLoad = true;
            }
            if (turn.stopped()) return AlphaLocalChatTemplate.parseOutput(family, "", 0, 0);
            byte[] promptUtf8 = prompt.getBytes(StandardCharsets.UTF_8);
            int[] promptTokens = engine.tokenize(textContext.handle(), promptUtf8);
            if (promptTokens == null || promptTokens.length == 0) {
                throw new IOException("Prompt tokenization returned no tokens");
            }
            int targetContextTokens = resolveContextTokens(entry);
            if (promptTokens.length >= targetContextTokens) {
                throw new IOException(
                    "Prompt exceeds local context window (" + promptTokens.length + " >= " + targetContextTokens + " tokens)"
                );
            }
            int effectiveTokenCap = Math.min(tokenCap, Math.max(1, targetContextTokens - promptTokens.length));
            if (turn.stopped()) return AlphaLocalChatTemplate.parseOutput(family, "", 0, 0);
            String effectiveDrafterPath = promptTokens.length <= MTP_MAX_SAFE_PROMPT_TOKENS
                ? modelManager.verifiedOptionalPath(entry, "mtp")
                : "";
            if (turn.stopped()) return AlphaLocalChatTemplate.parseOutput(family, "", 0, 0);
            boolean mtpActive = !effectiveDrafterPath.isEmpty();
            AcquiredStream acquired = acquireOrResetStreamLocked(
                entry,
                bundlePath,
                effectiveDrafterPath,
                effectiveTokenCap,
                temperature,
                promptTokens
            );
            long stream = acquired.handle;
            int reusedPrefixTokens = acquired.keptPrefixTokens;
            if (activeStreamHandle == stream && !coldLoad && acquired.openedFresh) {
                coldLoad = true;
            }
            long loadEndNs = System.nanoTime();
            long loadMs = Math.max(0L, (loadEndNs - loadStartNs) / 1_000_000L);
            long generateStartNs = loadEndNs;
            try {
                if (!prefillPromptLocked(stream, promptTokens, reusedPrefixTokens, mtpActive, turn) || turn.stopped()) {
                    return AlphaLocalChatTemplate.parseOutput(family, "", 0, 0);
                }
                StringBuilder accumulated = new StringBuilder();
                int visibleOffset = 0;
                int produced = 0;
                while (produced < effectiveTokenCap && !turn.stopped()) {
                    int stepCap = Math.min(Math.min(DEFAULT_STEP_TOKENS, MAX_STEP_TOKENS), effectiveTokenCap - produced);
                    String stepJson = engine.nextStep(stream, stepCap);
                    if (stepJson == null || stepJson.isEmpty() || (turn.requestId != null && turn.stopped())) break;
                    JSONObject step = new JSONObject(stepJson);
                    String piece = step.optString("text", "");
                    int nout = step.optInt("nout", 0);
                    boolean done = step.optBoolean("done", false);
                    accumulated.append(piece);
                    produced += Math.max(0, nout);

                    String raw = accumulated.toString();
                    int stopIndex = firstStopIndex(raw, stops);
                    if (stopIndex >= 0) {
                        accumulated.setLength(stopIndex);
                        break;
                    }
                    if (deltaConsumer != null && !turn.stopped()) {
                        String visible = AlphaLocalChatTemplate.stripPrivateChannels(raw);
                        int safeEnd = AlphaLocalChatTemplate.safeDeltaEnd(visible, stops);
                        if (safeEnd > visibleOffset && !turn.stopped()) {
                            deltaConsumer.onDelta(visible.substring(visibleOffset, safeEnd));
                            visibleOffset = safeEnd;
                        }
                    }
                    if (done || nout <= 0) break;
                }
                if (deltaConsumer != null && !turn.stopped()) {
                    String visible = AlphaLocalChatTemplate.stripPrivateChannels(accumulated.toString());
                    if (visible.length() > visibleOffset && !turn.stopped()) deltaConsumer.onDelta(visible.substring(visibleOffset));
                }
                if (turn.stopped()) {
                    return AlphaLocalChatTemplate.parseOutput(family, accumulated.toString(), promptTokens.length, produced);
                }
                long generateEndNs = System.nanoTime();
                long generateMs = Math.max(1L, (generateEndNs - generateStartNs) / 1_000_000L);
                long totalLatencyMs = Math.max(generateMs, (generateEndNs - turnStartNs) / 1_000_000L);
                double tokensPerSecond = produced > 0 ? (produced * 1000.0d) / generateMs : 0.0d;
                turn.metrics = new GenerationMetrics(
                    loadMs,
                    generateMs,
                    totalLatencyMs,
                    tokensPerSecond,
                    coldLoad,
                    promptTokens.length,
                    produced,
                    mtpActive,
                    reusedPrefixTokens
                );
                lastGenerationMetrics = turn.metrics;
                return AlphaLocalChatTemplate.parseOutput(family, accumulated.toString(), promptTokens.length, produced);
            } catch (JSONException malformedStep) {
                closeStreamLocked();
                throw new IOException("Malformed native decode step JSON", malformedStep);
            } catch (IOException | RuntimeException failed) {
                closeStreamLocked();
                throw failed;
            }
        } finally {
            activeGenerations.decrementAndGet();
            releaseTextTurn(turn);
            scheduleIdleUnloadIfIdle();
            if (needsDownload) modelManager.fetchSelectedWhenLocal();
        }
    }

    private String memoryRefusalMessage(AlphaLocalLlmCatalog.ModelEntry entry, String modelId, boolean embeddingRole) {
        if (entry != null) {
            String refusal = modelManager.ramRefusal(entry);
            if (refusal != null) return refusal;
        }
        long requiredMb = embeddingRole ? MIN_EMBEDDING_AVAILABLE_RAM_MB : requiredAvailableRamMb(entry);
        boolean lowMemory = modelManager.isLowMemory();
        long availableMb = modelManager.availableRamMb();
        if (lowMemory) {
            return "Device is in low-memory state; refusing to load " + modelId
                + (availableMb >= 0L ? " (" + availableMb + " MiB available, need " + requiredMb + " MiB)" : "");
        }
        if (availableMb >= 0L && availableMb < requiredMb) {
            return "Insufficient available RAM to load " + modelId + " ("
                + availableMb + " MiB available, need at least " + requiredMb + " MiB)";
        }
        return null;
    }

    private void cancelIdleUnload() {
        synchronized (idleTimerLock) {
            activityEpoch.incrementAndGet();
            if (pendingIdleUnload != null) {
                pendingIdleUnload.cancel(false);
                pendingIdleUnload = null;
            }
        }
    }

    private void shutdownIdleScheduler() {
        synchronized (idleTimerLock) {
            activityEpoch.incrementAndGet();
            if (pendingIdleUnload != null) {
                pendingIdleUnload.cancel(false);
                pendingIdleUnload = null;
            }
            if (idleScheduler != null) {
                idleScheduler.shutdownNow();
                idleScheduler = null;
            }
        }
    }

    private boolean isTextQueueIdle() {
        queueLock.lock();
        try {
            return textQueue.isEmpty() && activeGenerations.get() == 0;
        } finally {
            queueLock.unlock();
        }
    }

    private void scheduleIdleUnloadIfIdle() {
        if (idleUnloadMs <= 0L) return;
        if (textContext == null && embeddingContextHandle == 0L) return;
        if (!isTextQueueIdle()) return;
        synchronized (idleTimerLock) {
            if (pendingIdleUnload != null) {
                pendingIdleUnload.cancel(false);
                pendingIdleUnload = null;
            }
            if (textContext == null && embeddingContextHandle == 0L) return;
            if (!isTextQueueIdle()) return;
            long expectedEpoch = activityEpoch.incrementAndGet();
            if (idleScheduler == null || idleScheduler.isShutdown()) {
                ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
                    Thread thread = new Thread(task, "AlphaLocalLlmIdle");
                    thread.setDaemon(true);
                    return thread;
                });
                executor.setRemoveOnCancelPolicy(true);
                idleScheduler = executor;
            }
            pendingIdleUnload = idleScheduler.schedule(
                () -> runIdleUnload(expectedEpoch),
                idleUnloadMs,
                TimeUnit.MILLISECONDS
            );
        }
    }

    private void runIdleUnload(long expectedEpoch) {
        if (activityEpoch.get() != expectedEpoch) return;
        TextTurn idleTurn = new TextTurn(false);
        if (tryAcquireIdleTextTurn(idleTurn, expectedEpoch)) {
            try {
                if (activityEpoch.get() == expectedEpoch) {
                    closeContextLocked();
                }
            } finally {
                releaseTextTurn(idleTurn);
            }
        }
        if (activityEpoch.get() != expectedEpoch) return;
        if (embeddingLock.tryLock()) {
            try {
                if (activityEpoch.get() == expectedEpoch) {
                    closeEmbeddingContextLocked();
                }
            } finally {
                embeddingLock.unlock();
            }
        }
    }

    private boolean tryAcquireIdleTextTurn(TextTurn idleTurn, long expectedEpoch) {
        queueLock.lock();
        try {
            if (activityEpoch.get() != expectedEpoch || !textQueue.isEmpty() || activeGenerations.get() > 0) {
                return false;
            }
            textQueue.addLast(idleTurn);
            return true;
        } finally {
            queueLock.unlock();
        }
    }

    private boolean acquireTextTurn(TextTurn turn) {
        queueLock.lock();
        try {
            if (turn.requestId != null && earlyCancels.remove(turn.requestId)) {
                turn.cancelled.set(true);
                return false;
            }
            textQueue.addLast(turn);
            while (textQueue.peekFirst() != turn) {
                if (turn.cancellable && turn.stopped()) {
                    textQueue.remove(turn);
                    textTurnChanged.signalAll();
                    return false;
                }
                if (turn.cancellable) {
                    try {
                        if (turn.budgetNs > 0) textTurnChanged.awaitNanos(turn.remainingNs());
                        else textTurnChanged.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        turn.cancelled.set(true);
                        textQueue.remove(turn);
                        textTurnChanged.signalAll();
                        return false;
                    }
                } else {
                    textTurnChanged.awaitUninterruptibly();
                }
            }
            if (turn.cancellable && turn.stopped()) {
                textQueue.removeFirst();
                textTurnChanged.signalAll();
                return false;
            }
            return true;
        } finally {
            queueLock.unlock();
        }
    }

    private void releaseTextTurn(TextTurn turn) {
        queueLock.lock();
        try {
            if (textQueue.peekFirst() == turn) {
                textQueue.removeFirst();
            } else {
                textQueue.remove(turn);
            }
            textTurnChanged.signalAll();
        } finally {
            queueLock.unlock();
        }
    }

    private static final class AcquiredStream {
        final long handle;
        final boolean openedFresh;
        final int keptPrefixTokens;

        AcquiredStream(long handle, boolean openedFresh, int keptPrefixTokens) {
            this.handle = handle;
            this.openedFresh = openedFresh;
            this.keptPrefixTokens = keptPrefixTokens;
        }
    }

    /**
     * Computes the reusable KV prefix token count shared by {@code cached} and {@code next},
     * always leaving at least one trailing token in {@code next} so final-position logits are refreshed.
     */
    static int commonPrefixLength(int[] cached, int[] next) {
        if (cached == null || next == null || cached.length == 0 || next.length <= 1) {
            return 0;
        }
        int maxKeep = Math.min(cached.length, next.length - 1);
        int matched = 0;
        while (matched < maxKeep && cached[matched] == next[matched]) {
            matched++;
        }
        return matched;
    }

    private static float normalizeStreamTemperature(float temperature) {
        if (!Float.isFinite(temperature) || temperature <= LOW_TEMPERATURE_SNAP_THRESHOLD) {
            return 0.0f;
        }
        return temperature;
    }

    private boolean prefillPromptLocked(
        long stream,
        int[] promptTokens,
        int startOffset,
        boolean mtpActive,
        TextTurn turn
    ) {
        if (mtpActive) {
            if (turn.stopped()) {
                return false;
            }
            engine.prefill(stream, promptTokens);
            activeStreamCachedTokens = null;
            return true;
        }
        int offset = Math.max(0, startOffset);
        while (offset < promptTokens.length) {
            if (turn.stopped()) {
                return false;
            }
            int chunkEnd = Math.min(promptTokens.length, offset + PREFILL_CHUNK_TOKENS);
            int[] chunk = (offset == 0 && chunkEnd == promptTokens.length)
                ? promptTokens
                : Arrays.copyOfRange(promptTokens, offset, chunkEnd);
            engine.prefill(stream, chunk);
            offset = chunkEnd;
            activeStreamCachedTokens = Arrays.copyOf(promptTokens, offset);
        }
        return true;
    }

    private AcquiredStream acquireOrResetStreamLocked(
        AlphaLocalLlmCatalog.ModelEntry entry,
        String bundlePath,
        String drafterPath,
        int tokenCap,
        float temperature,
        int[] promptTokens
    )
        throws IOException {
        float normalizedTemp = normalizeStreamTemperature(temperature);
        int targetContextTokens = resolveContextTokens(entry);
        boolean matches = activeStreamHandle != 0L
            && bundlePath.equals(activeStreamBundleDir)
            && drafterPath.equals(activeStreamDrafterPath)
            && activeStreamMaxTokens >= tokenCap
            && activeStreamContextTokens == targetContextTokens
            && Math.abs(activeStreamTemperature - normalizedTemp) <= LOW_TEMPERATURE_SNAP_THRESHOLD;
        if (matches) {
            int desiredKeep = drafterPath.isEmpty()
                ? commonPrefixLength(activeStreamCachedTokens, promptTokens)
                : 0;
            if (desiredKeep > 0) {
                int kept = -1;
                try {
                    kept = engine.resetStreamKeep(activeStreamHandle, desiredKeep);
                } catch (RuntimeException ignored) {
                }
                if (kept >= 0 && kept <= desiredKeep) {
                    activeStreamCachedTokens = kept > 0 ? Arrays.copyOf(promptTokens, kept) : null;
                    return new AcquiredStream(activeStreamHandle, false, kept);
                }
            }
            activeStreamCachedTokens = null;
            try {
                if (engine.tryResetStream(activeStreamHandle)) {
                    return new AcquiredStream(activeStreamHandle, false, 0);
                }
            } catch (RuntimeException ignored) {
            }
            closeStreamLocked();
        } else if (activeStreamHandle != 0L) {
            closeStreamLocked();
        }
        engine.configureContextTokens(targetContextTokens);
        int streamCapacity = Math.max(DEFAULT_STREAM_MAX_TOKENS, tokenCap);
        long opened = engine.openStream(textContext.handle(), streamCapacity, normalizedTemp, DEFAULT_TOP_P, DEFAULT_TOP_K, 0, drafterPath);
        if (opened == 0L) {
            throw new IOException("Native LLM stream open failed");
        }
        activeStreamHandle = opened;
        activeStreamBundleDir = bundlePath;
        activeStreamDrafterPath = drafterPath;
        activeStreamMaxTokens = streamCapacity;
        activeStreamTemperature = normalizedTemp;
        activeStreamCachedTokens = null;
        activeStreamContextTokens = targetContextTokens;
        activeStreamMtp = !drafterPath.isEmpty();
        return new AcquiredStream(opened, true, 0);
    }

    private void acceptLoop() {
        while (running.get()) {
            SocketServer server = serverSocket;
            if (server == null) break;
            try {
                ClientConnection client = server.accept();
                if (client != null) {
                    workers.execute(() -> serveClient(client));
                }
            } catch (IOException stopped) {
                if (!running.get()) break;
            }
        }
    }

    private void serveClient(ClientConnection client) {
        try (ClientConnection socket = client;
             BufferedReader reader = new BufferedReader(new InputStreamReader(socket.inputStream(), StandardCharsets.UTF_8));
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.outputStream(), StandardCharsets.UTF_8))) {
            String line;
            while (running.get() && (line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                handleFrame(line, writer);
            }
        } catch (IOException ignored) {
        }
    }

    private void handleFrame(String line, BufferedWriter writer) throws IOException {
        String id = "";
        try {
            JSONObject req = new JSONObject(line);
            id = req.optString("id", "");
            String op = req.optString("op", "");
            switch (op) {
                case "status" -> {
                    var current = textContext;
                    String currentLoadedEmbeddingModelId = loadedEmbeddingModelId;
                    writeLine(writer, statusJson(current)
                        .put("id", id)
                        .put("ok", true)
                        .put("llmMode", modelManager.mode())
                        .put("visionAvailable", engine.isVisionAvailable())
                        .put("embedAvailable", engine.isEmbedAvailable())
                        .put("piiAvailable", engine.isPiiAvailable())
                        .put("piiLoaded", piiContextHandle != 0L)
                        .put("activeContextTokens", activeStreamContextTokens)
                        .put("mtpActive", activeStreamMtp)
                        .put("generating", isGenerating())
                        .put("loadedModelId", current == null ? JSONObject.NULL : current.modelId())
                        .put("loadedEmbeddingModelId", currentLoadedEmbeddingModelId == null ? JSONObject.NULL : currentLoadedEmbeddingModelId));
                }
                case "catalog" -> writeLine(writer, AlphaLocalLlmCatalog.catalogJson(
                        modelManager.totalRamMb(),
                        modelManager.freeDiskMb()
                    )
                    .put("id", id)
                    .put("ok", true));
                case "load" -> writeLine(writer, loadModel(req.optString("modelId", modelManager.activeModelId())).put("id", id));
                case "unload" -> {
                    unload();
                    writeLine(writer, new JSONObject().put("id", id).put("ok", true));
                }
                case "cancel" -> {
                    if (req.has("targetId") && (!(req.opt("targetId") instanceof String target)
                            || target.isBlank() || target.length() > 128)) {
                        writeLine(writer, errorJson("INVALID_TARGET", "Expected a generation request id").put("id", id));
                        return;
                    }
                    boolean matched = cancel(req.optString("targetId", null));
                    writeLine(writer, new JSONObject().put("id", id).put("ok", true).put("cancelled", matched));
                }
                case "generate", "generate_stream", "describe_image" -> handleGenerate(id, op, req, writer);
                case "embed" -> handleEmbed(id, req, writer);
                case "warmPii" -> handleWarmPii(id, req, writer);
                case "scanPii" -> handleScanPii(id, req, writer);
                case "scanPiiBatch" -> handleScanPiiBatch(id, req, writer);
                case "unloadPii" -> {
                    boolean unloaded = unloadPii();
                    writeLine(writer, new JSONObject().put("id", id).put("ok", true).put("unloaded", unloaded));
                }
                default -> writeLine(writer, errorJson("OP_REFUSED", "Unsupported operation: " + op).put("id", id));
            }
        } catch (JSONException malformed) {
            try {
                writeLine(writer, errorJson("MALFORMED_JSON", malformed.getMessage()).put("id", id));
            } catch (JSONException ignored) {
            }
        }
    }

    private static JSONObject stoppedReply(TextTurn turn) throws JSONException {
        return (turn.expired()
            ? errorJson("TIMEOUT", "Local generation timed out")
            : errorJson("CANCELLED", "Local generation cancelled")).put("id", turn.requestId);
    }

    private void handleGenerate(String id, String op, JSONObject req, BufferedWriter writer)
        throws IOException, JSONException {
        boolean stream = "generate_stream".equals(op);
        long timeoutMs = 0L;
        if (req.has("timeoutMs")) {
            Object value = req.opt("timeoutMs");
            if (!(value instanceof Integer || value instanceof Long) || req.optLong("timeoutMs") <= 0L) {
                JSONObject invalid = errorJson("INVALID_TIMEOUT", "Expected a positive timeout in milliseconds").put("id", id);
                if (stream) invalid.put("event", "error");
                writeLine(writer, invalid);
                return;
            }
            timeoutMs = req.getLong("timeoutMs");
        }
        TextTurn turn = new TextTurn(true, id, timeoutMs);
        if ("describe_image".equals(op)) {
            handleDescribeImage(turn, req, writer);
            return;
        }
        String modelId = req.optString("modelId", modelManager.activeModelId());
        List<AlphaLocalChatTemplate.ChatMessage> messages = AlphaLocalChatTemplate.parseMessages(req.optJSONArray("messages"));
        List<AlphaLocalChatTemplate.ToolSpec> tools = AlphaLocalChatTemplate.parseTools(req.optJSONArray("tools"));
        int maxTokens = req.optInt("maxTokens", DEFAULT_MAX_TOKENS);
        float temperature = (float) req.optDouble("temperature", 0.2d);
        try {
            DeltaConsumer consumer = stream ? delta -> {
                try {
                    writeLine(writer, new JSONObject()
                        .put("id", id)
                        .put("event", "delta")
                        .put("text", delta));
                } catch (JSONException ignored) {
                }
            } : null;
            AlphaLocalChatTemplate.ParsedCompletion completion = generate(modelId, messages, tools, maxTokens, temperature, consumer, turn);
            if (turn.stopped()) {
                JSONObject stopped = stoppedReply(turn);
                if (stream) stopped.put("event", "error");
                writeLine(writer, stopped);
                return;
            }
            JSONObject reply = completion.toStructuredJson()
                .put("id", id)
                .put("ok", true)
                .put("modelId", modelId);
            // Another client may already have acquired the stream after generate returned.
            GenerationMetrics metrics = turn.metrics;
            if (metrics != null) {
                reply.put("loadMs", metrics.loadMs())
                    .put("generateMs", metrics.generateMs())
                    .put("totalLatencyMs", metrics.totalLatencyMs())
                    .put("tokensPerSecond", Math.round(metrics.tokensPerSecond() * 100.0d) / 100.0d)
                    .put("coldLoad", metrics.coldLoad())
                    .put("mtpActive", metrics.mtpActive())
                    .put("reusedPrefixTokens", metrics.reusedPrefixTokens());
            }
            if (stream) {
                reply.put("event", "done");
            }
            writeLine(writer, reply);
        } catch (InsufficientMemoryException lowMemory) {
            JSONObject err = errorJson(ERROR_INSUFFICIENT_MEMORY, lowMemory.getMessage())
                .put("id", id);
            if (stream) {
                err.put("event", "error");
            }
            writeLine(writer, err);
        } catch (IOException failed) {
            JSONObject err = errorJson("GENERATE_FAILED", failed.getMessage() == null ? "Local generation failed" : failed.getMessage())
                .put("id", id);
            if (stream) {
                err.put("event", "error");
            }
            writeLine(writer, err);
        }
    }

    private void handleDescribeImage(TextTurn turn, JSONObject req, BufferedWriter writer)
        throws IOException, JSONException {
        JSONObject response;
        try {
            response = describeImage(req, turn);
        } catch (InsufficientMemoryException lowMemory) {
            response = errorJson(ERROR_INSUFFICIENT_MEMORY, lowMemory.getMessage());
        } catch (IllegalArgumentException | IllegalStateException | IOException failed) {
            response = errorJson("VISION_FAILED", failed.getMessage() == null ? "Local vision failed" : failed.getMessage());
        }
        writeLine(writer, turn.stopped() ? stoppedReply(turn) : response.put("id", turn.requestId));
    }

    JSONObject describeImage(JSONObject request) throws IOException, JSONException {
        return describeImage(request, new TextTurn(false));
    }

    private JSONObject describeImage(JSONObject request, TextTurn turn) throws IOException, JSONException {
        if (!(request.opt("imageBase64") instanceof String image) || image.isEmpty()
            || (!request.isNull("prompt") && !(request.opt("prompt") instanceof String))
            || (!request.isNull("modelId") && !(request.opt("modelId") instanceof String))) {
            throw new IOException("Invalid image request");
        }
        String modelId = request.isNull("modelId") ? modelManager.activeModelId() : request.getString("modelId");
        String prompt = request.isNull("prompt") ? null : request.getString("prompt");
        String text = describeImage(modelId, () -> java.util.Base64.getDecoder().decode(image), prompt, turn);
        return new JSONObject().put("ok", true).put("modelId", modelId).put("text", text);
    }

    private void handleEmbed(String id, JSONObject req, BufferedWriter writer)
        throws IOException, JSONException {
        String modelId = req.optString("modelId", AlphaLocalLlmCatalog.DEFAULT_EMBEDDING_ID);
        String text = req.optString("text", "");
        int pooling = req.optInt("pooling", POOLING_CLS);
        try {
            float[] vector = embed(modelId, text, pooling);
            JSONArray embedding = new JSONArray();
            for (float v : vector) {
                embedding.put(v);
            }
            writeLine(writer, new JSONObject()
                .put("id", id)
                .put("ok", true)
                .put("modelId", modelId)
                .put("dimensions", vector.length)
                .put("embedding", embedding));
        } catch (InsufficientMemoryException lowMemory) {
            writeLine(writer, errorJson(ERROR_INSUFFICIENT_MEMORY, lowMemory.getMessage()).put("id", id));
        } catch (IOException failed) {
            writeLine(writer, errorJson(
                "EMBED_FAILED",
                failed.getMessage() == null ? "Local embedding failed" : failed.getMessage()
            ).put("id", id));
        }
    }

    private static String piiDetectorPathOf(JSONObject req) {
        String path = req.optString("detectorPath", "");
        return path.isBlank() ? req.optString("file", "") : path;
    }

    private static String piiRouterPathOf(JSONObject req) {
        if (req.has("routerPath") && !req.isNull("routerPath")) {
            String path = req.optString("routerPath", "");
            return path.isBlank() ? null : path;
        }
        if (req.has("routerFile") && !req.isNull("routerFile")) {
            String path = req.optString("routerFile", "");
            return path.isBlank() ? null : path;
        }
        return null;
    }

    private static boolean piiRecallFirstOf(JSONObject req) {
        if (req.has("recallFirst")) return req.optBoolean("recallFirst", false);
        String mode = req.optString("mode", "");
        return "recall_first".equals(mode);
    }

    private void handleWarmPii(String id, JSONObject req, BufferedWriter writer)
        throws IOException, JSONException {
        String detectorPath = piiDetectorPathOf(req);
        String routerPath = piiRouterPathOf(req);
        try {
            writeLine(writer, warmPii(detectorPath, routerPath).put("id", id));
        } catch (IOException failed) {
            writeLine(writer, errorJson(
                "PII_WARM_FAILED",
                failed.getMessage() == null ? "Local PII warm failed" : failed.getMessage()
            ).put("id", id));
        }
    }

    private void handleScanPii(String id, JSONObject req, BufferedWriter writer)
        throws IOException, JSONException {
        if (!req.has("text") || !(req.opt("text") instanceof String text)) {
            writeLine(writer, errorJson("INVALID_PII_TEXT", "Expected a string text field").put("id", id));
            return;
        }
        float routeThreshold = (float) req.optDouble("routeThreshold", 0.35d);
        float nerThreshold = (float) req.optDouble("nerThreshold", 0.35d);
        boolean recallFirst = piiRecallFirstOf(req);
        try {
            String detectorPath = piiDetectorPathOf(req);
            if (!detectorPath.isBlank()) {
                warmPii(detectorPath, piiRouterPathOf(req));
            }
            writeLine(writer, scanPii(text, routeThreshold, nerThreshold, recallFirst).put("id", id));
        } catch (IOException failed) {
            writeLine(writer, errorJson(
                "PII_SCAN_FAILED",
                failed.getMessage() == null ? "Local PII scan failed" : failed.getMessage()
            ).put("id", id));
        }
    }

    private void handleScanPiiBatch(String id, JSONObject req, BufferedWriter writer)
        throws IOException, JSONException {
        JSONArray rawTexts = req.optJSONArray("texts");
        if (rawTexts == null) {
            writeLine(writer, errorJson("INVALID_PII_TEXTS", "Expected a texts array").put("id", id));
            return;
        }
        List<String> texts = new ArrayList<>(rawTexts.length());
        for (int i = 0; i < rawTexts.length(); i++) {
            Object item = rawTexts.opt(i);
            if (!(item instanceof String text)) {
                writeLine(writer, errorJson("INVALID_PII_TEXTS", "Expected string elements in texts").put("id", id));
                return;
            }
            texts.add(text);
        }
        float routeThreshold = (float) req.optDouble("routeThreshold", 0.35d);
        float nerThreshold = (float) req.optDouble("nerThreshold", 0.35d);
        boolean recallFirst = piiRecallFirstOf(req);
        try {
            String detectorPath = piiDetectorPathOf(req);
            if (!detectorPath.isBlank()) {
                warmPii(detectorPath, piiRouterPathOf(req));
            }
            writeLine(writer, scanPiiBatch(texts, routeThreshold, nerThreshold, recallFirst).put("id", id));
        } catch (IOException failed) {
            writeLine(writer, errorJson(
                "PII_SCAN_FAILED",
                failed.getMessage() == null ? "Local PII batch scan failed" : failed.getMessage()
            ).put("id", id));
        }
    }

    private void closeStreamLocked() {
        if (activeStreamHandle != 0L) {
            engine.closeStream(activeStreamHandle);
            activeStreamHandle = 0L;
        }
        activeStreamBundleDir = null;
        activeStreamDrafterPath = null;
        activeStreamMaxTokens = 0;
        activeStreamTemperature = 0f;
        activeStreamCachedTokens = null;
        activeStreamContextTokens = 0;
        activeStreamMtp = false;
    }

    private boolean closeContextLocked() {
        closeStreamLocked();
        var current = textContext;
        textContext = null;
        if (current == null) return false;
        engine.closeContext(current.handle());
        return true;
    }

    private boolean closeEmbeddingContextLocked() {
        long handle = embeddingContextHandle;
        embeddingContextHandle = 0L;
        loadedEmbeddingBundleDir = null;
        loadedEmbeddingModelId = null;
        if (handle == 0L) return false;
        engine.closeContext(handle);
        return true;
    }

    private static int firstStopIndex(String text, List<String> stops) {
        int earliest = -1;
        for (String stop : stops) {
            int found = text.indexOf(stop);
            if (found >= 0 && (earliest < 0 || found < earliest)) {
                earliest = found;
            }
        }
        return earliest;
    }

    private static void writeLine(BufferedWriter writer, JSONObject payload) throws IOException {
        writer.write(payload.toString());
        writer.write('\n');
        writer.flush();
    }

    private static JSONObject errorJson(String code, String message) throws JSONException {
        return new JSONObject().put("ok", false).put("code", code).put("error", message == null ? code : message);
    }

    private static void restrictSocketPermissions(Path path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | UnsupportedOperationException ignored) {
        }
        try {
            Os.chmod(path.toString(), 0600);
        } catch (ErrnoException | RuntimeException | LinkageError ignored) {
        }
    }

    private static SocketServerFactory androidSocketServerFactory() {
        return path -> {
            LocalSocket bound = new LocalSocket(LocalSocket.SOCKET_STREAM);
            boolean transferred = false;
            try {
                bound.bind(new LocalSocketAddress(path.toString(), LocalSocketAddress.Namespace.FILESYSTEM));
                restrictSocketPermissions(path);
                LocalServerSocket server = new LocalServerSocket(bound.getFileDescriptor());
                transferred = true;
                int ownUid = Process.myUid();
                return new SocketServer() {
                    @Override public ClientConnection accept() throws IOException {
                        LocalSocket client = server.accept();
                        try {
                            if (client.getPeerCredentials().getUid() != ownUid) {
                                client.close();
                                return null;
                            }
                        } catch (IOException | RuntimeException ignored) {
                        }
                        return new ClientConnection() {
                            @Override public InputStream inputStream() throws IOException {
                                return client.getInputStream();
                            }
                            @Override public OutputStream outputStream() throws IOException {
                                return client.getOutputStream();
                            }
                            @Override public void close() throws IOException {
                                client.close();
                            }
                        };
                    }

                    @Override public void close() throws IOException {
                        try {
                            Os.shutdown(server.getFileDescriptor(), OsConstants.SHUT_RDWR);
                        } catch (ErrnoException | RuntimeException ignored) {
                        }
                        try {
                            server.close();
                        } finally {
                            try {
                                bound.close();
                            } catch (IOException ignored) {
                            }
                        }
                    }
                };
            } finally {
                if (!transferred) {
                    try {
                        bound.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        };
    }

    /** Gemma 4 E2B config.json specifies 280 soft tokens with 3 by 3 pooling over 16-pixel patches. */
    record GemmaVisionResize(int width, int height, int sampleSize) {
        private static final int TOKEN_EDGE = 16 * 3;
        private static final int IMAGE_TOKENS = 280;

        static GemmaVisionResize forBounds(int width, int height) {
            if (width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid image dimensions");
            long columns = Math.max(1, Math.round((double) width / TOKEN_EDGE));
            long rows = Math.max(1, Math.round((double) height / TOKEN_EDGE));
            if (columns * rows <= IMAGE_TOKENS) return null;

            int small = Math.min(width, height);
            int large = Math.max(width, height);
            int across = Math.max(1, (int) Math.round(Math.sqrt(IMAGE_TOKENS * (double) small / large)));
            double scale = Math.min(across * TOKEN_EDGE / (double) small,
                (IMAGE_TOKENS / across) * TOKEN_EDGE / (double) large);
            return new GemmaVisionResize(Math.max(1, (int) Math.round(width * scale)),
                Math.max(1, (int) Math.round(height * scale)), Integer.highestOneBit((int) (1 / scale)));
        }
    }

    /** Reflection adapter invoking {@code ai.eliza.voice.VoiceNative} without modifying {@code .eliza/}. */
    static final class VoiceNativeReflectionEngine implements NativeLlmEngine {
        private static final String VOICE_NATIVE_CLASS = "ai.eliza.voice.VoiceNative";
        private final AlphaLocalModelManager manager;

        VoiceNativeReflectionEngine(AlphaLocalModelManager manager) {
            this.manager = manager;
        }

        private volatile boolean resolved;
        private Method llmStreamSupported;
        private Method embedSupported;
        private Method visionSupported;
        private Method contextCreateUtf8;
        private Method contextDestroy;
        private Method tokenizeWithOptionsUtf8;
        private Method llmStreamOpen;
        private Method llmStreamPrefill;
        private Method llmStreamNext;
        private Method llmStreamReset;
        private Method llmStreamResetKeep;
        private Method llmStreamClose;
        private Method describeImage;
        private Method embedWithOptionsUtf8;
        private Method piiSupported;
        private Method piiLoad;
        private Method piiUnload;
        private Method piiScanUtf8;
        private Method piiScanBatchUtf8;

        private synchronized boolean ensureResolved() {
            if (resolved) return llmStreamSupported != null;
            resolved = true;
            try {
                Class<?> cls = Class.forName(VOICE_NATIVE_CLASS);
                llmStreamSupported = accessible(cls.getDeclaredMethod("nativeLlmStreamSupported"));
                contextCreateUtf8 = accessible(cls.getDeclaredMethod("nativeContextCreateUtf8", byte[].class));
                contextDestroy = accessible(cls.getDeclaredMethod("nativeContextDestroy", long.class));
                tokenizeWithOptionsUtf8 = accessible(cls.getDeclaredMethod("nativeTokenizeWithOptionsUtf8", long.class, byte[].class, boolean.class));
                llmStreamOpen = accessible(cls.getDeclaredMethod("nativeLlmStreamOpen", long.class, int.class, float.class, float.class, int.class, int.class, String.class));
                llmStreamPrefill = accessible(cls.getDeclaredMethod("nativeLlmStreamPrefill", long.class, int[].class));
                llmStreamNext = accessible(cls.getDeclaredMethod("nativeLlmStreamNext", long.class, int.class));
                llmStreamReset = accessible(cls.getDeclaredMethod("nativeLlmStreamReset", long.class));
                llmStreamClose = accessible(cls.getDeclaredMethod("nativeLlmStreamClose", long.class));
                llmStreamResetKeep = optionalAccessible(cls, "nativeLlmStreamResetKeep", long.class, int.class);
                embedSupported = optionalAccessible(cls, "nativeEmbedSupported");
                embedWithOptionsUtf8 = optionalAccessible(cls, "nativeEmbedWithOptionsUtf8", long.class, byte[].class, int.class, boolean.class);
                visionSupported = optionalAccessible(cls, "nativeVisionSupported");
                describeImage = optionalAccessible(cls, "nativeDescribeImage", long.class, byte[].class, String.class, String.class);
                piiSupported = optionalAccessible(cls, "nativePiiSupported");
                piiLoad = optionalAccessible(cls, "nativePiiLoad", long.class, String.class, String.class, int.class);
                piiUnload = optionalAccessible(cls, "nativePiiUnload", long.class);
                piiScanUtf8 = optionalAccessible(cls, "nativePiiScanUtf8", long.class, byte[].class, float.class, float.class, boolean.class);
                piiScanBatchUtf8 = optionalAccessible(cls, "nativePiiScanBatchUtf8", long.class, byte[][].class, float.class, float.class, boolean.class);
                return true;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                llmStreamSupported = null;
                return false;
            }
        }

        private static Method accessible(Method method) {
            method.setAccessible(true);
            return method;
        }

        private static Method optionalAccessible(Class<?> cls, String name, Class<?>... params) {
            try {
                return accessible(cls.getDeclaredMethod(name, params));
            } catch (ReflectiveOperationException unavailable) {
                return null;
            }
        }

        @Override public boolean isAvailable() {
            if (!ensureResolved()) return false;
            try {
                Object result = llmStreamSupported.invoke(null);
                return result instanceof Integer code && code == 1;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return false;
            }
        }

        @Override public boolean isVisionAvailable() {
            if (!ensureResolved() || visionSupported == null || describeImage == null) return false;
            try {
                Object result = visionSupported.invoke(null);
                return result instanceof Integer code && code == 1;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return false;
            }
        }

        @Override public boolean isEmbedAvailable() {
            if (!ensureResolved() || embedSupported == null || embedWithOptionsUtf8 == null) return false;
            try {
                Object result = embedSupported.invoke(null);
                return result instanceof Integer code && code == 1;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return false;
            }
        }

        @Override public long openContext(String bundleDir) {
            var entry = AlphaLocalLlmCatalog.byId(new File(bundleDir).getName());
            if (entry == null || !manager.modelBundleDir(entry.id()).getAbsolutePath().equals(bundleDir)
                || !manager.verifiedForOpen(entry) || !ensureResolved()) return 0L;
            try {
                Object result = contextCreateUtf8.invoke(null, (Object) bundleDir.getBytes(StandardCharsets.UTF_8));
                return result instanceof Long handle ? handle : 0L;
            } catch (ReflectiveOperationException | LinkageError failed) {
                return 0L;
            }
        }

        @Override public void closeContext(long contextHandle) {
            if (!ensureResolved() || contextHandle == 0L) return;
            try {
                contextDestroy.invoke(null, contextHandle);
            } catch (ReflectiveOperationException | LinkageError ignored) {
            }
        }

        @Override public int[] tokenize(long contextHandle, byte[] promptUtf8) {
            if (!ensureResolved()) return new int[0];
            try {
                Object result = tokenizeWithOptionsUtf8.invoke(null, contextHandle, promptUtf8, true);
                return result instanceof int[] tokens ? tokens : new int[0];
            } catch (ReflectiveOperationException | LinkageError failed) {
                return new int[0];
            }
        }

        @Override public void configureContextTokens(int contextTokens) {
            setNativeEnvInt("ELIZA_LLM_N_CTX", contextTokens);
        }

        @Override public void configureVisionContextTokens(int contextTokens) {
            setNativeEnvInt("ELIZA_VISION_N_CTX", contextTokens);
        }

        private static void setNativeEnvInt(String key, int value) {
            if (value <= 0) return;
            try {
                Os.setenv(key, Integer.toString(value), true);
            } catch (ErrnoException | RuntimeException | LinkageError ignored) {
            }
        }

        @Override public long openStream(long contextHandle, int maxTokens, float temperature, float topP, int topK, int nGpuLayers, String drafterPath) {
            if (!ensureResolved()) return 0L;
            try {
                Object result = llmStreamOpen.invoke(null, contextHandle, maxTokens, temperature, topP, topK, nGpuLayers, drafterPath == null ? "" : drafterPath);
                return result instanceof Long handle ? handle : 0L;
            } catch (ReflectiveOperationException | LinkageError failed) {
                return 0L;
            }
        }

        @Override public void prefill(long streamHandle, int[] tokens) {
            if (!ensureResolved()) return;
            try {
                llmStreamPrefill.invoke(null, streamHandle, tokens);
            } catch (ReflectiveOperationException | LinkageError failed) {
                throw new IllegalStateException("nativeLlmStreamPrefill failed", failed);
            }
        }

        @Override public String nextStep(long streamHandle, int maxStepTokens) {
            if (!ensureResolved()) return null;
            try {
                Object result = llmStreamNext.invoke(null, streamHandle, maxStepTokens);
                return result instanceof String json ? json : null;
            } catch (ReflectiveOperationException | LinkageError failed) {
                throw new IllegalStateException("nativeLlmStreamNext failed", failed);
            }
        }

        @Override public void resetStream(long streamHandle) {
            tryResetStream(streamHandle);
        }

        @Override public boolean tryResetStream(long streamHandle) {
            if (!ensureResolved() || streamHandle == 0L) return false;
            try {
                Object result = llmStreamReset.invoke(null, streamHandle);
                return result instanceof Integer code && code == 1;
            } catch (ReflectiveOperationException | LinkageError failed) {
                return false;
            }
        }

        @Override public int resetStreamKeep(long streamHandle, int nKeep) {
            if (!ensureResolved() || streamHandle == 0L || llmStreamResetKeep == null) return -1;
            try {
                Object result = llmStreamResetKeep.invoke(null, streamHandle, nKeep);
                return result instanceof Integer kept ? kept : -1;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                return -1;
            }
        }

        @Override public void closeStream(long streamHandle) {
            if (!ensureResolved() || streamHandle == 0L) return;
            try {
                llmStreamClose.invoke(null, streamHandle);
            } catch (ReflectiveOperationException | LinkageError ignored) {
            }
        }

        @Override public byte[] prepareVisionImage(byte[] image) throws IOException {
            try {
                return resizeVisionImage(image);
            } catch (RuntimeException | OutOfMemoryError failed) {
                throw new IOException("Image resize failed", failed);
            }
        }

        private static byte[] resizeVisionImage(byte[] image) throws IOException {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
            boolean png = "image/png".equals(bounds.outMimeType);
            if (!png && !"image/jpeg".equals(bounds.outMimeType)) return image;
            var resize = GemmaVisionResize.forBounds(bounds.outWidth, bounds.outHeight);
            if (resize == null) return image;

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = resize.sampleSize();
            Bitmap decoded = BitmapFactory.decodeByteArray(image, 0, image.length, options);
            if (decoded == null) throw new IOException("Image decode failed");
            Bitmap scaled = null;
            try {
                scaled = Bitmap.createScaledBitmap(decoded, resize.width(), resize.height(), true);
                var encoded = new ByteArrayOutputStream();
                if (!scaled.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 85, encoded)
                    || encoded.size() == 0) throw new IOException("Image resize failed");
                return encoded.toByteArray();
            } finally {
                if (scaled != null && scaled != decoded) scaled.recycle();
                decoded.recycle();
            }
        }

        @Override public String describeImage(long contextHandle, byte[] imageBytes, String mmprojPath, String prompt) throws IOException {
            if (!ensureResolved() || describeImage == null || contextHandle == 0L) return null;
            try {
                Object result = describeImage.invoke(null, contextHandle, imageBytes, mmprojPath, prompt);
                return result instanceof String text ? text : null;
            } catch (ReflectiveOperationException | LinkageError | RuntimeException | OutOfMemoryError failed) {
                throw new IOException("Native image description failed", failed);
            }
        }

        @Override public float[] embed(long contextHandle, byte[] textUtf8, int pooling) {
            if (!ensureResolved() || embedWithOptionsUtf8 == null || contextHandle == 0L) return null;
            try {
                Object result = embedWithOptionsUtf8.invoke(null, contextHandle, textUtf8, pooling, false);
                return result instanceof float[] vector ? vector : null;
            } catch (ReflectiveOperationException | LinkageError failed) {
                throw new IllegalStateException("nativeEmbedWithOptionsUtf8 failed", failed);
            }
        }

        @Override public boolean isPiiAvailable() {
            if (!ensureResolved() || piiSupported == null || piiLoad == null || piiUnload == null || piiScanUtf8 == null) return false;
            try {
                Object result = piiSupported.invoke(null);
                return result instanceof Integer code && code == 1;
            } catch (ReflectiveOperationException | LinkageError unavailable) {
                return false;
            }
        }

        @Override public long openPii(String detectorPath, String routerPathOrNull) {
            if (!isPiiAvailable() || contextCreateUtf8 == null || contextDestroy == null) return 0L;
            File bundle = new File(manager.modelBundleDir("pii-context").getParentFile(), "pii-context.bundle");
            try {
                Files.createDirectories(bundle.toPath());
                Object ctxObj = contextCreateUtf8.invoke(null, (Object) bundle.getAbsolutePath().getBytes(StandardCharsets.UTF_8));
                long ctx = ctxObj instanceof Long handle ? handle : 0L;
                if (ctx == 0L) return 0L;
                int threads = resolvePiiThreads(System.getenv("ELIZA_PII_THREADS"), Runtime.getRuntime().availableProcessors());
                Object rcObj = piiLoad.invoke(null, ctx, routerPathOrNull, detectorPath, threads);
                int rc = rcObj instanceof Integer code ? code : -1;
                if (rc != 0) {
                    contextDestroy.invoke(null, ctx);
                    return 0L;
                }
                return ctx;
            } catch (IOException | ReflectiveOperationException | LinkageError failed) {
                return 0L;
            }
        }

        @Override public void closePii(long contextHandle) {
            if (!ensureResolved() || contextHandle == 0L) return;
            try {
                if (piiUnload != null) piiUnload.invoke(null, contextHandle);
            } catch (ReflectiveOperationException | LinkageError ignored) {
            } finally {
                closeContext(contextHandle);
            }
        }

        @Override public String scanPii(long contextHandle, byte[] utf8, float routeThreshold, float nerThreshold, boolean recallFirst) {
            if (!ensureResolved() || piiScanUtf8 == null || contextHandle == 0L) return null;
            try {
                Object result = piiScanUtf8.invoke(null, contextHandle, utf8, routeThreshold, nerThreshold, recallFirst);
                return result instanceof String json ? json : null;
            } catch (ReflectiveOperationException | LinkageError failed) {
                throw new IllegalStateException("nativePiiScanUtf8 failed", failed);
            }
        }

        @Override public String[] scanPiiBatch(long contextHandle, byte[][] utf8Batch, float routeThreshold, float nerThreshold, boolean recallFirst) {
            if (utf8Batch == null || utf8Batch.length == 0) return new String[0];
            if (ensureResolved() && piiScanBatchUtf8 != null && contextHandle != 0L) {
                try {
                    Object result = piiScanBatchUtf8.invoke(null, contextHandle, utf8Batch, routeThreshold, nerThreshold, recallFirst);
                    if (result instanceof String[] batch && batch.length == utf8Batch.length) return batch;
                    if (result instanceof String batchJson) {
                        String[] unpacked = parseNativePiiBatchEnvelope(batchJson, utf8Batch.length);
                        if (unpacked != null) return unpacked;
                    }
                } catch (ReflectiveOperationException | LinkageError failed) {
                    throw new IllegalStateException("nativePiiScanBatchUtf8 failed", failed);
                }
            }
            return NativeLlmEngine.super.scanPiiBatch(contextHandle, utf8Batch, routeThreshold, nerThreshold, recallFirst);
        }
    }
}
