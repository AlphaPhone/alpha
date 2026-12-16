// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/phone/voicemail.md, "Story: Read what was said"
package ai.alphacompute.alphaphone;

import ai.eliza.plugins.messages.VoicemailPcm;
import ai.eliza.plugins.messages.VoicemailStore;
import ai.eliza.plugins.media.RecordingWindow;
import ai.eliza.plugins.passwords.PasswordSurfaces;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.os.agent.AgentCredentials.Account;
import ai.eliza.voice.LocalSpeechBridgePlugin;
import ai.eliza.voice.RecordingPcm;
import android.Manifest;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.os.UserManager;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import java.io.IOException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

@CapacitorPlugin(name = "AlphaVoiceCloud",
  permissions = @Permission(alias = "microphone", strings = Manifest.permission.RECORD_AUDIO))
public class AlphaLocalSpeechPlugin extends LocalSpeechBridgePlugin {
 private static final String READ_VOICEMAIL = "com.android.voicemail.permission.READ_VOICEMAIL";
 private static final int WINDOW_SAMPLES = VoicemailPcm.SAMPLE_RATE * 60;
 private static final int TRANSCRIPT_LIMIT = 8_000;
 private volatile boolean screenHeld;
 private final PasswordSurfaces.Listener secretSurface = visible -> {
  if (visible) {
   screenHeld = false;
   keepScreenOn(false);
   stopVoicemailRead();
   retireSpeechAuthority();
  }
 };
 private CredentialReader.Subscription speechOwner;
 private Account heldSpeechOwner;
 private final Object voicemailLock = new Object();
 private VoicemailRead activeVoicemail, nextVoicemail;
 private volatile String activeLocalCaptureId;
 private volatile String pendingLocalCaptureId;
 private volatile boolean pendingLocalEchoCancel;
 private volatile boolean activeLocalEchoCancelled;
 private volatile boolean localPlaybackActive;
 private volatile long localPlaybackStartedAtMs;
 private volatile boolean localPlaybackBargeLatched;
 private final Object localBargeInLock = new Object();
 private static final float DEFAULT_LOCAL_PEAK_FLOOR = 0.03f;
 private static final float MIN_LOCAL_PEAK_FLOOR = 0.015f;
 private static final float MAX_LOCAL_PEAK_FLOOR = 0.25f;
 private static final long LOCAL_BARGE_WARMUP_MS = 180L;
 private static final double LOCAL_SPEECH_EDGE_MIN_PEAK = 0.06d;
 private static final double LOCAL_PEAK_ONLY_MIN_PEAK = 0.14d;
 private float localPeakFloor = DEFAULT_LOCAL_PEAK_FLOOR;
 private final AlphaVoiceVad localBargeInVad = BuildConfig.DEBUG ? new AlphaVoiceVad() : null;
 private final AtomicInteger consecutiveLocalSpeechEvents = new AtomicInteger();
 private final AlphaDebugAudioFeed.InjectionListener debugInjectionListener = this::handleDebugLocalInjection;

 enum Storage {
  RENDERER("alpha-cloud"), OVERLAY("alpha-overlay"), SHEET("alpha-sheet"), BROKER("alpha-broker");

  final String recordingPrefix;
  final String playbackPrefix;

  Storage(String prefix) {
   recordingPrefix = prefix + "-voice-";
   playbackPrefix = prefix + "-tts-";
  }
 }

 public AlphaLocalSpeechPlugin() {
  this(Storage.RENDERER);
 }

 AlphaLocalSpeechPlugin(Storage storage) {
  this(storage, "");
 }

 AlphaLocalSpeechPlugin(Storage storage, String namespace) {
  super(namespace + storage.recordingPrefix, namespace + storage.playbackPrefix);
 }

 @Override public void load() {
  super.load();
  PasswordSurfaces.addListener(secretSurface);
  var credentials = new AlphaAgentCredentials(getContext());
  heldSpeechOwner = AlphaTalkTransport.effectiveAccount(getContext(), credentials);
  speechOwner = credentials.reader().listen(notice -> mainHandler().post(() -> {
   if (destroyed()) return;
   Account current = AlphaTalkTransport.effectiveAccount(getContext(), credentials);
   if (!Objects.equals(current, heldSpeechOwner)) {
    heldSpeechOwner = current;
    retireSpeechAuthority();
   }
  }));
  if (BuildConfig.DEBUG) {
   AlphaDebugAudioFeed.shared().addListener(debugInjectionListener);
  }
 }

 @Override @PluginMethod public void startLiveCapture(PluginCall call) {
  String captureId = call.getString("captureId", "");
  boolean echoCancelRequested = Boolean.TRUE.equals(call.getBoolean("echoCancel", false));
  activeLocalEchoCancelled = false;
  pendingLocalCaptureId = null;
  pendingLocalEchoCancel = false;
  consecutiveLocalSpeechEvents.set(0);
  synchronized (localBargeInLock) {
   localPeakFloor = DEFAULT_LOCAL_PEAK_FLOOR;
  }
  if (captureId != null && !captureId.isBlank()) {
   activeLocalCaptureId = captureId;
   if (localBargeInVad != null) localBargeInVad.reset();
  }
  if (getPermissionState("microphone") != PermissionState.GRANTED) {
   pendingLocalCaptureId = captureId;
   pendingLocalEchoCancel = echoCancelRequested;
   super.startLiveCapture(call);
   return;
  }
  boolean emulatorOverride = BuildConfig.DEBUG && (AlphaVoiceEmulator.isEmulator() || AlphaDebugAudioFeed.shared().isActive());
  PluginCall wrapped = new PluginCall(null, call.getPluginId(), call.getCallbackId(), call.getMethodName(), call.getData()) {
   @Override public void resolve(JSObject result) {
    JSObject out = result == null ? new JSObject() : result;
    if (emulatorOverride) {
     out.put("echoCancelled", true);
    }
    if (Objects.equals(activeLocalCaptureId, captureId)) {
     activeLocalEchoCancelled = out.optBoolean("echoCancelled", false);
    }
    call.resolve(out);
   }
   @Override public void resolve() {
    if (Objects.equals(activeLocalCaptureId, captureId)) {
     activeLocalEchoCancelled = emulatorOverride;
    }
    call.resolve();
   }
   @Override public void reject(String msg, String code, Exception ex, JSObject data) {
    if (Objects.equals(activeLocalCaptureId, captureId)) {
     activeLocalCaptureId = null;
     activeLocalEchoCancelled = false;
    }
    call.reject(msg, code, ex, data);
   }
  };
  super.startLiveCapture(wrapped);
 }

 @Override @PluginMethod public void stopLiveCapture(PluginCall call) {
  String captureId = call.getString("captureId", "");
  if (captureId == null || captureId.isBlank() || Objects.equals(activeLocalCaptureId, captureId)) {
   activeLocalCaptureId = null;
   pendingLocalCaptureId = null;
   pendingLocalEchoCancel = false;
   activeLocalEchoCancelled = false;
   if (localBargeInVad != null) localBargeInVad.reset();
   synchronized (localBargeInLock) {
    localPeakFloor = DEFAULT_LOCAL_PEAK_FLOOR;
   }
   consecutiveLocalSpeechEvents.set(0);
  }
  super.stopLiveCapture(call);
 }

 boolean isLocalSpeakerBusy() {
  return speakerBusy();
 }

 void markLocalPlaybackStarted() {
  localPlaybackActive = true;
  localPlaybackStartedAtMs = SystemClock.elapsedRealtime();
  localPlaybackBargeLatched = false;
  synchronized (localBargeInLock) {
   localPeakFloor = DEFAULT_LOCAL_PEAK_FLOOR;
  }
  if (localBargeInVad != null) localBargeInVad.onPlaybackStarted();
  consecutiveLocalSpeechEvents.set(0);
 }

 @Override @PluginMethod public void play(PluginCall call) {
  markLocalPlaybackStarted();
  PluginCall wrapped = new PluginCall(null, call.getPluginId(), call.getCallbackId(), call.getMethodName(), call.getData()) {
   @Override public void resolve(JSObject result) {
    call.resolve(result);
   }
   @Override public void resolve() {
    call.resolve();
   }
   @Override public void reject(String msg, String code, Exception ex, JSObject data) {
    if (!isLocalSpeakerBusy()) {
     localPlaybackActive = false;
     localPlaybackBargeLatched = false;
     consecutiveLocalSpeechEvents.set(0);
    }
    call.reject(msg, code, ex, data);
   }
  };
  super.play(wrapped);
 }

 @Override protected void notifyListeners(String eventName, JSObject data, boolean retainUntilConsumed) {
  if ("liveCaptureEnded".equals(eventName)) {
   String endedId = data == null ? null : data.getString("captureId");
   if (endedId == null || Objects.equals(activeLocalCaptureId, endedId)) {
    activeLocalCaptureId = null;
    pendingLocalCaptureId = null;
    pendingLocalEchoCancel = false;
    activeLocalEchoCancelled = false;
    synchronized (localBargeInLock) {
     localPeakFloor = DEFAULT_LOCAL_PEAK_FLOOR;
    }
    consecutiveLocalSpeechEvents.set(0);
   }
  } else if ("playbackSegmentStarted".equals(eventName)) {
   markLocalPlaybackStarted();
  } else if ("playbackEnded".equals(eventName) || "playbackStopped".equals(eventName) || "playbackFailed".equals(eventName)) {
   localPlaybackActive = false;
   localPlaybackBargeLatched = false;
   consecutiveLocalSpeechEvents.set(0);
  } else if ("liveCaptureFrames".equals(eventName) && data != null) {
   String frameCaptureId = data.getString("captureId");
   if (!activeLocalEchoCancelled && frameCaptureId != null && Objects.equals(pendingLocalCaptureId, frameCaptureId)) {
    pendingLocalCaptureId = null;
    boolean emulator = BuildConfig.DEBUG && (AlphaVoiceEmulator.isEmulator() || AlphaDebugAudioFeed.shared().isActive());
    activeLocalEchoCancelled = pendingLocalEchoCancel && (AcousticEchoCanceler.isAvailable() || emulator);
   }
   boolean speakingNow = localPlaybackActive || isLocalSpeakerBusy();
   if (speakingNow) {
    if (!localPlaybackActive && !localPlaybackBargeLatched) {
     markLocalPlaybackStarted();
    }
    if (!localPlaybackBargeLatched) {
     inspectLocalBargeIn(data);
    }
   } else if (localPlaybackBargeLatched) {
    localPlaybackBargeLatched = false;
   }
  }
  deliverPluginEvent(eventName, data, retainUntilConsumed);
 }

 protected void deliverPluginEvent(String eventName, JSObject data, boolean retainUntilConsumed) {
  super.notifyListeners(eventName, data, retainUntilConsumed);
 }

 private void inspectLocalBargeIn(JSObject data) {
  if (!activeLocalEchoCancelled || localPlaybackBargeLatched) return;
  String captureId = data.getString("captureId");
  if (captureId == null || captureId.isBlank() || !Objects.equals(activeLocalCaptureId, captureId)) return;
  boolean speechEdge = false;
  JSONArray vad = data.optJSONArray("vad");
  if (vad != null) {
   for (int i = 0; i < vad.length(); i++) {
    JSONObject edge = vad.optJSONObject(i);
    if (edge != null && "speech-start".equals(edge.optString("type"))) {
     speechEdge = true;
     break;
    }
   }
  }
  double peak = data.optDouble("peak", 0.0d);
  long elapsedMs = SystemClock.elapsedRealtime() - localPlaybackStartedAtMs;
  boolean triggered = false;
  synchronized (localBargeInLock) {
   if (elapsedMs < LOCAL_BARGE_WARMUP_MS) {
    localPeakFloor = Math.max(MIN_LOCAL_PEAK_FLOOR, Math.min(MAX_LOCAL_PEAK_FLOOR, localPeakFloor + 0.20f * ((float) peak - localPeakFloor)));
    consecutiveLocalSpeechEvents.set(0);
    return;
   }
   double speechThreshold = Math.max(LOCAL_SPEECH_EDGE_MIN_PEAK, localPeakFloor * 1.6d);
   double peakOnlyThreshold = Math.max(LOCAL_PEAK_ONLY_MIN_PEAK, localPeakFloor * 2.2d);
   if (speechEdge && peak >= speechThreshold) {
    consecutiveLocalSpeechEvents.set(0);
    localPlaybackBargeLatched = true;
    triggered = true;
   } else if (peak >= peakOnlyThreshold) {
    if (consecutiveLocalSpeechEvents.incrementAndGet() >= 2) {
     consecutiveLocalSpeechEvents.set(0);
     localPlaybackBargeLatched = true;
     triggered = true;
    }
   } else {
    float alpha = peak < localPeakFloor ? 0.25f : 0.12f;
    localPeakFloor = Math.max(MIN_LOCAL_PEAK_FLOOR, Math.min(MAX_LOCAL_PEAK_FLOOR, localPeakFloor + alpha * ((float) peak - localPeakFloor)));
    consecutiveLocalSpeechEvents.set(0);
   }
  }
  if (triggered) {
   triggerLocalBargeIn(captureId, (float) peak);
  }
 }

 private void triggerLocalBargeIn(String captureId, float peak) {
  localPlaybackActive = false;
  PluginCall stopCall = new PluginCall(null, "AlphaVoiceCloud", "barge-in-" + UUID.randomUUID(), "stopPlayback", new JSObject()) {
   @Override public void resolve(JSObject result) {}
   @Override public void resolve() {}
   @Override public void reject(String msg, String code, Exception ex, JSObject data) {}
  };
  stopPlayback(stopCall);
  JSObject bargeEvent = new JSObject()
   .put("captureId", captureId)
   .put("reason", "voiceOnset")
   .put("level", (double) peak)
   .put("atMs", System.currentTimeMillis());
  deliverPluginEvent("liveCaptureBargeIn", bargeEvent, false);
 }

 private void handleDebugLocalInjection(byte[] pcm16, String transcript) {
  if (!BuildConfig.DEBUG || destroyed() || localBargeInVad == null) return;
  String captureId = activeLocalCaptureId;
  if (captureId == null || captureId.isBlank()) return;
  boolean speakingNow = localPlaybackActive || speakerBusy();
  boolean triggered = false;
  float maxPeak = 0f;
  localBargeInVad.onPlaybackStarted();
  for (int offset = 0; offset + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= pcm16.length; offset += AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
   AlphaVoiceVad.Decision decision = localBargeInVad.processPcm16(pcm16, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, speakingNow);
   if (decision.peak > maxPeak) maxPeak = decision.peak;
   if (decision.bargeInTriggered) triggered = true;
  }
  final float peak = maxPeak;
  final boolean shouldBarge = speakingNow && (triggered || peak >= 0.15f);
  mainHandler().post(() -> {
   if (destroyed() || !Objects.equals(activeLocalCaptureId, captureId)) return;
   JSONArray vadEdges = new JSONArray();
   try {
    vadEdges.put(new JSONObject().put("type", "speech-start").put("timestampMs", System.currentTimeMillis()));
   } catch (Exception ignored) {
   }
   deliverPluginEvent("liveCaptureFrames", new JSObject()
    .put("captureId", captureId)
    .put("vad", vadEdges)
    .put("peak", (double) peak), false);
   if (shouldBarge) {
    triggerLocalBargeIn(captureId, peak);
   }
   if (transcript != null && !transcript.isBlank()) {
    String turnId = "debug-" + UUID.randomUUID();
    JSObject soFar = new JSObject()
     .put("turnId", turnId)
     .put("text", transcript.trim())
     .put("heardMs", 320)
     .put("levelDbfs", -18.0d);
    deliverPluginEvent("liveCaptureTranscript", new JSObject()
     .put("captureId", captureId)
     .put("soFar", soFar), false);
    JSObject finalObj = new JSObject()
     .put("turnId", turnId)
     .put("text", transcript.trim())
     .put("mode", "debug-injected")
     .put("levelDbfs", -18.0d);
    deliverPluginEvent("liveCaptureTranscript", new JSObject()
     .put("captureId", captureId)
     .put("final", finalObj), false);
   }
  });
 }

 @Override protected ResidentRoute residentRoute(String ownerId) {
  return () -> AlphaTalkTransport.open(getContext());
 }

 @Override protected boolean residentTransport() {
  return AlphaTalkTransport.available();
 }

 @Override protected boolean sensitiveSurfaceActive() {
  return PasswordSurfaces.visible();
 }

 protected boolean isHeadlessHost() {
  return false;
 }

 void cancelReadingSpeech(String requestId) {
  cancelBrowserSpeech(requestId);
 }

 private boolean speechInFront() {
  return (isHeadlessHost()
    || AlphaDevicePlugin.shareForeground(getActivity())
    || ai.alphacompute.alphaphone.overlay.AlphaOverlayHostPlugin.isOverlayForeground(getContext()))
   && !PasswordSurfaces.visible();
 }

 void onOverlayResume() { handleOnResume(); }
 void onOverlayPause() { handleOnPause(); }
 void onOverlayDestroy() { handleOnDestroy(); }

 @Override @PluginMethod public void holdSpeechEngine(PluginCall call) {
  if (!destroyed() && !PasswordSurfaces.visible()) {
   screenHeld = true;
   keepScreenOn(true);
  }
  super.holdSpeechEngine(call);
 }

 @Override @PluginMethod public void releaseSpeechEngineHold(PluginCall call) {
  screenHeld = false;
  keepScreenOn(false);
  super.releaseSpeechEngineHold(call);
 }

 @Override public void removeAllListeners() {
  screenHeld = false;
  keepScreenOn(false);
  super.removeAllListeners();
 }

 protected void keepScreenOn(boolean on) {
  com.getcapacitor.Bridge bridge = getBridge();
  android.webkit.WebView page = bridge == null ? null : bridge.getWebView();
  if (page != null) mainHandler().post(() -> page.setKeepScreenOn(on));
 }

 @PluginMethod public void dictationForeground(PluginCall call) {
  mainHandler().post(() -> call.resolve(new JSObject().put("available", speechInFront())));
 }

 @PluginMethod public void synthesizeLocalBrowserReading(PluginCall call) {
  mainHandler().post(() -> {
   if (!"device".equals(call.getString("execution")) || !speechInFront()) {
    call.reject("Reading approval expired");
    return;
   }
   if (speakerBusy()) {
    call.reject("Speaker is in use", "playback-busy");
    return;
   }
   try {
    var browser = (AlphaBrowserPlugin) getBridge().getPlugin("AlphaBrowser").getInstance();
    synthesizeReviewed(call, browser.consumeReading(call));
   } catch (Exception unavailable) {
    call.reject("Reading approval expired");
   }
  });
 }

 void cancelBrowserSpeech(String requestId) {
  if (requestId == null || requestId.isBlank()) return;
  Runnable stop = () -> {
   if (destroyed()) return;
   cancelSpeech(requestId);
   notifyListeners("playbackStopped", new JSObject().put("requestId", requestId));
  };
  if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) stop.run();
  else mainHandler().post(stop);
 }

 @Override @PluginMethod public void transcribeLocalRecording(PluginCall call) {
  if (!Boolean.TRUE.equals(call.getBoolean("automatic", false))) {
   super.transcribeLocalRecording(call);
   return;
  }
  mainHandler().post(() -> {
   if (speechInFront()) super.transcribeLocalRecording(call);
   else call.reject("Open Alpha to transcribe the recording.", "dictation-obscured");
  });
 }

 /** Recognize one selected Notes recording window without transferring audio to the renderer. */
 @PluginMethod public void transcribeSavedNote(PluginCall call) {
  final String recordingId = call.getString("recordingId");
  final String noteId = call.getString("noteId");
  final Long offset = noteMilliseconds(call, "offsetMs");
  final Long duration = noteMilliseconds(call, "durationMs");
  transcribeNoteWindow(call, cancelled -> {
   BooleanSupplier retired = () -> cancelled.getAsBoolean() || !speechInFront();
   if (retired.getAsBoolean() || AlphaNotesPlugin.inCall(getContext())) throw new IOException();
   try (RecordingWindow window = RecordingWindow.open(AlphaNotesPlugin.recordings(getContext()), getContext().getCacheDir(),
       "noteId", recordingId, noteId, offset, duration, retired)) {
    if (window.empty) throw new IOException();
    byte[] decoded = RecordingPcm.decode(window.file, retired);
    try {
     window.check();
     if (retired.getAsBoolean()) throw new IOException();
     return decoded;
    } catch (Exception failure) {
     Arrays.fill(decoded, (byte) 0);
     throw failure;
    }
   }
  });
 }

 void transcribeNoteWindow(PluginCall call, WavSource source) {
  if (!call.getString("requestId", "").startsWith("notes-") || !speechInFront()) {
   call.reject("Open Notes to transcribe the recording.");
   return;
  }
  call.getData().put("replace", false);
  transcribeSuppliedWav(call, source);
 }

 private static Long noteMilliseconds(PluginCall call, String key) {
  Object number = call.getData().opt(key);
  return number instanceof Integer || number instanceof Long ? ((Number) number).longValue() : null;
 }

 @PluginMethod public void transcribeVoicemail(PluginCall call) {
  final long id;
  final String requestId;
  try {
   id = VoicemailStore.row(call.getString("id"));
   requestId = required(call.getString("requestId"), 128);
   if (id <= 0 || !requestId.startsWith("voicemail-") || !mayReadVoicemail()) throw new IllegalArgumentException();
  } catch (RuntimeException refused) {
   call.reject("Voicemail transcription unavailable.");
   return;
  }
  VoicemailRead read = new VoicemailRead(call, id, requestId);
  synchronized (voicemailLock) {
   if (activeVoicemail != null) {
    // The SDK voice gate still owns the cancelled request until its worker settles.
    if (activeVoicemail.retired && nextVoicemail == null && !activeVoicemail.requestId.equals(requestId)) {
     nextVoicemail = read;
    } else call.reject("Another voicemail is being transcribed.");
    return;
   }
   activeVoicemail = read;
  }
  read.next();
 }

 @PluginMethod public void cancelVoicemailTranscription(PluginCall call) {
  String id = call.getString("requestId");
  VoicemailRead read = null, waiting = null;
  synchronized (voicemailLock) {
   if (activeVoicemail != null && activeVoicemail.requestId.equals(id)) {
    read = activeVoicemail;
    read.retired = true;
   } else if (nextVoicemail != null && nextVoicemail.requestId.equals(id)) {
    waiting = nextVoicemail;
    nextVoicemail = null;
    waiting.retired = true;
   }
  }
  if (read != null) {
   read.cancel.cancel();
   mainHandler().post(() -> cancelSpeech(id));
  }
  if (waiting != null) waiting.refuse();
  call.resolve();
 }

 @Override protected void handleOnResume() {
  super.handleOnResume();
  if (screenHeld && !destroyed() && !PasswordSurfaces.visible()) keepScreenOn(true);
 }

 @Override protected void handleOnPause() {
  keepScreenOn(false);
  stopVoicemailRead();
  super.handleOnPause();
 }

 @Override protected void handleOnDestroy() {
  screenHeld = false;
  keepScreenOn(false);
  PasswordSurfaces.removeListener(secretSurface);
  if (BuildConfig.DEBUG) {
   AlphaDebugAudioFeed.shared().removeListener(debugInjectionListener);
  }
  activeLocalCaptureId = null;
  pendingLocalCaptureId = null;
  pendingLocalEchoCancel = false;
  activeLocalEchoCancelled = false;
  localPlaybackActive = false;
  localPlaybackBargeLatched = false;
  synchronized (localBargeInLock) {
   localPeakFloor = DEFAULT_LOCAL_PEAK_FLOOR;
  }
  consecutiveLocalSpeechEvents.set(0);
  if (speechOwner != null) speechOwner.close();
  stopVoicemailRead();
  super.handleOnDestroy();
 }

 private void stopVoicemailRead() {
  VoicemailRead read, waiting;
  synchronized (voicemailLock) {
   read = activeVoicemail;
   waiting = nextVoicemail;
   nextVoicemail = null;
   if (read != null) read.retired = true;
   if (waiting != null) waiting.retired = true;
  }
  if (read != null) read.cancel.cancel();
  if (waiting != null) waiting.refuse();
 }

 private boolean mayReadVoicemail() {
  Context context = getContext();
  if (!AlphaImageCapability.verified(context) || !AlphaDevicePlugin.shareForeground(getActivity()) || PasswordSurfaces.visible()) return false;
  UserManager users = context.getSystemService(UserManager.class);
  if (users == null || (Build.VERSION.SDK_INT >= 31 && !users.isUserForeground())) return false;
  if (!Boolean.FALSE.equals(AlphaCallState.read(context).inCall)) return false;
  RoleManager roles = context.getSystemService(RoleManager.class);
  return (roles != null && roles.isRoleAvailable(RoleManager.ROLE_DIALER) && roles.isRoleHeld(RoleManager.ROLE_DIALER))
   || context.checkSelfPermission(READ_VOICEMAIL) == PackageManager.PERMISSION_GRANTED;
 }

 /** Each recognized window shares one foreground request and one bounded provider decode. */
 private final class VoicemailRead {
  private final PluginCall owner;
  private final long id;
  private final String requestId;
  private final CancellationSignal cancel = new CancellationSignal();
  private final StringBuilder text = new StringBuilder();
  private byte[] pcm;
  private int offset = VoicemailPcm.WAV_HEADER_BYTES;
  private int windowBytes;
  private volatile boolean retired;

  VoicemailRead(PluginCall owner, long id, String requestId) {
   this.owner = owner;
   this.id = id;
   this.requestId = requestId;
  }

  private boolean current() {
   synchronized (voicemailLock) {
    if (retired || activeVoicemail != this) return false;
   }
   return mayReadVoicemail();
  }

  private void next() {
   try {
    if (!current()) { finish(false); return; }
   } catch (RuntimeException unavailable) {
    finish(false);
    return;
   }
   JSObject input = new JSObject().put("requestId", requestId).put("replace", false);
   PluginCall window = new PluginCall(null, owner.getPluginId(), owner.getCallbackId(), owner.getMethodName(), input) {
    @Override public void resolve(JSObject result) { heard(result.getString("text", "")); }
    @Override public void resolve() { finish(false); }
    @Override public void reject(String message, String code, Exception cause, JSObject data) { finish(false); }
   };
   transcribeSuppliedWav(window, this::wav);
  }

  private byte[] wav(BooleanSupplier cancelled) throws Exception {
   if (cancelled.getAsBoolean() || !current()) throw new IOException();
   boolean needLoad;
   synchronized (voicemailLock) {
    if (retired || activeVoicemail != this) throw new IOException();
    needLoad = pcm == null;
   }
   if (needLoad) {
    String data = VoicemailStore.pcm(getContext(), id, cancel).getString("data");
    if (data == null || data.length() > (VoicemailPcm.MAX_WAV_BYTES + 2) / 3 * 4) throw new IOException();
    byte[] decoded = Base64.getDecoder().decode(data);
    int bytes = decoded.length - offset;
    if (bytes <= 0 || (bytes & 1) != 0 || decoded.length > VoicemailPcm.MAX_WAV_BYTES) {
     Arrays.fill(decoded, (byte) 0);
     throw new IOException();
    }
    // Balance the windows so that the last one is never shorter than the recognizer's minimum.
    int samples = bytes / 2;
    int windows = (samples + WINDOW_SAMPLES - 1) / WINDOW_SAMPLES;
    int computedWindow = 2 * ((samples + windows - 1) / windows);
    synchronized (voicemailLock) {
     if (retired || activeVoicemail != this) {
      Arrays.fill(decoded, (byte) 0);
      throw new IOException();
     }
     if (pcm == null) {
      pcm = decoded;
      windowBytes = computedWindow;
     } else {
      Arrays.fill(decoded, (byte) 0);
     }
    }
   }
   if (cancelled.getAsBoolean() || !current()) throw new IOException();
   synchronized (voicemailLock) {
    if (retired || activeVoicemail != this || pcm == null) throw new IOException();
    int length = Math.min(windowBytes, pcm.length - offset);
    if (length <= 0) throw new IOException();
    byte[] header = VoicemailPcm.wavHeader(length);
    byte[] window = Arrays.copyOf(header, header.length + length);
    System.arraycopy(pcm, offset, window, header.length, length);
    offset += length;
    return window;
   }
  }

  private void heard(String result) {
   try {
    if (!current()) { finish(false); return; }
    String spoken = result == null ? "" : result.trim();
    if (!spoken.isEmpty() && text.length() < TRANSCRIPT_LIMIT) {
     if (!text.isEmpty()) text.append(' ');
     text.append(spoken, 0, Math.min(spoken.length(), TRANSCRIPT_LIMIT - text.length()));
    }
    boolean done;
    synchronized (voicemailLock) {
     done = pcm != null && offset >= pcm.length;
    }
    if (done) finish(true);
    else next();
   } catch (RuntimeException unavailable) {
    finish(false);
   }
  }

  private void finish(boolean success) {
   VoicemailRead waiting;
   boolean publish;
   synchronized (voicemailLock) {
    if (pcm != null) {
     Arrays.fill(pcm, (byte) 0);
     pcm = null;
    }
    if (activeVoicemail != this) return;
    publish = success && !retired;
    waiting = nextVoicemail;
    activeVoicemail = waiting;
    nextVoicemail = null;
   }
   try {
    if (publish) owner.resolve(new JSObject().put("text", text.toString()));
    else refuse();
   } finally {
    if (waiting != null) waiting.next();
   }
  }

  private void refuse() { owner.reject("Voicemail transcription unavailable."); }
 }
}
