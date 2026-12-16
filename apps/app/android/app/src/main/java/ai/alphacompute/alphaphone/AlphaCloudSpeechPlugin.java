// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/route.md, "Story: Choose where speech is processed"; spec/app/platform/index.md, "Story: Reach the phone's native capabilities"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.passwords.PasswordSurfaces;
import ai.eliza.plugins.signin.CredentialJson;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.SignInRegistration;
import ai.eliza.voice.SpeechStreamBridgePlugin;
import android.Manifest;
import android.content.Context;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * eliza's Cloud speech relay under Alpha's identity: the reviewed origin and the signed-in key of each cloud
 * the sign-in registration names, read from the phone's own custody, and a session that ends as soon as a
 * password surface opens. Also hosts Alpha's immediate-capture unified streaming voice bridge.
 */
@CapacitorPlugin(name = "ElizaCloudSpeech", permissions = { @Permission(alias = "microphone", strings = { Manifest.permission.RECORD_AUDIO }) })
public class AlphaCloudSpeechPlugin extends SpeechStreamBridgePlugin {
 private static final String SIGN_IN = "ElizaSignIn";
 private AlphaCloudSpeechAuthority authority;
 private AlphaUnifiedVoiceBridge unifiedBridge;
 private volatile boolean unifiedForeground = true;
 private static final class UnifiedStart {
  final PluginCall call;
  final String sessionId;
  final long epoch;
  final boolean muted;
  final AtomicBoolean opening = new AtomicBoolean();
  volatile boolean ready;

  UnifiedStart(PluginCall call, long epoch) {
   this.call = call;
   this.epoch = epoch;
   String session = call.getString("sessionId");
   sessionId = session == null || session.isBlank() ? UUID.randomUUID().toString() : session;
   muted = Boolean.TRUE.equals(call.getBoolean("muted", false));
  }
 }

 private final AtomicReference<UnifiedStart> pendingUnifiedStart = new AtomicReference<>();
 private final PasswordSurfaces.Listener secretSurface = visible -> {
  if (visible) {
   retireUnified("authority-changed", true);
   retireSpeechAuthority();
  }
 };

 @Override public void load() {
  super.load();
  authority = new AlphaCloudSpeechAuthority(origins(), origin -> DeviceCustody.reader(getContext(), origin), PasswordSurfaces::visible);
  unifiedBridge = new AlphaUnifiedVoiceBridge(new AlphaUnifiedVoiceBridge.Host() {
   @Override public Context context() { return getContext(); }
   @Override public String cloudOrigin(String environment) throws Exception { return AlphaCloudSpeechPlugin.this.cloudOrigin(environment); }
   @Override public AlphaUnifiedVoiceBridge.CredentialInfo readCredentialInfo(String environment, String credentialId, long epoch) throws Exception {
    Credential credential = readCredential(environment, credentialId, epoch);
    return credential == null ? null : new AlphaUnifiedVoiceBridge.CredentialInfo(credential.token, credential.expiresAt);
   }
   @Override public void reportCredentialRefused(String environment, String credentialId, String reason) {
    credentialRefused(environment, credentialId, reason);
   }
   @Override public long authorityEpoch() { return AlphaCloudSpeechPlugin.this.authorityEpoch(); }
   @Override public boolean sensitiveSurfaceActive() { return AlphaCloudSpeechPlugin.this.sensitiveSurfaceActive(); }
   @Override public boolean foreground() { return unifiedForeground; }
   @Override public void emit(String eventName, JSONObject data) {
    try {
     notifyListeners(eventName, data == null ? new JSObject() : JSObject.fromJSONObject(data));
    } catch (JSONException ignored) {
    }
   }
  });
  PasswordSurfaces.addListener(secretSurface);
 }

 @Override protected void handleOnResume() {
  unifiedForeground = true;
  super.handleOnResume();
  beginUnifiedVoice(pendingUnifiedStart.get());
 }

 @Override protected void handleOnPause() {
  unifiedForeground = false;
  retireUnified("paused", false);
  super.handleOnPause();
 }

 @Override protected void handleOnDestroy() {
  unifiedForeground = false;
  PasswordSurfaces.removeListener(secretSurface);
  rejectPendingUnified("cancelled");
  if (unifiedBridge != null) unifiedBridge.destroy();
  super.handleOnDestroy();
  if (authority != null) authority.close();
 }

 @Override @PluginMethod public void prewarmCloudSpeech(PluginCall call) {
  String environment = call.getString("environment");
  String credentialId = call.getString("credentialId");
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null && environment != null && !environment.isBlank()) {
   bridge.prewarm(environment, credentialId);
  }
  super.prewarmCloudSpeech(call);
 }

 @Override @PluginMethod public void startCloudSpeech(PluginCall call) {
  boolean emulatorOverride = BuildConfig.DEBUG && (AlphaVoiceEmulator.isEmulator() || AlphaDebugAudioFeed.shared().isActive());
  if (!emulatorOverride || getPermissionState("microphone") != PermissionState.GRANTED) {
   super.startCloudSpeech(call);
   return;
  }
  PluginCall wrapped = new PluginCall(null, call.getPluginId(), call.getCallbackId(), call.getMethodName(), call.getData()) {
   @Override public void resolve(JSObject data) {
    JSObject out = data == null ? new JSObject() : data;
    out.put("echoCancelled", true);
    call.resolve(out);
   }
   @Override public void resolve() { call.resolve(); }
   @Override public void reject(String msg, String code, Exception ex, JSObject data) { call.reject(msg, code, ex, data); }
  };
  super.startCloudSpeech(wrapped);
 }

 @PluginMethod public void startUnifiedVoice(PluginCall call) {
  if (!unifiedForeground || sensitiveSurfaceActive()) {
   call.reject("Voice is not in the foreground", "paused");
   return;
  }
  UnifiedStart request;
  try {
   request = new UnifiedStart(call, authorityEpoch());
  } catch (RuntimeException unavailable) {
   call.reject("Voice authority unavailable", "authority-changed");
   return;
  }
  UnifiedStart prior = pendingUnifiedStart.getAndSet(request);
  if (prior != null) prior.call.reject("Unified voice replaced", "cancelled");
  if (!request.muted && getPermissionState("microphone") != PermissionState.GRANTED) {
   if (!launch(call, () -> requestPermissionForAlias("microphone", call, "unifiedMicrophoneReady"))) {
    pendingUnifiedStart.compareAndSet(request, null);
   }
   return;
  }
  request.ready = true;
  beginUnifiedVoice(request);
 }

 @PermissionCallback void unifiedMicrophoneReady(PluginCall call) {
  UnifiedStart request = pendingUnifiedStart.get();
  if (request == null || request.call != call || request.ready) return;
  if (getPermissionState("microphone") != PermissionState.GRANTED) {
   rejectUnified(request, "Microphone permission denied", "permission-denied");
   return;
  }
  request.ready = true;
  beginUnifiedVoice(request);
 }

 private void beginUnifiedVoice(UnifiedStart request) {
  if (request == null || !request.ready || !unifiedForeground || pendingUnifiedStart.get() != request
    || !request.opening.compareAndSet(false, true)) return;
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge == null) {
   rejectUnified(request, "Unified voice unavailable", "unavailable");
   return;
  }
  PluginCall call = request.call;
  try {
   if (sensitiveSurfaceActive() || request.epoch != authorityEpoch()) {
    rejectUnified(request, "Voice authority changed", "authority-changed");
    return;
   }
   if (!request.muted && getPermissionState("microphone") != PermissionState.GRANTED) {
    rejectUnified(request, "Microphone permission denied", "permission-denied");
    return;
   }
   AlphaUnifiedVoiceBridge.StartResult result = bridge.start(
    new AlphaUnifiedVoiceBridge.StartConfig(request.sessionId, call.getString("environment", "production"),
     call.getString("credentialId", ""), call.getString("voiceId"), request.muted,
     !Boolean.FALSE.equals(call.getBoolean("tts", true)), Boolean.TRUE.equals(call.getBoolean("outputMuted", false))),
    request.epoch, () -> pendingUnifiedStart.get() == request
   );
   if (!pendingUnifiedStart.compareAndSet(request, null)) return;
   call.resolve(new JSObject()
    .put("sessionId", result.sessionId)
    .put("sampleRate", result.sampleRate)
    .put("echoCancelled", result.echoCancelled)
    .put("muted", result.muted)
    .put("transport", "unified"));
  } catch (Exception failure) {
   String message = failure.getMessage() == null ? "Unified voice could not start" : failure.getMessage();
   String code = "call-active".equals(message) ? "call-active" : "capture";
   rejectUnified(request, message, code);
  }
 }

 private void rejectUnified(UnifiedStart request, String message, String code) {
  if (pendingUnifiedStart.compareAndSet(request, null)) request.call.reject(message, code);
 }

 @PluginMethod public void updateUnifiedContext(PluginCall call) {
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null) {
   JSArray rawMessages = call.getArray("messages");
   JSONArray messages = rawMessages;
   bridge.updateContext(
    call.getString("sessionId"),
    call.getString("turnId"),
    messages,
    call.getString("voiceId"),
    call.getBoolean("tts"),
    call.getInt("maxTokens")
   );
  }
  call.resolve();
 }

 @PluginMethod public void commitUnifiedVoice(PluginCall call) {
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge == null) {
   call.reject("Unified voice unavailable", "unavailable");
   return;
  }
  JSArray rawMessages = call.getArray("messages");
  JSONArray messages = rawMessages;
  bridge.commit(
   call.getString("sessionId"),
   call.getString("turnId"),
   messages,
   call.getString("text"),
   call.getString("voiceId"),
   call.getBoolean("tts"),
   call.getInt("maxTokens")
  );
  call.resolve();
 }

 @PluginMethod public void cancelUnifiedVoice(PluginCall call) {
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null) {
   boolean discardAudio = Boolean.TRUE.equals(call.getBoolean("discardAudio", false));
   bridge.cancel(call.getString("sessionId"), call.getString("turnId"), discardAudio);
  }
  call.resolve();
 }

 @PluginMethod public void stopUnifiedVoice(PluginCall call) {
  String session = call.getString("sessionId");
  UnifiedStart request = pendingUnifiedStart.get();
  if (request != null && (session == null || session.isBlank() || request.sessionId.equals(session))) {
   rejectUnified(request, "Unified voice stopped", "cancelled");
  }
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null) bridge.stop(session);
  call.resolve();
 }

 @PluginMethod public void setUnifiedVoiceMuted(PluginCall call) {
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  boolean muted = Boolean.TRUE.equals(call.getBoolean("muted", false));
  boolean discardAudio = Boolean.TRUE.equals(call.getBoolean("discardAudio", false));
  boolean buffered = bridge != null && bridge.setMuted(call.getString("sessionId"), muted, discardAudio);
  call.resolve(new JSObject().put("hasBufferedAudio", buffered));
 }

 @PluginMethod public void setUnifiedVoiceOutputMuted(PluginCall call) {
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null) {
   bridge.setOutputMuted(call.getString("sessionId"), Boolean.TRUE.equals(call.getBoolean("muted", false)));
  }
  call.resolve();
 }

 @PluginMethod public void streamUnifiedTextTurn(PluginCall call) {
  if (!unifiedForeground || sensitiveSurfaceActive()) {
   call.reject("Voice is not in the foreground", "paused");
   return;
  }
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge == null) {
   call.reject("Unified voice unavailable", "unavailable");
   return;
  }
  String turnId = call.getString("turnId");
  if (turnId == null || turnId.isBlank()) turnId = UUID.randomUUID().toString();
  String sessionId = call.getString("sessionId");
  if (sessionId == null || sessionId.isBlank()) sessionId = "text:" + turnId.trim();
  String environment = call.getString("environment", "production");
  String credentialId = call.getString("credentialId", "");
  String text = call.getString("text");
  JSArray rawMessages = call.getArray("messages");
  JSONArray messages = rawMessages;
  String voiceId = call.getString("voiceId");
  Integer maxTokens = call.getInt("maxTokens");
  try {
   bridge.streamTextTurn(sessionId, environment, credentialId, turnId, text, messages, voiceId, maxTokens);
   call.resolve(new JSObject().put("sessionId", sessionId).put("turnId", turnId.trim()));
  } catch (Exception failure) {
   String message = failure.getMessage() == null ? "Unified text turn unavailable" : failure.getMessage();
   call.reject(message, "unavailable");
  }
 }

 @PluginMethod public void cancelUnifiedTextTurn(PluginCall call) {
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null) {
   bridge.cancelTextTurn(call.getString("turnId"));
  }
  call.resolve();
 }

 private void rejectPendingUnified(String reason) {
  UnifiedStart request = pendingUnifiedStart.getAndSet(null);
  if (request != null) request.call.reject("Unified voice stopped", reason);
 }

 private void retireUnified(String reason, boolean rejectPending) {
  if (rejectPending) {
   rejectPendingUnified(reason);
  }
  AlphaUnifiedVoiceBridge bridge = unifiedBridge;
  if (bridge != null) bridge.retireAllAsync(reason);
 }

 @Override protected String cloudOrigin(String environment) { return authority.origin(environment); }

 @Override protected Credential readCredential(String environment, String expectedId, long epoch) {
  CredentialReader.Credential key = authority.read(environment, expectedId, epoch);
  return new Credential(key.value(), key.keyExpiresAt());
 }

 @Override protected long authorityEpoch() { return authority.epoch(); }

 @Override protected boolean sensitiveSurfaceActive() { return PasswordSurfaces.visible(); }

 @Override protected void credentialRefused(String environment, String credentialId, String reason) { authority.refused(environment, credentialId, reason); }

 void cancelReadingSpeech(String requestId) {
  if (requestId == null || requestId.isBlank()) return;
  retireSpeechAuthority();
 }

 // spec/app/voice/index.md, "Cloud's plan and rate limits are recorded on the route"
 @Override protected JSObject limitData(int status, String retryAfter, String body) {
  if (status != 429) return null;
  long wait = AlphaUnifiedVoiceBridge.parseRetryAfterMs(retryAfter);
  return wait > 0 ? new JSObject().put("retryAfterMs", (int) wait) : null;
 }

 @Override protected String diagnosticFormat() { return "alpha-cloud-stream-timing-v1"; }

 void onOverlayResume() { handleOnResume(); }
 void onOverlayPause() { handleOnPause(); }
 void onOverlayDestroy() { handleOnDestroy(); }

 private Map<String, String> origins() {
  Map<String, String> origins = new HashMap<>();
  try {
   com.getcapacitor.Bridge bridge = getBridge();
   com.getcapacitor.CapConfig capConfig = bridge == null ? null : bridge.getConfig();
   com.getcapacitor.PluginConfig pluginConfig = capConfig == null ? null : capConfig.getPluginConfiguration(SIGN_IN);
   org.json.JSONObject json = pluginConfig == null ? null : pluginConfig.getConfigJSON();
   if (json == null) json = loadSignInConfigFromAssets();
   if (json != null) {
    String config = json.toString();
    for (SignInRegistration.Environment environment : SignInRegistration.parse(CredentialJson.object(CredentialJson.parse(config), SIGN_IN)).environments())
     origins.put(environment.name, environment.apiOrigin);
   }
  } catch (IllegalArgumentException | NullPointerException refused) {
   origins.clear();
  }
  if (origins.isEmpty() && BuildConfig.CLOUD_API_ORIGIN != null && !BuildConfig.CLOUD_API_ORIGIN.isBlank()) {
   origins.put("production", BuildConfig.CLOUD_API_ORIGIN);
  }
  return origins;
 }

 private org.json.JSONObject loadSignInConfigFromAssets() {
  try (java.io.InputStream in = getContext().getAssets().open("capacitor.config.json")) {
   byte[] bytes = AlphaUtil.readBounded(in, 256 * 1024, null);
   org.json.JSONObject root = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
   org.json.JSONObject plugins = root.optJSONObject("plugins");
   return plugins == null ? null : plugins.optJSONObject(SIGN_IN);
  } catch (Exception unavailable) {
   return null;
  }
 }
}
