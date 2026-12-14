// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentConfig;
import ai.eliza.os.agent.AgentCredentials;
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
import java.util.Arrays;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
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
  private static final long MAX_LOG_BYTES = 1024L * 1024L;
  private static final long[] RESTART_DELAYS_MS = { 3_000L, 10_000L, 30_000L, 60_000L };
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

  private static final ScheduledThreadPoolExecutor PROBES = createSerialExecutor("AlphaLocalAgentHealth");

  private final Context appContext;
  private final AgentSocketClient socketClient = AgentSocketClient.android();
  private final ScheduledThreadPoolExecutor serial = createSerialExecutor("AlphaLocalAgentRunner");
  private static final String LAST_LOCAL_EPOCH = "last-local-epoch";
  private static final long MAX_SAFE_EPOCH = 9_007_199_254_740_991L;
  private long lastEpoch;
  private final Object lifecycleLock = new Object();

  private record Status(Phase phase, long epoch, String failure, String detail) {
    static Status starting(long epoch) { return new Status(Phase.STARTING, epoch, null, null); }
  }
  private static final Status STOPPED = new Status(Phase.STOPPED, 0L, null, null);
  private volatile Status status = STOPPED;
  private long handoffEpoch;
  private volatile long childEpoch;
  private volatile long bridgeEpoch;
  private Path activeSocket;
  private Process childProcess;
  private ScheduledFuture<?> watchdogTask;
  private ScheduledFuture<?> restartTask;
  enum LaunchReason { START, RESTART, PREFERENCES }

  // A queued replacement must be identifiable before the serial worker picks it up.
  record LaunchInputs(Map<String, String> environment, AgentConfig.GoogleConsent consent,
                      AlphaDirectConfigStore.LlmConfig directLlm, Map<String, String> secrets) {
    @Override public String toString() { return "LaunchInputs[redacted]"; }
  }
  private static final LaunchInputs EMPTY_LAUNCH = new LaunchInputs(Map.of(), null, null, Map.of());
  private volatile LaunchInputs requested = EMPTY_LAUNCH;
  private volatile String activeMode = "local";
  private volatile long activeDirectLlmVersion;
  private volatile long servingDirectEpoch;
  private volatile long activeDirectVoiceUpdatedAtMs;
  private int restartAttempt;
  private volatile AlphaAgentCredentials.Owner activeOwner;
  private volatile AlphaAgentCredentials.Owner publishedOwner;
  private HealthPolicy.HealthWatch health = HealthPolicy.HealthWatch.FRESH;

  boolean matchesOwner(AlphaAgentCredentials.Owner owner) {
    return owner != null && owner.equals(activeOwner);
  }

  AlphaAgentCredentials.Owner servingOwner(long epoch) {
    Status snapshot = status;
    var owner = publishedOwner;
    return snapshot.phase() == Phase.RUNNING && snapshot.epoch() == epoch && snapshot == status ? owner : null;
  }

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
    if (current != null && current.status.phase() == Phase.RUNNING) {
      NOTICES.execute(observer);
    }
    return () -> READY_OBSERVERS.remove(observer);
  }

  /** True while this runner owns a starting, running, or locally failed agent lifecycle. */
  public boolean isActive() {
    return status.phase() != Phase.STOPPED;
  }

  /** True when the local Node 26 agent is healthy and serving on {@link AgentService#channel()}. */
  public boolean isRunning() {
    Status current = status;
    return current.phase() == Phase.RUNNING && AgentService.channel().policy().servingEpoch() == current.epoch();
  }

  boolean exhausted() {
    Status current = status;
    return current.phase() == Phase.FAILED
        && ("payload".equals(current.failure()) || restartAttempt >= RESTART_DELAYS_MS.length);
  }

  /** Returns the active launch mode ({@code own-key} or {@code local}) owned by this runner. */
  public String activeLaunchMode() {
    return activeMode;
  }

  boolean matchesDirect(AlphaDirectConfigStore.LlmConfig selected) {
    return selected != null && selected.equals(requested.directLlm()) && selected.version() == activeDirectLlmVersion;
  }

  static AlphaLocalAgentRunner directLaunch(long epoch) {
    var runner = instance;
    return runner != null && epoch > 0 && runner.servingDirectEpoch == epoch
        ? runner : null;
  }

  boolean currentDirect(long epoch) {
    var launched = requested.directLlm();
    return matchesDirect(launched) && AlphaDirectConfigStore.matchesCachedLlm(launched)
        && status.epoch() == epoch && status.phase() == Phase.RUNNING;
  }

  boolean verifyDirect(long epoch) {
    var launched = requested.directLlm();
    if (!matchesDirect(launched) || status.epoch() != epoch || status.phase() != Phase.RUNNING) return false;
    var check = AlphaDirectConfigStore.checkLlm(appContext, launched);
    if (check == AlphaDirectConfigStore.LlmCheck.UNREADABLE) {
      if (directLaunch(epoch) == this && AlphaDirectConfigStore.verifyLlm(appContext, launched)) notifyObservers();
      return false;
    }
    if (check != AlphaDirectConfigStore.LlmCheck.MATCH) return false;
    var session = AlphaAgentService.servingSession(appContext);
    return session != null && session.epoch() == epoch;
  }

  /** Returns the BYOK credential version currently configured for this runner, or 0 for local mode. */
  public long activeDirectLlmVersion() {
    return activeDirectLlmVersion;
  }

  /** Returns the direct voice configuration timestamp currently configured for this runner, or 0 when unset. */
  public long activeDirectVoiceUpdatedAtMs() {
    return activeDirectVoiceUpdatedAtMs;
  }

  /** Returns the {@code ElizaAgent.getStatus()} JSON snapshot for the local runner. */
  public JSONObject statusJson() {
    Status current = status;
    String state = switch (current.phase()) {
      case STOPPED -> "stopped";
      case STARTING -> "starting";
      case RUNNING -> "running";
      case FAILED -> "failed";
    };
    JSONObject out = new JSONObject();
    try {
      out.put("available", true)
        .put("state", state)
        .put("epoch", current.epoch())
        .put("requestBodyLimit", AgentService.REQUEST_BODY_LIMIT)
        .put("mode", activeMode);
      if (current.phase() == Phase.FAILED) {
        out.put("failure", current.failure());
        out.put("error", current.detail());
      }
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
    return out;
  }

  private long beginLaunch(boolean handoff) {
    var policy = AgentService.channel().policy();
    if (handoff) handoffEpoch = policy.servingEpoch();
    var store = appContext.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
    long previous = Math.max(lastEpoch, store.getLong(LAST_LOCAL_EPOCH, 0L));
    long epoch = policy.firstOpenable(Math.max(System.currentTimeMillis(), previous + 1L));
    lastEpoch = epoch;
    status = Status.starting(epoch);
    notifyObservers();
    return epoch;
  }

  /** Starts the local Node 26 agent if not already starting or running. */
  public void start(Map<String, String> environment, AgentConfig.GoogleConsent consent) {
    start(environment, consent, null, Map.of(), 0L);
  }

  /** Starts the local Node 26 agent with optional BYOK own-key LLM credentials and memory-only secret env. */
  public void start(
    Map<String, String> environment,
    AgentConfig.GoogleConsent consent,
    AlphaDirectConfigStore.LlmConfig directLlm,
    Map<String, String> secretEnv,
    long directVoiceUpdatedAtMs
  ) {
    requestLaunch(environment, consent, directLlm, secretEnv, directVoiceUpdatedAtMs, LaunchReason.START);
  }

  /** Restarts the local Node 26 agent with updated environment and consent. */
  public void restart(Map<String, String> environment, AgentConfig.GoogleConsent consent) {
    restart(environment, consent, null, Map.of(), 0L);
  }

  /** Restarts the local Node 26 agent with updated environment, consent, BYOK own-key credentials, and secret env. */
  public void restart(
    Map<String, String> environment,
    AgentConfig.GoogleConsent consent,
    AlphaDirectConfigStore.LlmConfig directLlm,
    Map<String, String> secretEnv,
    long directVoiceUpdatedAtMs
  ) {
    requestLaunch(environment, consent, directLlm, secretEnv, directVoiceUpdatedAtMs, LaunchReason.RESTART);
  }

  void requestLaunch(
    Map<String, String> environment,
    AgentConfig.GoogleConsent consent,
    AlphaDirectConfigStore.LlmConfig directLlm,
    Map<String, String> secretEnv,
    long directVoiceUpdatedAtMs,
    LaunchReason reason
  ) {
    var owner = AlphaAgentCredentials.owner(appContext);
    Map<String, String> envCopy = environment == null ? Map.of() : Map.copyOf(environment);
    Map<String, String> secretCopy = secretEnv == null ? Map.of() : Map.copyOf(secretEnv);
    AlphaDirectConfigStore.LlmConfig activeDirect = directLlm != null && directLlm.isUsable() ? directLlm : null;
    var inputs = new LaunchInputs(envCopy, consent, activeDirect, secretCopy);
    synchronized (lifecycleLock) {
      if (reason == LaunchReason.START && (status.phase() == Phase.STARTING || status.phase() == Phase.RUNNING)
        && Objects.equals(activeOwner, owner)) return;
      if (reason == LaunchReason.PREFERENCES && status.phase() == Phase.STARTING && matchesOwner(owner)
          && activeDirectVoiceUpdatedAtMs == directVoiceUpdatedAtMs && inputs.equals(requested)) return;
      activeOwner = owner;
      activeMode = activeDirect != null ? "own-key" : "local";
      activeDirectLlmVersion = activeDirect != null ? activeDirect.version() : 0L;
      activeDirectVoiceUpdatedAtMs = directVoiceUpdatedAtMs;
      long targetEpoch = beginLaunch(true);
      requested = inputs;
      serial.execute(() -> {
        if (status.epoch() != targetEpoch) return;
        restartAttempt = 0;
        cancelRestartLocked();
        teardownChildLocked();
        launchLocked(targetEpoch, envCopy, consent, activeDirect, secretCopy);
      });
    }
  }

  private Future<?> submitStop() {
    long serving;
    Future<?> teardown;
    synchronized (lifecycleLock) {
      serving = childEpoch;
      handoffEpoch = 0L;
      activeOwner = null;
      activeMode = "local";
      activeDirectLlmVersion = 0L;
      activeDirectVoiceUpdatedAtMs = 0L;
      status = STOPPED;
      requested = EMPTY_LAUNCH;
      publishedOwner = null;
      notifyObservers();
      teardown = serial.submit(() -> {
        restartAttempt = 0;
        cancelRestartLocked();
        teardownChildLocked();
      });
    }
    if (serving > 0L) AgentService.channel().retire(serving);
    return teardown;
  }

  /** Stops the local Node 26 agent, retiring its channel epoch before returning so a Cloud launch started next can open the channel. */
  public void stop() {
    submitStop();
  }

  /** A rejected payload can remain failed without a child. Keep its retry policy intact on a cancelled sign-out. */
  boolean idleForSignOut() {
    Phase phase = status.phase();
    return (phase == Phase.STOPPED || phase == Phase.FAILED) && childEpoch == 0L;
  }

  /** Stop publishes STOPPED before its serial teardown. Wait behind it without issuing a second stop. */
  Future<Boolean> settledForSignOut() {
    return serial.submit(() -> idleForSignOut() && childProcess == null);
  }

  /** Stops the local Node 26 agent if instantiated and waits until child teardown completes before an OTA commit. */
  public static boolean stopIfCreatedAndAwait(long timeoutMs) {
    AlphaLocalAgentRunner current = instance;
    return current == null || current.stopAndAwait(timeoutMs);
  }

  /** Stops the local Node 26 agent and waits until child teardown completes or {@code timeoutMs} elapses. */
  public boolean stopAndAwait(long timeoutMs) {
    Future<?> teardown = submitStop();
    try {
      teardown.get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } catch (ExecutionException | TimeoutException failed) {
      return false;
    }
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

  // Native providers read launch.environment. Mint on the serial worker, never in
  // the requested environment, so crash recovery cannot inherit a retired launch's bearers.
  Map<String, String> providerEnvironment(long epoch, AlphaAgentCredentials.Owner owner, Map<String, String> base) {
    var environment = new LinkedHashMap<>(base);
    bridgeEpoch = epoch;
    AlphaAgentService.injectResidentBridges(appContext, environment, owner, epoch,
      () -> bridgeEpoch == epoch && status.epoch() == epoch && matchesOwner(owner));
    return environment;
  }

  private void retireProviders(long epoch) {
    if (epoch <= 0L || bridgeEpoch != epoch) return;
    bridgeEpoch = 0L;
    AlphaAgentService.retireStaleBridges();
  }

  private void launchLocked(
    long epoch,
    Map<String, String> environment,
    AgentConfig.GoogleConsent consent,
    AlphaDirectConfigStore.LlmConfig directLlm,
    Map<String, String> secretEnv
  ) {
    if (status.epoch() != epoch) return;
    try {
      RuntimeUpdatePause.beforeStart();
    } catch (IllegalStateException paused) {
      synchronized (lifecycleLock) {
        if (status.epoch() == epoch) {
          cancelWatchdogLocked();
          cancelRestartLocked();
          status = STOPPED;
          notifyObservers();
        }
      }
      return;
    }

    if (directLlm != null && !AlphaDirectConfigStore.verifyLlm(appContext, directLlm)) {
      failLocked(epoch, "config", "The AI provider key changed or is unavailable. Check your key in Settings.");
      return;
    }
    AgentConfig config;
    Map<String, String> processEnvironment;
    try {
      processEnvironment = AlphaAgentService.localProcessEnvironment(appContext, environment, activeOwner,
        () -> status.epoch() == epoch);
      if (status.epoch() != epoch) return;
      config = AgentService.config(appContext);
    } catch (AgentConfig.Refused | IOException | RuntimeException refused) {
      failLocked(epoch, "config", refused.getMessage());
      return;
    }

    AgentChannel channel = AgentService.channel();
    synchronized (lifecycleLock) {
      if (status.epoch() != epoch) return;
      channel.policy().loadRoutes(CallerKind.NATIVE, config.routes(CallerKind.NATIVE));
      if (!channel.policy().loadRoutes(CallerKind.RENDERER, config.routes(CallerKind.RENDERER))) {
        failLocked(epoch, "config", "The agent renderer route list could not be loaded");
        return;
      }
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
      failOrScheduleRestartLocked(epoch, "payload", "The agent runtime could not be verified: " + failed.getMessage());
      return;
    }

    if (status.epoch() != epoch) return;
    String token = LaunchFrame.newToken();

    try {
      var owner = activeOwner;
      if (owner == null || !owner.equals(AlphaAgentCredentials.owner(appContext)) || !AlphaAgentService.isUnlockedForegroundUser(appContext)) {
        failLocked(epoch, "owner", "Resident owner unavailable");
        return;
      }
      Path stateDir = ensurePrivateDir(owner.localStateDirectory(appContext));
      Path tmpDir = ensurePrivateDir(stateDir.resolve("tmp"));
      Path ipcDir = ensurePrivateDir(appContext.getFilesDir().toPath().resolve("ipc"));
      Path socketPath = ipcDir.resolve(SOCKET_NAME);
      Files.deleteIfExists(socketPath);

      if (!Objects.equals(consent, AlphaAgentService.kept(appContext, owner))) consent = null;
      var launchEnvironment = providerEnvironment(epoch, owner, processEnvironment);
      String launchJson = buildLocalLaunchDocument(prepared.workflowWorker(), launchEnvironment, consent, directLlm,
        AlphaAgentCredentials.localAccount(appContext, owner));
      Path launchFile = writePrivateFile(directories.runtime(), LAUNCH_FILE_NAME, launchJson);
      Path logFile = directories.runtime().resolve(LOG_FILE_NAME);
      rotateLog(logFile);

      LaunchFrame.Credential credential = (directLlm != null && directLlm.isUsable())
        ? new LaunchFrame.Credential(directLlm.version(), directLlm.apiKey())
        : null;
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
      procEnv.putAll(processEnvironment);
      if (secretEnv != null) {
        for (Map.Entry<String, String> entry : secretEnv.entrySet()) {
          if (entry.getKey() != null && entry.getValue() != null && !entry.getKey().isEmpty()) {
            procEnv.put(entry.getKey(), entry.getValue());
          }
        }
      }
      builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()));

      if (status.epoch() != epoch) return;
      if (!owner.equals(AlphaAgentCredentials.owner(appContext)) || !AlphaAgentService.isUnlockedForegroundUser(appContext)) {
        failLocked(epoch, "owner", "Resident owner changed before launch");
        return;
      }
      if (directLlm != null && !AlphaDirectConfigStore.matchesCachedLlm(directLlm)) {
        failLocked(epoch, "config", "The AI provider key changed before launch.");
        return;
      }
      Process spawned = builder.start();
      try (OutputStream stdin = spawned.getOutputStream()) {
        byte[] frame = LaunchFrame.first(token, epoch, credential, null).encode();
        try {
          stdin.write(frame);
        } finally {
          Arrays.fill(frame, (byte) 0);
        }
        stdin.flush();
      } catch (IOException | RuntimeException writeFailed) {
        spawned.destroyForcibly();
        throw writeFailed;
      }

      childProcess = spawned;
      childEpoch = epoch;
      activeSocket = socketPath;
      if (status.epoch() != epoch) {
        teardownChildLocked();
        return;
      }
      Log.i(TAG, "Spawned resident local runner epoch=" + epoch + " mode=" + (credential != null ? "own-key" : "local") + " socket=" + socketPath);

      Thread exitWatcher = new Thread(() -> watchExit(spawned, epoch), "AlphaLocalAgentExit");
      exitWatcher.setDaemon(true);
      exitWatcher.start();

      Thread readyWatcher = new Thread(() -> awaitChildReady(spawned, epoch, socketPath, token), "AlphaLocalAgentReady");
      readyWatcher.setDaemon(true);
      readyWatcher.start();
    } catch (IOException failed) {
      Log.e(TAG, "Local agent launch I/O failed", failed);
      failOrScheduleRestartLocked(epoch, "spawn", "Local agent launch I/O failed");
    } catch (JSONException | RuntimeException failed) {
      Log.e(TAG, "Failed to spawn zero-cloud local agent", failed);
      failLocked(epoch, "spawn", failed.getMessage() == null ? "Local agent failed to spawn" : failed.getMessage());
    }
  }

  private void awaitChildReady(Process process, long epoch, Path socketPath, String token) {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READY_TIMEOUT_MS);
    while (process.isAlive() && status.epoch() == epoch) {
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
          if (childProcess == process && status.epoch() == epoch) {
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

  private boolean publishReadyChannel(long epoch, Path socketPath, String token) {
    Status snapshot = status;
    if (snapshot.epoch() != epoch || snapshot.phase() != Phase.STARTING) return false;
    var store = appContext.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
    if (epoch <= store.getLong(LAST_LOCAL_EPOCH, 0L) || epoch > MAX_SAFE_EPOCH
        || !store.edit().putLong(LAST_LOCAL_EPOCH, epoch).commit()) {
      failLocked(epoch, "storage", "Could not reserve local agent epoch");
      return false;
    }
    if (!AlphaAgentService.isUnlockedForegroundUser(appContext) || !matchesOwner(AlphaAgentCredentials.owner(appContext))) {
      failLocked(epoch, "owner", "Resident owner changed before readiness");
      return false;
    }
    synchronized (lifecycleLock) {
      if (status.epoch() != epoch || status.phase() != Phase.STARTING) return false;
      AgentChannel channel = AgentService.channel();
      if ("own-key".equals(activeMode) && !AlphaDirectConfigStore.matchesCachedLlm(requested.directLlm())) {
        failLocked(epoch, "config", "The AI provider key changed during launch.");
        return false;
      }
      if (handoffEpoch > 0L) channel.retire(handoffEpoch);
      servingDirectEpoch = "own-key".equals(activeMode) ? epoch : 0L;
      if (!channel.open(epoch, token, socketPath)) {
        failLocked(epoch, "channel", "Could not open local agent channel for epoch " + epoch);
        return false;
      }
      handoffEpoch = 0L;
      AlphaAgentService.noteTextLaunch(epoch, activeMode);
      publishedOwner = activeOwner;
      status = new Status(Phase.RUNNING, epoch, null, null);
      return true;
    }
  }

  private void markReadyLocked(Process process, long epoch, Path socketPath, String token) {
    if (childProcess != process) return;
    if (!publishReadyChannel(epoch, socketPath, token)) {
      teardownChildLocked();
      return;
    }
    Log.i(TAG, "Zero-cloud local agent ready epoch=" + epoch);
    startWatchdogLocked(process, epoch, socketPath, token);
    notifyObservers();
    notifyReadyObservers();
  }

  private void watchExit(Process process, long epoch) {
    int exitCode;
    boolean interrupted = false;
    while (true) {
      try {
        exitCode = process.waitFor();
        break;
      } catch (InterruptedException retry) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
    int code = exitCode;
    serial.execute(() -> {
      if (childProcess != process) return;
      Log.i(TAG, "Local agent epoch=" + epoch + " exited code=" + code);
      cancelWatchdogLocked();
      AgentService.channel().retire(epoch);
      childProcess = null;
      childEpoch = 0L;
      activeSocket = null;
      failOrScheduleRestartLocked(epoch, "exit", "Local agent exited with code " + code);
    });
  }

  private void startWatchdogLocked(Process process, long epoch, Path socketPath, String token) {
    cancelWatchdogLocked();
    health = HealthPolicy.HealthWatch.FRESH;
    long started = System.nanoTime();
    long interval = HealthPolicy.CONNECT_CHECK_INTERVAL_MS;
    watchdogTask = PROBES.scheduleWithFixedDelay(() -> {
      if (status.epoch() != epoch || !process.isAlive()) return;
      var probe = new HealthPolicy.Probed(probeHealth(socketPath, token, process::isAlive));
      serial.execute(() -> {
        if (childProcess == process) observeProbe(epoch, probe, System.nanoTime() - started);
      });
    }, interval, interval, TimeUnit.MILLISECONDS);
  }

  private void observeProbe(long epoch, HealthPolicy.Probed probe, long uptimeNanos) {
    if (status.epoch() != epoch || status.phase() != Phase.RUNNING) return;
    var verdict = HealthPolicy.verdict(health, probe, epoch);
    health = HealthPolicy.afterObservation(health, probe, epoch);
    if (verdict == HealthPolicy.Verdict.RESTART) {
      teardownChildLocked();
      failOrScheduleRestartLocked(epoch, "unhealthy", "Local agent stopped responding");
    } else if (HealthPolicy.classify(probe.reply(), epoch) == HealthPolicy.Probe.OK
        && uptimeNanos >= TimeUnit.MILLISECONDS.toNanos(HealthPolicy.STABLE_RUN_MS)) {
      restartAttempt = 0;
    }
  }

  private void failOrScheduleRestartLocked(long epoch, String reason, String detail) {
    retireProviders(epoch);
    synchronized (lifecycleLock) {
      if (status.epoch() != epoch) return;
      if (restartAttempt >= RESTART_DELAYS_MS.length) {
        failLocked(epoch, reason, detail);
        return;
      }
      status = Status.starting(epoch);
      notifyObservers();
      cancelRestartLocked();
      restartTask = serial.schedule(() -> {
        long next;
        LaunchInputs inputs;
        synchronized (lifecycleLock) {
          if (status.epoch() != epoch || status.phase() != Phase.STARTING) return;
          inputs = requested;
          next = beginLaunch(false);
        }
        launchLocked(next, inputs.environment(), inputs.consent(), inputs.directLlm(), inputs.secrets());
      }, RESTART_DELAYS_MS[restartAttempt++], TimeUnit.MILLISECONDS);
    }
  }

  private void failLocked(long epoch, String reason, String detail) {
    retireProviders(epoch);
    synchronized (lifecycleLock) {
      if (status.epoch() != epoch) return;
      cancelWatchdogLocked();
      status = new Status(Phase.FAILED, epoch, reason, detail);
      notifyObservers();
    }
  }

  private void teardownChildLocked() {
    retireProviders(bridgeEpoch);
    cancelWatchdogLocked();
    long retiringEpoch = childEpoch;
    Process stopping = childProcess;
    Path retiringSocket = activeSocket;
    childProcess = null;
    activeSocket = null;
    if (retiringEpoch > 0L) AgentService.channel().retire(retiringEpoch);
    childEpoch = 0L;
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
    AgentConfig.GoogleConsent consent,
    AlphaDirectConfigStore.LlmConfig directLlm,
    AgentCredentials.Account account
  ) throws IOException, JSONException {
    JSONObject host = readJsonAsset(AgentConfig.HOST_ASSET);
    JSONObject character = readJsonAsset(AgentConfig.CHARACTER_ASSET);
    JSONObject rawPolicy = readJsonAsset(AgentConfig.POLICY_ASSET);
    return buildLocalLaunchDocument(host, character, rawPolicy, workflowWorker, environment, consent, directLlm, account);
  }

  static String buildLocalLaunchDocument(
    JSONObject host,
    JSONObject character,
    JSONObject rawPolicy,
    Optional<PayloadCheck.WorkflowWorker> workflowWorker,
    Map<String, String> environment,
    AgentConfig.GoogleConsent consent,
    AlphaDirectConfigStore.LlmConfig directLlm,
    AgentCredentials.Account account
  ) throws JSONException {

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
    if (account != null) {
      doc.put("account", new JSONObject().put("userId", account.userId()).put("organizationId", account.organizationId()));
    }
    if (directLlm != null && directLlm.isUsable()) {
      doc.put("model", new JSONObject()
        .put("backend", "own-key")
        .put("ownKeyBaseUrl", directLlm.baseUrl())
        .put("ownKeySmall", directLlm.model())
        .put("ownKeyLarge", directLlm.model()));
    } else {
      doc.put("model", new JSONObject().put("backend", "none"));
    }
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
        .put("calendarEdits", consent.calendarEdits())
        .put("driveChanges", consent.driveChanges()));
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
    return new HealthPolicy.Answered(result.status(), healthBody(result.body()));
  }

  static HealthPolicy.HealthBody healthBody(byte[] bytes) {
    try {
      JSONObject health = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
      Object epoch = health.opt("epoch");
      if (!(health.opt("ready") instanceof Boolean ready)
          || !(health.opt("runtime") instanceof String runtime)
          || !(health.opt("agentState") instanceof String state)
          || !(epoch instanceof Integer || epoch instanceof Long)) return null;
      return new HealthPolicy.HealthBody(ready, runtime, state, ((Number) epoch).longValue());
    } catch (JSONException malformed) {
      return null;
    }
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

  private static void rotateLog(Path logFile) throws IOException {
    File file = logFile.toFile();
    if (Files.isRegularFile(logFile, LinkOption.NOFOLLOW_LINKS) && file.length() > MAX_LOG_BYTES) {
      Files.move(logFile, logFile.resolveSibling(logFile.getFileName() + ".1"), StandardCopyOption.REPLACE_EXISTING);
    }
  }

  static void notifyObservers() {
    for (Runnable observer : OBSERVERS) {
      NOTICES.execute(observer);
    }
  }

  private static void notifyReadyObservers() {
    for (Runnable observer : READY_OBSERVERS) {
      NOTICES.execute(observer);
    }
  }

  private static ScheduledThreadPoolExecutor createSerialExecutor(String name) {
    ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, task -> {
      Thread thread = new Thread(task, name);
      thread.setDaemon(true);
      return thread;
    });
    executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
    executor.setRemoveOnCancelPolicy(true);
    return executor;
  }
}
