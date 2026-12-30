// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/app/platform/adoption.md, "The archived store is brought in only for the account that owns it"; spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail, Calendar and Drive exactly as the phone last read or saved, allowed none once it could not read them, and Alpha says nothing of it before the first answer"; spec/app/workflows/recap.md, "Story: Let a recap read my Phone Messages"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.contacts.AlphaContactsBridge;
import ai.alphacompute.alphaphone.passwords.AlphaPasswordsBridge;
import ai.alphacompute.alphaphone.ipc.AlphaAgentBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.linux.AlphaLinuxLoopbackBridge;
import ai.alphacompute.alphaphone.overlay.AlphaControlRuntimeBridge;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.alphaphone.signal.AlphaSignalBridge;
import ai.alphacompute.alphaphone.signal.SignalDeviceSync;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaScheduledMessagesReader;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.ipc.HostedInference;
import ai.alphacompute.ipc.ScheduledMessagesWire;
import ai.alphacompute.localllm.AlphaLocalInferenceHost;
import ai.alphacompute.localllm.AlphaLocalLlmCatalog;
import ai.alphacompute.localllm.AlphaLocalModelManager;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentConfig;
import ai.eliza.os.agent.AgentCredentials;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.ChannelPolicy.CallerKind;
import ai.eliza.os.agent.ChannelPolicy.FailCode;
import ai.eliza.os.agent.ChannelPolicy.Outcome;
import ai.eliza.os.agent.ChannelPolicy.OutcomeKind;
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
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.UnaryOperator;
import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

public final class AlphaAgentService extends AgentService {
  private static final String TAG = "AlphaAgentService";
  private static final String STORE = "alpha-agent";
  private static final String LIFECYCLE_PREFS = "alpha_agent_lifecycle";
  private static final String KEY_OWNER_STOPPED = "owner_stopped";
  private static final String STOPPED_SCOPE = "stopped_scope";
  private static final String STOPPED_GENERATION = "stopped_generation";
  static final long AUTO_START_DEBOUNCE_MS = 3_000L;
  private static volatile Boolean ownerStop;
  private static final AtomicLong LAST_AUTO_START_ATTEMPT_MS = new AtomicLong(0L);
  private static final String GMAIL = "google-gmail-changes";
  private static final String CALENDAR = "google-calendar-edits";
  private static final String DRIVE = "google-drive-changes";
  private static final String GOOGLE_OWNER = "google-consent-owner";
  private static final String GOOGLE_GENERATION = "google-consent-generation";

  private static final String SPEECH_SOCKET = "ALPHA_LOCAL_SPEECH_SOCKET";
  private static final String LOCAL_LLM_SOCKET = "ALPHA_LOCAL_LLM_SOCKET";
  private static final String AI_MODE_ENV = "ALPHA_AI_MODE";
  private static final String LLM_MODE_ENV = "ALPHA_LLM_MODE";
  private static final String VOICE_MODE_ENV = "ALPHA_VOICE_MODE";
  private static final String LOCAL_MODEL_ENV = "ALPHA_LOCAL_MODEL";
  private static final String LOCAL_LLM_MODE_PATH = "/api/alpha/local-llm/mode";
  private static volatile AlphaAgentCredentials.Owner stoppedOwner;
  private static volatile long unavailableProviderEpoch;
  private static volatile boolean editingDirectLlm;
  // Guarded by the resident channel policy. Sequence numbers never repeat on a channel.
  private static final java.util.Set<Long> turnRequests = new java.util.HashSet<>();
  private static final Object AI_MODE_LOCK = new Object();
  private static final Object SHARED_SPEECH_LOCK = new Object();
  private static final ExecutorService MODE_SYNC_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaLlmModeSync");
    thread.setDaemon(true);
    return thread;
  });
  private static final AlphaInferenceSync INFERENCE =
    new AlphaInferenceSync(MODE_SYNC_EXECUTOR, AlphaLocalAgentRunner::notifyObservers);
  private static final ExecutorService MESSAGES_READS = Executors.newSingleThreadExecutor(task -> {
    Thread thread = new Thread(task, "AlphaScheduledMessages");
    thread.setDaemon(true);
    return thread;
  });
  private static SpeechHost sharedSpeech;
  private static long speechGeneration;
  private static AutoCloseable pendingStartModeSync;
  private static long startModeSyncRevision;

  private record SpeechHost(String name, InferenceHost host, AlphaAgentCredentials.Owner owner, File models) {}

  private AgentCredentials.Account launchAccount() {
    try {
      AgentCredentials.Active active = credentials().current();
      return active == null ? null : active.account();
    } catch (Exception unavailable) {
      return null;
    }
  }

  /** Resolves the persisted LLM mode ({@code local}, {@code cloud}, or {@code own-key}) with {@code alpha.aiMode} fallback. */
  public static String resolvedLlmMode(Context context) {
    if (context == null) return "cloud";
    Context appContext = context.getApplicationContext();
    String llmPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_LLM_MODE);
    if (llmPref != null && AlphaLocalModelManager.VALID_MODES.contains(llmPref.trim())) {
      return llmPref.trim();
    }
    String fallbackPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_AI_MODE);
    if (fallbackPref != null && AlphaLocalModelManager.VALID_MODES.contains(fallbackPref.trim())) {
      return fallbackPref.trim();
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

  /** True when the owner selected on-device Local Voice mode ({@code alpha.voiceMode}, falling back to {@code alpha.aiMode}). */
  public static boolean isLocalVoiceMode(Context context) {
    if (context == null) return false;
    Context appContext = context.getApplicationContext();
    String voicePref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_VOICE_MODE);
    if (voicePref != null) {
      String trimmed = voicePref.trim();
      if ("local".equals(trimmed)) return true;
      if ("cloud".equals(trimmed)) return false;
    }
    String fallbackPref = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_AI_MODE);
    return fallbackPref != null && "local".equals(fallbackPref.trim());
  }

  /** Alias for {@link #isLocalLlmMode(Context)}. */
  public static boolean isLocalAiMode(Context context) {
    return isLocalLlmMode(context);
  }

  /** True when a non-expired Eliza Cloud device credential is held in custody. */
  public static boolean hasCloudCredentials(Context context) {
    if (context == null || !AlphaApplication.credentialsReady(context)) return false;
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

  // spec/app/account/provider.md, "The owner's own key is selected only while a text key is saved"
  private record TextSelection(String mode, AlphaDirectConfigStore.LlmConfig direct) {
    boolean missingKey() {
      return "own-key".equals(mode) && direct == null;
    }

    boolean usesLocalRunner(Context context) {
      return direct != null || ("local".equals(mode) && !hasCloudCredentials(context));
    }
  }

  private static TextSelection textSelection(Context context) {
    String mode = resolvedLlmMode(context);
    return new TextSelection(mode, "own-key".equals(mode) ? AlphaDirectConfigStore.loadActiveLlm(context) : null);
  }

  /**
   * True when {@link AlphaLocalAgentRunner} should supervise Node 26: either Direct-Key (BYOK)
   * mode with a saved provider key (works both signed out and signed in via stdin credential frame)
   * or on-device Local LLM mode without Cloud credentials. When signed in on Cloud or Local mode,
   * {@link AgentService} stays resident and hot-switches LLM routing per turn with zero restart.
   */
  public static boolean shouldUseLocalRunner(Context context) {
    return textSelection(context).usesLocalRunner(context);
  }

  /** Resident agent status across both zero-cloud local runner and Cloud {@link AgentService}. */
  public static JSONObject status(Context context) {
    if (context == null) return AgentService.status(null);
    if (!AlphaApplication.credentialsReady(context)) {
      return failedStatus("credential", "Credential storage is unavailable. Unlock the phone. Alpha will retry automatically.");
    }
    Context appContext = context.getApplicationContext();
    TextSelection selected = textSelection(appContext);
    if (selected.missingKey()) {
      return failedStatus("config", "Your AI provider key is unavailable. Unlock the phone or check your key in Settings.");
    }
    AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(appContext);
    if (selected.direct() != null && runner.isRunning() && !runner.matchesDirect(selected.direct())) {
      return failedStatus("config", "Your AI provider key changed. Restart Alpha to use the new key.");
    }
    if (runner.isActive() || selected.usesLocalRunner(appContext)) {
      return runner.statusJson();
    }
    return AgentService.status(appContext);
  }

  private static JSONObject failedStatus(String failure, String detail) {
    try {
      return new JSONObject().put("available", true).put("state", "failed").put("epoch", 0)
          .put("requestBodyLimit", AgentService.REQUEST_BODY_LIMIT).put("failure", failure).put("error", detail);
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  public record Session(long epoch, String ownerScope) {}

  private record SignalLaunch(Session session, BooleanSupplier current) {}
  private static final AtomicReference<SignalLaunch> signalLaunch = new AtomicReference<>();

  public static Session servingSession(Context context) {
    long epoch = AgentService.channel().policy().servingEpoch();
    if (epoch <= 0L || !isUnlockedForegroundUser(context)) return null;
    var local = AlphaLocalAgentRunner.shared(context);
    if (epoch == unavailableProviderEpoch) return null;
    var direct = AlphaLocalAgentRunner.directLaunch(epoch);
    if (direct != null && !direct.currentDirect(epoch)) return null;
    var owner = local.isActive() ? local.servingOwner(epoch) : AlphaAgentCredentials.cloudOwner(epoch);
    if (owner == null || owner.equals(stoppedOwner) || !owner.equals(AlphaAgentCredentials.owner(context))
        || AgentService.channel().policy().servingEpoch() != epoch) return null;
    return new Session(epoch, owner.scope());
  }

  static void noteTextLaunch(long epoch, String mode) {
    INFERENCE.confirmMode(epoch, mode);
  }

  // spec/app/assistant/reply.md, "Story: Understand why a reply did not finish"
  /** Capture before dispatch, outside the policy lock. A preference alone never proves local inference. */
  public static BooleanSupplier localInferenceForTurn(Context context, AgentChannel channel, long epoch) {
    if (context == null || channel != AgentService.channel()) return null;
    long revision = INFERENCE.localRevision(epoch);
    if (revision < 0) return null;
    var session = localSession(context, epoch, revision);
    return session == null ? null : () -> session.equals(localSession(context, epoch, revision));
  }

  private static Session localSession(Context context, long epoch, long revision) {
    try {
      var session = servingSession(context);
      return session != null && session.epoch() == epoch && isLocalLlmMode(context)
          && INFERENCE.localRevision(epoch) == revision ? session : null;
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  // spec/app/assistant/context.md, "Story: Know when my words leave the phone"
  public static String inferenceDisclosure(Context context) {
    if (context == null) return null;
    HostedInference provider = servingProvider(context, servingSession(context));
    return provider == null ? null : provider.label;
  }

  private static HostedInference servingProvider(Context context, Session session) {
    if (session == null || INFERENCE.pending(session.epoch())) return null;
    var runner = AlphaLocalAgentRunner.shared(context);
    HostedInference provider;
    if (runner.isActive()) {
      if (!runner.isRunning() || !"own-key".equals(runner.activeLaunchMode())) return null;
      provider = directProvider(AlphaDirectConfigStore.loadActiveLlm(context), runner.activeDirectLlmVersion());
    } else {
      provider = "cloud".equals(resolvedLlmMode(context)) && hasCloudCredentials(context)
          ? HostedInference.CLOUD : null;
    }
    return provider != null && session.equals(servingSession(context)) && !INFERENCE.pending(session.epoch())
        ? provider : null;
  }

  static HostedInference directProvider(AlphaDirectConfigStore.LlmConfig config, long activeVersion) {
    if (config == null || !config.isUsable() || config.version() != activeVersion) return null;
    String base = AlphaDirectConfigStore.normalizeHttpsBaseUrl(config.baseUrl());
    if (base == null) return null;
    return switch (java.net.URI.create(base).getHost().toLowerCase(Locale.ROOT)) {
      case "api.cerebras.ai" -> HostedInference.CEREBRAS;
      case "api.openai.com" -> HostedInference.OPENAI;
      case "openrouter.ai" -> HostedInference.OPENROUTER;
      case "api.anthropic.com" -> HostedInference.ANTHROPIC;
      default -> HostedInference.CUSTOM;
    };
  }

  private record CalendarChange(Session session, long revision) {}
  private static final java.util.concurrent.ConcurrentMap<String, CalendarChange> calendarChanges =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** Wakes only the matching chat client's transcript reader, without exposing any event or message. */
  public static void calendarReplyReady(String client, Session session) {
    calendarChanges.compute(client, (key, previous) -> new CalendarChange(session,
        previous == null ? 1L : previous.revision() + 1L));
    AlphaLocalAgentRunner.notifyObservers();
  }

  static void describeCalendarChange(JSONObject result, Session serving, String client) {
    result.remove("calendarCompletionRevision");
    if (client == null || serving == null) return;
    var change = calendarChanges.get(client);
    if (change == null || !serving.equals(change.session())) return;
    try {
      result.put("calendarCompletionRevision", change.revision());
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  // spec/app/platform/index.md, "Story: Talk to the resident agent"
  private static final java.util.Set<String> SIGN_IN_HINT_APPS = java.util.Set.of(
      "ai.alphacompute.native.files", "ai.alphacompute.native.inbox", "ai.alphacompute.native.signal",
      "ai.alphacompute.native.slack", "ai.alphacompute.native.telegram", "ai.alphacompute.native.wallet",
      "ai.alphacompute.native.workflows");

  static void describeSignIn(JSONObject status, String caller, BooleanSupplier signedOut) {
    status.remove("signInRequired");
    if (caller == null || !SIGN_IN_HINT_APPS.contains(caller) || !Boolean.TRUE.equals(status.opt("available"))
        || status.has("ownerScope")) return;
    boolean stopped = "stopped".equals(status.opt("state")) && !status.has("failure");
    boolean credential = "failed".equals(status.opt("state")) && "credential".equals(status.opt("failure"));
    if (!stopped && !credential) return;
    try {
      if (signedOut.getAsBoolean()) status.put("signInRequired", true);
    } catch (JSONException | RuntimeException unavailable) {
      // A missing or unreadable store cannot establish that the owner signed out.
    }
  }

  public static JSONObject suiteStatus(Context context) {
    return suiteStatus(context, null);
  }

  public static JSONObject suiteStatus(Context context, String verifiedPackage) {
    JSONObject result = status(context);
    result.remove("alertOwnerScope");
    if (isUnlockedForegroundUser(context)) {
      var owner = AlphaAgentCredentials.owner(context);
      if (owner != null) {
        try {
          result.put("alertOwnerScope", owner.scope());
        } catch (JSONException impossible) {
          throw new IllegalStateException(impossible);
        }
      }
    }
    Session serving = "running".equals(result.optString("state")) ? servingSession(context) : null;
    SignalLaunch bridge = signalLaunch.get();
    Session loopback = bridge != null && serving != null && serving.equals(bridge.session())
        && bridge.current().getAsBoolean() ? bridge.session() : null;
    describeSuiteSession(result, serving, loopback, servingProvider(context, serving));
    result.remove("calendarDeviceOnly");
    if ("ai.alphacompute.native.calendar".equals(verifiedPackage) && serving != null
        && serving.ownerScope().equals(result.opt("ownerScope"))) {
      var visit = AlphaAgentCredentials.preferenceVisit(context);
      if (visit != null && "".equals(visit.credential()) && visit.scope().equals(serving.ownerScope())
          && serving.equals(servingSession(context))) {
        try {
          result.put("calendarDeviceOnly", true);
        } catch (JSONException impossible) {
          throw new IllegalStateException(impossible);
        }
      }
    }
    describeSignIn(result, verifiedPackage, () -> AlphaIpcContract.isInteractiveAndUnlocked(context)
        && !held(context) && "cloud".equals(resolvedLlmMode(context)) && !pausedForUpdate()
        && DeviceCustody.deviceOnly(context, BuildConfig.CLOUD_API_ORIGIN));
    result.remove("agentStartReview");
    if ("ai.alphacompute.os.settings".equals(verifiedPackage)) {
      try {
        result.put("agentStartReview", settingsStartReview(context, result));
      } catch (JSONException impossible) {
        throw new IllegalStateException(impossible);
      }
    }
    AlphaAssistantDraftVisit.describe(result, context, serving, verifiedPackage);
    describeCalendarChange(result, serving, verifiedPackage);
    return result;
  }

  public static final String SIGNAL_CHATS_PATH = "/api/signal/account/chats";
  public static final String SIGNAL_SYNC_PATH = "/api/signal/account/sync";
  public static final String SIGNAL_SIGN_OUT_PATH = "/api/signal/account/sign-out";
  public static final String SIGNAL_UNLINK_UNCONFIRMED_JSON = "{\"code\":\"SIGNAL_UNLINK_UNCONFIRMED\",\"message\":"
      + "\"Signal could not confirm removing this device's link. Check linked devices on your primary phone.\"}";

  public static String decodedSignalRoute(String path) {
    String route = AlphaSuitePolicy.normalizePath(path);
    if (route == null) return null;
    for (int i = 0; i < 3 && route.indexOf('%') >= 0; i++) route = android.net.Uri.decode(route);
    return route.endsWith("/") ? route.substring(0, route.length() - 1) : route;
  }

  public static boolean isSignalChatsRoute(String method, String path) {
    return "GET".equals(method) && path != null
        && (path.equals(SIGNAL_CHATS_PATH) || path.startsWith(SIGNAL_CHATS_PATH + "?"));
  }

  public static boolean isSignalSyncRoute(String method, String path) {
    return "POST".equals(method) && SIGNAL_SYNC_PATH.equals(decodedSignalRoute(path));
  }

  public static boolean isSignalSignOutRoute(String method, String path) {
    return "POST".equals(method) && SIGNAL_SIGN_OUT_PATH.equals(decodedSignalRoute(path));
  }

  public static boolean isUnconfirmedSignalWipe(long status, BooleanSupplier receipt) {
    return receipt != null && status >= 200 && status < 300 && !receipt.getAsBoolean();
  }

  public static UnaryOperator<byte[]> prepareSignalChatList(Session serving) {
    SignalLaunch launch = signalLaunch.get();
    if (launch == null || !launch.session().equals(serving)) return null;
    return AlphaSignalBridge.prepareNativeChatList(launch.current());
  }

  public static SignalDeviceSync.Request prepareSignalSync(Session serving) {
    SignalLaunch launch = signalLaunch.get();
    if (launch == null) return null;
    if (!launch.session().equals(serving)) return active -> SignalDeviceSync.Result.STALE;
    var request = AlphaSignalBridge.prepareSync(launch.current());
    return active -> request.dispatch(() -> signalLaunch.get() == launch && active.getAsBoolean());
  }

  /** Only the launched Android provider needs a local wipe receipt. Remote providers own their own result. */
  public static BooleanSupplier signalWipeReceipt(Session serving) {
    SignalLaunch launch = signalLaunch.get();
    if (launch == null || !launch.session().equals(serving)) return null;
    BooleanSupplier wiped = AlphaSignalBridge.observeWipe();
    return () -> signalLaunch.get() == launch && launch.current().getAsBoolean() && wiped.getAsBoolean();
  }

  static void describeSuiteSession(JSONObject result, Session serving, Session loopback, HostedInference provider) {
    result.remove("ownerScope");
    result.remove("signalBackend");
    result.remove("inferenceProvider");
    if (serving == null || !"running".equals(result.optString("state"))
        || serving.epoch() <= 0 || serving.epoch() != result.optLong("epoch")) return;
    try {
      result.put("ownerScope", serving.ownerScope());
      if (provider != null) result.put("inferenceProvider", provider.id);
      if (serving.equals(loopback)) result.put("signalBackend", "android-loopback");
    } catch (JSONException impossible) {
      throw new IllegalStateException(impossible);
    }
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
   * A resident requires unlocked credential storage and, on Android 12+, the foreground user.
   */
  public static boolean isUnlockedForegroundUser(Context context) {
    if (context == null) return false;
    try {
      UserManager users = context.getSystemService(UserManager.class);
      return users != null && users.isUserUnlocked()
          && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || users.isUserForeground());
    } catch (RuntimeException unavailable) {
      return false;
    }
  }

  // spec/app/account/index.md, "Story: Reopen Alpha"
  private static boolean launcherHeld(Context context) {
    return launcherHeld(context, null);
  }

  private static boolean launcherHeld(Context context, LauncherLifecycle releasing) {
    synchronized (AI_MODE_LOCK) {
      try {
        return LauncherLifecycle.pending(context) != null || (launcherChange != null && launcherChange != releasing);
      } catch (RuntimeException unavailable) {
        return true;
      }
    }
  }

  private static boolean held(Context context) {
    if (launcherHeld(context) || settingsSignOutHeld(context)) return true;
    return !AlphaApplication.credentialsReady(context) || isOwnerStopped(context) || AlphaRecordsRecovery.pending(context);
  }

  // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
  record SettingsSignOut(AlphaAgentCredentials.Owner owner, String credential, boolean resume,
                         CompletableFuture<Void> drained) {}
  private static volatile SettingsSignOut signingOut;

  private static boolean settingsSignOutHeld(Context context) {
    if (signingOut == null) return false;
    synchronized (AI_MODE_LOCK) {
      if (signingOut == null) return false;
      var current = AlphaAgentCredentials.preferenceVisit(context);
      if (current == null || (current.scope().equals(signingOut.owner().scope())
          && current.credential().equals(signingOut.credential()))) return true;
      signingOut = null;
      return false;
    }
  }

  public static boolean settingsCredentialCurrent(Context context, String credential) {
    return credential != null && !credential.isBlank() && AlphaIpcContract.isInteractiveAndUnlocked(context)
        && AlphaAgentCredentials.owner(context, credential) != null;
  }

  static SettingsSignOut beginSettingsSignOut(Context context, String credential) {
    synchronized (AI_MODE_LOCK) {
      if (launcherHeld(context) || !settingsCredentialCurrent(context, credential) || settingsSignOutHeld(context)) return null;
      var owner = AlphaAgentCredentials.owner(context, credential);
      if (owner == null) return null;
      var local = AlphaLocalAgentRunner.shared(context);
      String localState = local.statusJson().optString("state");
      String cloudState = AgentService.status(context).optString("state");
      boolean active = "running".equals(localState) || "starting".equals(localState)
          || "running".equals(cloudState) || "starting".equals(cloudState);
      var hold = new SettingsSignOut(owner, credential, active && !isOwnerStopped(context), new CompletableFuture<>());
      signingOut = hold;
      sealSettingsWhenIdle();
      return hold;
    }
  }

  /** Seal admission at the first quiet point. In-flight reads may submit their completion before then. */
  private static void sealSettingsWhenIdle() {
    var hold = signingOut;
    if (hold == null || hold.drained().isDone()) return;
    var policy = AgentService.channel().policy();
    synchronized (policy) {
      if (signingOut == hold && policy.pending().stream().noneMatch(call -> turnRequests.contains(call.seq()))) {
        hold.drained().complete(null);
      }
    }
  }

  private static boolean reviewedSettingsOwner(Context context, SettingsSignOut hold) {
    return signingOut == hold && AlphaIpcContract.isInteractiveAndUnlocked(context)
        && hold.owner().equals(AlphaAgentCredentials.owner(context, hold.credential()));
  }

  private static boolean stopAfterTurns(Context context, SettingsSignOut hold, long deadline) {
    synchronized (AI_MODE_LOCK) {
      if (!reviewedSettingsOwner(context, hold)) return false;
      var local = AlphaLocalAgentRunner.shared(context);
      String cloudState = AgentService.status(context).optString("state");
      if (deadline - System.nanoTime() <= 0L) return false;
      cancelPendingStartModeSyncLocked();
      if (!local.idleForSignOut() || "running".equals(cloudState) || "starting".equals(cloudState)) stopRuntime(context);
      else if (!"stopped".equals(cloudState)) AgentService.stop(context);
      return true;
    }
  }

  static boolean settingsSupervisorsStopped(Context context) {
    return AlphaLocalAgentRunner.shared(context).idleForSignOut()
        && "stopped".equals(AgentService.status(context).optString("state"))
        && AgentService.channel().policy().servingEpoch() == 0L;
  }

  static boolean awaitSettingsSignOut(Context context, SettingsSignOut hold) {
    var stopped = new CompletableFuture<Boolean>();
    Runnable check = () -> {
      if (settingsSupervisorsStopped(context)) stopped.complete(true);
    };
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    try (var observer = observe(check)) {
      // The launcher owns its reply listener. Its last turn can leave the shared policy
      // without a native settlement callback to wake Settings.
      while (!hold.drained().isDone()) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0L || signingOut != hold) return false;
        try {
          hold.drained().get(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS);
        } catch (TimeoutException pending) {
          sealSettingsWhenIdle();
        }
      }
      if (!stopAfterTurns(context, hold, deadline)) return false;
      if (!AlphaLocalAgentRunner.shared(context).settledForSignOut().get(
          deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) return false;
      check.run();
      stopped.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
      synchronized (AI_MODE_LOCK) {
        return reviewedSettingsOwner(context, hold) && settingsSupervisorsStopped(context);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    } catch (Exception unavailable) {
      return false;
    }
  }

  static void finishSettingsSignOut(Context context, SettingsSignOut hold) {
    synchronized (AI_MODE_LOCK) {
      if (signingOut != hold) return;
      signingOut = null;
      if (hold.drained().isDone() && hold.resume()
          && hold.owner().equals(AlphaAgentCredentials.owner(context, hold.credential()))) {
        ensureSettingsAgent(context, hold.credential());
      }
    }
  }

  private static void requireLiveBroker(Context context) {
    if (context instanceof AlphaAgentBrokerService broker) broker.requireLive();
  }

  // spec/agent/index.md, "Settings verifies the current resident session"
  public static void ensureSettingsAgent(Context context, String credential) {
    synchronized (AI_MODE_LOCK) {
      requireLiveBroker(context);
      if (!settingsCredentialCurrent(context, credential) || held(context) || pausedForUpdate()) return;
      String state = status(context).optString("state");
      if ("running".equals(state) || "starting".equals(state)) return;
      try {
        ensureAgentStarted(context);
      } catch (IllegalStateException deferred) {
        Log.w(TAG, "Resident start deferred after account check");
      }
    }
  }

  // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
  private record SettingsStart(AlphaAgentCredentials.PreferenceVisit visit, long failure, String ticket) {}
  private static SettingsStart pendingSettingsStart;

  private static AlphaAgentCredentials.PreferenceVisit startableSettingsVisit(Context context) {
    if (launcherHeld(context) || !AlphaIpcContract.isInteractiveAndUnlocked(context)
        || settingsSignOutHeld(context) || pausedForUpdate()) return null;
    var visit = AlphaAgentCredentials.preferenceVisit(context);
    if (visit == null) return null;
    var selected = textSelection(context);
    boolean local = selected.usesLocalRunner(context);
    if (selected.missingKey() || (!local && !hasCloudCredentials(context))
        || !(isOwnerStopped(context) || (local && exhaustedForOwner(context)))) return null;
    String state = status(context).optString("state");
    return "stopped".equals(state) || "failed".equals(state) ? visit : null;
  }

  // spec/app/account/records.md, "Story: Restart after a failure that kept records"
  private static long storageFailure(JSONObject status) {
    return "failed".equals(status.optString("state")) && "storage".equals(status.optString("failure"))
        ? status.optLong("epoch", -1L) : -1L;
  }

  private static String settingsStartReview(Context context, JSONObject status) {
    synchronized (AI_MODE_LOCK) {
      if (AlphaRecordsRecovery.pending(context)) {
        pendingSettingsStart = null;
        return AlphaIpcContract.RECORDS_RESTART_REQUIRED;
      }
      // Local epoch reservation errors do not refer to the SDK's retained records.
      long failure = AlphaLocalAgentRunner.shared(context).isActive() ? -1 : storageFailure(status);
      var visit = failure < 0 ? startableSettingsVisit(context) : recoveryVisit(context, failure);
      if (visit == null) {
        pendingSettingsStart = null;
        return null;
      }
      if (pendingSettingsStart == null || !visit.equals(pendingSettingsStart.visit()) || pendingSettingsStart.failure() != failure) {
        String prefix = failure < 0 ? "" : AlphaIpcContract.RECORDS_REVIEW_PREFIX;
        pendingSettingsStart = new SettingsStart(visit, failure, prefix + UUID.randomUUID());
      }
      return pendingSettingsStart.ticket();
    }
  }

  private static AlphaAgentCredentials.PreferenceVisit recoveryVisit(Context context, long epoch) {
    if (epoch <= 0 || !AlphaIpcContract.isInteractiveAndUnlocked(context) || launcherHeld(context)
        || settingsSignOutHeld(context) || pausedForUpdate() || isOwnerStopped(context)
        || AlphaLocalAgentRunner.shared(context).isActive() || shouldUseLocalRunner(context)) return null;
    return AlphaAgentCredentials.failedLaunchVisit(context, epoch);
  }

  static AlphaRecordsRecovery.Failure failedLaunch(Context context) {
    synchronized (AI_MODE_LOCK) {
      long epoch = storageFailure(status(context));
      var visit = recoveryVisit(context, epoch);
      return visit == null ? null : new AlphaRecordsRecovery.Failure(visit, epoch);
    }
  }

  static AlphaRecordsRecovery.Failure takeSettingsFailure(Context context, String ticket) {
    synchronized (AI_MODE_LOCK) {
      var offered = pendingSettingsStart;
      if (offered == null || offered.failure() < 0 || !offered.ticket().equals(ticket)) return null;
      pendingSettingsStart = null;
      if (!offered.visit().equals(recoveryVisit(context, offered.failure()))) return null;
      return new AlphaRecordsRecovery.Failure(offered.visit(), offered.failure());
    }
  }

  static boolean stillFailed(Context context, AlphaRecordsRecovery.Failure failure) {
    return failure.equals(failedLaunch(context));
  }

  static boolean restartArchived(Context context, AlphaRecordsRecovery.Failure failure) {
    synchronized (AI_MODE_LOCK) {
      var agent = status(context);
      if (!failure.owner().equals(recoveryVisit(context, failure.epoch())) || !"stopped".equals(agent.optString("state"))
          || failure.epoch() != agent.optLong("epoch", -1L)) return false;
      ensureAgentStarted(context);
      return true;
    }
  }

  public static boolean startSettingsAgent(Context context, String ticket, String credential) {
    synchronized (AI_MODE_LOCK) {
      requireLiveBroker(context);
      var review = pendingSettingsStart;
      if (review == null || review.failure() >= 0 || !review.ticket().equals(ticket)
          || !review.visit().credential().equals(credential) || AlphaRecordsRecovery.pending(context)) return false;
      pendingSettingsStart = null;
      if (!review.visit().equals(startableSettingsVisit(context))) return false;
      return startReviewed(context);
    }
  }

  private static boolean startReviewed(Context context) {
    boolean stopped = isOwnerStopped(context);
    try {
      if (!clearOwnerStopped(context)) return false;
      startConfigured(context, false);
      return true;
    } catch (IllegalStateException deferred) {
      if (stopped) stopForOwner(context);
      return false;
    }
  }

  private static long ownerStopRevision;
  private static volatile LauncherLifecycle launcherChange;

  // spec/app/account/index.md, "A start takes the next number and launches the agent, or joins the one the phone already runs"
  // spec/app/account/index.md, "A cancelled start stops the agent only if that start launched it"
  public static final class LauncherLifecycle implements AutoCloseable {
    private boolean closed;
    private AlphaAgentCredentials.PreferenceVisit reviewedStart;
    private long reviewedRevision;
    private boolean awaitingJoinStart;

    private void reviewStart(Context context) {
      reviewedStart = AlphaAgentCredentials.preferenceVisit(context);
      reviewedRevision = ownerStopRevision;
    }

    public enum Start { TRANSPORT, RESTART, AUTOMATIC, OWNER }

    public static Start request(boolean resident, boolean explicit) {
      if (!resident) return Start.TRANSPORT;
      return explicit ? Start.OWNER : Start.AUTOMATIC;
    }

    /** Only the account machine that acquired a temporary hold may release it. */
    public boolean start(Context context, Start request) {
      synchronized (AI_MODE_LOCK) {
        if (closed) return false;
        boolean releasing = launcherChange == this && request == (awaitingJoinStart ? Start.OWNER : Start.AUTOMATIC);
        if (launcherHeld(context, releasing ? this : null)) return false;
        if (releasing && request == Start.AUTOMATIC) launcherChange = null;
        if (settingsSignOutHeld(context) || !isUnlockedForegroundUser(context)
            || !AlphaApplication.credentialsReady(context) || pausedForUpdate()) return false;
        // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
        if (request == Start.OWNER) {
          if (!AlphaIpcContract.isInteractiveAndUnlocked(context)) return false;
          var prior = reviewedStart;
          long revision = reviewedRevision;
          reviewStart(context);
          if (prior == null || !prior.equals(reviewedStart) || revision != ownerStopRevision) return false;
          if (releasing) {
            awaitingJoinStart = false;
            launcherChange = null;
          }
          boolean started = startReviewed(context);
          reviewStart(context);
          return started;
        }
        boolean blocked = isOwnerStopped(context) || (exhaustedForOwner(context) && shouldUseLocalRunner(context));
        if (request == Start.AUTOMATIC) reviewStart(context);
        if (blocked) return false;
        startConfigured(context, request == Start.RESTART);
        return true;
      }
    }

    // spec/app/account/index.md, "Story: Reopen Alpha"
    private static final String PENDING = "launcher_pending_stop";
    private static final String JOINED_CHANGE = "JoinedChange";
    private String reviewed;
    private String dispatched;
    private java.util.concurrent.Future<Boolean> settled;

    private static SharedPreferences journal(Context context) {
      return context.getApplicationContext().getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE);
    }

    private static String visit(Context context) {
      int boot = android.provider.Settings.Global.getInt(context.getContentResolver(),
          android.provider.Settings.Global.BOOT_COUNT, -1);
      if (boot < 0) throw new IllegalStateException("Boot count unavailable");
      return boot + ":" + AlphaAgentCredentials.stopScope(context) + ":";
    }

    private static String pending(Context context) {
      var saved = journal(context);
      String value = saved.getString(PENDING, null);
      if (value == null || value.startsWith(visit(context))) return value;
      if (launcherChange != null && value.equals(launcherChange.dispatched)) launcherChange = null;
      saved.edit().remove(PENDING).apply();
      return null;
    }

    public String checkStop(Context context, JSONObject options) {
      return checkStop(context, Boolean.TRUE.equals(options.opt("confirm")), Boolean.TRUE.equals(options.opt("inspect")));
    }

    public String checkStop(Context context, boolean confirm) {
      return checkStop(context, confirm, false);
    }

    // spec/app/account/index.md, "Rechecking the phone keeps the current stop and retires a superseded retry"
    String checkStop(Context context, boolean confirm, boolean inspect) {
      synchronized (AI_MODE_LOCK) {
        try {
          if (closed) return "unavailable";
          String current = pending(context);
          if (inspect) return Objects.equals(current, reviewed) ? "" : "retired";
          if (!confirm) {
            reviewed = current;
            return current == null ? "" : current.substring(current.lastIndexOf(':') + 1);
          }
          if (current == null || !current.equals(dispatched) || settled == null) return "unavailable";
          if (!settled.isDone() || !settingsSupervisorsStopped(context)) return "settling";
          if (!settled.get() || !journal(context).edit().remove(PENDING).commit()) return "unavailable";
          awaitingJoinStart = current.endsWith(":" + JOINED_CHANGE);
          settled = null;
          dispatched = null;
          reviewStart(context);
          return "";
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          return "unavailable";
        } catch (java.util.concurrent.ExecutionException | RuntimeException unavailable) {
          return "unavailable";
        }
      }
    }

    public boolean stop(Context context, JSONObject options) {
      boolean temporary = Boolean.TRUE.equals(options.opt("temporary"));
      if (!Boolean.TRUE.equals(options.opt("resident"))) return stop(context, temporary);
      synchronized (AI_MODE_LOCK) {
        if (closed || settingsSignOutHeld(context) || (launcherChange != null && launcherChange != this)) return false;
        boolean joined = Boolean.TRUE.equals(options.opt("cancelledJoin"));
        boolean erasing = Boolean.TRUE.equals(options.opt("erasing"));
        if ((joined && !temporary) || (temporary && erasing)) return false;
        String purpose = temporary ? (joined ? JOINED_CHANGE : "ForChange") : erasing ? "Erased" : "Cancelled";
        String current = pending(context);
        if (!Objects.equals(current, reviewed)
            || (current != null && !current.endsWith(":" + purpose) && !"Erased".equals(purpose))) return false;
        String scope = visit(context);
        if (current != null && !current.startsWith(scope)) return false;
        String receipt = scope + UUID.randomUUID() + ":" + purpose;
        reviewed = receipt;
        if (!journal(context).edit().putString(PENDING, receipt).commit() || !scope.equals(visit(context))) return false;
        if (!stop(context, temporary)) return false;
        settled = AlphaLocalAgentRunner.shared(context).settledForSignOut();
        dispatched = receipt;
        return true;
      }
    }

    public boolean stop(Context context, boolean temporary) {
      synchronized (AI_MODE_LOCK) {
        if (closed) return false;
        if (!temporary) {
          if (launcherChange == this) launcherChange = null;
          return stopForOwner(context);
        }
        if (settingsSignOutHeld(context) || (launcherChange != null && launcherChange != this)) return false;
        launcherChange = this;
        awaitingJoinStart = false;
        cancelPendingStartModeSyncLocked();
        stopRuntime(context);
        return true;
      }
    }

    @Override public void close() {
      synchronized (AI_MODE_LOCK) {
        closed = true;
        if (launcherChange == this) launcherChange = null;
      }
    }

    /** A refusal is a reply to this request. getStatus still describes the resident itself. */
    public static JSONObject refused() {
      try {
        return new JSONObject().put("available", false).put("state", "unavailable")
            .put("epoch", 0).put("requestBodyLimit", AgentService.REQUEST_BODY_LIMIT);
      } catch (JSONException impossible) {
        throw new IllegalStateException(impossible);
      }
    }
  }

  public static boolean stopForOwner(Context context) {
    if (context == null) return false;
    synchronized (AI_MODE_LOCK) {
      requireLiveBroker(context);
      pendingSettingsStart = null;
      ownerStopRevision++;
      stoppedOwner = AlphaAgentCredentials.owner(context);
      ownerStop = true;
      cancelPendingStartModeSyncLocked();
      boolean saved = persistOwnerStopped(context, true);
      stopRuntime(context);
      return saved;
    }
  }

  // spec/app/account/index.md, "A start refused for a reason another start cannot fix asks the owner at once"
  private static boolean exhaustedForOwner(Context context) {
    var runner = AlphaLocalAgentRunner.shared(context);
    if (!runner.exhausted()) return false;
    var owner = AlphaAgentCredentials.owner(context);
    return owner == null || runner.matchesOwner(owner);
  }

  public static void ensureAgentStarted(Context context) {
    if (context == null) return;
    synchronized (AI_MODE_LOCK) {
      if (held(context)) return;
      TextSelection selected = textSelection(context);
      if (selected.missingKey()) return;
      if (selected.usesLocalRunner(context)) {
        if (exhaustedForOwner(context)) return;
      } else if (!hasCloudCredentials(context)) return;
      startConfigured(context, false);
    }
  }

  /** An explicit stop follows the same owner and sign-in across process restarts. */
  public static boolean isOwnerStopped(Context context) {
    if (context == null) return true;
    if (Boolean.FALSE.equals(ownerStop)) return false;
    synchronized (AI_MODE_LOCK) {
      if (Boolean.FALSE.equals(ownerStop)) return false;
      try {
        SharedPreferences saved = ownerStop == null
          ? context.getApplicationContext().getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE) : null;
        if (saved != null && !saved.getBoolean(KEY_OWNER_STOPPED, false)) {
          ownerStop = false;
          return false;
        }
        var current = AlphaAgentCredentials.owner(context);
        if (current == null || current.equals(stoppedOwner)) return true;
        boolean scoped = saved != null && saved.contains(STOPPED_SCOPE) && saved.contains(STOPPED_GENERATION);
        if (stoppedOwner != null || (scoped && (!current.scope().equals(saved.getString(STOPPED_SCOPE, null))
            || current.generation() != saved.getInt(STOPPED_GENERATION, -1)))) {
          return !clearOwnerStopped(context);
        }
        stoppedOwner = current;
        ownerStop = true;
        if (!scoped) persistOwnerStopped(context, true);
        return true;
      } catch (RuntimeException unavailable) {
        return true;
      }
    }
  }

  public static boolean clearOwnerStopped(Context context) {
    synchronized (AI_MODE_LOCK) {
      pendingSettingsStart = null;
      ownerStopRevision++;
      if (!Boolean.FALSE.equals(ownerStop) && !persistOwnerStopped(context, false)) {
        // A failed commit may already have updated the process's preference cache.
        // Keep the hold in force until a fresh decision can be saved.
        ownerStop = true;
        persistOwnerStopped(context, true);
        return false;
      }
      stoppedOwner = null;
      ownerStop = false;
      LAST_AUTO_START_ATTEMPT_MS.set(0L);
      return true;
    }
  }

  private static boolean persistOwnerStopped(Context context, boolean stopped) {
    if (context == null) return false;
    try {
      var edit = context.getApplicationContext()
        .getSharedPreferences(LIFECYCLE_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(KEY_OWNER_STOPPED, stopped);
      if (!stopped || stoppedOwner == null) edit.remove(STOPPED_SCOPE).remove(STOPPED_GENERATION);
      else edit.putString(STOPPED_SCOPE, stoppedOwner.scope()).putInt(STOPPED_GENERATION, stoppedOwner.generation());
      // This is the handoff to the next process. apply() may still be queued when we die.
      return edit.commit();
    } catch (RuntimeException unavailable) {
      return false;
    }
  }

  static void resetAutoStartStateForTest() {
    launcherChange = null;
    signingOut = null;
    pendingSettingsStart = null;
    ownerStop = null;
    stoppedOwner = null;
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
    return ensureStartedIfEligibleAt(context, trigger, android.os.SystemClock.elapsedRealtime(), () -> ensureAgentStarted(context));
  }

  private static boolean pausedForUpdate() {
    try {
      RuntimeUpdatePause.beforeStart();
      return false;
    } catch (IllegalStateException paused) {
      return true;
    }
  }

  static boolean ensureStartedIfEligibleAt(Context context, String trigger, long nowMs, Runnable startAction) {
    if (context == null || startAction == null) return false;
    Context appContext = context.getApplicationContext();
    if (!isUnlockedForegroundUser(appContext) || held(appContext)) return false;
    if (pausedForUpdate()) return false;
    TextSelection selected = textSelection(appContext);
    if (selected.missingKey()) return false;
    boolean useLocal = selected.usesLocalRunner(appContext);
    if (useLocal && exhaustedForOwner(appContext)) return false;
    boolean hasCloud = !useLocal && hasCloudCredentials(appContext);
    String state = status(appContext).optString("state", "");
    if (!shouldAutoStartOnEnsure(state, true, false, false, useLocal, hasCloud)) {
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
    if (context == null || !AlphaApplication.credentialsReady(context)) return;
    synchronized (AI_MODE_LOCK) {
      requireLiveBroker(context);
      if (launcherHeld(context) || settingsSignOutHeld(context)) return;
      if (isUnlockedForegroundUser(context) && !clearOwnerStopped(context)) return;
      startConfigured(context, false);
    }
  }

  private static void startConfigured(Context context, boolean restart) {
    if (AlphaRecordsRecovery.pending(context)) return;
    Context appContext = context.getApplicationContext();
    if (!isUnlockedForegroundUser(appContext)) {
      suspendForBackground(appContext);
      return;
    }
    TextSelection selected = textSelection(appContext);
    if (stopIfMissingKey(appContext, selected)) return;
    if (selected.usesLocalRunner(appContext)) {
      var runner = AlphaLocalAgentRunner.shared(appContext);
      boolean replaced = selected.direct() != null && runner.isRunning() && !runner.matchesDirect(selected.direct());
      launchLocalRunner(appContext, restart || replaced, selected);
      AgentService.stop(appContext);
      return;
    }
    AlphaLocalAgentRunner.shared(appContext).stop();
    AlphaControlRuntimeBridge.attach(appContext);
    String state = restart ? AgentService.status(appContext).optString("state") : "";
    if ("running".equals(state) || "starting".equals(state)) AgentService.restart(appContext);
    else AgentService.start(appContext);
  }

  /** Stops whichever resident agent supervisor is running and records explicit owner stop. */
  public static void stopAgent(Context context) {
    stopForOwner(context);
  }

  static void stopRuntime(Context context) {
    teardownLocalRuntime(context, false);
    AgentService.stop(context.getApplicationContext());
  }

  static void suspendForBackground(Context context) {
    synchronized (AI_MODE_LOCK) {
      teardownLocalRuntime(context, true);
      AgentService.stop(context.getApplicationContext());
    }
  }

  /** Restarts the resident agent in the currently active AI mode. */
  public static void restartAgent(Context context) {
    if (context == null || !AlphaApplication.credentialsReady(context)) return;
    synchronized (AI_MODE_LOCK) {
      requireLiveBroker(context);
      if (launcherHeld(context) || settingsSignOutHeld(context)) return;
      if (isUnlockedForegroundUser(context) && !clearOwnerStopped(context)) return;
      startConfigured(context, true);
    }
  }

  /** Launches the local inference host, speech host, and zero-cloud local runner directly for debug self-tests. */
  static void startLocalForSelfTest(Context context) {
    if (context == null) return;
    Context appContext = context.getApplicationContext();
    TextSelection selected = textSelection(appContext);
    if (selected.missingKey()) return;
    launchLocalRunner(appContext, false, selected);
    AgentService.stop(appContext);
  }

  @Override public void onCreate() {
    super.onCreate();
    AlphaNotificationChannels.describe(this);
    AlphaControlRuntimeBridge.attach(this);
  }

  @Override protected NotificationChannel runtimeNotificationChannel() {
    return AlphaNotificationChannels.agentStatus(this, super.runtimeNotificationChannel());
  }

  @Override protected Notification runtimeNotification() {
    return AlphaNotificationChannels.configureAgentStatusNotification(this, super.runtimeNotification());
  }

  @Override public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent == null ? null : intent.getAction();
    if (ACTION_STOP.equals(action)) {
      stopForOwner(this);
      return super.onStartCommand(intent, flags, startId);
    }
    Intent command = routeServiceStart() ? intent : new Intent(this, AlphaAgentService.class).setAction(ACTION_STOP);
    return super.onStartCommand(command, flags, startId);
  }

  // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
  private boolean routeServiceStart() {
    boolean paused = pausedForUpdate();
    synchronized (AI_MODE_LOCK) {
      boolean background = !isUnlockedForegroundUser(this);
      if (background || held(this)) {
        teardownLocalRuntime(this, background);
        return false;
      }
      if (paused) return false;
      TextSelection selected = textSelection(this);
      if (selected.missingKey()) {
        holdServingInference(true);
        teardownLocalRuntime(this, false);
        return false;
      }
      if (selected.usesLocalRunner(this)) {
        if (!exhaustedForOwner(this)) {
          launchAdmittedLocalRunner(getApplicationContext(), AlphaLocalAgentRunner.LaunchReason.HANDOFF, selected);
        }
        return false;
      }
      AlphaLocalAgentRunner.shared(this).stop();
      return true;
    }
  }

  @Override protected void configureLaunch(Map<String, String> variables) throws LaunchRefused {
    if (!isUnlockedForegroundUser(this)) {
      throw new LaunchRefused("Resident agent runs only for the foreground user");
    }
    if (held(this)) throw new LaunchRefused("Resident agent was stopped by its owner");
    TextSelection selected = textSelection(this);
    if (selected.missingKey()) throw new LaunchRefused("The selected AI provider key is unavailable");
    if (selected.usesLocalRunner(this)) {
      throw new LaunchRefused("Local AI mode uses AlphaLocalAgentRunner");
    }
    RuntimeUpdatePause.beforeStart();
    AlphaAgentArchive.prepareLaunch(this, launchAccount(), variables);
    configureLocalLlm(this, variables, selected.mode());
    long epoch = AgentService.status(this).optLong("epoch");
    var owner = AlphaAgentCredentials.cloudOwner(epoch);
    if (owner == null) throw new LaunchRefused("Resident owner unavailable");
    Context app = getApplicationContext();
    injectResidentBridges(app, variables, owner, epoch, () -> {
      var snapshot = AgentService.status(app);
      String state = snapshot.optString("state");
      return snapshot.optLong("epoch") == epoch && ("starting".equals(state) || "running".equals(state));
    });
    String speechName = ensureSpeechHost(app, owner, false, () -> owner.equals(AlphaAgentCredentials.cloudOwner(epoch)));
    if (speechName != null) {
      variables.put(SPEECH_SOCKET, speechName);
    }
    noteTextLaunch(epoch, selected.mode());
  }

  static void injectResidentBridges(Context app, Map<String, String> variables, AlphaAgentCredentials.Owner owner,
                                    long epoch, BooleanSupplier currentLaunch) {
    BooleanSupplier current = () -> currentLaunch.getAsBoolean() && !owner.equals(stoppedOwner) && isUnlockedForegroundUser(app)
      && owner.equals(AlphaAgentCredentials.owner(app));
    variables.remove(AlphaLocalPiiChoice.STARTUP);
    if (BuildConfig.ALPHA_CORE_HEADLESS && current.getAsBoolean()) {
      var visit = AlphaAgentCredentials.preferenceVisit(app);
      if (visit != null && owner.scope().equals(visit.scope())) AlphaLocalPiiChoice.launch(app, variables, owner.scope());
    }
    boolean injected = AlphaSignalBridge.injectEnvironment(app, variables, owner.scope(), current);
    SignalLaunch launch = injected ? new SignalLaunch(new Session(epoch, owner.scope()), current) : null;
    signalLaunch.updateAndGet(previous -> current.getAsBoolean() ? launch : previous);
    AlphaContactsBridge.injectEnvironment(app, variables, current);
    AlphaPasswordsBridge.injectEnvironment(app, variables, current);
  }

  static void retireStaleBridges() {
    SignalLaunch bridge = signalLaunch.get();
    if (bridge != null && !bridge.current().getAsBoolean()) signalLaunch.compareAndSet(bridge, null);
    AlphaSignalBridge.retireIfStale();
    AlphaContactsBridge.retireIfStale();
    AlphaPasswordsBridge.retireIfStale();
  }

  private static void launchLocalRunner(Context context, boolean restart, TextSelection selected) {
    launchLocalRunner(context, restart ? AlphaLocalAgentRunner.LaunchReason.RESTART : AlphaLocalAgentRunner.LaunchReason.START, selected);
  }

  private static void launchLocalRunner(Context context, AlphaLocalAgentRunner.LaunchReason reason, TextSelection selected) {
    if (!AlphaApplication.credentialsReady(context)) return;
    Context appContext = context.getApplicationContext();
    if (reason == AlphaLocalAgentRunner.LaunchReason.PREFERENCES) {
      if (pausedForUpdate()) return;
    } else {
      RuntimeUpdatePause.beforeStart();
    }
    launchAdmittedLocalRunner(appContext, reason, selected);
  }

  private static void launchAdmittedLocalRunner(Context appContext, AlphaLocalAgentRunner.LaunchReason reason,
                                                 TextSelection selected) {
    AlphaControlRuntimeBridge.attach(appContext);
    Map<String, String> variables = new LinkedHashMap<>();
    configureLocalLlm(appContext, variables, selected.mode());
    AlphaDirectConfigStore.LlmConfig directLlm = selected.direct();
    String launchMode = directLlm != null ? "own-key" : "local";
    variables.put(AI_MODE_ENV, launchMode);
    variables.put(LLM_MODE_ENV, launchMode);
    AlphaLocalAgentRunner.shared(appContext).requestLaunch(variables, kept(appContext), directLlm, reason);
  }

  private static void configureLocalLlm(Context context, Map<String, String> variables, String llmMode) {
    AlphaLocalModelManager manager = AlphaLocalModelManager.shared(context);
    String localModel = resolvedLocalModel(context);
    if (!llmMode.equals(manager.mode()) || !localModel.equals(manager.activeModelId())) {
      try {
        manager.setMode(llmMode, AlphaLocalLlmCatalog.byId(localModel) != null ? localModel : null);
      } catch (Exception ignored) {
      }
    }
    manager.fetchSelectedWhenLocal();
    variables.put(AI_MODE_ENV, llmMode);
    variables.put(LLM_MODE_ENV, llmMode);
    variables.put(VOICE_MODE_ENV, isLocalVoiceMode(context) ? "local" : "cloud");
    variables.put(LOCAL_MODEL_ENV, localModel);
    try {
      AlphaLocalInferenceHost localHost = AlphaLocalInferenceHost.shared(context);
      localHost.start();
      variables.put(LOCAL_LLM_SOCKET, localHost.socketPath().toString());
    } catch (IOException | RuntimeException unavailable) {
    }
  }

  private static boolean canStartSpeech(Context app, AlphaAgentCredentials.Owner owner) {
    return owner != null && !owner.equals(stoppedOwner) && isUnlockedForegroundUser(app)
      && owner.equals(AlphaAgentCredentials.owner(app));
  }

  // spec/app/settings/localPii.md, "Story: Enable or disable local PII redaction and load or unload its model"
  private static File residentModels(Context app, AlphaAgentCredentials.Owner owner, boolean localRunner) {
    Path files = app.getFilesDir().toPath();
    if (!localRunner && owner.device()) return null;
    Path state = localRunner ? owner.localStateDirectory(app) : files.resolve("agent").resolve(owner.scope());
    Path models = state.resolve("local-inference").resolve("models");
    if (!models.startsWith(files) || !models.equals(models.normalize())) return null;
    Path directory = files;
    for (Path part : files.relativize(models)) {
      directory = directory.resolve(part);
      if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) break;
      if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return null;
    }
    return models.toFile();
  }

  static String ensureSpeechHost(Context app, AlphaAgentCredentials.Owner owner, boolean localRunner,
                                 BooleanSupplier launchCurrent) {
    if (!launchCurrent.getAsBoolean() || !canStartSpeech(app, owner)) return null;
    long generation;
    synchronized (SHARED_SPEECH_LOCK) {
      generation = ++speechGeneration;
    }
    File models = residentModels(app, owner, localRunner);
    SpeechHost previous;
    synchronized (SHARED_SPEECH_LOCK) {
      if (generation != speechGeneration || !launchCurrent.getAsBoolean()) return null;
      previous = sharedSpeech;
      if (previous != null && previous.owner().equals(owner) && previous.models().equals(models)) return previous.name();
      sharedSpeech = null;
    }
    if (previous != null) previous.host().stop();
    if (models == null) return null;
    SpeechHost started;
    try {
      String name = "alpha-talk-" + UUID.randomUUID();
      var assets = VoiceAssets.install(app);
      if (!launchCurrent.getAsBoolean() || !canStartSpeech(app, owner)) return null;
      started = new SpeechHost(name, LocalInferenceHost.start(app, name, assets, models), owner, models);
    } catch (IOException | RuntimeException | LinkageError unavailable) {
      return null;
    }
    boolean authorized = canStartSpeech(app, owner);
    synchronized (SHARED_SPEECH_LOCK) {
      if (authorized && generation == speechGeneration && launchCurrent.getAsBoolean()) {
        sharedSpeech = started;
        return started.name();
      }
    }
    started.host().stop();
    return null;
  }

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
      if (held(appContext)) return;
      holdServingInference(false);
      TextSelection selected = textSelection(appContext);
      if (stopIfMissingKey(appContext, selected)) return;
      AlphaLocalModelManager manager = AlphaLocalModelManager.shared(appContext);
      String resolvedMode = selected.mode();
      String resolvedModel = resolvedLocalModel(appContext);
      if (!resolvedMode.equals(manager.mode()) || !Objects.equals(resolvedModel, manager.activeModelId())) {
        try {
          manager.setMode(resolvedMode, resolvedModel);
        } catch (Exception ignored) {
        }
      }
      if (!isUnlockedForegroundUser(appContext)) {
        suspendForBackground(appContext);
        return;
      }
      if (pausedForUpdate()) {
        cancelPendingStartModeSyncLocked();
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
      if (selected.usesLocalRunner(appContext)) {
        cancelPendingStartModeSyncLocked();
        AlphaDirectConfigStore.LlmConfig activeDirectLlm = selected.direct();
        String desiredLaunchMode = activeDirectLlm != null ? "own-key" : "local";
        boolean launchConfigChanged = !desiredLaunchMode.equals(localRunner.activeLaunchMode())
          || (activeDirectLlm != null && !localRunner.matchesDirect(activeDirectLlm));
        if (localRunner.isRunning() && !launchConfigChanged && localRunner.matchesOwner(AlphaAgentCredentials.owner(appContext))) {
          notifyRunningAgentModeAsync(appContext, localRunner.statusJson().optLong("epoch"));
        } else {
          launchLocalRunner(appContext, AlphaLocalAgentRunner.LaunchReason.PREFERENCES, selected);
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
      JSONObject cloud = AgentService.status(appContext);
      String state = cloud.optString("state");
      if ("running".equals(state)) {
        cancelPendingStartModeSyncLocked();
        notifyRunningAgentModeAsync(appContext, cloud.optLong("epoch"));
      } else if ("starting".equals(state)) {
        scheduleStartModeSyncLocked(appContext, cloud.optLong("epoch"));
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
    synchronized (AI_MODE_LOCK) {
      if (held(context)) return;
      stoppedOwner = null;
      applyCloudCredentialNotice(context.getApplicationContext(), announced);
    }
  }

  private static void applyCloudCredentialNotice(Context appContext, boolean announced) {
    if (!isUnlockedForegroundUser(appContext)) {
      suspendForBackground(appContext);
      return;
    }
    TextSelection selected = textSelection(appContext);
    if (stopIfMissingKey(appContext, selected)) return;
    if (selected.usesLocalRunner(appContext)) {
      AgentService.stop(appContext);
      AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(appContext);
      var owner = AlphaAgentCredentials.owner(appContext);
      if (runner.isActive() && runner.matchesOwner(owner)
          && (selected.direct() == null || runner.matchesDirect(selected.direct()))) return;
      runner.stop();
      if (owner == null) return;
      try {
        launchLocalRunner(appContext, false, selected);
      } catch (IllegalStateException deferred) {
        return;
      }
      return;
    }
    AlphaLocalAgentRunner.shared(appContext).stop();
    if (announced && hasCloudCredentials(appContext)) {
      JSONObject status = AgentService.status(appContext);
      String state = status.optString("state");
      var launch = AlphaAgentCredentials.cloudOwner(status.optLong("epoch"));
      var current = AlphaAgentCredentials.owner(appContext);
      if (launch != null && current != null && launch.scope().equals(current.scope()) && !launch.equals(current)
          && ("running".equals(state) || "starting".equals(state))) {
        try {
          AgentService.restart(appContext);
        } catch (IllegalStateException deferred) {
          AgentService.stop(appContext);
        }
        return;
      }
      if (shouldStartCloudAgentOnPreferenceChange(state, true)) {
        if (pausedForUpdate()) return;
        AlphaControlRuntimeBridge.attach(appContext);
        try {
          AgentService.start(appContext);
        } catch (IllegalStateException deferred) {
          Log.w(TAG, "Resident start deferred after sign-in");
        }
        return;
      }
    }
    try {
      AgentService.credentialChanged(appContext);
    } catch (IllegalStateException deferred) {
      Log.w(TAG, "Resident credential update deferred");
    }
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
      onCloudCredentialNotice(appContext, false);
      return;
    }
    if (("signed-in-as".equals(normalized) || normalized.isEmpty()) && hasCloudCredentials(appContext)) {
      onCloudCredentialNotice(appContext, true);
    }
  }

  static String resolvedLocalModel(Context appContext) {
    AlphaLocalModelManager manager = AlphaLocalModelManager.shared(appContext);
    String prefModel = AlphaPreferencesProvider.readForCore(appContext, AlphaIpcContract.KEY_LOCAL_MODEL);
    if (prefModel != null && AlphaLocalLlmCatalog.byId(prefModel.trim()) != null) return prefModel.trim();
    String active = manager.activeModelId();
    return active == null || active.isBlank() ? AlphaLocalLlmCatalog.DEFAULT_MODEL_ID : active;
  }

  static Map<String, String> localProcessEnvironment(Context context, Map<String, String> base,
                                                      AlphaAgentCredentials.Owner owner, BooleanSupplier current) {
    var variables = new LinkedHashMap<>(base);
    variables.remove(AlphaSignalBridge.ENV_BRIDGE_URL);
    variables.remove(AlphaSignalBridge.ENV_BRIDGE_TOKEN);
    variables.remove(AlphaContactsBridge.ENV_BRIDGE_URL);
    variables.remove(AlphaContactsBridge.ENV_BRIDGE_TOKEN);
    variables.remove(AlphaPasswordsBridge.ENV_BRIDGE_URL);
    variables.remove(AlphaPasswordsBridge.ENV_BRIDGE_TOKEN);
    variables.remove(SPEECH_SOCKET);
    if (variables.containsKey(VOICE_MODE_ENV)) {
      String speechName = ensureSpeechHost(context, owner, true, current);
      if (speechName != null) variables.put(SPEECH_SOCKET, speechName);
      variables.put(VOICE_MODE_ENV, isLocalVoiceMode(context) ? "local" : "cloud");
    }
    if (variables.containsKey(LOCAL_MODEL_ENV)) variables.put(LOCAL_MODEL_ENV, resolvedLocalModel(context));
    return variables;
  }

  private static void holdServingInference(boolean unavailable) {
    var policy = AgentService.channel().policy();
    synchronized (policy) {
      long epoch = policy.servingEpoch();
      if (unavailable) unavailableProviderEpoch = epoch;
      if (epoch > 0) INFERENCE.hold(epoch);
    }
  }

  private static boolean stopIfMissingKey(Context context, TextSelection selected) {
    if (!selected.missingKey()) return false;
    holdServingInference(true);
    cancelPendingStartModeSyncLocked();
    stopRuntime(context);
    return true;
  }

  private static void cancelPendingStartModeSyncLocked() {
    startModeSyncRevision++;
    closeQuietly(pendingStartModeSync);
    pendingStartModeSync = null;
  }

  private static void scheduleStartModeSyncLocked(Context appContext, long epoch) {
    cancelPendingStartModeSyncLocked();
    if (epoch > 0) INFERENCE.hold(epoch);
    long revision = startModeSyncRevision;
    Runnable ready = () -> {
      synchronized (AI_MODE_LOCK) {
        if (revision != startModeSyncRevision) return;
        cancelPendingStartModeSyncLocked();
        TextSelection selected = textSelection(appContext);
        if (!selected.missingKey() && !selected.usesLocalRunner(appContext)) notifyRunningAgentModeAsync(appContext, epoch);
      }
    };
    pendingStartModeSync = AgentService.onReady(ready);
    if ("running".equals(AgentService.status(appContext).optString("state"))) ready.run();
  }

  static void dispatchMode(Context context, Session expected, Runnable send) {
    if (expected == null || !expected.equals(servingSession(context))) return;
    var policy = AgentService.channel().policy();
    synchronized (policy) {
      if (expected.epoch() == policy.servingEpoch()) send.run();
    }
  }

  // spec/app/account/provider.md, "Only removing the text key in use clears the provider choice in Account"
  // Never wait for an answer or touch encrypted storage while holding the channel monitor.
  static JSONObject editDirectLlm(Context context, Callable<JSONObject> persist) throws Exception {
    var policy = AgentService.channel().policy();
    synchronized (policy) {
      if (editingDirectLlm) return null;
      long epoch = policy.servingEpoch();
      if (AlphaLocalAgentRunner.directLaunch(epoch) != null && policy.pending().stream()
          .anyMatch(call -> call.epoch() == epoch && turnRequests.contains(call.seq()))) return null;
      editingDirectLlm = true;
    }
    try {
      JSONObject config = persist.call();
      onDirectConfigChanged(context);
      return config;
    } finally {
      synchronized (policy) {
        editingDirectLlm = false;
      }
    }
  }

  public static boolean requiresInferenceCheck(long epoch, String method, String path) {
    return isInferenceTurn(method, path) && AlphaLocalAgentRunner.directLaunch(epoch) != null;
  }

  /** Called once on the turn worker, before taking the channel policy lock. */
  public static boolean verifyInference(long epoch, String method, String path) {
    if (!isInferenceTurn(method, path)) return true;
    var runner = AlphaLocalAgentRunner.directLaunch(epoch);
    return runner == null || runner.verifyDirect(epoch);
  }

  /** The caller already holds the channel policy lock. Only compare the in-memory snapshot here. */
  public static boolean admitsInference(long epoch, String method, String path) {
    if (!isInferenceTurn(method, path)) return true;
    var runner = AlphaLocalAgentRunner.directLaunch(epoch);
    var hold = signingOut;
    // A pending read may finish its original turn. A new question must not extend the hold.
    if (hold != null) {
      if (!READ_COMPLETION.matcher(inferenceRoute(path)).matches()) return false;
      sealSettingsWhenIdle();
      if (hold.drained().isDone() || signingOut != hold) return false;
    }
    return !editingDirectLlm
        && (runner == null || runner.currentDirect(epoch)) && INFERENCE.admit(epoch);
  }

  /** Settlement includes aborts, retirement and a broken socket. Preserve the whole streamed reply. */
  public static <T> T dispatchChecked(ChannelPolicy policy, long epoch, String method, String path, T denied,
                                      AgentChannel.Listener listener, java.util.function.Function<AgentChannel.Listener, T> send) {
    return dispatchChecked(policy, epoch, method, path, denied, () -> {
      if (!isInferenceTurn(method, path)) return send.apply(listener);
      return send.apply(new AgentChannel.Listener() {
        @Override public void head(String id, long index, int status, Map<String, String> headers) {
          listener.head(id, index, status, headers);
        }
        @Override public void chunk(String id, long index, byte[] data) { listener.chunk(id, index, data); }
        @Override public void event(String id, long index, JSONObject event) { listener.event(id, index, event); }
        @Override public void eventData(String id, String data) { listener.eventData(id, data); }
        @Override public void settled(String id, Outcome outcome, byte[] data) {
          try {
            listener.settled(id, outcome, data);
          } finally {
            sealSettingsWhenIdle();
          }
        }
      });
    });
  }

  /** Only successful turn admissions can hold sign-out or pin an own key. Exclude probes and watches. */
  public static <T> T dispatchChecked(ChannelPolicy policy, long epoch, String method, String path,
                                      T denied, Supplier<T> send) {
    synchronized (policy) {
      if (epoch != policy.servingEpoch() || !admitsInference(epoch, method, path)) return denied;
      if (!isInferenceTurn(method, path)) return send.get();
      if (policy != AgentService.channel().policy()) return requiresInferenceCheck(epoch, method, path) ? denied : send.get();
      // The policy records a sequence number but discards the route. The lock spans exactly one ask.
      if (!turnRequests.isEmpty()) {
        var pending = new java.util.HashSet<Long>();
        for (var entry : policy.pending()) pending.add(entry.seq());
        turnRequests.retainAll(pending);
      }
      long sequence = policy.nextSeq();
      try {
        return send.get();
      } finally {
        if (policy.nextSeq() != sequence) turnRequests.add(sequence);
      }
    }
  }

  /** Like AgentChannel.request, but cancellation releases this call even on a silent socket. */
  public static CompletableFuture<AgentChannel.Response> requestChecked(AgentChannel channel, long epoch,
      CallerKind kind, String method, String path, byte[] body, Map<String, ?> headers) {
    String id = UUID.randomUUID().toString();
    var answer = new CompletableFuture<AgentChannel.Response>();
    var listener = new AgentChannel.Listener() {
      @Override public void head(String id, long index, int status, Map<String, String> headers) {}
      @Override public void chunk(String id, long index, byte[] data) {}
      @Override public void event(String id, long index, JSONObject event) {}
      @Override public void settled(String id, Outcome outcome, byte[] data) {
        if (outcome.kind() == OutcomeKind.RESPONSE) answer.complete(new AgentChannel.Response((int) outcome.status(), data));
        else answer.completeExceptionally(new AgentChannel.Unanswered(outcome));
      }
    };
    FailCode refused = dispatchChecked(channel.policy(), epoch, method, path, FailCode.NOT_READY,
        listener, watched -> channel.ask(kind, AgentChannel.NATIVE_OWNER, id, method, path, false, body, headers, watched));
    if (refused != null) answer.completeExceptionally(new AgentChannel.Unanswered(Outcome.failed(refused)));
    answer.whenComplete((response, error) -> {
      if (answer.isCancelled()) channel.abort(AgentChannel.NATIVE_OWNER, id);
    });
    return answer;
  }

  private static final java.util.regex.Pattern RUN_TRIGGER =
      java.util.regex.Pattern.compile("/api/triggers/[^/]+/execute");
  private static final java.util.regex.Pattern READ_COMPLETION =
      java.util.regex.Pattern.compile("/api/client-devices/proposals/[^/]+/read-completion");

  private static String inferenceRoute(String path) {
    path = path.trim();
    int query = path.indexOf('?');
    return query < 0 ? path : path.substring(0, query);
  }

  public static boolean isInferenceTurn(String method, String path) {
    if (method == null || !"POST".equalsIgnoreCase(method.trim()) || path == null) return false;
    if (AlphaHeadlessViewOpenHandler.isConversationTurnRequest(method, path)) return true;
    String route = inferenceRoute(path);
    return switch (route) {
      case "/api/chat", "/api/turns/warm", "/api/messages/reply-draft", "/api/workflow/phone/generate" -> true;
      default -> READ_COMPLETION.matcher(route).matches() || RUN_TRIGGER.matcher(route).matches();
    };
  }

  private static void notifyRunningAgentModeAsync(Context context, long epoch) {
    Session expected = servingSession(context);
    if (expected == null || expected.epoch() != epoch) return;
    String mode = resolvedLlmMode(context);
    String model = resolvedLocalModel(context);
    INFERENCE.select(epoch, mode, model, () -> expected.equals(servingSession(context)), body -> {
      var reply = new AtomicReference<CompletableFuture<AgentChannel.Response>>();
      dispatchMode(context, expected, () -> reply.set(requestChecked(AgentService.channel(), epoch,
          CallerKind.RENDERER, "POST", LOCAL_LLM_MODE_PATH, body, Map.of())));
      return reply.get();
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

  // spec/agent/index.md, "Retired overlay bindings cannot reconnect or complete work for a later visit"
  private static void teardownLocalRuntime(Context context, boolean background) {
    if (background) {
      pendingSettingsStart = null;
      cancelPendingStartModeSyncLocked();
    }
    Context appContext = context.getApplicationContext();
    AlphaLinuxLoopbackBridge.stopIfRunning();
    signalLaunch.set(null);
    AlphaSignalBridge.stopIfRunning();
    AlphaContactsBridge.stopIfRunning();
    AlphaPasswordsBridge.stopIfRunning();
    AlphaControlRuntimeBridge.detach();
    var runner = AlphaLocalAgentRunner.shared(appContext);
    if (!background || !runner.exhausted() || !runner.idleForSignOut()) runner.stop();
    SpeechHost stopped;
    synchronized (SHARED_SPEECH_LOCK) {
      speechGeneration++;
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
      if (!AlphaLocalAgentRunner.shared(this).isActive()) teardownLocalRuntime(this, false);
    }
    super.onDestroy();
  }

  /** The consent the owner's Settings last gave, in place of the host file's; none until Settings first read the owner's choice. */
  @Override protected AgentConfig.GoogleConsent googleConsent() throws LaunchRefused {
    var owner = AlphaAgentCredentials.cloudOwner(AgentService.status(this).optLong("epoch"));
    if (owner == null || !owner.equals(AlphaAgentCredentials.owner(this))) {
      throw new LaunchRefused("Resident owner changed");
    }
    return kept(this, owner);
  }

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

  /** The two-field request predates Drive. A new request must name the exact signed-in credential. */
  static boolean keepGoogleChoices(Context context, JSONObject request) {
    if (!(request.opt("gmailChanges") instanceof Boolean gmail)
        || !(request.opt("calendarEdits") instanceof Boolean calendar)) throw new IllegalArgumentException();
    if (!request.has("driveChanges") && !request.has("expectedCredentialId")) {
      return keep(context, new AgentConfig.GoogleConsent(gmail, calendar, false));
    }
    if (!(request.opt("driveChanges") instanceof Boolean drive)) throw new IllegalArgumentException();
    if (!(request.opt("expectedCredentialId") instanceof String expected)) {
      var owner = AlphaAgentCredentials.owner(context);
      return !request.has("expectedCredentialId") && !gmail && !calendar && !drive && owner != null && owner.device()
          && AlphaIpcContract.isInteractiveAndUnlocked(context);
    }
    return keepForAccount(context, expected, new AgentConfig.GoogleConsent(gmail, calendar, drive));
  }

  public static boolean keepForAccount(Context context, String expectedCredentialId, AgentConfig.GoogleConsent consent) {
    if (expectedCredentialId == null || expectedCredentialId.isBlank()) return false;
    return keep(context, consent, expectedCredentialId);
  }

  /**
   * The old two-switch Binder and plugin calls belong to an unlocked device owner only.
   * They cannot grant Drive or replace a signed-in owner's stored choices, even after sign-out.
   */
  public static boolean keep(Context context, AgentConfig.GoogleConsent consent) {
    return keep(context, consent, null);
  }

  private static boolean keep(Context context, AgentConfig.GoogleConsent consent, String expectedCredentialId) {
    synchronized (AI_MODE_LOCK) {
      if (consent == null || !AlphaIpcContract.isInteractiveAndUnlocked(context)) return false;
      var owner = AlphaAgentCredentials.owner(context, expectedCredentialId);
      if (owner == null) return false;
      if (expectedCredentialId == null) {
        if (!owner.device() || consent.driveChanges()) return false;
        var stored = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
        if (stored.getInt(GOOGLE_GENERATION, 0) != 0 || !owner.scope().equals(stored.getString(GOOGLE_OWNER, owner.scope()))) return false;
      }
      AgentConfig.GoogleConsent before = kept(context, owner);
      if (Objects.equals(consent, before)) return true;
      if (!save(context, owner, consent) || !AlphaIpcContract.isInteractiveAndUnlocked(context)
          || !owner.equals(AlphaAgentCredentials.owner(context, expectedCredentialId))) {
        save(context, owner, before);
        return false;
      }
      if (owner.equals(stoppedOwner)) return true;
      String state = status(context).optString("state");
      if (!state.equals("running") && !state.equals("starting")) return true;
      try { restartAgent(context); return true; }
      catch (IllegalStateException refused) { save(context, owner, before); return false; }
    }
  }

  /** Saves {@code consent}, or forgets the one saved where it is null. */
  private static boolean save(Context context, AlphaAgentCredentials.Owner owner, AgentConfig.GoogleConsent consent) {
    SharedPreferences.Editor edit = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit();
    if (consent == null) edit.remove(GMAIL).remove(CALENDAR).remove(DRIVE).remove(GOOGLE_OWNER).remove(GOOGLE_GENERATION);
    else edit.putBoolean(GMAIL, consent.gmailChanges()).putBoolean(CALENDAR, consent.calendarEdits())
      .putBoolean(DRIVE, consent.driveChanges())
      .putString(GOOGLE_OWNER, owner.scope()).putInt(GOOGLE_GENERATION, owner.generation());
    return edit.commit();
  }

  public static AgentConfig.GoogleConsent kept(Context context) {
    return kept(context, AlphaAgentCredentials.owner(context));
  }

  static AgentConfig.GoogleConsent kept(Context context, AlphaAgentCredentials.Owner owner) {
    synchronized (AI_MODE_LOCK) {
      SharedPreferences store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE);
      if (owner == null || !owner.scope().equals(store.getString(GOOGLE_OWNER, null))
          || owner.generation() != store.getInt(GOOGLE_GENERATION, -1)
          || !store.contains(GMAIL) || !store.contains(CALENDAR)) return null;
      return new AgentConfig.GoogleConsent(store.getBoolean(GMAIL, false), store.getBoolean(CALENDAR, false),
          store.getBoolean(DRIVE, false));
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
