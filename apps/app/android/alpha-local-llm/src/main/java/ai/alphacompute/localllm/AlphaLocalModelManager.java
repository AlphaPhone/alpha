// spec/agent/index.md, "In local mode the phone fetches the chosen on-device model over an unmetered network"
package ai.alphacompute.localllm;

import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.net.ConnectivityManager;
import android.os.StatFs;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.nio.file.LinkOption;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Manages resumable HTTP Range downloads, SHA-256 verification, Wi-Fi metered checks,
 * activation state, and memory-pressure eviction for local GGUF models.
 */
public final class AlphaLocalModelManager {
    /** Valid AI routing modes persisted by Alpha. */
    public static final Set<String> VALID_MODES = Set.of("local", "cloud", "own-key");
    /** Subdirectory inside {@code getNoBackupFilesDir()} that stores downloaded GGUF models. */
    public static final String MODELS_DIR_NAME = "local-models";
    /** Rejection code returned when a large model download is attempted on a metered cellular link without opt-in. */
    public static final String ERROR_METERED_NETWORK = "METERED_NETWORK_REQUIRED";
    public static final long CONSTRAINED_RAM_CEILING_MB = 9_216L;
    private static final int TRIM_LEVEL_RUNNING_LOW = 10;
    private static final int TRIM_LEVEL_RUNNING_CRITICAL = 15;

    /** Download and verification progress update emitted during model installation. */
    public record DownloadProgress(
        String modelId,
        String phase,
        long downloadedBytes,
        long totalBytes,
        int percent,
        String error
    ) {
        /** Serializes this progress snapshot to JSON. */
        public JSONObject toJson() throws JSONException {
            JSONObject out = new JSONObject()
                .put("modelId", modelId)
                .put("phase", phase)
                .put("downloadedBytes", downloadedBytes)
                .put("totalBytes", totalBytes)
                .put("percent", percent);
            if (error != null) out.put("error", error);
            return out;
        }
    }

    /** Listener notified as a model download progresses or settles. */
    public interface ProgressListener {
        /** Receives a progress update. */
        void onProgress(DownloadProgress progress);
    }

    /** Supplies total device RAM, live memory pressure, and free storage in MiB. */
    public interface DeviceMetricsProvider {
        /** Total usable RAM in MiB. */
        long totalRamMb();
        /** Available storage in MiB on the model storage filesystem. */
        long freeDiskMb();
        /** Currently available RAM in MiB from ActivityManager, or -1 when unknown. */
        default long availableRamMb() { return -1L; }
        /** True when Android reports the device is currently in a low-memory state. */
        default boolean isLowMemory() { return false; }
    }

    /** HTTP transfer abstraction supporting {@code Range} headers for resumable downloads. */
    public interface HttpRangeTransport {
        /** Response returned by one range-capable HTTP GET request. */
        interface Response extends AutoCloseable {
            /** HTTP status code (200, 206, 416, etc.). */
            int statusCode();
            /** Content-Length header if provided, or -1. */
            long contentLength();
            /** Body stream. */
            InputStream stream() throws IOException;
            @Override void close() throws IOException;
        }

        /** Executes an HTTP GET for {@code url}, sending {@code Range: bytes=<resumeFrom>-} when positive. */
        Response open(String url, long resumeFrom) throws IOException;
    }

    /** Exception raised when a download or activation is refused cleanly. */
    public static final class ModelRefusedException extends Exception {
        private static final long serialVersionUID = 1L;
        public final String code;

        /** Creates a refusal carrying a stable machine-readable {@code code}. */
        public ModelRefusedException(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static final Object SINGLETON_LOCK = new Object();
    private static AlphaLocalModelManager sharedInstance;

    private final File modelsRoot;
    private final File stateFile;
    private final BooleanSupplier meteredChecker;
    private final DeviceMetricsProvider metricsProvider;
    private final HttpRangeTransport transport;
    private final ExecutorService downloadExecutor = Executors.newCachedThreadPool(task -> {
        Thread thread = new Thread(task, "AlphaLocalModelDownload");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<String, ActiveDownload> activeDownloads = new ConcurrentHashMap<>();
    private final Set<String> stoppedByOwner = new java.util.HashSet<>();
    private final Map<String, DownloadProgress> lastProgress = new ConcurrentHashMap<>();
    private final Set<ProgressListener> progressListeners = new CopyOnWriteArraySet<>();
    private final Object stateLock = new Object();

    private volatile BooleanSupplier memoryReleaseHook;
    private volatile String lastEvictionReason;
    private volatile long lastEvictionAtMs;
    private String mode = "cloud";
    private String activeModelId = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;
    private String activeStatus = "idle";
    private String activatedStamp;
    private long selectionRevision;
    private final Map<String, String> verifiedFiles = new ConcurrentHashMap<>();

    private static final class ActiveDownload {
        enum State { RUNNING, CANCELLED, FINALIZING }
        final boolean requestedByOwner;
        volatile State state = State.RUNNING;
        Thread worker;

        boolean cancelled() {
            return state == State.CANCELLED;
        }

        ActiveDownload(boolean requestedByOwner) {
            this.requestedByOwner = requestedByOwner;
        }
    }

    /** Returns the process-wide shared manager backed by {@code context.getNoBackupFilesDir()/local-models}. */
    public static AlphaLocalModelManager shared(Context context) {
        synchronized (SINGLETON_LOCK) {
            if (sharedInstance == null) {
                Context appContext = context.getApplicationContext();
                File root = new File(appContext.getNoBackupFilesDir(), MODELS_DIR_NAME);
                sharedInstance = new AlphaLocalModelManager(
                    root,
                    () -> isAndroidNetworkMetered(appContext),
                    androidMetricsProvider(appContext, root),
                    urlConnectionTransport()
                );
            }
            return sharedInstance;
        }
    }

    /** Creates a manager with explicit storage, network, device metrics, and HTTP transport hooks. */
    public AlphaLocalModelManager(
        File modelsRoot,
        BooleanSupplier meteredChecker,
        DeviceMetricsProvider metricsProvider,
        HttpRangeTransport transport
    ) {
        this.modelsRoot = modelsRoot;
        this.stateFile = new File(modelsRoot, "state.json");
        this.meteredChecker = meteredChecker;
        this.metricsProvider = metricsProvider;
        this.transport = transport;
        if (!modelsRoot.isDirectory()) {
            modelsRoot.mkdirs();
        }
        loadState();
        adoptPreStagedModels();
    }

    /**
     * Registers a callback invoked when memory pressure or model removal must release native state;
     * it answers whether any native model context was resident and has now been freed.
     */
    public void setMemoryReleaseHook(BooleanSupplier hook) {
        this.memoryReleaseHook = hook;
    }

    /** Subscribes to live download progress events across all model downloads until closed. */
    public AutoCloseable subscribeProgress(ProgressListener listener) {
        if (listener == null) return () -> {};
        progressListeners.add(listener);
        return () -> progressListeners.remove(listener);
    }

    /** Returns the canonical root directory where all local GGUF bundles live. */
    public File modelsRoot() {
        return modelsRoot;
    }

    /** Returns the bundle directory for {@code modelId}. */
    public File modelBundleDir(String modelId) {
        return new File(modelsRoot, modelId);
    }

    /** Returns the installed primary GGUF file path for {@code entry}. */
    public File modelFile(AlphaLocalLlmCatalog.ModelEntry entry) {
        var companion = AlphaLocalLlmCatalog.companion(entry.id());
        if (companion != null) return optionalArtifactFile(companion.parent(), companion.artifact());
        return new File(modelBundleDir(entry.id()), entry.relativePath());
    }

    /** Returns the installed path for an optional companion artifact of {@code entry}. */
    public File optionalArtifactFile(AlphaLocalLlmCatalog.ModelEntry entry, AlphaLocalLlmCatalog.Artifact artifact) {
        return new File(modelBundleDir(entry.id()), artifact.relativePath());
    }

    /** Returns true when {@code artifact} exists on disk with its exact pinned byte length. */
    public boolean isOptionalArtifactInstalled(AlphaLocalLlmCatalog.ModelEntry entry, AlphaLocalLlmCatalog.Artifact artifact) {
        File file = optionalArtifactFile(entry, artifact);
        return file.isFile() && file.length() == artifact.sizeBytes();
    }

    /**
     * Scans {@code modelsRoot} for pre-staged GGUF bundles (or flat GGUF files placed directly
     * in {@code modelsRoot}), normalizes them into canonical {@code <id>/text|mtp|vision/} paths,
     * and discovers candidate chat files without hashing multi-gigabyte files on the startup thread.
     */
    public int adoptPreStagedModels() {
        int installedCount = 0;
        String firstInstalledChatId = null;
        long ram = totalRamMb();
        for (AlphaLocalLlmCatalog.ModelEntry entry : AlphaLocalLlmCatalog.all()) {
            adoptFlatPreStagedFile(new File(modelsRoot, entry.fileName()), modelFile(entry), entry.sizeBytes());
            for (AlphaLocalLlmCatalog.Artifact artifact : entry.optionalArtifacts()) {
                adoptFlatPreStagedFile(
                    new File(modelsRoot, artifact.fileName()),
                    optionalArtifactFile(entry, artifact),
                    artifact.sizeBytes()
                );
            }
            if (isInstalled(entry)) {
                installedCount++;
                if (firstInstalledChatId == null && "chat".equals(entry.role()) && entry.fitsRam(ram)) {
                    firstInstalledChatId = entry.id();
                }
            }
        }
        synchronized (stateLock) {
            AlphaLocalLlmCatalog.ModelEntry active = AlphaLocalLlmCatalog.byId(activeModelId);
            if ((active == null || !isInstalled(active) || !active.fitsRam(ram)) && firstInstalledChatId != null) {
                activeModelId = firstInstalledChatId;
                selectionRevision++;
                activeStatus = "idle";
                activatedStamp = null;
                persistStateLocked();
            }
        }
        return installedCount;
    }

    private static void adoptFlatPreStagedFile(File flatSource, File canonicalTarget, long expectedBytes) {
        if (!flatSource.isFile() || flatSource.length() != expectedBytes) return;
        if (canonicalTarget.isFile() && canonicalTarget.length() == expectedBytes) return;
        File parent = canonicalTarget.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return;
        try {
            Files.move(flatSource.toPath(), canonicalTarget.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
        }
    }

    /** Returns the staging {@code .part} file path for resumable downloads of {@code entry}. */
    public File partialFile(AlphaLocalLlmCatalog.ModelEntry entry) {
        File target = modelFile(entry);
        return new File(target.getParentFile(), target.getName() + ".part");
    }

    /** Reports whether the active network is currently metered. */
    public boolean isNetworkMetered() {
        try {
            return meteredChecker.getAsBoolean();
        } catch (RuntimeException unavailable) {
            // An unknown network is never consent to a multi-gigabyte transfer.
            return true;
        }
    }

    /** Returns the current AI mode ({@code local}, {@code cloud}, or {@code own-key}). */
    public String mode() {
        synchronized (stateLock) {
            return mode;
        }
    }

    /** Returns the currently selected local model identifier. */
    public String activeModelId() {
        synchronized (stateLock) {
            return activeModelId;
        }
    }

    /** Returns the current active model load status ({@code idle}, {@code ready}, or {@code failed}). */
    public String activeStatus() {
        synchronized (stateLock) {
            return activeStatus;
        }
    }

    /** Updates the persisted AI mode and optional selected local model identifier. */
    public JSONObject setMode(String nextMode, String optionalModelId) throws ModelRefusedException, JSONException {
        if (nextMode == null || !VALID_MODES.contains(nextMode.trim())) {
            throw new ModelRefusedException("INVALID_MODE", "Mode must be local, cloud, or own-key");
        }
        String normalizedMode = nextMode.trim();
        synchronized (stateLock) {
            String previousMode = mode;
            String previousId = activeModelId;
            String previousStatus = activeStatus;
            String previousStamp = activatedStamp;
            if (optionalModelId != null && !optionalModelId.isBlank()) {
                AlphaLocalLlmCatalog.ModelEntry entry = AlphaLocalLlmCatalog.byId(optionalModelId);
                if (entry == null) {
                    throw new ModelRefusedException("UNKNOWN_MODEL", "Unknown local model: " + optionalModelId);
                }
                if (!entry.id().equals(activeModelId)) {
                    activeModelId = entry.id();
                    activeStatus = "idle";
                    activatedStamp = null;
                }
            }
            selectionRevision++;
            mode = normalizedMode;
            if (!"local".equals(mode)) {
                activeStatus = "idle";
            }
            if (!persistStateLocked()) {
                mode = previousMode;
                activeModelId = previousId;
                activeStatus = previousStatus;
                activatedStamp = previousStamp;
                throw new ModelRefusedException("STORAGE", "Could not save the AI mode");
            }
        }
        if (!"local".equals(normalizedMode)) {
            triggerMemoryRelease();
        }
        return new JSONObject()
            .put("ok", true)
            .put("mode", mode())
            .put("activeModelId", activeModelId());
    }

    /** Returns true when {@code entry}'s GGUF exists on disk with the expected byte size. */
    public boolean isInstalled(AlphaLocalLlmCatalog.ModelEntry entry) {
        File file = modelFile(entry);
        return file.isFile() && file.length() == entry.sizeBytes();
    }

    /** Verifies {@code entry}'s installed GGUF against its pinned byte length and SHA-256 digest. */
    public boolean verifyInstalledDigest(AlphaLocalLlmCatalog.ModelEntry entry) throws IOException {
        return verifyAndStamp(entry) != null;
    }

    private String verifyAndStamp(AlphaLocalLlmCatalog.ModelEntry entry) throws IOException {
        return entry == null ? null : verifyFile(entry.id(), modelFile(entry), entry.sizeBytes(), entry.sha256(), false);
    }

    /** Only pass verified companion paths to native inference. An unavailable drafter leaves plain text usable. */
    String verifiedOptionalPath(AlphaLocalLlmCatalog.ModelEntry entry, String role) {
        if (entry == null) return "";
        for (var artifact : entry.optionalArtifacts()) {
            if (!role.equals(artifact.role())) continue;
            File file = optionalArtifactFile(entry, artifact);
            String key = artifact.downloadId(entry.id());
            try {
                if (verifyFile(key, file, artifact.sizeBytes(), artifact.sha256(), true) != null) return file.getAbsolutePath();
            } catch (IOException | SecurityException unavailable) {
                verifiedFiles.remove(key);
            }
        }
        return "";
    }

    private String verifyFile(String key, File file, long bytes, String digest, boolean useCache) throws IOException {
        String stamp = fileStamp(key, file, bytes, digest);
        if (stamp != null && useCache && stamp.equals(verifiedFiles.get(key))) return stamp;
        if (stamp == null || !digest.equalsIgnoreCase(sha256Hex(file))
            || !stamp.equals(fileStamp(key, file, bytes, digest))) {
            verifiedFiles.remove(key);
            return null;
        }
        verifiedFiles.put(key, stamp);
        return stamp;
    }

    String fileStamp(AlphaLocalLlmCatalog.ModelEntry entry) {
        return entry == null ? null : fileStamp(entry.id(), modelFile(entry), entry.sizeBytes(), entry.sha256());
    }

    private static String fileStamp(String key, File path, long bytes, String digest) {
        try {
            var file = Files.readAttributes(path.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!file.isRegularFile() || file.size() != bytes) return null;
            return key + ":" + digest + ":" + file.fileKey() + ":" + file.size() + ":" + file.lastModifiedTime();
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }

    private boolean verifiedOnDisk(AlphaLocalLlmCatalog.ModelEntry entry) {
        String stamp = verifiedFiles.get(entry.id());
        return stamp != null && stamp.equals(fileStamp(entry));
    }

    boolean verifiedForOpen(AlphaLocalLlmCatalog.ModelEntry entry) {
        if (entry == null) return false;
        try {
            return verifiedOnDisk(entry) || verifyInstalledDigest(entry);
        } catch (IOException | SecurityException unavailable) {
            return false;
        }
    }

    void noteLoaded(AlphaLocalLlmCatalog.ModelEntry entry, BooleanSupplier stillLoaded) {
        if (entry == null || !verifiedOnDisk(entry)) return;
        synchronized (stateLock) {
            if (!"local".equals(mode) || !entry.id().equals(activeModelId) || !"chat".equals(entry.role())
                || !stillLoaded.getAsBoolean()) return;
            String stamp = verifiedFiles.get(entry.id());
            if (stamp == null || (stamp.equals(activatedStamp) && "ready".equals(activeStatus))) return;
            activatedStamp = stamp;
            activeStatus = "ready";
            persistStateLocked();
        }
    }

    String ramRefusal(AlphaLocalLlmCatalog.ModelEntry entry) {
        long total = totalRamMb();
        if (entry.fitsRam(total)) return null;
        return "Requires at least " + entry.minRamMb() + " MiB RAM (device reports " + total + " MiB)";
    }

    private void requireRam(AlphaLocalLlmCatalog.ModelEntry entry) throws ModelRefusedException {
        String reason = ramRefusal(entry);
        if (reason != null) throw new ModelRefusedException(AlphaLocalInferenceHost.ERROR_INSUFFICIENT_MEMORY, reason);
    }

    /** Starts an asynchronous resumable download for {@code modelId}. */
    public DownloadProgress startDownload(String modelId, boolean allowMetered, ProgressListener listener)
        throws ModelRefusedException {
        return startDownload(requireEntry(modelId), allowMetered, listener, true);
    }

    private DownloadProgress startDownload(AlphaLocalLlmCatalog.ModelEntry entry, boolean allowMetered,
                                           ProgressListener listener, boolean requestedByOwner) throws ModelRefusedException {
        ActiveDownload task;
        DownloadProgress started;
        synchronized (this) {
            requireRam(entry);
            ActiveDownload existing = activeDownloads.get(entry.id());
            if (existing != null) {
                if (existing.cancelled()) throw new ModelRefusedException("DOWNLOAD_STOPPING", "Wait for the download to stop");
                return lastProgress.getOrDefault(
                    entry.id(),
                    new DownloadProgress(entry.id(), "downloading", existingPartialBytes(entry), entry.sizeBytes(), 0, null)
                );
            }
            if (isInstalled(entry)) {
                task = null;
                started = new DownloadProgress(entry.id(), "installed", entry.sizeBytes(), entry.sizeBytes(), 100, null);
            } else {
                task = reserveDownload(entry, allowMetered, requestedByOwner);
                long existingBytes = existingPartialBytes(entry);
                started = new DownloadProgress(entry.id(), "downloading", existingBytes, entry.sizeBytes(),
                    percentOf(existingBytes, entry.sizeBytes()), null);
            }
            lastProgress.put(entry.id(), started);
        }
        notifyProgress(listener, started);
        if (task != null) downloadExecutor.execute(() -> downloadBlockingInternal(entry, entry.url(), entry.sizeBytes(), entry.sha256(),
            allowMetered, task, listener));
        return started;
    }

    private boolean wantsAutomaticDownloadLocked(String id) {
        return "local".equals(mode) && id.equals(activeModelId) && !stoppedByOwner.contains(id);
    }

    private boolean beginFinalizing(ActiveDownload task, AlphaLocalLlmCatalog.ModelEntry entry) {
        synchronized (task) {
            if (task.state == ActiveDownload.State.RUNNING) {
                synchronized (stateLock) {
                    task.state = task.requestedByOwner || wantsAutomaticDownloadLocked(entry.id())
                        ? ActiveDownload.State.FINALIZING : ActiveDownload.State.CANCELLED;
                }
            }
            return task.state == ActiveDownload.State.FINALIZING;
        }
    }

    private boolean shouldStop(ActiveDownload task, AlphaLocalLlmCatalog.ModelEntry entry) {
        if (task.cancelled()) return true;
        if (task.requestedByOwner) return false;
        synchronized (stateLock) {
            return !wantsAutomaticDownloadLocked(entry.id());
        }
    }

    private ActiveDownload reserveDownload(AlphaLocalLlmCatalog.ModelEntry entry, boolean allowMetered, boolean requestedByOwner)
        throws ModelRefusedException {
        var companion = AlphaLocalLlmCatalog.companion(entry.id());
        if (companion != null && (!requestedByOwner || !isInstalled(companion.parent()))) {
            throw new ModelRefusedException("MODEL_NOT_INSTALLED", "Install " + companion.parent().displayName() + " first.");
        }
        if (!allowMetered && isNetworkMetered()) {
            throw new ModelRefusedException(ERROR_METERED_NETWORK, "Connect to Wi-Fi or confirm cellular download");
        }
        long room = downloadRoomMb(entry, freeDiskMb());
        if (room < entry.requiredDiskMb()) {
            throw new ModelRefusedException("INSUFFICIENT_STORAGE", AlphaLocalLlmCatalog.deviceFit(entry, totalRamMb(), room).reason());
        }
        if (requestedByOwner) setStoppedByOwner(entry.id(), false);
        synchronized (stateLock) {
            if (!requestedByOwner && !wantsAutomaticDownloadLocked(entry.id())) {
                throw new ModelRefusedException("MODEL_CHANGED", "The selected model changed.");
            }
            ActiveDownload task = new ActiveDownload(requestedByOwner);
            activeDownloads.put(entry.id(), task);
            return task;
        }
    }

    private long downloadRoomMb(AlphaLocalLlmCatalog.ModelEntry entry, long freeDiskMb) {
        long partial = existingPartialBytes(entry);
        long credit = partial <= entry.sizeBytes() ? partial / (1024L * 1024L) : 0L;
        return freeDiskMb - otherDownloadsStillNeedMb(entry.id()) + credit;
    }

    /** Megabytes the downloads running for other models still have to write, which free space must also hold. */
    private long otherDownloadsStillNeedMb(String modelId) {
        long bytes = 0L;
        for (String running : activeDownloads.keySet()) {
            if (running.equals(modelId)) continue;
            AlphaLocalLlmCatalog.ModelEntry other = AlphaLocalLlmCatalog.downloadById(running);
            if (other != null) bytes += Math.max(0L, other.sizeBytes() - existingPartialBytes(other));
        }
        return (bytes + 1024L * 1024L - 1L) / (1024L * 1024L);
    }

    /**
     * Starts fetching the selected chat model while text runs on the device and the network is unmetered,
     * resuming any partial file; a metered network or a full disk leaves the download to the owner.
     */
    public void fetchSelectedWhenLocal() {
        AlphaLocalLlmCatalog.ModelEntry selected;
        synchronized (stateLock) {
            if (!wantsAutomaticDownloadLocked(activeModelId)) return;
            selected = AlphaLocalLlmCatalog.byId(activeModelId);
        }
        if (selected == null || !"chat".equals(selected.role()) || isInstalled(selected)) return;
        try {
            startDownload(selected, false, null, false);
        } catch (ModelRefusedException waitingForOwner) {
        }
    }

    /** Synchronously downloads (resuming from any existing {@code .part} file) and verifies an artifact. */
    public DownloadProgress downloadBlocking(
        String modelId,
        boolean allowMetered,
        ProgressListener listener
    ) throws ModelRefusedException {
        var entry = requireEntry(modelId);
        return downloadBlocking(entry, entry.url(), entry.sizeBytes(), entry.sha256(), allowMetered, listener);
    }

    /** Synchronously downloads and verifies an explicit URL/size/digest into {@code modelId}'s bundle for testing. */
    DownloadProgress downloadBlockingForTest(
        AlphaLocalLlmCatalog.ModelEntry entry,
        String overrideUrl,
        long expectedBytes,
        String expectedSha256,
        boolean allowMetered,
        ProgressListener listener
    ) throws ModelRefusedException {
        return downloadBlocking(entry, overrideUrl, expectedBytes, expectedSha256, allowMetered, listener);
    }

    private DownloadProgress downloadBlocking(
        AlphaLocalLlmCatalog.ModelEntry entry,
        String url,
        long expectedBytes,
        String expectedSha256,
        boolean allowMetered,
        ProgressListener listener
    ) throws ModelRefusedException {
        ActiveDownload task;
        synchronized (this) {
            requireRam(entry);
            if (activeDownloads.containsKey(entry.id())) {
                throw new ModelRefusedException("DOWNLOAD_IN_PROGRESS", "Wait for the current download to finish");
            }
            task = expectedBytes == entry.sizeBytes() && entry.sha256().equalsIgnoreCase(expectedSha256) && isInstalled(entry)
                ? null : reserveDownload(entry, allowMetered, true);
        }
        if (task == null) {
            return recordProgress(listener, new DownloadProgress(entry.id(), "installed", expectedBytes, expectedBytes, 100, null));
        }
        return downloadBlockingInternal(entry, url, expectedBytes, expectedSha256, allowMetered, task, listener);
    }

    private DownloadProgress cancelled(AlphaLocalLlmCatalog.ModelEntry entry, long expectedBytes) {
        long bytes = existingPartialBytes(entry);
        return new DownloadProgress(entry.id(), "cancelled", bytes, expectedBytes, percentOf(bytes, expectedBytes), null);
    }

    private DownloadProgress networkPaused(AlphaLocalLlmCatalog.ModelEntry entry, long received, long expectedBytes) {
        return new DownloadProgress(entry.id(), "failed", received, expectedBytes,
            percentOf(received, expectedBytes), ERROR_METERED_NETWORK);
    }

    private DownloadProgress downloadBlockingInternal(
        AlphaLocalLlmCatalog.ModelEntry entry,
        String url,
        long expectedBytes,
        String expectedSha256,
        boolean allowMetered,
        ActiveDownload task,
        ProgressListener listener
    ) {
        try {
            synchronized (task) {
                task.worker = Thread.currentThread();
            }
            DownloadProgress result = transfer(entry, url, expectedBytes, expectedSha256, allowMetered, task, listener);
            if (!beginFinalizing(task, entry)) result = cancelled(entry, expectedBytes);
            return recordProgress(listener, result);
        } finally {
            synchronized (task) {
                task.worker = null;
                activeDownloads.remove(entry.id(), task);
            }
        }
    }

    private DownloadProgress transfer(
        AlphaLocalLlmCatalog.ModelEntry entry,
        String url,
        long expectedBytes,
        String expectedSha256,
        boolean allowMetered,
        ActiveDownload task,
        ProgressListener listener
    ) {
        if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
        File target = modelFile(entry);
        File partial = partialFile(entry);
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            return new DownloadProgress(entry.id(), "failed", 0L, expectedBytes, 0, "Cannot create model directory");
        }
        long existing = partial.isFile() ? partial.length() : 0L;
        if (existing > expectedBytes) {
            partial.delete();
            existing = 0L;
        }
        try {
            if (existing < expectedBytes) {
                if (!allowMetered && isNetworkMetered()) return networkPaused(entry, existing, expectedBytes);
                if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
                try (HttpRangeTransport.Response response = transport.open(url, existing)) {
                    if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
                    int status = response.statusCode();
                    boolean append;
                    if (status == 206 && existing > 0L) {
                        append = true;
                    } else if (status == 200) {
                        append = false;
                        existing = 0L;
                    } else {
                        return new DownloadProgress(
                            entry.id(),
                            "failed",
                            existing,
                            expectedBytes,
                            percentOf(existing, expectedBytes),
                            "HTTP " + status
                        );
                    }
                    long received = existing;
                    long nextNetworkCheck = existing + 1_048_576L;
                    byte[] buffer = new byte[65536];
                    int lastReportedPercent = percentOf(received, expectedBytes);
                    try (InputStream in = response.stream();
                         FileOutputStream out = new FileOutputStream(partial, append)) {
                        while (true) {
                            if (shouldStop(task, entry) || Thread.currentThread().isInterrupted()) {
                                return cancelled(entry, expectedBytes);
                            }
                            if (!allowMetered && received >= nextNetworkCheck && received < expectedBytes) {
                                if (isNetworkMetered()) return networkPaused(entry, received, expectedBytes);
                                if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
                                nextNetworkCheck = received + 1_048_576L;
                            }
                            int read = in.read(buffer);
                            if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
                            if (read < 0) break;
                            if (read > expectedBytes - received) {
                                return new DownloadProgress(entry.id(), "failed", received,
                                    expectedBytes, percentOf(received, expectedBytes), "SIZE_MISMATCH");
                            }
                            out.write(buffer, 0, read);
                            received += read;
                            int nextPercent = percentOf(received, expectedBytes);
                            if (nextPercent != lastReportedPercent) {
                                lastReportedPercent = nextPercent;
                                recordProgress(listener, new DownloadProgress(
                                    entry.id(),
                                    "downloading",
                                    received,
                                    expectedBytes,
                                    nextPercent,
                                    null
                                ));
                            }
                        }
                        out.getFD().sync();
                    }
                }
            }
            if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
            long finalLen = partial.length();
            recordProgress(listener, new DownloadProgress(entry.id(), "verifying", finalLen, expectedBytes, 100, null));
            if (shouldStop(task, entry)) return cancelled(entry, expectedBytes);
            String actualDigest = finalLen == expectedBytes ? sha256Hex(partial, task) : null;
            if (!beginFinalizing(task, entry)) return cancelled(entry, expectedBytes);
            if (finalLen != expectedBytes) {
                if (finalLen > expectedBytes) partial.delete();
                return new DownloadProgress(entry.id(), "failed", finalLen, expectedBytes, 0, "SIZE_MISMATCH");
            }
            if (!expectedSha256.equalsIgnoreCase(actualDigest)) {
                partial.delete();
                return new DownloadProgress(entry.id(), "failed", finalLen, expectedBytes, 0, "DIGEST_MISMATCH");
            }
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            if (entry.sha256().equalsIgnoreCase(actualDigest)) {
                String stamp = fileStamp(entry);
                if (stamp != null) verifiedFiles.put(entry.id(), stamp);
            }
            return new DownloadProgress(entry.id(), "installed", expectedBytes, expectedBytes, 100, null);
        } catch (IOException ioError) {
            long got = partial.isFile() ? partial.length() : 0L;
            return new DownloadProgress(
                entry.id(),
                "failed",
                got,
                expectedBytes,
                percentOf(got, expectedBytes),
                ioError.getMessage() == null ? "IO_ERROR" : ioError.getMessage()
            );
        }
    }

    /**
     * Cancels an active download while preserving the {@code .part} file for future resume. The download keeps its
     * slot until its worker stops, and the automatic fetch leaves the model to the owner until they download it again.
     */
    public synchronized boolean cancelDownload(String modelId) throws ModelRefusedException {
        var entry = requireEntry(modelId);
        ActiveDownload active = activeDownloads.get(entry.id());
        if (active == null) {
            setStoppedByOwner(entry.id(), true);
            return false;
        }
        synchronized (active) {
            try {
                setStoppedByOwner(entry.id(), true);
            } finally {
                if (active.state != ActiveDownload.State.FINALIZING && activeDownloads.get(entry.id()) == active) {
                    active.state = ActiveDownload.State.CANCELLED;
                    if (active.worker != null && active.worker != Thread.currentThread()) active.worker.interrupt();
                }
            }
            return active.cancelled();
        }
    }

    record Activation(AlphaLocalLlmCatalog.ModelEntry entry, long revision, String stamp) {}

    long advanceSelection() {
        synchronized (stateLock) {
            return ++selectionRevision;
        }
    }

    Activation prepareActivation(String modelId) throws ModelRefusedException, IOException {
        return prepareActivation(requireEntry(modelId));
    }

    Activation prepareActivation(AlphaLocalLlmCatalog.ModelEntry entry) throws ModelRefusedException, IOException {
        if (!"chat".equals(entry.role())) throw new ModelRefusedException("INVALID_MODEL", "Select a chat model");
        requireRam(entry);
        long revision = advanceSelection();
        String stamp = verifyAndStamp(entry);
        if (stamp == null) {
            throw new ModelRefusedException("MODEL_NOT_INSTALLED", "Model is missing or failed SHA-256 verification: " + entry.id());
        }
        var attempt = new Activation(entry, revision, stamp);
        requireCurrent(attempt);
        return attempt;
    }

    void requireCurrent(Activation attempt) throws ModelRefusedException {
        synchronized (stateLock) {
            if (selectionRevision != attempt.revision() || Thread.currentThread().isInterrupted()
                || !attempt.stamp().equals(fileStamp(attempt.entry()))) {
                throw new ModelRefusedException("MODEL_CHANGED", "The selected model changed. Try again.");
            }
        }
    }

    JSONObject commitActivation(Activation attempt, JSONObject loaded, Runnable publish) throws ModelRefusedException, JSONException {
        var entry = attempt.entry();
        if (loaded == null || !Boolean.TRUE.equals(loaded.opt("ok")) || !Boolean.TRUE.equals(loaded.opt("loaded"))
            || !entry.id().equals(loaded.opt("modelId"))) {
            if (loaded != null && !loaded.optBoolean("ok") && loaded.has("code")) {
                throw new ModelRefusedException(loaded.optString("code"), loaded.optString("error", "Could not load the selected model"));
            }
            throw new ModelRefusedException("LOAD_FAILED", "Could not confirm the selected model loaded");
        }
        synchronized (stateLock) {
            requireCurrent(attempt);
            String previousId = activeModelId;
            String previousStatus = activeStatus;
            String previousStamp = activatedStamp;
            activeModelId = entry.id();
            activeStatus = "ready";
            activatedStamp = attempt.stamp();
            if (!persistStateLocked()) {
                activeModelId = previousId;
                activeStatus = previousStatus;
                activatedStamp = previousStamp;
                throw new ModelRefusedException("STORAGE", "Could not save the selected model");
            }
            publish.run();
        }
        return new JSONObject()
            .put("ok", true)
            .put("activeModelId", entry.id())
            .put("activeStatus", "ready")
            .put("loaded", true)
            .put("bundleDir", modelBundleDir(entry.id()).getAbsolutePath());
    }

    /** Unloads the active model from native memory without removing files from disk. */
    public JSONObject unload() throws JSONException {
        releaseWeights(true);
        return new JSONObject().put("ok", true).put("activeStatus", "idle");
    }

    private boolean releaseWeights(boolean persist) {
        long revision = advanceSelection();
        boolean released = triggerMemoryRelease();
        synchronized (stateLock) {
            if (selectionRevision == revision) {
                activeStatus = "idle";
                if (persist) persistStateLocked();
            }
        }
        return released;
    }

    /** Unloads and deletes all stored files for {@code modelId}. */
    public synchronized JSONObject delete(String modelId) throws ModelRefusedException, JSONException {
        AlphaLocalLlmCatalog.ModelEntry entry = requireEntry(modelId);
        for (var artifact : entry.optionalArtifacts()) {
            if (activeDownloads.containsKey(artifact.downloadId(entry.id()))) {
                throw new ModelRefusedException("DOWNLOAD_IN_PROGRESS", "Stop the image download before removing this model.");
            }
        }
        if (cancelDownload(entry.id()) || activeDownloads.containsKey(entry.id())) {
            throw new ModelRefusedException("DOWNLOAD_STOPPING", "Wait for the download to stop before deleting the model");
        }
        if (AlphaLocalLlmCatalog.companion(entry.id()) != null) {
            verifiedFiles.remove(entry.id());
            try {
                Files.deleteIfExists(partialFile(entry).toPath());
                Files.deleteIfExists(modelFile(entry).toPath());
            } catch (IOException | SecurityException failure) {
                throw new ModelRefusedException("DELETE_FAILED", "Could not remove image understanding");
            }
            lastProgress.remove(entry.id());
            return new JSONObject().put("ok", true).put("deletedModelId", entry.id()).put("activeModelId", activeModelId());
        }
        boolean wasActive;
        synchronized (stateLock) {
            selectionRevision++;
            verifiedFiles.remove(entry.id());
            for (var artifact : entry.optionalArtifacts()) {
                verifiedFiles.remove(artifact.downloadId(entry.id()));
                lastProgress.remove(artifact.downloadId(entry.id()));
            }
            wasActive = entry.id().equals(activeModelId);
            if (wasActive) {
                activatedStamp = null;
                activeStatus = "idle";
                persistStateLocked();
            }
        }
        if (wasActive) {
            triggerMemoryRelease();
        }
        try {
            deleteRecursively(modelBundleDir(entry.id()));
        } catch (IOException | SecurityException failure) {
            throw new ModelRefusedException("DELETE_FAILED", "Could not remove all files for the local model");
        }
        lastProgress.remove(entry.id());
        return new JSONObject()
            .put("ok", true)
            .put("deletedModelId", entry.id())
            .put("activeModelId", activeModelId());
    }

    /** Returns total usable device RAM in MiB reported by the metrics provider. */
    public long totalRamMb() {
        try {
            return Math.max(0L, metricsProvider.totalRamMb());
        } catch (RuntimeException unavailable) {
            return 0L;
        }
    }

    /** Returns available storage in MiB on the model storage filesystem. */
    public long freeDiskMb() {
        try {
            return Math.max(0L, metricsProvider.freeDiskMb());
        } catch (RuntimeException unavailable) {
            return 0L;
        }
    }

    /** Returns currently available device RAM in MiB, or -1 when unknown. */
    public long availableRamMb() {
        try {
            return metricsProvider.availableRamMb();
        } catch (RuntimeException unavailable) {
            return -1L;
        }
    }

    /** Reports whether Android currently signals a low-memory condition. */
    public boolean isLowMemory() {
        try {
            return metricsProvider.isLowMemory();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Returns the reason string for the most recent memory-pressure or workload eviction, or null. */
    public String lastEvictionReason() {
        return lastEvictionReason;
    }

    /** Returns the epoch millisecond timestamp of the most recent eviction, or 0 if none occurred. */
    public long lastEvictionAtMs() {
        return lastEvictionAtMs;
    }

    /**
     * Proactively evicts resident local model weights prior to launching a heavy external workload
     * such as the AVF Debian Linux Terminal on an 8 GB device, answering whether any were resident.
     */
    public boolean evictForWorkload(String reason) {
        String normalized = (reason == null || reason.isBlank()) ? "external_workload" : reason.trim();
        return evictWeights(normalized);
    }

    /** Handles Android {@code onTrimMemory(int)} callbacks by releasing native model weights under pressure. */
    public boolean onTrimMemory(int level) {
        String reason = evictionReasonForTrim(level);
        if (reason != null) {
            evictWeights(reason);
            return true;
        }
        return false;
    }

    private String evictionReasonForTrim(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            return "trim_background";
        }
        if (level == TRIM_LEVEL_RUNNING_CRITICAL) {
            return "trim_running_critical";
        }
        if (level == TRIM_LEVEL_RUNNING_LOW) {
            return "trim_running_low";
        }
        return null;
    }

    private boolean evictWeights(String reason) {
        lastEvictionReason = reason;
        lastEvictionAtMs = System.currentTimeMillis();
        return releaseWeights(false);
    }

    /** Builds a full status JSON payload for Settings and the resident agent. */
    public JSONObject statusJson(boolean engineAvailable, boolean visionAvailable, String socketPath) throws JSONException {
        long totalRamMb = totalRamMb();
        long availableRamMb = availableRamMb();
        boolean lowMemory = isLowMemory();
        long freeDiskMb = freeDiskMb();
        JSONArray models = new JSONArray();
        String currentActiveId;
        String currentActiveStatus;
        String currentMode;
        String stamp;
        synchronized (stateLock) {
            currentActiveId = activeModelId;
            currentActiveStatus = activeStatus;
            currentMode = mode;
            stamp = activatedStamp;
        }
        var selected = AlphaLocalLlmCatalog.byId(currentActiveId);
        if (selected == null || !selected.fitsRam(totalRamMb) || stamp == null || !stamp.equals(fileStamp(selected))) {
            currentActiveStatus = "idle";
        }
        for (AlphaLocalLlmCatalog.ModelEntry entry : AlphaLocalLlmCatalog.downloads()) {
            var companion = AlphaLocalLlmCatalog.companion(entry.id());
            if (companion != null && (!engineAvailable || !visionAvailable || !isInstalled(companion.parent()))) continue;
            boolean installed = isInstalled(entry);
            long room = installed ? Math.max(freeDiskMb, entry.requiredDiskMb()) : downloadRoomMb(entry, freeDiskMb);
            AlphaLocalLlmCatalog.DeviceFit fit = AlphaLocalLlmCatalog.deviceFit(entry, totalRamMb, availableRamMb, room);
            JSONObject item = AlphaLocalLlmCatalog.toJson(entry, fit);
            if (companion != null) item.put("parentModelId", companion.parent().id());
            long partialBytes = installed ? entry.sizeBytes() : existingPartialBytes(entry);
            DownloadProgress progress = lastProgress.get(entry.id());
            ActiveDownload transfer = activeDownloads.get(entry.id());
            String installPhase = transfer != null && transfer.cancelled() ? "cancelled"
                : transfer != null ? (progress != null ? progress.phase() : "downloading")
                : installed ? "installed"
                : partialBytes > 0L ? "partial"
                : progress != null && "failed".equals(progress.phase()) ? "failed"
                : "absent";
            JSONArray installedOptional = new JSONArray();
            for (AlphaLocalLlmCatalog.Artifact artifact : entry.optionalArtifacts()) {
                if (isOptionalArtifactInstalled(entry, artifact)) {
                    installedOptional.put(artifact.role());
                }
            }
            boolean active = installed && entry.id().equals(currentActiveId) && "ready".equals(currentActiveStatus);
            item.put("installPhase", installPhase)
                .put("verified", active || (installed && verifiedOnDisk(entry)))
                .put("installed", installed)
                .put("active", active)
                .put("downloadedBytes", partialBytes)
                .put("percent", installed ? 100 : percentOf(partialBytes, entry.sizeBytes()))
                .put("installedOptionalArtifacts", installedOptional);
            if (progress != null && progress.error() != null) {
                item.put("lastError", progress.error());
            }
            models.put(item);
        }
        JSONObject out = new JSONObject()
            .put("mode", currentMode)
            .put("activeModelId", currentActiveId)
            .put("activeStatus", currentActiveStatus)
            .put("engineAvailable", engineAvailable)
            .put("socketPath", socketPath == null ? JSONObject.NULL : socketPath)
            .put("metered", isNetworkMetered())
            .put("deviceRamMb", totalRamMb)
            .put("availableRamMb", availableRamMb)
            .put("lowMemory", lowMemory)
            .put("constrainedRamDevice", totalRamMb > 0L && totalRamMb <= CONSTRAINED_RAM_CEILING_MB)
            .put("freeDiskMb", freeDiskMb)
            .put("ramTier", AlphaLocalLlmCatalog.ramTier(totalRamMb))
            .put("modelsRoot", modelsRoot.getAbsolutePath())
            .put("models", models);
        String evictionReason = lastEvictionReason;
        if (evictionReason != null) {
            out.put("lastEvictionReason", evictionReason)
                .put("lastEvictionAtMs", lastEvictionAtMs);
        }
        return out;
    }

    /** Computes lowercase hexadecimal SHA-256 of {@code file}. */
    public static String sha256Hex(File file) throws IOException {
        return sha256Hex(file, null);
    }

    private static String sha256Hex(File file, ActiveDownload task) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            try (FileInputStream in = new FileInputStream(file)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (task != null && task.cancelled()) throw new IOException("Download cancelled");
                    digest.update(buffer, 0, read);
                }
            }
            byte[] sum = digest.digest();
            StringBuilder hex = new StringBuilder(sum.length * 2);
            for (byte b : sum) {
                hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private AlphaLocalLlmCatalog.ModelEntry requireEntry(String modelId) throws ModelRefusedException {
        AlphaLocalLlmCatalog.ModelEntry entry = AlphaLocalLlmCatalog.downloadById(modelId);
        if (entry == null) {
            throw new ModelRefusedException("UNKNOWN_MODEL", "Unknown curated model: " + modelId);
        }
        return entry;
    }

    private long existingPartialBytes(AlphaLocalLlmCatalog.ModelEntry entry) {
        File partial = partialFile(entry);
        return partial.isFile() ? partial.length() : 0L;
    }

    private static int percentOf(long downloaded, long total) {
        if (total <= 0L) return 0;
        return (int) Math.min(100L, Math.max(0L, (downloaded * 100L) / total));
    }

    private DownloadProgress recordProgress(ProgressListener listener, DownloadProgress progress) {
        lastProgress.put(progress.modelId(), progress);
        notifyProgress(listener, progress);
        return progress;
    }

    private void notifyProgress(ProgressListener listener, DownloadProgress progress) {
        if (listener != null) {
            try {
                listener.onProgress(progress);
            } catch (RuntimeException ignored) {
            }
        }
        for (ProgressListener subscriber : progressListeners) {
            if (subscriber == listener) continue;
            try {
                subscriber.onProgress(progress);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private boolean triggerMemoryRelease() {
        BooleanSupplier hook = memoryReleaseHook;
        return hook != null && hook.getAsBoolean();
    }

    private void loadState() {
        if (!stateFile.isFile()) return;
        try {
            String raw = new String(Files.readAllBytes(stateFile.toPath()), StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(raw);
            String savedMode = obj.optString("mode", "cloud");
            String savedModel = obj.optString("activeModelId", AlphaLocalLlmCatalog.DEFAULT_MODEL_ID);
            synchronized (stateLock) {
                if (VALID_MODES.contains(savedMode)) mode = savedMode;
                JSONArray stopped = obj.optJSONArray("stoppedByOwner");
                if (stopped != null) {
                    for (int i = 0; i < stopped.length(); i++) {
                        var entry = AlphaLocalLlmCatalog.downloadById(stopped.optString(i, ""));
                        if (entry != null) stoppedByOwner.add(entry.id());
                    }
                }
                var selected = AlphaLocalLlmCatalog.byId(savedModel);
                if (selected != null) {
                    activeModelId = selected.id();
                    String stamp = obj.optString("activationStamp", "");
                    if (selected.fitsRam(totalRamMb()) && "ready".equals(obj.optString("activeStatus")) && stamp.equals(fileStamp(selected))) {
                        activatedStamp = stamp;
                        activeStatus = "ready";
                    }
                }
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private void setStoppedByOwner(String id, boolean stopped) throws ModelRefusedException {
        synchronized (stateLock) {
            if (stopped) {
                stoppedByOwner.add(id);
            } else if (!stoppedByOwner.remove(id)) {
                return;
            }
            if (!persistStateLocked()) {
                stoppedByOwner.add(id);
                throw new ModelRefusedException("STORAGE", "Could not save the download choice");
            }
        }
    }

    private boolean persistStateLocked() {
        try {
            if (!modelsRoot.isDirectory()) modelsRoot.mkdirs();
            JSONObject obj = new JSONObject()
                .put("mode", mode)
                .put("activeModelId", activeModelId)
                .put("activeStatus", activeStatus)
                .put("activationStamp", activatedStamp)
                .put("stoppedByOwner", new JSONArray(stoppedByOwner));
            File temp = new File(modelsRoot, "state.json.tmp");
            Files.write(temp.toPath(), (obj.toString(2) + "\n").getBytes(StandardCharsets.UTF_8));
            Files.move(temp.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException | JSONException | SecurityException unavailable) {
            return false;
        }
    }

    private static void deleteRecursively(File target) throws IOException {
        if (Files.isDirectory(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            File[] children = target.listFiles();
            if (children == null) throw new IOException("Could not enumerate model files");
            for (File child : children) deleteRecursively(child);
        }
        Files.deleteIfExists(target.toPath());
    }

    private static boolean isAndroidNetworkMetered(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        return manager == null || manager.isActiveNetworkMetered();
    }

    private static DeviceMetricsProvider androidMetricsProvider(Context context, File root) {
        return new DeviceMetricsProvider() {
            private ActivityManager.MemoryInfo readMemoryInfo() {
                ActivityManager manager = context.getSystemService(ActivityManager.class);
                if (manager == null) return null;
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                manager.getMemoryInfo(info);
                return info;
            }

            @Override public long totalRamMb() {
                ActivityManager.MemoryInfo info = readMemoryInfo();
                return info == null ? 0L : info.totalMem / (1024L * 1024L);
            }

            @Override public long availableRamMb() {
                ActivityManager.MemoryInfo info = readMemoryInfo();
                if (info == null || info.availMem < 0L) return -1L;
                return info.availMem / (1024L * 1024L);
            }

            @Override public boolean isLowMemory() {
                ActivityManager.MemoryInfo info = readMemoryInfo();
                return info != null && info.lowMemory;
            }

            @Override public long freeDiskMb() {
                File dir = root.isDirectory() ? root : root.getParentFile();
                if (dir == null || !dir.exists()) return 0L;
                StatFs stat = new StatFs(dir.getAbsolutePath());
                return stat.getAvailableBytes() / (1024L * 1024L);
            }
        };
    }

    private static HttpRangeTransport urlConnectionTransport() {
        return (url, resumeFrom) -> {
            HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "AlphaPhone-LocalLLM/1.0");
            if (resumeFrom > 0L) {
                conn.setRequestProperty("Range", "bytes=" + resumeFrom + "-");
            }
            int status = conn.getResponseCode();
            long length = conn.getContentLengthLong();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new HttpRangeTransport.Response() {
                @Override public int statusCode() { return status; }
                @Override public long contentLength() { return length; }
                @Override public InputStream stream() throws IOException {
                    if (stream == null) throw new IOException("Empty HTTP response body");
                    return stream;
                }
                @Override public void close() throws IOException {
                    if (stream != null) stream.close();
                    conn.disconnect();
                }
            };
        };
    }
}
