// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/app/platform/adoption.md, "The earlier store is brought in only for the account that signed in to the earlier Alpha"; spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"; spec/app/workflows/recap.md, "Story: Let a recap read my Phone Messages"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.contacts.AlphaContactsBridge;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.linux.AlphaLinuxLoopbackBridge;
import ai.alphacompute.alphaphone.overlay.AlphaControlRuntimeBridge;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.alphaphone.signal.AlphaSignalBridge;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaScheduledMessagesReader;
import ai.alphacompute.ipc.ScheduledMessagesWire;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.alphacompute.localllm.AlphaLocalLlmCatalog;
import ai.alphacompute.localllm.AlphaLocalModelManager;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentConfig;
import ai.eliza.os.agent.AgentCredentials;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ScheduledMessagesTransport;
import ai.eliza.os.agent.inference.InferenceHost;
import ai.eliza.plugins.messages.ScheduledMessageReader;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.voice.LocalInferenceHost;
import ai.eliza.voice.VoiceAssets;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.UserManager;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

public final class AlphaAgentService extends AgentService {
  private static final String TAG = "AlphaAgentService";
  private static final String STORE = "alpha-agent";
  private static final String LIFECYCLE_PREFS = "alpha_agent_lifecycle";
  private static final String KEY_OWNER_STOPPED = "owner_stopped";
  static final long AUTO_START_DEBOUNCE_MS = 3_000L;
  private static final AtomicBoolean OWNER_STOPPED = new AtomicBoolean(false);
  private static final AtomicBoolean OWNER_STOPPED_LOADED = new AtomicBoolean(false);
  private static final AtomicLong LAST_AUTO_START_ATTEMPT_MS = new AtomicLong(0L);
  private static final String GMAIL = "google-gmail-changes";
  private static final String CALENDAR = "google-calendar-edits";

  private static final String SPEECH_SOCKET = "ALPHA_LOCAL_SPEECH_SOCKET";
  private static final String LOCAL_LLM_SOCKET = "ALPHA_LOCAL_LLM_SOCKET";
  private static final String AI_MODE_ENV = "ALPHA_AI_MODE";
  private static final String LLM_MODE_ENV = "ALPHA_LLM_MODE";
  private static final String VOICE_MODE_ENV = "ALPHA_VOICE_MODE";
  private static final String LOCAL_MODEL_ENV = "ALPHA_LOCAL_MODEL";
  private static final String DIRECT_VOICE_PROVIDER_ENV = "ALPHA_DIRECT_VOICE_PROVIDER";
  private static final String DIRECT_VOICE_MODEL_ENV = "ALPHA_DIRECT_VOICE_MODEL_ID";
  private static final String DIRECT_VOICE_ID_ENV = "ALPHA_DIRECT_VOICE_VOICE_ID";
  private static final String LOCAL_LLM_MODE_PATH = "/api/alpha/local-llm/mode";
  private static final Object CONSENT_LOCK = new Object();
  private static final Object AI_MODE_LOCK = new Object();
  private static final Object SHARED_SPEECH_LOCK = new Object();
  private static final ExecutorService MODE_SYNC_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaLlmModeSync");
    thread.setDaemon(true);
    return thread;
  });
  private static final ExecutorService MESSAGES_READS = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaScheduledMessages");
    thread.setDaemon(true);
    return thread;
  });
  private static SpeechHost sharedSpeech;
  private static AutoCloseable pendingStartModeSync;

  private record SpeechHost(String name, InferenceHost host) {}

  private AgentCredentials.Account launchAccount() {
    try {
      AgentCredentials.Active active = credentials().current();
      return active == null ? null : active.account();
    } catch (Exception unavailable) {
      return null;
    }
  }

  /** Resolves the persisted LLM mode ({@code local}, {@code cloud}, or {@code own-key}) with legacy {@code alpha.aiMode} fallback. */
  public static String resolvedLlmMode(Context context) {
    if (context == null) return "cloud";
    Context appContext = context.getApplicationContext();
    String llmPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_LLM_MODE);
    if (llmPref != null && AlphaLocalModelManager.VALID_MODES.contains(llmPref.trim())) {
      return llmPref.trim();
    }
    String legacyPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_AI_MODE);
    if (legacyPref != null && AlphaLocalModelManager.VALID_MODES.contains(legacyPref.trim())) {
      return legacyPref.trim();
    }
    return AlphaLocalModelManager.shared(appContext).mode();
  }

  /** True when the owner selected on-device Local LLM mode in shared preferences or model state. */
  public static boolean isLocalLlmMode(Context context) {
    return "local".equals(resolvedLlmMode(context));
  }

  /** True when the owner selected Direct-Key (BYOK) LLM mode in shared preferences or model state. */
  public static boolean isOwnKeyLlmMode(Context context) {
    return "own-key".equals(resolvedLlmMode(context));
  }

  /** True when an enabled, validated Direct-Key (BYOK) LLM configuration is stored in AlphaCore. */
  public static boolean hasDirectLlmConfig(Context context) {
    return AlphaDirectConfigStore.loadActiveLlm(context) != null;
  }

  /** True when the owner selected on-device Local Voice mode ({@code alpha.voiceMode}, falling back to legacy {@code alpha.aiMode}). */
  public static boolean isLocalVoiceMode(Context context) {
    if (context == null) return false;
    Context appContext = context.getApplicationContext();
    String voicePref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_VOICE_MODE);
    if (voicePref != null) {
      String trimmed = voicePref.trim();
      if ("local".equals(trimmed)) return true;
      if ("cloud".equals(trimmed)) return false;
    }
    String legacyPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_AI_MODE);
    return legacyPref != null && "local".equals(legacyPref.trim());
  }

  /** Compatibility alias for {@link #isLocalLlmMode(Context)}. */
  public static boolean isLocalAiMode(Context context) {
    return isLocalLlmMode(context);
  }

  /** True when a non-expired Eliza Cloud device credential is held in custody. */
  public static boolean hasCloudCredentials(Context context) {
    if (context == null) return false;
    try {
      CredentialReader.Credential active = DeviceCustody
        .reader(context.getApplicationContext(), BuildConfig.CLOUD_API_ORIGIN)
        .current();
      return active != null
        && active.account() != null
        && active.account().complete()
        && (active.keyExpiresAt() <= 0L || active.keyExpiresAt() > System.currentTimeMillis());
    } catch (RuntimeException unavailable) {
      return false;
    }
  }

  /**
   * True when {@link AlphaLocalAgentRunner} should supervise Node 26: either Direct-Key (BYOK)
   * mode with a saved provider key (works both signed out and signed in via stdin credential frame)
   * or on-device Local LLM mode without Cloud credentials. When signed in on Cloud or Local mode,
   * {@link AgentService} stays resident and hot-switches LLM routing per turn with zero restart.
   */
  public static boolean shouldUseLocalRunner(Context context) {
    if (isOwnKeyLlmMode(context) && hasDirectLlmConfig(context)) {
      return true;
    }
    return isLocalLlmMode(context) && !hasCloudCredentials(context);
  }

  /** Unified resident agent status across both zero-cloud local runner and Cloud {@link AgentService}. */
  public static JSONObject status(Context context) {
    if (context == null) return AgentService.status(null);
    Context appContext = context.getApplicationContext();
    AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(appContext);
    if (runner.isActive() || shouldUseLocalRunner(appContext)) {
      return runner.statusJson();
    }
    return AgentService.status(appContext);
  }

  /** Subscribes to status updates from both {@link AgentService} and {@link AlphaLocalAgentRunner}. */
  public static AutoCloseable observe(Runnable observer) {
    AutoCloseable upstream = AgentService.observe(observer);
    AutoCloseable local = AlphaLocalAgentRunner.observe(observer);
    return () -> {
      closeQuietly(upstream);
      closeQuietly(local);
    };
  }

  /** Subscribes to ready signals from both {@link AgentService} and {@link AlphaLocalAgentRunner}. */
  public static AutoCloseable onReady(Runnable observer) {
    AutoCloseable upstream = AgentService.onReady(observer);
    AutoCloseable local = AlphaLocalAgentRunner.onReady(observer);
    return () -> {
      closeQuietly(upstream);
      closeQuietly(local);
    };
  }

  /**
   * True when this process belongs to the active foreground Android user. Secondary background
   * users must not keep a duplicate resident Node and speech runtime pinned in RAM on 8 GB devices.
   */
  public static boolean isForegroundUser(Context context) {
    if (context == null) return false;
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true;
    try {
      UserManager users = context.getSystemService(UserManager.class);
      return users == null || users.isUserForeground();
    } catch (RuntimeException unavailable) {
      return true;
    }
  }

  /** Records whether the owner explicitly stopped the resident agent (cleared on start, boot, or upgrade). */
  public static boolean isOwnerStopped(Context context) {
    if (context != null && OWNER_STOPPED_LOADED.compareAndSet(false, true)) {
      try {
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE);
        OWNER_STOPPED.set(prefs.getBoolean(KEY_OWNER_STOPPED, false));
      } catch (RuntimeException ignored) {
      }
    }
    return OWNER_STOPPED.get();
  }

  /** Clears the explicit owner-stop flag (called on start, restart, sign-in, boot, or package replacement). */
  public static void clearOwnerStopped(Context context) {
    OWNER_STOPPED.set(false);
    OWNER_STOPPED_LOADED.set(true);
    persistOwnerStopped(context, false);
  }

  private static void markOwnerStopped(Context context) {
    OWNER_STOPPED.set(true);
    OWNER_STOPPED_LOADED.set(true);
    persistOwnerStopped(context, true);
  }

  private static void persistOwnerStopped(Context context, boolean stopped) {
    if (context == null) return;
    try {
      context.getApplicationContext()
        .getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(KEY_OWNER_STOPPED, stopped)
        .apply();
    } catch (RuntimeException ignored) {
    }
  }

  static void resetAutoStartStateForTest() {
    OWNER_STOPPED.set(false);
    OWNER_STOPPED_LOADED.set(false);
    LAST_AUTO_START_ATTEMPT_MS.set(0L);
  }

  /**
   * Pure decision gate for automatic resident agent startup on foreground broker activity.
   * Respects foreground user, explicit owner stop, RuntimeUpdatePause, and signed-out state.
   */
  public static boolean shouldAutoStartOnEnsure(
    String state,
    boolean foregroundUser,
    boolean ownerStopped,
    boolean updatePaused,
    boolean useLocalRunner,
    boolean hasCloudCredentials
  ) {
    if (!foregroundUser || ownerStopped || updatePaused) {
      return false;
    }
    if (!useLocalRunner && !hasCloudCredentials) {
      return false;
    }
    String normalized = state == null ? "" : state.trim().toLowerCase(Locale.ROOT);
    return "stopped".equals(normalized) || "failed".equals(normalized) || normalized.isEmpty();
  }

  /**
   * Automatically starts the resident agent if it is stopped or failed while configured, respecting
   * {@link RuntimeUpdatePause}, explicit owner stop, foreground-user ownership, and a 3-second debounce.
   */
  public static boolean ensureStartedIfEligible(Context context, String trigger) {
    return ensureStartedIfEligibleAt(context, trigger, System.currentTimeMillis(), () -> startAgent(context.getApplicationContext()));
  }

  static boolean ensureStartedIfEligibleAt(Context context, String trigger, long nowMs, Runnable startAction) {
    if (context == null || startAction == null) return false;
    Context appContext = context.getApplicationContext();
    boolean foregroundUser = isForegroundUser(appContext);
    boolean ownerStopped = isOwnerStopped(appContext);
    boolean updatePaused = false;
    try {
      RuntimeUpdatePause.beforeStart();
    } catch (IllegalStateException paused) {
      updatePaused = true;
    }
    boolean useLocal = shouldUseLocalRunner(appContext);
    boolean hasCloud = hasCloudCredentials(appContext);
    String state = status(appContext).optString("state", "");
    if (!shouldAutoStartOnEnsure(state, foregroundUser, ownerStopped, updatePaused, useLocal, hasCloud)) {
      return false;
    }
    long prev = LAST_AUTO_START_ATTEMPT_MS.get();
    if (prev > 0L && nowMs - prev < AUTO_START_DEBOUNCE_MS) {
      return false;
    }
    if (!LAST_AUTO_START_ATTEMPT_MS.compareAndSet(prev, nowMs)) {
      return false;
    }
    try {
      startAction.run();
      return true;
    } catch (RuntimeException failed) {
      Log.w(TAG, "Resident agent auto-start deferred (" + trigger + "): " + failed.getMessage());
      return false;
    }
  }

  /** Starts the resident agent in zero-cloud local mode or Cloud mode as configured. */
  public static void startAgent(Context context) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    if (!isForegroundUser(appContext)) {
      stopForNonForegroundUser(appContext);
      return;
    }
    clearOwnerStopped(appContext);
    if (shouldUseLocalRunner(appContext)) {
      launchLocalRunner(appContext, false);
      AgentService.stop(appContext);
      return;
    }
    AlphaLocalAgentRunner.shared(appContext).stop();
    AlphaControlRuntimeBridge.attach(appContext);
    AgentService.start(appContext);
  }

  /** Stops whichever resident agent supervisor is running and records explicit owner stop. */
  public static void stopAgent(Context context) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    markOwnerStopped(appContext);
    teardownLocalRuntime(appContext);
    AgentService.stop(appContext);
  }

  private static void stopForNonForegroundUser(Context appContext) {
    teardownLocalRuntime(appContext);
    AgentService.stop(appContext);
  }

  /** Restarts the resident agent in the currently active AI mode. */
  public static void restartAgent(Context context) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    if (!isForegroundUser(appContext)) {
      stopForNonForegroundUser(appContext);
      return;
    }
    clearOwnerStopped(appContext);
    if (shouldUseLocalRunner(appContext)) {
      launchLocalRunner(appContext, true);
      AgentService.stop(appContext);
      return;
    }
    AlphaLocalAgentRunner.shared(appContext).stop();
    AlphaControlRuntimeBridge.attach(appContext);
    String state = AgentService.status(appContext).optString("state", "");
    if ("running".equals(state) || "starting".equals(state)) {
      AgentService.restart(appContext);
    } else {
      AgentService.start(appContext);
    }
  }

  /** Launches the local inference host, speech host, and zero-cloud local runner directly for debug self-tests. */
  static void startLocalForSelfTest(Context context) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    launchLocalRunner(appContext, false);
    AgentService.stop(appContext);
  }

  @Override public void onCreate() {
    super.onCreate();
    AlphaNotificationChannels.describe(this);
    AlphaControlRuntimeBridge.attach(this);
  }

  @Override protected NotificationChannel runtimeNotificationChannel() {
    return AlphaNotificationChannels.configureAgentStatusChannel(super.runtimeNotificationChannel());
  }

  @Override protected Notification runtimeNotification() {
    return AlphaNotificationChannels.configureAgentStatusNotification(this, super.runtimeNotification());
  }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent == null ? null : intent.getAction();
    if (ACTION_STOP.equals(action)) {
      markOwnerStopped(this);
      AlphaLocalAgentRunner.shared(this).stop();
      return super.onStartCommand(intent, flags, startId);
    }
    if (!isForegroundUser(this)) {
      teardownLocalRuntime(this);
      return super.onStartCommand(new Intent(this, AlphaAgentService.class).setAction(ACTION_STOP), flags, startId);
    }
    if (shouldUseLocalRunner(this)) {
      launchLocalRunner(this, ACTION_RESTART.equals(action));
      return super.onStartCommand(new Intent(this, AlphaAgentService.class).setAction(ACTION_STOP), flags, startId);
    }
    AlphaLocalAgentRunner.shared(this).stop();
    return super.onStartCommand(intent, flags, startId);
  }

  @Override protected void configureLaunch(Map<String, String> variables) throws LaunchRefused {
    if (!isForegroundUser(this)) {
      throw new LaunchRefused("Resident agent runs only for the foreground user");
    }
    if (shouldUseLocalRunner(this)) {
      throw new LaunchRefused("Local AI mode uses AlphaLocalAgentRunner");
    }
    RuntimeUpdatePause.beforeStart();
    AlphaLegacyAgentArchive.prepareLaunch(this, launchAccount(), variables);
    configureLocalLlm(this, variables);
    injectDirectVoiceMetadata(this, variables);
    AlphaSignalBridge.injectEnvironment(this, variables);
    AlphaContactsBridge.injectEnvironment(this, variables);
    configureSpeechHost(this, variables, () -> true);
  }

  private static void launchLocalRunner(Context context, boolean restart) {
    Context appContext = context.getApplicationContext();
    RuntimeUpdatePause.beforeStart();
    AlphaControlRuntimeBridge.attach(appContext);
    Map<String, String> variables = new LinkedHashMap<>();
    configureLocalLlm(appContext, variables);
    AlphaDirectConfigStore.LlmConfig directLlm = isOwnKeyLlmMode(appContext)
      ? AlphaDirectConfigStore.loadActiveLlm(appContext)
      : null;
    AlphaDirectConfigStore.VoiceConfig directVoice = AlphaDirectConfigStore.loadActiveVoice(appContext);
    Map<String, String> secretEnv = new LinkedHashMap<>();
    injectDirectVoiceEnvironment(directVoice, variables, secretEnv);
    AlphaSignalBridge.injectEnvironment(appContext, variables);
    AlphaContactsBridge.injectEnvironment(appContext, variables);
    String launchMode = directLlm != null ? "own-key" : "local";
    variables.put(AI_MODE_ENV, launchMode);
    variables.put(LLM_MODE_ENV, launchMode);
    long voiceUpdatedAtMs = directVoice != null ? directVoice.updatedAtMs() : 0L;
    AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(appContext);
    if (restart) {
      runner.restart(variables, kept(appContext), directLlm, secretEnv, voiceUpdatedAtMs);
    } else {
      runner.start(variables, kept(appContext), directLlm, secretEnv, voiceUpdatedAtMs);
    }
  }

  private static void injectDirectVoiceMetadata(Context context, Map<String, String> variables) {
    AlphaDirectConfigStore.VoiceConfig directVoice = AlphaDirectConfigStore.loadActiveVoice(context);
    if (directVoice == null) return;
    variables.put(DIRECT_VOICE_PROVIDER_ENV, directVoice.provider());
    if (!directVoice.modelId().isEmpty()) {
      variables.put(DIRECT_VOICE_MODEL_ENV, directVoice.modelId());
    }
    if (!directVoice.voiceId().isEmpty()) {
      variables.put(DIRECT_VOICE_ID_ENV, directVoice.voiceId());
    }
  }

  static void injectDirectVoiceEnvironment(
    AlphaDirectConfigStore.VoiceConfig directVoice,
    Map<String, String> variables,
    Map<String, String> secretEnv
  ) {
    if (directVoice == null || !directVoice.isUsable()) return;
    variables.put(DIRECT_VOICE_PROVIDER_ENV, directVoice.provider());
    if (!directVoice.modelId().isEmpty()) {
      variables.put(DIRECT_VOICE_MODEL_ENV, directVoice.modelId());
    }
    if (!directVoice.voiceId().isEmpty()) {
      variables.put(DIRECT_VOICE_ID_ENV, directVoice.voiceId());
    }
    String keyEnvName = directVoice.providerEnvKeyName();
    if (keyEnvName != null && !directVoice.apiKey().isEmpty()) {
      secretEnv.put(keyEnvName, directVoice.apiKey());
    }
  }

  private static void configureLocalLlm(Context context, Map<String, String> variables) {
    AlphaLocalModelManager manager = AlphaLocalModelManager.shared(context);
    String llmMode = resolvedLlmMode(context);
    String voiceMode = isLocalVoiceMode(context) ? "local" : "cloud";
    String prefModel = AlphaPreferencesProvider.readForCore(context, AlphaIpcContract.KEY_LOCAL_MODEL);
    String localModel = prefModel != null && !prefModel.isBlank()
      ? prefModel.trim()
      : manager.activeModelId();
    if (localModel == null || localModel.isBlank()) {
      localModel = AlphaLocalLlmCatalog.DEFAULT_MODEL_ID;
    }
    if (!llmMode.equals(manager.mode()) || !localModel.equals(manager.activeModelId())) {
      try {
        manager.setMode(llmMode, AlphaLocalLlmCatalog.byId(localModel) != null ? localModel : null);
      } catch (Exception ignored) {
      }
    }
    manager.fetchSelectedWhenLocal();
    variables.put(AI_MODE_ENV, llmMode);
    variables.put(LLM_MODE_ENV, llmMode);
    variables.put(VOICE_MODE_ENV, voiceMode);
    variables.put(LOCAL_MODEL_ENV, localModel);
    try {
      AlphaLocalInferenceHost localHost = AlphaLocalInferenceHost.shared(context);
      localHost.start();
      variables.put(LOCAL_LLM_SOCKET, localHost.socketPath().toString());
    } catch (IOException | RuntimeException unavailable) {
    }
  }

  static void configureSpeechHost(Context context, Map<String, String> variables, BooleanSupplier current) {
    if (!variables.containsKey(VOICE_MODE_ENV) || !current.getAsBoolean()) return;
    synchronized (SHARED_SPEECH_LOCK) {
      if (sharedSpeech != null) {
        variables.put(SPEECH_SOCKET, sharedSpeech.name());
        return;
      }
    }
    SpeechHost started;
    try {
      Context appContext = context.getApplicationContext();
      String name = "alpha-talk-" + UUID.randomUUID();
      File models = new File(appContext.getNoBackupFilesDir(), "resident-speech-models");
      if (!models.isDirectory() && !models.mkdirs()) return;
      VoiceAssets.Bundle assets = VoiceAssets.install(appContext);
      if (!current.getAsBoolean()) return;
      started = new SpeechHost(name, LocalInferenceHost.start(appContext, name, assets, models));
    } catch (IOException | IllegalStateException | LinkageError unavailable) {
      return;
    }
    synchronized (SHARED_SPEECH_LOCK) {
      if (current.getAsBoolean()) {
        if (sharedSpeech == null) sharedSpeech = started;
        variables.put(SPEECH_SOCKET, sharedSpeech.name());
        if (sharedSpeech == started) return;
      }
    }
    started.host().stop();
  }

  /**
   * Synchronizes the resident agent supervisor whenever Direct-Key (BYOK) LLM or voice configuration
   * changes inside {@link AlphaDirectConfigStore}.
   */
  public static void onDirectConfigChanged(Context context) {
    onAiPreferenceChanged(context);
  }

  /**
   * Synchronizes {@code AlphaLocalModelManager} and hot-notifies a running resident agent when
   * {@code alpha.llmMode}, {@code alpha.aiMode}, {@code alpha.localModel}, or BYOK config changes,
   * restarting when transitioning between local/BYOK/Cloud supervision or rotating BYOK credentials.
   */
  public static void onAiPreferenceChanged(Context context) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    synchronized (AI_MODE_LOCK) {
      AlphaLocalModelManager manager = AlphaLocalModelManager.shared(appContext);
      String resolvedMode = resolvedLlmMode(appContext);
      String prefModel = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_LOCAL_MODEL);
      String resolvedModel = prefModel != null && AlphaLocalLlmCatalog.byId(prefModel.trim()) != null
        ? prefModel.trim()
        : manager.activeModelId();
      if (!resolvedMode.equals(manager.mode()) || !Objects.equals(resolvedModel, manager.activeModelId())) {
        try {
          manager.setMode(resolvedMode, resolvedModel);
        } catch (Exception ignored) {
        }
      }
      if (!isForegroundUser(appContext)) {
        cancelPendingStartModeSyncLocked();
        stopForNonForegroundUser(appContext);
        return;
      }
      manager.fetchSelectedWhenLocal();
      if ("local".equals(resolvedMode)) {
        try {
          AlphaLocalInferenceHost.shared(appContext).start();
        } catch (IOException | RuntimeException ignored) {
        }
      }
      AlphaLocalAgentRunner localRunner = AlphaLocalAgentRunner.shared(appContext);
      if (shouldUseLocalRunner(appContext)) {
        cancelPendingStartModeSyncLocked();
        AlphaDirectConfigStore.LlmConfig activeDirectLlm = isOwnKeyLlmMode(appContext)
          ? AlphaDirectConfigStore.loadActiveLlm(appContext)
          : null;
        AlphaDirectConfigStore.VoiceConfig activeDirectVoice = AlphaDirectConfigStore.loadActiveVoice(appContext);
        String desiredLaunchMode = activeDirectLlm != null ? "own-key" : "local";
        long desiredDirectVersion = activeDirectLlm != null ? activeDirectLlm.version() : 0L;
        long desiredVoiceUpdatedAtMs = activeDirectVoice != null ? activeDirectVoice.updatedAtMs() : 0L;
        boolean launchConfigChanged = !desiredLaunchMode.equals(localRunner.activeLaunchMode())
          || desiredDirectVersion != localRunner.activeDirectLlmVersion()
          || desiredVoiceUpdatedAtMs != localRunner.activeDirectVoiceUpdatedAtMs();
        if (localRunner.isRunning() && !launchConfigChanged) {
          notifyRunningAgentModeAsync(resolvedMode, resolvedModel);
        } else {
          launchLocalRunner(appContext, localRunner.isActive());
        }
        AgentService.stop(appContext);
        return;
      }
      if (localRunner.isActive()) {
        cancelPendingStartModeSyncLocked();
        localRunner.stop();
        if (hasCloudCredentials(appContext)) {
          try {
            AgentService.start(appContext);
          } catch (IllegalStateException ignored) {
          }
        }
        return;
      }
      String state = AgentService.status(appContext).optString("state");
      if ("running".equals(state)) {
        cancelPendingStartModeSyncLocked();
        notifyRunningAgentModeAsync(resolvedMode, resolvedModel);
      } else if ("starting".equals(state)) {
        scheduleStartModeSyncLocked(appContext);
      } else if (shouldStartCloudAgentOnPreferenceChange(state, hasCloudCredentials(appContext))) {
        cancelPendingStartModeSyncLocked();
        AlphaControlRuntimeBridge.attach(appContext);
        try {
          AgentService.start(appContext);
        } catch (IllegalStateException ignored) {
        }
      }
    }
  }

  static boolean shouldStartCloudAgentOnPreferenceChange(String state, boolean hasCloudCredentials) {
    if (!hasCloudCredentials) return false;
    String normalized = state == null ? "" : state.trim().toLowerCase(java.util.Locale.ROOT);
    return normalized.isEmpty() || "stopped".equals(normalized) || "failed".equals(normalized);
  }

  /**
   * Synchronizes the resident agent after a Cloud credential custody change in {@link AlphaApplication}.
   * Starts a stopped or failed Cloud agent when fresh credentials are announced and local runner is inactive.
   */
  public static void onCloudCredentialNotice(Context context, boolean announced) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    if (shouldUseLocalRunner(appContext)) {
      AgentService.stop(appContext);
      return;
    }
    AlphaLocalAgentRunner.shared(appContext).stop();
    if (announced && isForegroundUser(appContext) && hasCloudCredentials(appContext)) {
      String state = AgentService.status(appContext).optString("state");
      if (shouldStartCloudAgentOnPreferenceChange(state, true)) {
        AlphaControlRuntimeBridge.attach(appContext);
        try {
          AgentService.start(appContext);
          return;
        } catch (IllegalStateException ignored) {
        }
      }
    }
    AgentService.credentialChanged(appContext);
  }

  /**
   * Synchronizes the resident agent when headless {@link AlphaCoreSignInHost} settles a Cloud sign-in
   * or sign-out so Cloud sessions recover cleanly after updates or mode switches without a reboot.
   */
  public static void onCloudSignInSettled(Context context, String verdict) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    String normalized = verdict == null ? "" : verdict.trim().toLowerCase(java.util.Locale.ROOT);
    if ("signed-out".equals(normalized)) {
      if (!shouldUseLocalRunner(appContext)) {
        markOwnerStopped(appContext);
        AgentService.credentialChanged(appContext);
      }
      return;
    }
    if ("signed-in-as".equals(normalized) || (normalized.isEmpty() && hasCloudCredentials(appContext))) {
      clearOwnerStopped(appContext);
      onCloudCredentialNotice(appContext, true);
    }
  }

  private static String resolvedLocalModel(Context appContext) {
    AlphaLocalModelManager manager = AlphaLocalModelManager.shared(appContext);
    String prefModel = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_LOCAL_MODEL);
    return prefModel != null && AlphaLocalLlmCatalog.byId(prefModel.trim()) != null
      ? prefModel.trim()
      : manager.activeModelId();
  }

  private static void cancelPendingStartModeSyncLocked() {
    closeQuietly(pendingStartModeSync);
    pendingStartModeSync = null;
  }

  private static void scheduleStartModeSyncLocked(Context appContext) {
    cancelPendingStartModeSyncLocked();
    pendingStartModeSync = AgentService.onReady(() -> {
      synchronized (AI_MODE_LOCK) {
        cancelPendingStartModeSyncLocked();
      }
      if (!shouldUseLocalRunner(appContext)) {
        notifyRunningAgentModeAsync(resolvedLlmMode(appContext), resolvedLocalModel(appContext));
      }
    });
    if ("running".equals(AgentService.status(appContext).optString("state"))) {
      cancelPendingStartModeSyncLocked();
      notifyRunningAgentModeAsync(resolvedLlmMode(appContext), resolvedLocalModel(appContext));
    }
  }

  private static void notifyRunningAgentModeAsync(String mode, String modelId) {
    MODE_SYNC_EXECUTOR.execute(() -> {
      AgentChannel channel = AgentService.channel();
      if (channel.policy().servingEpoch() <= 0L) return;
      try {
        JSONObject payload = new JSONObject().put("mode", mode);
        if (modelId != null && !modelId.isBlank()) {
          payload.put("modelId", modelId);
        }
        byte[] body = payload.toString().getBytes(StandardCharsets.UTF_8);
        String id = "llm-mode-" + UUID.randomUUID();
        channel.ask(
          CallerKind.RENDERER,
          "alpha-llm-mode-sync",
          id,
          "POST",
          LOCAL_LLM_MODE_PATH,
          false,
          body,
          Map.of(),
          new AgentChannel.Listener() {
            @Override public void head(String callId, long index, int status, Map<String, String> headers) {}
            @Override public void chunk(String callId, long index, byte[] bytes) {}
            @Override public void event(String callId, long index, JSONObject event) {}
            @Override public void settled(String callId, Outcome outcome, byte[] bytes) {}
          }
        );
      } catch (JSONException | RuntimeException ignored) {
      }
    });
  }

  /**
   * Releases local LLM and resident speech weights before a heavy external workload such as AVF
   * Linux Terminal, on the caller's thread, answering whether local LLM weights were resident.
   */
  public static boolean evictLocalMemory(Context context, String reason) {
    if (context == null) return false;
    Context appContext = context.getApplicationContext();
    String label = (reason == null || reason.isBlank()) ? "external_workload" : reason.trim();
    boolean evicted = AlphaLocalModelManager.shared(appContext).evictForWorkload(label);
    SpeechHost active = residentSpeech();
    if (active != null) active.host().release(label);
    return evicted;
  }

  /** Releases resident speech contexts off the calling thread after the local model was trimmed. */
  static void releaseSpeechForMemoryPressure(String reason) {
    SpeechHost active = residentSpeech();
    if (active != null) {
      Thread worker = new Thread(() -> active.host().release(reason), "AlphaResidentSpeechTrim");
      worker.setDaemon(true);
      worker.start();
    }
  }

  private static SpeechHost residentSpeech() {
    synchronized (SHARED_SPEECH_LOCK) {
      return sharedSpeech;
    }
  }

  static boolean localSpeechHostReady() {
    synchronized (SHARED_SPEECH_LOCK) {
      return sharedSpeech != null;
    }
  }

  private static void teardownLocalRuntime(Context context) {
    Context appContext = context.getApplicationContext();
    AlphaLinuxLoopbackBridge.stopIfRunning();
    AlphaSignalBridge.stopIfRunning();
    AlphaContactsBridge.stopIfRunning();
    AlphaControlRuntimeBridge.detach();
    AlphaLocalAgentRunner.shared(appContext).stop();
    SpeechHost stopped;
    synchronized (SHARED_SPEECH_LOCK) {
      stopped = sharedSpeech;
      sharedSpeech = null;
    }
    AlphaLocalInferenceHost.shared(appContext).stop();
    if (stopped != null) {
      Thread worker = new Thread(stopped.host()::stop, "AlphaResidentSpeechStop");
      worker.setDaemon(true);
      worker.start();
    }
  }

  @Override public void onDestroy() {
    synchronized (AI_MODE_LOCK) {
      cancelPendingStartModeSyncLocked();
    }
    if (!AlphaLocalAgentRunner.shared(this).isActive()) {
      teardownLocalRuntime(this);
    }
    super.onDestroy();
  }

  /** The consent the owner's Settings last gave, in place of the host file's; none until Settings first read the owner's choice. */
  @Override protected AgentConfig.GoogleConsent googleConsent() { return kept(this); }

  /**
   * The phone's Messages, read for a reviewed recap's window while the resident keeps confirming its grant: here where Alpha holds
   * the SMS role, as the one app does, and otherwise from the suite's Messages app that holds it. An ended read answers nothing.
   */
  @Override protected ScheduledMessagesTransport.Reader scheduledMessagesReader() {
    Context context = getApplicationContext();
    return (window, current, canceled) -> {
      CancellationSignal cancel = new CancellationSignal();
      canceled.thenRun(cancel::cancel);
      if (!holdsSmsRole(context)) {
        return AlphaScheduledMessagesReader.read(context, new ScheduledMessagesWire.Window(window.startAt(), window.endAt()), current, cancel)
          .thenApply(AlphaAgentService::fromSuite);
      }
      return CompletableFuture.supplyAsync(() -> readMessages(context, window, current, cancel), MESSAGES_READS);
    };
  }

  /** Whether this app holds the SMS role, asked of the role itself: the default SMS package reads null while Android cannot repair an SMS app-op. */
  private static boolean holdsSmsRole(Context context) {
    RoleManager roles = context.getSystemService(RoleManager.class);
    return roles != null && roles.isRoleHeld(RoleManager.ROLE_SMS);
  }

  private static ScheduledMessagesTransport.Result fromSuite(ScheduledMessagesWire.Result result) {
    if (!(result instanceof ScheduledMessagesWire.Read read)) return ScheduledMessagesTransport.Unavailable.INSTANCE;
    List<ScheduledMessagesTransport.Text> texts = new ArrayList<>(read.texts().size());
    for (ScheduledMessagesWire.Text text : read.texts()) {
      texts.add(new ScheduledMessagesTransport.Text(ScheduledMessagesTransport.Kind.valueOf(text.kind()),
        ScheduledMessagesTransport.Direction.valueOf(text.direction()), text.date(), text.body()));
    }
    return new ScheduledMessagesTransport.Read(texts, read.partial());
  }

  private static ScheduledMessagesTransport.Result readMessages(Context context, ScheduledMessagesTransport.Window window,
      BooleanSupplier current, CancellationSignal cancel) {
    ScheduledMessageReader.Result read;
    try {
      read = ScheduledMessageReader.read(context, new ScheduledMessageReader.Window(window.startAt(), window.endAt()), current, cancel);
    } catch (IllegalArgumentException | OperationCanceledException refused) {
      return ScheduledMessagesTransport.Unavailable.INSTANCE;
    }
    if (!(read instanceof ScheduledMessageReader.Snapshot snapshot)) return ScheduledMessagesTransport.Unavailable.INSTANCE;
    List<ScheduledMessagesTransport.Text> texts = new ArrayList<>(snapshot.texts().size());
    for (ScheduledMessageReader.Text text : snapshot.texts()) {
      texts.add(new ScheduledMessagesTransport.Text(ScheduledMessagesTransport.Kind.valueOf(text.kind().name()),
        ScheduledMessagesTransport.Direction.valueOf(text.direction().name()), text.date(), text.body()));
    }
    return new ScheduledMessagesTransport.Read(texts, snapshot.partial());
  }

  /**
   * Keeps {@code consent} for every launch from now on, restarting an agent that runs or is starting with another. Whether it is kept:
   * where it cannot be saved, or a running agent cannot be restarted with it, what was kept before stays, so the agent and Settings agree.
   */
  public static boolean keep(Context context, AgentConfig.GoogleConsent consent) {
    synchronized (CONSENT_LOCK) {
      AgentConfig.GoogleConsent before = kept(context);
      if (Objects.equals(consent, before)) return true;
      if (!save(context, consent)) return false;
      String state = status(context).optString("state");
      if (!state.equals("running") && !state.equals("starting")) return true;
      try { restartAgent(context); return true; }
      catch (IllegalStateException refused) { save(context, before); return false; }
    }
  }

  /** Saves {@code consent}, or forgets the one saved where it is null. */
  private static boolean save(Context context, AgentConfig.GoogleConsent consent) {
    SharedPreferences.Editor edit = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit();
    if (consent == null) edit.remove(GMAIL).remove(CALENDAR);
    else edit.putBoolean(GMAIL, consent.gmailChanges()).putBoolean(CALENDAR, consent.calendarEdits());
    return edit.commit();
  }

  public static AgentConfig.GoogleConsent kept(Context context) {
    synchronized (CONSENT_LOCK) {
      SharedPreferences store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
      if (!store.contains(GMAIL) || !store.contains(CALENDAR)) return null;
      return new AgentConfig.GoogleConsent(store.getBoolean(GMAIL, false), store.getBoolean(CALENDAR, false));
    }
  }

  private static void closeQuietly(AutoCloseable closeable) {
    if (closeable == null) return;
    try {
      closeable.close();
    } catch (Exception ignored) {
    }
  }
}
