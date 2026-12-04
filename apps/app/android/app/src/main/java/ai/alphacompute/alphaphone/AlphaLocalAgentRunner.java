// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentConfig;
import ai.eliza.os.agent.AgentDirectories;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.AgentSocketClient;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.HealthPolicy;
import ai.eliza.os.agent.LaunchFrame;
import ai.eliza.os.agent.PayloadCheck;
import ai.eliza.plugins.agent.runtime.AndroidRuntimeDirectories;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.ZoneId;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Zero-cloud-credential local supervisor for Alpha's bundled Node 26 {@code agent.mjs}.
 * Spawns {@code libeliza_node.so} over an owner-only {@code 0600} Unix domain socket with a
 * per-launch random Bearer token and opens {@link AgentService#channel()} directly so every
 * thin app, overlay, voice pipeline, and control bridge reaches the resident agent offline.
 */
public final class AlphaLocalAgentRunner {
  private static final String TAG = "AlphaLocalAgent";
  private static final String AGENT_SCRIPT = "agent.mjs";
  private static final String SOCKET_NAME = "local-agent.sock";
  private static final String LAUNCH_FILE_NAME = "launch-local.json";
  private static final String LOG_FILE_NAME = "local-agent.log";
  private static final String HEALTH_PATH = "/api/health";
  private static final long READY_TIMEOUT_MS = 120_000L;
  private static final long READY_POLL_MS = 400L;
  private static final long STOP_GRACE_MS = 3_000L;
  private static final long WATCHDOG_INTERVAL_MS = 30_000L;
  private static final long MAX_LOG_BYTES = 1024L * 1024L;
  private static final int MAX_RESTART_ATTEMPTS = 5;
  private static final Set<PosixFilePermission> DIR_PRIVATE = PosixFilePermissions.fromString("rwx------");
  private static final Set<PosixFilePermission> FILE_PRIVATE = PosixFilePermissions.fromString("rw-------");

  private enum Phase { STOPPED, STARTING, RUNNING, FAILED }

  private static final Object INSTANCE_LOCK = new Object();
  private static volatile AlphaLocalAgentRunner instance;
  private static final Set<Runnable> OBSERVERS = new CopyOnWriteArraySet<>();
  private static final Set<Runnable> READY_OBSERVERS = new CopyOnWriteArraySet<>();
  private static final ExecutorService NOTICES = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaLocalAgentNotices");
    thread.setDaemon(true);
    return thread;
  });

  private final Context appContext;
  private final AgentSocketClient socketClient = AgentSocketClient.android();
  private final ScheduledThreadPoolExecutor serial = createSerialExecutor();
  private final AtomicLong nextEpoch = new AtomicLong(1_000L);
  private final Object lifecycleLock = new Object();

  private volatile Phase phase = Phase.STOPPED;
  private volatile long activeEpoch;
  private volatile String failureReason;
  private volatile String errorDetail;
  private volatile boolean desiredRunning;
  private volatile Path activeSocket;
  private volatile String activeToken;
  private Process childProcess;
  private long childEpoch;
  private ScheduledFuture<?> watchdogTask;
  private ScheduledFuture<?> restartTask;
  private Map<String, String> lastEnvironment = Map.of();
  private AgentConfig.GoogleConsent lastConsent;
  private int restartAttempt;

  private AlphaLocalAgentRunner(Context context) {
    this.appContext = context.getApplicationContext();
  }

  /** Returns the process-wide local agent runner singleton. */
  public static AlphaLocalAgentRunner shared(Context context) {
    AlphaLocalAgentRunner current = instance;
    if (current != null) return current;
    synchronized (INSTANCE_LOCK) {
      if (instance == null) {
        instance = new AlphaLocalAgentRunner(context);
      }
      return instance;
    }
  }

  /** Subscribes to status transitions of the local agent runner. */
  public static AutoCloseable observe(Runnable observer) {
    Objects.requireNonNull(observer);
    OBSERVERS.add(observer);
    return () -> OBSERVERS.remove(observer);
  }

  /** Subscribes to ready notifications of the local agent runner, firing immediately if running. */
  public static AutoCloseable onReady(Runnable observer) {
    Objects.requireNonNull(observer);
    READY_OBSERVERS.add(observer);
    AlphaLocalAgentRunner current = instance;
    if (current != null && current.isPhaseRunning()) {
      NOTICES.execute(observer);
    }
    return () -> READY_OBSERVERS.remove(observer);
  }

  /** True while this runner owns a starting, running, or locally failed agent lifecycle. */
  public boolean isActive() {
    return desiredRunning;
  }

  /** True when the local Node 26 agent is healthy and serving on {@link AgentService#channel()}. */
  public boolean isRunning() {
    long epoch;
    synchronized (lifecycleLock) {
      if (!desiredRunning || phase != Phase.RUNNING || activeEpoch <= 0L) {
        return false;
      }
      epoch = activeEpoch;
    }
    return AgentService.channel().policy().servingEpoch() == epoch;
  }

  private boolean isEpochCurrent(long epoch) {
    synchronized (lifecycleLock) {
      return desiredRunning && activeEpoch == epoch;
    }
  }

  private boolean isPhaseRunning() {
    synchronized (lifecycleLock) {
      return desiredRunning && phase == Phase.RUNNING;
    }
  }

  /** Returns the {@code ElizaAgent.getStatus()} JSON snapshot for the local runner. */
  public JSONObject statusJson() {
    Phase current;
    long epoch;
    String failure;
    String detail;
    synchronized (lifecycleLock) {
      if (!desiredRunning) {
        current = Phase.STOPPED;
      } else if (phase == Phase.STOPPED) {
        current = Phase.STARTING;
      } else {
        current = phase;
      }
      epoch = current == Phase.STOPPED ? 0L : activeEpoch;
      failure = current == Phase.FAILED ? failureReason : null;
      detail = current == Phase.FAILED ? errorDetail : null;
    }
    String state = switch (current) {
      case STOPPED -> "stopped";
      case STARTING -> "starting";
      case RUNNING -> "running";
      case FAILED -> "failed";
    };
    JSONObject out = new JSONObject();
    try {
      out.put("available", true)
        .put("state", state)
        .put("epoch", epoch)
        .put("requestBodyLimit", AgentService.REQUEST_BODY_LIMIT)
        .put("mode", "local");
      if (current == Phase.FAILED) {
        if (failure != null) out.put("failure", failure);
        if (detail != null) out.put("error", detail);
      }
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
    return out;
  }

  private long reserveEpoch() {
    long channelLast = AgentService.channel().policy().lastEpoch();
    return nextEpoch.updateAndGet(current -> Math.max(current, channelLast) + 1L);
  }

  /** Starts the local Node 26 agent if not already starting or running. */
  public void start(Map<String, String> environment, AgentConfig.GoogleConsent consent) {
    Map<String, String> envCopy = environment == null ? Map.of() : Map.copyOf(environment);
    synchronized (lifecycleLock) {
      desiredRunning = true;
      long launchEpoch;
      if (phase == Phase.STARTING || phase == Phase.RUNNING) {
        launchEpoch = activeEpoch;
      } else {
        launchEpoch = reserveEpoch();
        activeEpoch = launchEpoch;
        phase = Phase.STARTING;
        failureReason = null;
        errorDetail = null;
      }
      long targetEpoch = launchEpoch;
      serial.execute(() -> {
        if (!isEpochCurrent(targetEpoch)) return;
        lastEnvironment = envCopy;
        lastConsent = consent;
        restartAttempt = 0;
        cancelRestartLocked();
        if (childProcess != null && childEpoch == targetEpoch) {
          synchronized (lifecycleLock) {
            if (desiredRunning && activeEpoch == targetEpoch
                && (phase == Phase.RUNNING || phase == Phase.STARTING)) {
              return;
            }
          }
        }
        launchLocked(targetEpoch, envCopy, consent);
      });
    }
  }

  /** Restarts the local Node 26 agent with updated environment and consent. */
  public void restart(Map<String, String> environment, AgentConfig.GoogleConsent consent) {
    Map<String, String> envCopy = environment == null ? Map.of() : Map.copyOf(environment);
    synchronized (lifecycleLock) {
      desiredRunning = true;
      long targetEpoch = reserveEpoch();
      activeEpoch = targetEpoch;
      phase = Phase.STARTING;
      failureReason = null;
      errorDetail = null;
      serial.execute(() -> {
        if (!isEpochCurrent(targetEpoch)) return;
        lastEnvironment = envCopy;
        lastConsent = consent;
        restartAttempt = 0;
        cancelRestartLocked();
        teardownChildLocked();
        launchLocked(targetEpoch, envCopy, consent);
      });
    }
  }

  /** Stops the local Node 26 agent, retiring its channel epoch before returning so a Cloud launch started next can open the channel. */
  public void stop() {
    long serving;
    synchronized (lifecycleLock) {
      desiredRunning = false;
      serving = activeEpoch;
      phase = Phase.STOPPED;
      failureReason = null;
      errorDetail = null;
      serial.execute(() -> {
        restartAttempt = 0;
        cancelRestartLocked();
        teardownChildLocked();
        boolean shouldNotify = false;
        synchronized (lifecycleLock) {
          if (!desiredRunning) {
            phase = Phase.STOPPED;
            failureReason = null;
            errorDetail = null;
            shouldNotify = true;
          }
        }
        if (shouldNotify) {
          notifyObservers();
        }
      });
    }
    if (serving > 0L) AgentService.channel().retire(serving);
  }

  /** Blocks until the local runner reaches {@code RUNNING} or {@code timeoutMs} elapses. */
  public boolean awaitReady(long timeoutMs) {
    if (isRunning()) return true;
    CountDownLatch latch = new CountDownLatch(1);
    AutoCloseable sub = onReady(latch::countDown);
    try {
      if (isRunning()) return true;
      return latch.await(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS) && isRunning();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } finally {
      try {
        sub.close();
      } catch (Exception ignored) {
      }
    }
  }

  private void launchLocked(long epoch, Map<String, String> environment, AgentConfig.GoogleConsent consent) {
    synchronized (lifecycleLock) {
      if (!desiredRunning || activeEpoch != epoch) return;
      phase = Phase.STARTING;
      failureReason = null;
      errorDetail = null;
    }
    notifyObservers();

    AgentConfig config;
    try {
      config = AgentService.config(appContext);
    } catch (AgentConfig.Refused | IOException refused) {
      failLocked(epoch, "config", refused.getMessage());
      return;
    }

    AgentChannel channel = AgentService.channel();
    channel.policy().loadRoutes(CallerKind.NATIVE, config.routes(CallerKind.NATIVE));
    if (!channel.policy().loadRoutes(CallerKind.RENDERER, config.routes(CallerKind.RENDERER))) {
      failLocked(epoch, "config", "The agent renderer route list could not be loaded");
      return;
    }

    AgentDirectories directories = new AgentDirectories(appContext.getFilesDir().toPath(), AndroidRuntimeDirectories::syncRuntimeDirectory);
    PayloadCheck.PreparedPayload prepared;
    try {
      PayloadCheck.Check check = PayloadCheck.prepare(
        name -> appContext.getAssets().open(name),
        versionCode(),
        List.of(Build.SUPPORTED_ABIS),
        Paths.get(appContext.getApplicationInfo().nativeLibraryDir),
        directories.runtime(),
        directories.sync()
      );
      if (check instanceof PayloadCheck.Failed failed) {
        failLocked(epoch, "payload", String.join("; ", failed.errors()));
        return;
      }
      prepared = AlphaDevBuild.agent(appContext, ((PayloadCheck.Ready) check).payload());
    } catch (IOException | PackageManager.NameNotFoundException failed) {
      failLocked(epoch, "payload", "The agent runtime could not be verified: " + failed.getMessage());
      return;
    }

    if (!isEpochCurrent(epoch)) return;

    String token = LaunchFrame.newToken();

    try {
      Path stateDir = ensurePrivateDir(appContext.getFilesDir().toPath().resolve("local-state").resolve("device"));
      Path tmpDir = ensurePrivateDir(stateDir.resolve("tmp"));
      Path ipcDir = ensurePrivateDir(appContext.getFilesDir().toPath().resolve("ipc"));
      Path socketPath = ipcDir.resolve(SOCKET_NAME);
      Files.deleteIfExists(socketPath);

      String launchJson = buildLocalLaunchDocument(prepared.workflowWorker(), environment, consent);
      Path launchFile = writePrivateFile(directories.runtime(), LAUNCH_FILE_NAME, launchJson);
      Path logFile = directories.runtime().resolve(LOG_FILE_NAME);
      rotateLog(logFile);

      byte[] frame = LaunchFrame.first(token, epoch, null, null).encode();
      ProcessBuilder builder = new ProcessBuilder(List.of(
        prepared.node().toAbsolutePath().toString(),
        prepared.bundleDir().resolve(AGENT_SCRIPT).toAbsolutePath().toString(),
        "serve",
        "--launch", launchFile.toAbsolutePath().toString(),
        "--state", stateDir.toAbsolutePath().toString(),
        "--socket", socketPath.toAbsolutePath().toString()
      )).directory(prepared.bundleDir().toFile());
      Map<String, String> procEnv = builder.environment();
      procEnv.clear();
      procEnv.put("PATH", "/system/bin");
      procEnv.put("HOME", stateDir.toAbsolutePath().toString());
      procEnv.put("TMPDIR", tmpDir.toAbsolutePath().toString());
      procEnv.put("ELIZA_STATE_DIR", stateDir.toAbsolutePath().toString());
      for (Map.Entry<String, String> entry : environment.entrySet()) {
        if (entry.getKey() != null && entry.getValue() != null) {
          procEnv.put(entry.getKey(), entry.getValue());
        }
      }
      builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));

      if (!isEpochCurrent(epoch)) return;

      Process spawned = builder.start();
      try (OutputStream stdin = spawned.getOutputStream()) {
        stdin.write(frame);
        stdin.flush();
      } catch (IOException writeFailed) {
        spawned.destroyForcibly();
        throw writeFailed;
      }

      if (!isEpochCurrent(epoch)) {
        spawned.destroyForcibly();
        try {
          Files.deleteIfExists(socketPath);
        } catch (IOException ignored) {
        }
        return;
      }

      childProcess = spawned;
      childEpoch = epoch;
      activeSocket = socketPath;
      activeToken = token;
      Log.i(TAG, "Spawned zero-cloud local agent epoch=" + epoch + " socket=" + socketPath);

      Thread exitWatcher = new Thread(() -> watchExit(spawned, epoch), "AlphaLocalAgentExit");
      exitWatcher.setDaemon(true);
      exitWatcher.start();

      Thread readyWatcher = new Thread(() -> awaitChildReady(spawned, epoch, socketPath, token), "AlphaLocalAgentReady");
      readyWatcher.setDaemon(true);
      readyWatcher.start();
    } catch (IOException | JSONException | RuntimeException failed) {
      Log.e(TAG, "Failed to spawn zero-cloud local agent", failed);
      failLocked(epoch, "spawn", failed.getMessage() == null ? "Local agent failed to spawn" : failed.getMessage());
    }
  }

  private void awaitChildReady(Process process, long epoch, Path socketPath, String token) {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READY_TIMEOUT_MS);
    while (process.isAlive() && isEpochCurrent(epoch)) {
      enforceSocketPermissions(socketPath);
      HealthPolicy.ProbeReply reply = probeHealth(socketPath, token, process::isAlive);
      if (HealthPolicy.classify(reply, epoch) == HealthPolicy.Probe.OK) {
        enforceSocketPermissions(socketPath);
        serial.execute(() -> markReadyLocked(process, epoch, socketPath, token));
        return;
      }
      long remaining = deadline - System.nanoTime();
      if (remaining <= 0L) {
        serial.execute(() -> {
          if (childProcess == process && childEpoch == epoch && isEpochCurrent(epoch)) {
            Log.w(TAG, "Local agent readiness timed out for epoch=" + epoch);
            teardownChildLocked();
            failOrScheduleRestartLocked(epoch, "timeout", "Local agent did not become healthy in time");
          }
        });
        return;
      }
      try {
        TimeUnit.NANOSECONDS.sleep(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(READY_POLL_MS)));
      } catch (InterruptedException interrupted) {
        return;
      }
    }
  }

  private void markReadyLocked(Process process, long epoch, Path socketPath, String token) {
    if (childProcess != process || childEpoch != epoch || !isEpochCurrent(epoch)) return;
    if (!AgentService.channel().open(epoch, token, socketPath)) {
      long currentServing = AgentService.channel().policy().servingEpoch();
      if (currentServing > 0L && currentServing != epoch) {
        AgentService.channel().retire(currentServing);
      }
      if (!AgentService.channel().open(epoch, token, socketPath)) {
        teardownChildLocked();
        failLocked(epoch, "channel", "Could not open local agent channel for epoch " + epoch);
        return;
      }
    }
    boolean becameRunning;
    synchronized (lifecycleLock) {
      if (desiredRunning && activeEpoch == epoch) {
        phase = Phase.RUNNING;
        failureReason = null;
        errorDetail = null;
        becameRunning = true;
      } else {
        becameRunning = false;
      }
    }
    if (!becameRunning) {
      AgentService.channel().retire(epoch);
      teardownChildLocked();
      return;
    }
    restartAttempt = 0;
    Log.i(TAG, "Zero-cloud local agent ready epoch=" + epoch);
    startWatchdogLocked(process, epoch, socketPath);
    notifyObservers();
    notifyReadyObservers();
  }

  private void watchExit(Process process, long epoch) {
    int exitCode;
    while (true) {
      try {
        exitCode = process.waitFor();
        break;
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
    }
    int code = exitCode;
    serial.execute(() -> {
      if (childProcess != process || childEpoch != epoch) return;
      Log.i(TAG, "Local agent epoch=" + epoch + " exited code=" + code);
      cancelWatchdogLocked();
      AgentService.channel().retire(epoch);
      childProcess = null;
      childEpoch = 0L;
      activeSocket = null;
      activeToken = null;
      boolean stillCurrent;
      boolean notifyStopped = false;
      synchronized (lifecycleLock) {
        stillCurrent = desiredRunning && activeEpoch == epoch;
        if (!desiredRunning) {
          phase = Phase.STOPPED;
          failureReason = null;
          errorDetail = null;
          notifyStopped = true;
        }
      }
      if (notifyStopped) {
        notifyObservers();
        return;
      }
      if (!stillCurrent) {
        return;
      }
      failOrScheduleRestartLocked(epoch, "exit", "Local agent exited with code " + code);
    });
  }

  private void startWatchdogLocked(Process process, long epoch, Path socketPath) {
    cancelWatchdogLocked();
    watchdogTask = serial.scheduleWithFixedDelay(() -> {
      if (childProcess != process || childEpoch != epoch || !isEpochCurrent(epoch) || !isPhaseRunning()) return;
      if (!process.isAlive() || !socketAccepts(socketPath)) {
        Log.w(TAG, "Local agent watchdog detected dead process/socket for epoch=" + epoch);
        teardownChildLocked();
        failOrScheduleRestartLocked(epoch, "unhealthy", "Local agent stopped accepting connections");
      }
    }, WATCHDOG_INTERVAL_MS, WATCHDOG_INTERVAL_MS, TimeUnit.MILLISECONDS);
  }

  private void failOrScheduleRestartLocked(long epoch, String reason, String detail) {
    if (!isEpochCurrent(epoch)) {
      return;
    }
    if (restartAttempt >= MAX_RESTART_ATTEMPTS) {
      failLocked(epoch, reason, detail);
      return;
    }
    synchronized (lifecycleLock) {
      if (!desiredRunning || activeEpoch != epoch) {
        return;
      }
      phase = Phase.STARTING;
      failureReason = null;
      errorDetail = null;
    }
    long delayMs = HealthPolicy.restartDelay(restartAttempt++);
    notifyObservers();
    cancelRestartLocked();
    restartTask = serial.schedule(() -> {
      long retryEpoch;
      synchronized (lifecycleLock) {
        if (!desiredRunning || activeEpoch != epoch || phase == Phase.RUNNING) {
          return;
        }
        retryEpoch = reserveEpoch();
        activeEpoch = retryEpoch;
        phase = Phase.STARTING;
        failureReason = null;
        errorDetail = null;
      }
      launchLocked(retryEpoch, lastEnvironment, lastConsent);
    }, delayMs, TimeUnit.MILLISECONDS);
  }

  private void failLocked(long epoch, String reason, String detail) {
    cancelWatchdogLocked();
    synchronized (lifecycleLock) {
      if (!desiredRunning || activeEpoch != epoch) {
        return;
      }
      phase = Phase.FAILED;
      failureReason = reason;
      errorDetail = detail;
    }
    notifyObservers();
  }

  private void teardownChildLocked() {
    cancelWatchdogLocked();
    long retiringEpoch = childEpoch;
    Process stopping = childProcess;
    Path retiringSocket = activeSocket;
    childProcess = null;
    childEpoch = 0L;
    activeSocket = null;
    activeToken = null;
    if (retiringEpoch > 0L) {
      AgentService.channel().retire(retiringEpoch);
    }
    if (stopping != null) {
      stopping.destroy();
      try {
        if (!stopping.waitFor(STOP_GRACE_MS, TimeUnit.MILLISECONDS)) {
          stopping.destroyForcibly();
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        stopping.destroyForcibly();
      }
    }
    if (retiringSocket != null) {
      try {
        Files.deleteIfExists(retiringSocket);
      } catch (IOException ignored) {
      }
    }
  }

  private void cancelWatchdogLocked() {
    if (watchdogTask != null) {
      watchdogTask.cancel(false);
      watchdogTask = null;
    }
  }

  private void cancelRestartLocked() {
    if (restartTask != null) {
      restartTask.cancel(false);
      restartTask = null;
    }
  }

  private String buildLocalLaunchDocument(
    Optional<PayloadCheck.WorkflowWorker> workflowWorker,
    Map<String, String> environment,
    AgentConfig.GoogleConsent consent
  ) throws IOException, JSONException {
    JSONObject host = readJsonAsset(AgentConfig.HOST_ASSET);
    JSONObject character = readJsonAsset(AgentConfig.CHARACTER_ASSET);
    JSONObject rawPolicy = readJsonAsset(AgentConfig.POLICY_ASSET);

    JSONObject actionsRaw = rawPolicy.getJSONObject("actions");
    Object allowedRaw = actionsRaw.get("allowed");
    JSONArray allowedList = new JSONArray();
    if (allowedRaw instanceof JSONArray arr) {
      for (int i = 0; i < arr.length(); i++) allowedList.put(arr.getString(i));
    } else if (allowedRaw instanceof JSONObject obj) {
      Set<String> sorted = new TreeSet<>();
      for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) sorted.add(keys.next());
      for (String key : sorted) allowedList.put(key);
    }
    JSONObject pluginsRaw = rawPolicy.getJSONObject("plugins");
    JSONObject cleanPlugins = new JSONObject().put("load", pluginsRaw.getJSONArray("load"));
    if (pluginsRaw.has("product") && !pluginsRaw.isNull("product")) {
      cleanPlugins.put("product", pluginsRaw.getString("product"));
    }
    JSONObject cleanPolicy = new JSONObject()
      .put("actions", new JSONObject().put("allowed", allowedList))
      .put("plugins", cleanPlugins);

    JSONObject doc = new JSONObject();
    doc.put("schema", 1);
    doc.put("character", character);
    doc.put("policy", cleanPolicy);
    doc.put("model", new JSONObject().put("backend", "none"));
    String embeddings = host.optString("embeddings", "none");
    doc.put("embeddings", embeddings);
    if ("local".equals(embeddings) && host.has("embeddingDimensions")) {
      doc.put("embeddingDimensions", host.getInt("embeddingDimensions"));
    }
    doc.put("persistMemory", host.optBoolean("persistMemory", true));
    doc.put("callerRole", host.optString("callerRole", "owner"));
    if (host.has("hostContextRevision")) {
      doc.put("hostContextRevision", host.getInt("hostContextRevision"));
    }
    if (host.has("views")) {
      doc.put("views", host.getJSONArray("views"));
    }
    String deviceZone = ZoneId.systemDefault().getId();
    if (host.has("timeZone")) {
      doc.put("timeZone", host.getString("timeZone"));
    } else if ("UTC".equals(deviceZone) || (deviceZone.contains("/") && ZoneId.getAvailableZoneIds().contains(deviceZone))) {
      doc.put("timeZone", deviceZone);
    }
    if (host.has("privacy")) {
      doc.put("privacy", host.getJSONObject("privacy"));
    }
    if (consent != null) {
      doc.put("google", new JSONObject()
        .put("gmailChanges", consent.gmailChanges())
        .put("calendarEdits", consent.calendarEdits()));
    } else if (host.has("google")) {
      doc.put("google", host.getJSONObject("google"));
    }
    if (host.has("retention")) {
      doc.put("retention", host.getJSONObject("retention"));
    }
    if (workflowWorker.isPresent()) {
      PayloadCheck.WorkflowWorker worker = workflowWorker.get();
      doc.put("workflowWorker", new JSONObject()
        .put("runtimeDir", worker.runtimeDir().toString())
        .put("executable", worker.executable().toString())
        .put("sha256", worker.sha256()));
    }

    JSONObject envObj = new JSONObject();
    JSONObject hostEnv = host.optJSONObject("environment");
    if (hostEnv != null) {
      for (Iterator<String> keys = hostEnv.keys(); keys.hasNext(); ) {
        String key = keys.next();
        envObj.put(key, hostEnv.getString(key));
      }
    }
    for (Map.Entry<String, String> entry : environment.entrySet()) {
      String key = entry.getKey();
      String value = entry.getValue();
      if (key != null && value != null && !key.isEmpty()) {
        envObj.put(key, value);
      }
    }
    if (envObj.length() > 0) {
      doc.put("environment", envObj);
    }
    return doc.toString();
  }

  private JSONObject readJsonAsset(String assetPath) throws IOException, JSONException {
    try (InputStream input = appContext.getAssets().open(assetPath)) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      for (int count; (count = input.read(buffer)) >= 0; ) {
        out.write(buffer, 0, count);
      }
      return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
    }
  }

  private HealthPolicy.ProbeReply probeHealth(Path socketPath, String launchToken, java.util.function.BooleanSupplier alive) {
    AtomicBoolean connected = new AtomicBoolean();
    AtomicReference<AgentSocketClient.Result> answer = new AtomicReference<>();
    try {
      socketClient.exchange(
        socketPath,
        launchToken,
        "local-health-" + UUID.randomUUID(),
        new AgentSocketClient.HttpCall("GET", HEALTH_PATH, null, false, Map.of()),
        link -> connected.set(true),
        frame -> {
          if (frame instanceof AgentSocketClient.Result result) answer.set(result);
          return false;
        }
      );
    } catch (IOException | RuntimeException ignored) {
    }
    AgentSocketClient.Result result = answer.get();
    if (result == null) return new HealthPolicy.Unanswered(alive.getAsBoolean(), connected.get());
    HealthPolicy.HealthBody body;
    try {
      JSONObject health = new JSONObject(new String(result.body(), StandardCharsets.UTF_8));
      body = new HealthPolicy.HealthBody(
        health.optBoolean("ready"),
        health.optString("runtime", null),
        health.optString("agentState", null),
        health.optLong("epoch", -1L)
      );
    } catch (JSONException malformed) {
      body = null;
    }
    return new HealthPolicy.Answered(result.status(), body);
  }

  private long versionCode() throws PackageManager.NameNotFoundException {
    return appContext.getPackageManager().getPackageInfo(appContext.getPackageName(), 0).getLongVersionCode();
  }

  private static Path ensurePrivateDir(Path dir) throws IOException {
    Files.createDirectories(dir);
    try {
      Files.setPosixFilePermissions(dir, DIR_PRIVATE);
    } catch (IOException | UnsupportedOperationException ignored) {
    }
    try {
      Os.chmod(dir.toString(), 0700);
    } catch (ErrnoException | RuntimeException | LinkageError ignored) {
    }
    return dir;
  }

  private static Path writePrivateFile(Path dir, String name, String content) throws IOException {
    ensurePrivateDir(dir);
    Path target = dir.resolve(name);
    Path temp = Files.createTempFile(dir, ".local-launch-", ".tmp", PosixFilePermissions.asFileAttribute(FILE_PRIVATE));
    try {
      Files.write(temp, content.getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE, StandardOpenOption.SYNC);
      Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      try {
        Os.chmod(target.toString(), 0600);
      } catch (ErrnoException | RuntimeException | LinkageError ignored) {
      }
      AndroidRuntimeDirectories.syncRuntimeDirectory(dir);
    } finally {
      Files.deleteIfExists(temp);
    }
    return target;
  }

  private static void enforceSocketPermissions(Path socketPath) {
    if (socketPath == null || Files.notExists(socketPath, LinkOption.NOFOLLOW_LINKS)) return;
    try {
      Os.chmod(socketPath.toString(), 0600);
    } catch (ErrnoException | RuntimeException | LinkageError ignored) {
    }
  }

  private static boolean socketAccepts(Path socketPath) {
    if (socketPath == null) return false;
    try (LocalSocket probe = new LocalSocket()) {
      probe.connect(new LocalSocketAddress(socketPath.toString(), LocalSocketAddress.Namespace.FILESYSTEM));
      return true;
    } catch (IOException refused) {
      return false;
    }
  }

  private static void rotateLog(Path logFile) throws IOException {
    File file = logFile.toFile();
    if (Files.isRegularFile(logFile, LinkOption.NOFOLLOW_LINKS) && file.length() > MAX_LOG_BYTES) {
      Files.move(logFile, logFile.resolveSibling(logFile.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
    }
  }

  private static void notifyObservers() {
    for (Runnable observer : OBSERVERS) {
      NOTICES.execute(observer);
    }
  }

  private static void notifyReadyObservers() {
    for (Runnable observer : READY_OBSERVERS) {
      NOTICES.execute(observer);
    }
  }

  private static ScheduledThreadPoolExecutor createSerialExecutor() {
    ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
      Thread thread = new Thread(task, "AlphaLocalAgentRunner");
      thread.setDaemon(true);
      return thread;
    });
    executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    executor.setRemoveOnCancelPolicy(true);
    return executor;
  }
}
