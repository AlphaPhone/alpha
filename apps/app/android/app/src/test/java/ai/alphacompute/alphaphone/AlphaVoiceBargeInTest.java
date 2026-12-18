package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.SystemClock;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.PluginCall;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAudioRecord;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowSystemClock;

/**
 * End-to-end Robolectric verification of {@link AlphaVoiceBridge},
 * {@link AlphaVoiceVad}, {@link AlphaDebugAudioFeed}, {@link AlphaDebugVoiceReceiver},
 * and {@link AlphaVoiceEmulator} over real loopback HTTP NDJSON and RFC 6455 WebSocket servers.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaVoiceBargeInTest {
 private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

 private AlphaVoiceBridge bridge;
 private ServerSocket server;
 private Thread serverThread;
 private final AtomicReference<Throwable> serverFailure = new AtomicReference<>();

 @Before public void setUp() {
  serverFailure.set(null);
  ShadowBuild.setFingerprint("google/sdk_phone64_arm64/emu64a:15/AP3A/1234:userdebug/dev-keys");
  ShadowBuild.setModel("Android SDK built for arm64");
  ShadowBuild.setProduct("sdk_phone64_arm64");
  ShadowBuild.setHardware("ranchu");
  ShadowBuild.setDevice("emu64a");
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO);
  ShadowAudioRecord.setSource(new RealTimeSilentMicrophone());
  AlphaDebugAudioFeed.shared().clear();
 }

 @After public void tearDown() {
  AlphaDebugAudioFeed.shared().clear();
  if (bridge != null) {
   bridge.destroy();
   bridge = null;
  }
  if (server != null) {
   try {
    server.close();
   } catch (IOException ignored) {
   }
   server = null;
  }
  if (serverThread != null) {
   serverThread.interrupt();
   serverThread = null;
  }
  ShadowAudioRecord.clearSource();
 }

 /** A microphone that delivers silence at the capture rate, as a real {@code AudioRecord} blocks until each frame is recorded. */
 private static final class RealTimeSilentMicrophone implements ShadowAudioRecord.AudioRecordSource {
  private static final int BYTES_PER_MS = 32;

  @Override public int readInByteArray(byte[] audioData, int offsetInBytes, int sizeInBytes, boolean isBlocking) {
   try {
    Thread.sleep(Math.max(1, sizeInBytes / BYTES_PER_MS));
   } catch (InterruptedException interrupted) {
    Thread.currentThread().interrupt();
    return 0;
   }
   Arrays.fill(audioData, offsetInBytes, offsetInBytes + sizeInBytes, (byte) 0);
   return sizeInBytes;
  }
 }

 private static final class PermissionHost extends AlphaCloudSpeechPlugin {
  PermissionState mic = PermissionState.DENIED;
  long epoch = 1L;
  boolean protectedSurface;

  @Override public Context getContext() { return RuntimeEnvironment.getApplication(); }
  @Override public PermissionState getPermissionState(String alias) { return mic; }
  @Override protected void requestPermissionForAlias(String alias, PluginCall call, String callback) {
   assertEquals("microphone", alias);
   assertEquals("voiceMicrophoneReady", callback);
  }
  @Override protected long authorityEpoch() { return epoch; }
  @Override protected boolean sensitiveSurfaceActive() { return protectedSurface; }
  @Override protected String cloudOrigin(String environment) { return "http://127.0.0.1:1"; }
  @Override protected Credential readCredential(String environment, String expectedId, long epoch) {
   throw new SecurityException("Offline permission test");
  }
  @Override protected void notifyListeners(String name, JSObject data) {}
 }

 private static final class GrantCall extends PluginCall {
  final List<String> results = new CopyOnWriteArrayList<>();

  GrantCall(String session, String callback) {
   super(null, "ElizaCloudSpeech", callback, "startVoice", new JSObject().put("sessionId", session));
  }
  @Override public void reject(String message, String code, Exception failure, JSObject details) { results.add(code); }
  @Override public void resolve(JSObject result) { results.add(result.getString("sessionId")); }
  @Override public void resolve() { results.add("stopped"); }
 }

 // spec/app/voice/index.md, "Cloud's plan and rate limits are recorded on the route"
 @Test public void bothSpeechBridgesRetainOnlyTheBoundedServerWait() {
  PermissionHost plugin = new PermissionHost();
  JSObject data = plugin.limitData(429, "720", "private response body");
  assertEquals(1, data.length());
  assertEquals(720_000, data.optInt("retryAfterMs"));
  assertTrue(plugin.limitData(403, "10", "{}") == null);
  assertTrue(plugin.limitData(429, null, "wait") == null);
  assertTrue(plugin.limitData(429, "NaN", "wait") == null);
  assertEquals(3_600_000L, AlphaVoiceBridge.parseRetryAfterMs("5000"));
  assertEquals(90_000L, AlphaVoiceBridge.parseRetryAfterMs("Thu, 1 Jan 1970 00:01:31 GMT", 1000));
  assertEquals(0L, AlphaVoiceBridge.parseRetryAfterMs("Thu, 1 Jan 1970 00:01:31 GMT", 100000));
 }

 @Test public void onlyTheRequestedGrantResumesAndOldStopsCannotCancelTheNextRequest() {
  PermissionHost plugin = new PermissionHost();
  plugin.load();
  try {
   GrantCall old = new GrantCall("old", "one");
   GrantCall current = new GrantCall("current", "two");
   plugin.startVoice(old);
   plugin.startVoice(current);
   assertEquals(List.of("cancelled"), old.results);
   plugin.stopVoice(new GrantCall("old", "three"));
   plugin.onOverlayPause();
   plugin.mic = PermissionState.GRANTED;
   plugin.voiceMicrophoneReady(old);
   plugin.voiceMicrophoneReady(new GrantCall("current", "two"));
   plugin.onOverlayResume();
   assertTrue(current.results.isEmpty());
   plugin.onOverlayPause();
   plugin.voiceMicrophoneReady(current);
   assertTrue(current.results.isEmpty());
   plugin.onOverlayResume();
   plugin.voiceMicrophoneReady(current);
   assertEquals(List.of("current"), current.results);
  } finally {
   plugin.onOverlayDestroy();
  }
 }

 @Test public void grantAfterSignInChangeRevocationProtectionOrExplicitStopCannotStartCapture() {
  PermissionHost plugin = new PermissionHost();
  plugin.load();
  try {
   for (String reason : List.of("owner", "permission", "secret", "stop")) {
    plugin.mic = PermissionState.DENIED;
    GrantCall call = new GrantCall(reason, reason);
    plugin.startVoice(call);
    plugin.onOverlayPause();
    plugin.mic = PermissionState.GRANTED;
    plugin.voiceMicrophoneReady(call);
    String expected = "authority-changed";
    switch (reason) {
     case "owner" -> plugin.epoch++;
     case "permission" -> {
      plugin.mic = PermissionState.DENIED;
      expected = "permission-denied";
     }
     case "secret" -> plugin.protectedSurface = true;
     case "stop" -> {
      plugin.stopVoice(new GrantCall(reason, "stop-this"));
      expected = "cancelled";
     }
    }
    plugin.onOverlayResume();
    plugin.protectedSurface = false;
    plugin.voiceMicrophoneReady(call);
    assertEquals(reason, List.of(expected), call.results);
   }
  } finally {
   plugin.onOverlayDestroy();
  }
 }

 // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
 @Test public void deniedFocusRefusesCaptureAndOnlyTheCurrentSessionCanBeInterruptedByACall() throws Exception {
  var manager = RuntimeEnvironment.getApplication().getSystemService(AudioManager.class);
  var audio = Shadows.shadowOf(manager);
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  bridge = new AlphaVoiceBridge(new TestHost("http://127.0.0.1:1", "expired", 0L, events, null, null, null));
  var first = new AlphaVoiceBridge.StartConfig("first", "staging", "cred-1", "voice-a", false, false, false);
  audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
  assertThrows(IllegalStateException.class, () -> bridge.start(first));
  audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
  bridge.start(first);
  var old = audio.getLastAudioFocusRequest().listener;
  bridge.start(new AlphaVoiceBridge.StartConfig("second", "staging", "cred-1", "voice-a", false, false, false));
  var current = audio.getLastAudioFocusRequest().listener;
  current.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
  manager.setMode(AudioManager.MODE_IN_CALL);
  try {
   old.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
   assertFalse(events.stream().anyMatch(event -> "call-active".equals(event.optString("code"))));
   current.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
   current.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS);
   assertEquals(List.of("second"), events.stream().filter(event -> "call-active".equals(event.optString("code")))
    .map(event -> event.optString("sessionId")).toList());
  } finally {
   manager.setMode(AudioManager.MODE_NORMAL);
  }
 }

 // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
 @Test public void anInterruptedSessionCannotReportLateCredentialFailuresAfterItsReplacement() throws Exception {
  var waiting = new CountDownLatch(2);
  var release = new CountDownLatch(1);
  var next = new CountDownLatch(2);
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  bridge = new AlphaVoiceBridge(new TestHost("http://127.0.0.1:1", "expired", 0L, events, null, null, null) {
   @Override public AlphaVoiceBridge.CredentialInfo readCredentialInfo(String env, String id, long epoch) {
    if ("old".equals(id)) {
     waiting.countDown();
     try {
      release.await(5, TimeUnit.SECONDS);
     } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
     }
    } else {
     next.countDown();
    }
    return null;
   }
  });
  bridge.start(new AlphaVoiceBridge.StartConfig("prior", "staging", "old", "voice-a", false, false, false));
  bridge.commit("prior", "a", new JSONArray(), "Waiting", "voice-a", false, 64);
  try {
   assertTrue(waiting.await(5, TimeUnit.SECONDS));
   bridge.retireAllAsync("call-active");
   bridge.start(new AlphaVoiceBridge.StartConfig("next", "staging", "new", "voice-a", false, false, false));
   bridge.commit("next", "b", new JSONArray(), "New turn", "voice-a", false, 64);
  } finally {
   release.countDown();
  }
  assertTrue(next.await(5, TimeUnit.SECONDS));
  assertEquals(List.of("call-active"), events.stream().filter(event -> "prior".equals(event.optString("sessionId"))
   && "error".equals(event.optString("type"))).map(event -> event.optString("code")).toList());
 }

 @Test public void checksAdmissionBeforeAndAfterWaitingForTheOldMicrophoneToRetire() throws Exception {
  CountDownLatch ending = new CountDownLatch(1);
  CountDownLatch readOwner = new CountDownLatch(1);
  AtomicLong owner = new AtomicLong(1L);
  AtomicBoolean checking = new AtomicBoolean(false);
  bridge = new AlphaVoiceBridge(new TestHost("http://127.0.0.1:1", "expired", 0L, new CopyOnWriteArrayList<>(), null, null, null) {
   @Override public long authorityEpoch() {
    long observed = owner.get();
    if (checking.compareAndSet(true, false)) readOwner.countDown();
    return observed;
   }
   @Override public void emit(String name, JSONObject event) {
    if (!"ended".equals(event.optString("type"))) return;
    ending.countDown();
    try {
     if (readOwner.await(5, TimeUnit.SECONDS)) owner.incrementAndGet();
    } catch (InterruptedException interrupted) {
     Thread.currentThread().interrupt();
    }
   }
  });
  var old = new AlphaVoiceBridge.StartConfig("old", "staging", "cred-1", "voice-a", false, false, false);
  var next = new AlphaVoiceBridge.StartConfig("new", "staging", "cred-1", "voice-a", false, false, false);
  assertThrows(IllegalStateException.class, () -> bridge.start(old, 1L, () -> false));
  assertThrows(SecurityException.class, () -> bridge.start(old, 2L, () -> true));
  bridge.start(old, 1L, () -> true);
  bridge.stop("old");
  assertTrue("Old host entered retirement", ending.await(5, TimeUnit.SECONDS));
  checking.set(true);
  assertThrows(SecurityException.class, () -> bridge.start(next, 1L, () -> true));
  assertEquals(2L, owner.get());
 }

 @Test public void destroyDrainsQueuedStopAfterTheSessionWasDetached() throws Exception {
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  bridge = new AlphaVoiceBridge(new TestHost("http://127.0.0.1:1", "expired", 0L, events, null, null, null));
  bridge.start(new AlphaVoiceBridge.StartConfig("last", "staging", "cred-1", "voice-a", false, false, false));
  Field field = AlphaVoiceBridge.class.getDeclaredField("retireExecutor");
  field.setAccessible(true);
  ExecutorService retire = (ExecutorService) field.get(bridge);
  CountDownLatch blocked = new CountDownLatch(1);
  CountDownLatch release = new CountDownLatch(1);
  retire.execute(() -> {
   blocked.countDown();
   try {
    release.await(5, TimeUnit.SECONDS);
   } catch (InterruptedException interrupted) {
    Thread.currentThread().interrupt();
   }
  });
  try {
   assertTrue("Retirement worker occupied", blocked.await(5, TimeUnit.SECONDS));
   bridge.stop("last");
   bridge.destroy();
   bridge = null;
  } finally {
   release.countDown();
  }
  assertTrue("Pending retirement completed", retire.awaitTermination(5, TimeUnit.SECONDS));
  assertEquals(1L, events.stream().filter(event ->
   "ended".equals(event.optString("type")) && "last".equals(event.optString("sessionId"))).count());
 }

 @Test public void oldCaptureLosingAuthorityDuringReplacementCannotRetireTheNewSession() throws Exception {
  CountDownLatch checking = new CountDownLatch(1);
  CountDownLatch interrupted = new CountDownLatch(1);
  CountDownLatch completed = new CountDownLatch(1);
  AtomicBoolean holdCapture = new AtomicBoolean(false);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    writeHttpResponse(out, 200, "application/x-ndjson", "{\"t\":\"done\",\"text\":\"Fresh reply\"}\n", null);
   } else {
    writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
   }
  });
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  bridge = new AlphaVoiceBridge(new TestHost(origin, "valid-token", Long.MAX_VALUE, events, completed, null, null) {
   @Override public long authorityEpoch() {
    if ("alpha-voice-capture".equals(Thread.currentThread().getName()) && holdCapture.compareAndSet(true, false)) {
     checking.countDown();
     try {
      interrupted.await(5, TimeUnit.SECONDS);
     } catch (InterruptedException retiring) {
      interrupted.countDown();
      Thread.currentThread().interrupt();
      return -1L;
     }
    }
    return super.authorityEpoch();
   }
  });
  bridge.start(new AlphaVoiceBridge.StartConfig("old", "staging", "cred-1", "voice-a", false, false, false));
  holdCapture.set(true);
  assertTrue("Old capture entered its authority check", checking.await(5, TimeUnit.SECONDS));
  bridge.start(new AlphaVoiceBridge.StartConfig("new", "staging", "cred-1", "voice-a", false, false, false));
  assertTrue("Replacement interrupted that pending check", interrupted.await(5, TimeUnit.SECONDS));
  bridge.commit("new", "latest", new JSONArray(), "New draft", "voice-a", false, 64);
  assertTrue("New microphone session remained usable", completed.await(5, TimeUnit.SECONDS));
  JSONObject reply = events.get(firstEventIndex(events, "turnDone"));
  assertEquals("new", reply.getString("sessionId"));
  assertEquals("latest", reply.getString("turnId"));
  assertEquals("Fresh reply", reply.getString("text"));
 }

 @Test public void preReadyRingBufferSurvivesMuteAndStreamsHttpTurnInOrder() throws Exception {
  AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
  CountDownLatch requestSeen = new CountDownLatch(1);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    receivedBody.set(new JSONObject(body));
    requestSeen.countDown();
    byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(96, 0.2f);
    String ndjson =
     "{\"t\":\"transcript\",\"turnId\":\"old-http\",\"text\":\"old draft\"}\n"
      + "{\"t\":\"error\",\"turnId\":\"old-http\",\"code\":\"insufficient_credits\"}\n"
      + "{\"t\":\"transcript\",\"turnId\":\"turn-1\",\"text\":\"check my calendar\"}\n"
      + "{\"t\":\"llm_delta\",\"turnId\":\"turn-1\",\"delta\":\"You have \"}\n"
      + "{\"t\":\"llm_delta\",\"turnId\":\"turn-1\",\"delta\":\"two meetings.\"}\n"
      + "{\"t\":\"audio_chunk\",\"turnId\":\"turn-1\",\"sampleRate\":24000,\"pcm16Base64\":\""
      + Base64.getEncoder().encodeToString(pcm) + "\"}\n"
      + "{\"t\":\"done\",\"turnId\":\"turn-1\",\"transcript\":\"check my calendar\",\"text\":\"You have two meetings.\"}\n";
    writeHttpResponse(out, 200, "application/x-ndjson", ndjson, null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch turnDoneLatch = new CountDownLatch(1);
  CountDownLatch speechCapturedLatch = new CountDownLatch(3);
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, turnDoneLatch, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("level".equals(payload.optString("type")) && payload.optDouble("peak", 0.0d) > 0.05d) {
     speechCapturedLatch.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  AlphaDebugAudioFeed.shared().injectSpeechBurst(192, 0.35f, null);
  AlphaVoiceBridge.StartResult started = bridge.start(
   new AlphaVoiceBridge.StartConfig("sess-1", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue(started.echoCancelled);
  assertEquals(16_000, started.sampleRate);

  assertTrue("Expected capture loop to ingest injected audio", speechCapturedLatch.await(5, TimeUnit.SECONDS));
  assertTrue(bridge.setMuted("sess-1", true));

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi"));
  bridge.commit("sess-1", "turn-1", messages, null, "voice-a", true, 256);

  assertTrue(requestSeen.await(5, TimeUnit.SECONDS));
  assertTrue(turnDoneLatch.await(5, TimeUnit.SECONDS));

  assertFalse(events.stream().anyMatch(event -> "old-http".equals(event.optString("turnId"))));
  assertEquals("check my calendar", events.get(firstEventIndex(events, "sttFinal")).getString("text"));
  JSONObject sent = receivedBody.get();
  assertNotNull(sent);
  assertEquals("turn-1", sent.getString("turnId"));
  String pcmB64 = sent.getJSONObject("audio").getString("pcm16Base64");
  byte[] sentPcm = Base64.getDecoder().decode(pcmB64);
  assertTrue("Expected non-empty pre-ready PCM16 preserved across setMuted(true)", sentPcm.length >= AlphaVoiceWire.PCM_FRAME_BYTES);

  int llmIndex = firstEventIndex(events, "llmDelta");
  int audioStartIndex = firstEventIndex(events, "audioStart");
  int audioEndIndex = firstEventIndex(events, "audioEnd");
  int turnDoneIndex = firstEventIndex(events, "turnDone");
  assertTrue(llmIndex >= 0);
  assertTrue(audioStartIndex > llmIndex);
  assertTrue(audioEndIndex > audioStartIndex);
  assertTrue(turnDoneIndex > audioEndIndex);
 }

 // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
 @Test public void relayWithoutPcmInputKeepsTextOnWebSocketAndSendsSpeechOnceOverHttp() throws Exception {
  List<JSONObject> httpTurns = new CopyOnWriteArrayList<>();
  List<String> wsFrames = new CopyOnWriteArrayList<>();
  CountDownLatch sendPressed = new CountDownLatch(1);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    httpTurns.add(new JSONObject(body));
    if (!sendPressed.await(5, TimeUnit.SECONDS)) return;
    writeHttpResponse(out, 200, "application/x-ndjson",
     "{\"t\":\"transcript\",\"turnId\":\"spoken\",\"text\":\"hello\"}\n"
      + "{\"t\":\"done\",\"turnId\":\"spoken\",\"transcript\":\"hello\",\"text\":\"hi\"}\n", null);
    return;
   }
   upgradeWebSocket(headers, out);
   while (true) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
    } else if (frame.opcode == 2) {
     wsFrames.add("pcm");
    } else if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String type = msg.getString("t");
     wsFrames.add(type);
     if ("hello".equals(type)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"sampleRate\":24000}");
     } else if ("commit".equals(type) && "typed".equals(msg.optString("turnId")) && "next".equals(msg.optString("text"))) {
      writeServerWsText(out, "{\"t\":\"turn_done\",\"turnId\":\"typed\",\"text\":\"ok\"}");
     }
    }
   }
  });

  CountDownLatch ready = new CountDownLatch(1);
  CountDownLatch quiet = new CountDownLatch(2);
  CountDownLatch endpoint = new CountDownLatch(1);
  CountDownLatch spokenDone = new CountDownLatch(1);
  CountDownLatch typedDone = new CountDownLatch(1);
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  bridge = new AlphaVoiceBridge(new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) ready.countDown();
    if ("level".equals(type) && payload.optDouble("peak") == 0d) quiet.countDown();
    if ("endpoint".equals(type)) endpoint.countDown();
    if ("turnDone".equals(type) && "spoken".equals(payload.optString("turnId"))) spokenDone.countDown();
    if ("turnDone".equals(type) && "typed".equals(payload.optString("turnId"))) typedDone.countDown();
   }
  });
  bridge.start(new AlphaVoiceBridge.StartConfig("sess-buffered", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue(ready.await(5, TimeUnit.SECONDS));
  assertTrue(quiet.await(5, TimeUnit.SECONDS));
  assertFalse("Silence must not send a turn", bridge.setMuted("sess-buffered", true));
  bridge.setMuted("sess-buffered", false);
  JSONArray messages = new JSONArray();
  bridge.updateContext("sess-buffered", "spoken", messages, "voice-a", true, 128);
  byte[] speech = AlphaDebugAudioFeed.synthesizeSpeechBurst(240, 0.45f);
  AlphaDebugAudioFeed.shared().injectPcm16(speech, null);
  assertTrue("Local VAD should end the turn", endpoint.await(5, TimeUnit.SECONDS));
  assertFalse(bridge.setMuted("stale-session", true));
  assertTrue("Send must find speech after silence", bridge.setMuted("sess-buffered", true));
  bridge.commit("sess-buffered", "spoken", messages, null, "voice-a", true, 128);
  bridge.commit("sess-buffered", "spoken", messages, null, "voice-a", true, 128);
  sendPressed.countDown();
  assertTrue(spokenDone.await(5, TimeUnit.SECONDS));
  assertFalse("The next Send must not reuse the last turn", bridge.setMuted("sess-buffered", true));
  assertEquals("hello", events.get(firstEventIndex(events, "sttFinal")).getString("text"));
  bridge.commit("sess-buffered", "typed", messages, "next", "voice-a", true, 128);
  assertTrue(typedDone.await(5, TimeUnit.SECONDS));
  assertEquals(List.of("hello", "commit"), wsFrames);
  assertEquals(1, httpTurns.size());
  assertEquals("spoken", httpTurns.get(0).getString("turnId"));
  JSONObject audio = httpTurns.get(0).getJSONObject("audio");
  assertEquals(16_000, audio.getInt("sampleRate"));
  byte[] sent = Base64.getDecoder().decode(audio.getString("pcm16Base64"));
  assertTrue("Expected the entire captured utterance", okio.ByteString.of(sent).indexOf(speech, 0) >= 0);
 }

 @Test public void debugBroadcastTriggersLiveVoiceOnsetBargeInDuringPlayback() throws Exception {
  CountDownLatch playbackActive = new CountDownLatch(1);
  CountDownLatch bargeInSeen = new CountDownLatch(1);
  CountDownLatch secondTurnSeen = new CountDownLatch(1);
  AtomicReference<JSONObject> secondTurnBody = new AtomicReference<>();
  AtomicBoolean releaseFirstTurn = new AtomicBoolean(false);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    String turnId = parsed.optString("turnId");
    if ("turn-barge-1".equals(turnId)) {
     String respHeaders = "HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nConnection: close\r\n\r\n";
     out.write(respHeaders.getBytes(StandardCharsets.US_ASCII));
     out.flush();
     byte[] chunk = AlphaDebugAudioFeed.synthesizeSpeechBurst(128, 0.2f);
     String line = "{\"t\":\"audio_chunk\",\"turnId\":\"turn-barge-1\",\"sampleRate\":24000,\"pcm16Base64\":\""
      + Base64.getEncoder().encodeToString(chunk) + "\"}\n";
     for (int i = 0; i < 40 && !releaseFirstTurn.get(); i++) {
      try {
       out.write(line.getBytes(StandardCharsets.UTF_8));
       out.flush();
       Thread.sleep(60);
      } catch (IOException | InterruptedException stopped) {
       break;
      }
     }
     return;
    }
    secondTurnBody.set(parsed);
    secondTurnSeen.countDown();
    writeHttpResponse(out, 200, "application/x-ndjson",
     "{\"t\":\"done\",\"turnId\":\"turn-barge-2\",\"transcript\":\"wait stop\",\"text\":\"Stopped.\"}\n", null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, playbackActive, bargeInSeen);
  bridge = new AlphaVoiceBridge(host);

  AlphaVoiceBridge.StartResult started = bridge.start(
   new AlphaVoiceBridge.StartConfig("sess-barge", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue(started.echoCancelled);

  bridge.commit("sess-barge", "turn-barge-1", new JSONArray(), "Tell me a long story", "voice-a", true, 512);
  assertTrue("Expected agent TTS playback to start", playbackActive.await(5, TimeUnit.SECONDS));

  Context context = RuntimeEnvironment.getApplication();
  Intent inject = new Intent(AlphaDebugVoiceReceiver.ACTION_DEBUG_INJECT_VOICE_PCM)
   .putExtra("durationMs", 420)
   .putExtra("amplitude", 0.65f)
   .putExtra("transcript", "wait stop");
  new AlphaDebugVoiceReceiver().onReceive(context, inject);

  assertTrue("Expected voice-onset barge-in during playback", bargeInSeen.await(5, TimeUnit.SECONDS));
  releaseFirstTurn.set(true);

  int audioEndIndex = firstEventIndex(events, "audioEnd");
  int bargeIndex = firstEventIndex(events, "bargeIn");
  assertTrue(audioEndIndex >= 0);
  assertTrue(bargeIndex >= 0);
  assertEquals("voiceOnset", events.get(bargeIndex).getString("reason"));

  bridge.commit("sess-barge", "turn-barge-2", new JSONArray(), null, "voice-a", false, 128);
  assertTrue(secondTurnSeen.await(5, TimeUnit.SECONDS));
  String preRollB64 = secondTurnBody.get().getJSONObject("audio").getString("pcm16Base64");
  assertTrue("Expected barge-in pre-roll audio retained for follow-up turn", Base64.getDecoder().decode(preRollB64).length > 0);
 }

 @Test public void immediateMuteAndCommitOnFirstSpeechLevelPreservesPreReadyAudio() throws Exception {
  AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
  CountDownLatch requestSeen = new CountDownLatch(1);
  CountDownLatch turnDoneLatch = new CountDownLatch(1);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    receivedBody.set(new JSONObject(body));
    requestSeen.countDown();
    writeHttpResponse(out, 200, "application/x-ndjson",
     "{\"t\":\"done\",\"turnId\":\"turn-onset-1\",\"transcript\":\"yes\",\"text\":\"Got it.\"}\n", null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch firstSpeechLevelLatch = new CountDownLatch(1);
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, turnDoneLatch, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("level".equals(payload.optString("type")) && payload.optDouble("peak", 0.0d) > 0.05d) {
     firstSpeechLevelLatch.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-onset", "staging", "cred-1", "voice-a", false, true, false));
  // Wait for at least one silence frame so the very first speech frame triggers level immediately.
  Thread.sleep(60);
  AlphaDebugAudioFeed.shared().injectSpeechBurst(256, 0.35f, null);

  assertTrue("Expected first speech level event", firstSpeechLevelLatch.await(5, TimeUnit.SECONDS));
  assertTrue("Expected setMuted(true) to flush pending speech onset into uplink buffer", bridge.setMuted("sess-onset", true));
  bridge.commit("sess-onset", "turn-onset-1", new JSONArray(), null, "voice-a", true, 256);

  assertTrue("Expected HTTP turn request", requestSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected turnDone", turnDoneLatch.await(5, TimeUnit.SECONDS));

  JSONObject sent = receivedBody.get();
  assertNotNull(sent);
  assertTrue("Expected audio object in HTTP turn body", sent.has("audio"));
  byte[] sentPcm = Base64.getDecoder().decode(sent.getJSONObject("audio").getString("pcm16Base64"));
  assertTrue("Expected at least one PCM frame preserved on immediate mute+commit", sentPcm.length >= AlphaVoiceWire.PCM_FRAME_BYTES);
 }

 @Test public void followUpCommitImmediatelyAfterBargeInSurvivesRemainingSpeechBurst() throws Exception {
  CountDownLatch playbackActive = new CountDownLatch(1);
  CountDownLatch bargeInSeen = new CountDownLatch(1);
  CountDownLatch secondTurnSeen = new CountDownLatch(1);
  AtomicReference<JSONObject> secondTurnBody = new AtomicReference<>();
  AtomicBoolean releaseFirstTurn = new AtomicBoolean(false);
  AtomicInteger bargeInCount = new AtomicInteger(0);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    if ("turn-slow-barge-1".equals(parsed.optString("turnId"))) {
     String respHeaders = "HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nConnection: close\r\n\r\n";
     out.write(respHeaders.getBytes(StandardCharsets.US_ASCII));
     out.flush();
     byte[] chunk = AlphaDebugAudioFeed.synthesizeSpeechBurst(128, 0.25f);
     String line = "{\"t\":\"audio_chunk\",\"turnId\":\"turn-slow-barge-1\",\"sampleRate\":24000,\"pcm16Base64\":\""
      + Base64.getEncoder().encodeToString(chunk) + "\"}\n";
     for (int i = 0; i < 60 && !releaseFirstTurn.get(); i++) {
      try {
       out.write(line.getBytes(StandardCharsets.UTF_8));
       out.flush();
       Thread.sleep(60);
      } catch (IOException | InterruptedException stopped) {
       break;
      }
     }
     return;
    }
    secondTurnBody.set(parsed);
    secondTurnSeen.countDown();
    writeHttpResponse(out, 200, "application/x-ndjson",
     "{\"t\":\"done\",\"turnId\":\"turn-slow-barge-2\",\"transcript\":\"wait what time is it\",\"text\":\"It is noon.\"}\n", null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, playbackActive, bargeInSeen) {
   @Override public void emit(String eventName, JSONObject payload) {
    if ("bargeIn".equals(payload.optString("type"))) {
     bargeInCount.incrementAndGet();
    }
    super.emit(eventName, payload);
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-slow-barge", "staging", "cred-1", "voice-a", false, true, false));
  bridge.commit("sess-slow-barge", "turn-slow-barge-1", new JSONArray(), "Read me a long briefing", "voice-a", true, 512);
  assertTrue("Expected agent TTS playback to start", playbackActive.await(5, TimeUnit.SECONDS));

  // Inject a 450ms speech burst: barge-in triggers after ~100ms, leaving ~350ms of active speech.
  AlphaDebugAudioFeed.shared().injectSpeechBurst(450, 0.65f, "wait what time is it");
  assertTrue("Expected voice-onset barge-in during playback", bargeInSeen.await(5, TimeUnit.SECONDS));
  releaseFirstTurn.set(true);

  // Occupy httpExecutor for 220ms (> 5 VAD frames = 100ms) so the remaining 350ms of the speech burst
  // is processed while turn-slow-barge-2 is queued in alphaThinking before its HTTP call executes.
  Field httpExecField = AlphaVoiceBridge.class.getDeclaredField("httpExecutor");
  httpExecField.setAccessible(true);
  ExecutorService httpExec = (ExecutorService) httpExecField.get(bridge);
  CountDownLatch blockerEntered = new CountDownLatch(1);
  httpExec.execute(() -> {
   blockerEntered.countDown();
   try {
    Thread.sleep(220);
   } catch (InterruptedException interrupted) {
    Thread.currentThread().interrupt();
   }
  });
  assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

  bridge.commit("sess-slow-barge", "turn-slow-barge-2", new JSONArray(), null, "voice-a", false, 128);
  assertTrue("Expected follow-up turn commit to survive remaining barge-in speech burst", secondTurnSeen.await(5, TimeUnit.SECONDS));
  assertEquals("Expected only the initial barge-in, not a self-barge-in on follow-up turn", 1, bargeInCount.get());
  byte[] preRoll = Base64.getDecoder().decode(secondTurnBody.get().getJSONObject("audio").getString("pcm16Base64"));
  assertTrue("Expected non-empty barge-in pre-roll PCM16 retained for follow-up turn", preRoll.length >= AlphaVoiceWire.PCM_FRAME_BYTES);
 }

 @Test public void webSocketStreamFullDuplexTurnBargeInStaleCancelAndMidTurnDisconnect() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch binaryUplinkSeen = new CountDownLatch(1);
  CountDownLatch audioStartTurn1 = new CountDownLatch(1);
  CountDownLatch bargeInSeen = new CountDownLatch(1);
  CountDownLatch cancelFrameSeen = new CountDownLatch(1);
  CountDownLatch staleFramesHandled = new CountDownLatch(1);
  CountDownLatch turn2Done = new CountDownLatch(1);
  CountDownLatch disconnectErrorSeen = new CountDownLatch(1);
  AtomicReference<JSONObject> disconnectError = new AtomicReference<>();
  AtomicInteger binaryFramesReceived = new AtomicInteger();
  AtomicBoolean dropTurn3Socket = new AtomicBoolean(false);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   String wsKey = findHeader(headers, "sec-websocket-key");
   if (wsKey == null) {
    writeHttpResponse(out, 400, "text/plain", "missing key", null);
    return;
   }
   String accept = Base64.getEncoder().encodeToString(
    MessageDigest.getInstance("SHA-1").digest((wsKey + WS_GUID).getBytes(StandardCharsets.US_ASCII))
   );
   String upgrade = "HTTP/1.1 101 Switching Protocols\r\n"
    + "Upgrade: websocket\r\n"
    + "Connection: Upgrade\r\n"
    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
   out.write(upgrade.getBytes(StandardCharsets.US_ASCII));
   out.flush();

   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
     continue;
    }
    if (frame.opcode == 2) {
     if (frame.payload.length >= AlphaVoiceWire.PCM_FRAME_BYTES) {
      binaryFramesReceived.incrementAndGet();
      binaryUplinkSeen.countDown();
     }
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String t = msg.optString("t");
     if ("hello".equals(t)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     } else if ("commit".equals(t)) {
      String tid = msg.optString("turnId");
      if ("ws-turn-1".equals(tid)) {
       writeServerWsText(out, "{\"t\":\"stt_final\",\"text\":\"tell me a story\",\"endOfTurn\":true}");
       writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"ws-turn-1\",\"delta\":\"Once upon a time \"}");
       byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(192, 0.2f);
       byte[] bin = AlphaVoiceWire.encodeAudioFrame("ws-turn-1", pcm);
       writeServerWsFrame(out, 2, bin);
       writeServerWsFrame(out, 2, bin);
      } else if ("ws-turn-2".equals(tid)) {
       bridge.cancel("sess-ws", "ws-turn-1", true);
       writeServerWsText(out, "{\"t\":\"cancelled\",\"turnId\":\"ws-turn-1\"}");
       writeServerWsText(out, "{\"t\":\"turn_done\",\"turnId\":\"ws-turn-1\",\"text\":\"stale reply\"}");
       writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"ws-turn-2\",\"delta\":\"Fresh reply.\"}");
       byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(96, 0.2f);
       writeServerWsFrame(out, 2, AlphaVoiceWire.encodeAudioFrame("ws-turn-2", pcm));
       writeServerWsText(out, "{\"t\":\"turn_done\",\"turnId\":\"ws-turn-2\",\"transcript\":\"new question\",\"text\":\"Fresh reply.\"}");
      } else if ("ws-turn-3".equals(tid)) {
       dropTurn3Socket.set(true);
       break;
      }
     } else if ("cancel".equals(t)) {
      if ("ws-turn-1".equals(msg.optString("turnId"))) {
       cancelFrameSeen.countDown();
       writeServerWsText(out, "{\"t\":\"stt_final\",\"turnId\":\"ws-turn-1\",\"autoCommitted\":true,\"text\":\"stale draft\"}");
       writeServerWsText(out, "{\"t\":\"error\",\"turnId\":\"ws-turn-1\",\"code\":\"insufficient_credits\"}");
       writeServerWsFrame(out, 2, AlphaVoiceWire.encodeAudioFrame("ws-turn-1", AlphaDebugAudioFeed.synthesizeSpeechBurst(96, 0.2f)));
       writeServerWsText(out, "{\"t\":\"stt_resume\"}");
      }
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, bargeInSeen) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) readySeen.countDown();
    if ("audioStart".equals(type) && "ws-turn-1".equals(payload.optString("turnId"))) audioStartTurn1.countDown();
    if ("sttResume".equals(type)) staleFramesHandled.countDown();
    if ("turnDone".equals(type) && "ws-turn-2".equals(payload.optString("turnId"))) turn2Done.countDown();
    if ("error".equals(type) && "ws-turn-3".equals(payload.optString("turnId"))) {
     disconnectError.set(payload);
     disconnectErrorSeen.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-ws", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected WS ready handshake", readySeen.await(5, TimeUnit.SECONDS));

  AlphaDebugAudioFeed.shared().injectSpeechBurst(160, 0.35f, null);
  assertTrue("Expected binary PCM16 uplink over WS", binaryUplinkSeen.await(5, TimeUnit.SECONDS));
  assertTrue(binaryFramesReceived.get() >= 1);
  AlphaDebugAudioFeed.shared().clear();

  bridge.commit("sess-ws", "ws-turn-1", new JSONArray(), null, "voice-a", true, 256);
  assertTrue("Expected Turn 1 binary audio playback start", audioStartTurn1.await(5, TimeUnit.SECONDS));

  AlphaDebugAudioFeed.shared().injectSpeechBurst(420, 0.65f, "stop");
  assertTrue("Expected barge-in over WS", bargeInSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected WS cancel frame for ws-turn-1", cancelFrameSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected late frames before the next turn", staleFramesHandled.await(5, TimeUnit.SECONDS));
  assertEquals(1L, events.stream().filter(event -> "audioStart".equals(event.optString("type"))).count());
  assertFalse(events.stream().anyMatch(event -> "stale draft".equals(event.optString("text")) || "error".equals(event.optString("type"))));

  bridge.commit("sess-ws", "ws-turn-2", new JSONArray(), "new question", "voice-a", true, 128);
  assertTrue("Expected Turn 2 to complete despite stale ws-turn-1 cancelled ack", turn2Done.await(5, TimeUnit.SECONDS));
  assertFalse(events.stream().anyMatch(event -> "turnDone".equals(event.optString("type")) && "ws-turn-1".equals(event.optString("turnId"))));

  bridge.commit("sess-ws", "ws-turn-3", new JSONArray(), "will disconnect", "voice-a", true, 128);
  assertTrue("Expected mid-turn WS disconnect to emit error instead of hanging", disconnectErrorSeen.await(5, TimeUnit.SECONDS));
  assertTrue(dropTurn3Socket.get());
  assertEquals("disconnect", disconnectError.get().getString("code"));
  assertEquals("ws-turn-3", disconnectError.get().getString("turnId"));
 }

 @Test public void streamTextTurnStreamsLlmDeltasWithoutMicAndSupportsCancel() throws Exception {
  AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
  CountDownLatch doneSeen = new CountDownLatch(1);
  CountDownLatch cancelSeen = new CountDownLatch(1);
  CountDownLatch slowStarted = new CountDownLatch(1);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    String tid = parsed.optString("turnId");
    if ("text-turn-1".equals(tid)) {
     receivedBody.set(parsed);
     String ndjson =
      "{\"t\":\"llm_delta\",\"turnId\":\"stale-turn\",\"delta\":\"Stale\"}\n"
       + "{\"t\":\"error\",\"turnId\":\"stale-turn\",\"code\":\"insufficient_credits\"}\n"
       + "{\"t\":\"llm_delta\",\"turnId\":\"text-turn-1\",\"delta\":\"Hello \"}\n"
       + "{\"t\":\"llm_delta\",\"delta\":\"local voice.\"}\n"
       + "{\"t\":\"done\",\"turnId\":\"text-turn-1\",\"transcript\":\"hi\",\"text\":\"Hello local voice.\"}\n"
       + "{\"t\":\"llm_delta\",\"turnId\":\"text-turn-1\",\"delta\":\"After completion\"}\n";
     writeHttpResponse(out, 200, "application/x-ndjson", ndjson, null);
     return;
    }
    slowStarted.countDown();
    String respHeaders = "HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nConnection: close\r\n\r\n";
    out.write(respHeaders.getBytes(StandardCharsets.US_ASCII));
    out.flush();
    for (int i = 0; i < 40; i++) {
     try {
      out.write("{\"t\":\"llm_delta\",\"turnId\":\"text-turn-2\",\"delta\":\"x\"}\n".getBytes(StandardCharsets.UTF_8));
      out.flush();
      Thread.sleep(50);
     } catch (IOException | InterruptedException stopped) {
      break;
     }
    }
    return;
   }
   writeHttpResponse(out, 404, "text/plain", "not found", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  StringBuilder streamedText = new StringBuilder();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("llmDelta".equals(type) && "text-turn-1".equals(payload.optString("turnId"))) {
     streamedText.append(payload.optString("delta"));
    } else if ("turnDone".equals(type) && "text-turn-1".equals(payload.optString("turnId"))) {
     doneSeen.countDown();
    } else if ("cancelled".equals(type) && "text-turn-2".equals(payload.optString("turnId"))) {
     cancelSeen.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi"));
  bridge.streamTextTurn("text:text-turn-1", "staging", "cred-1", "text-turn-1", "hi", messages, null, 256);
  assertTrue("Expected text turn completion", doneSeen.await(5, TimeUnit.SECONDS));
  assertEquals("Hello local voice.", streamedText.toString());
  assertNotNull(receivedBody.get());
  assertFalse(receivedBody.get().getBoolean("tts"));
  assertFalse(receivedBody.get().has("audio"));

  bridge.streamTextTurn("text:text-turn-2", "staging", "cred-1", "text-turn-2", "cancel me", messages, null, 256);
  assertTrue(slowStarted.await(5, TimeUnit.SECONDS));
  bridge.cancelTextTurn("text-turn-2");
  assertTrue("Expected text turn cancellation event", cancelSeen.await(5, TimeUnit.SECONDS));
  assertFalse(events.stream().anyMatch(event -> "stale-turn".equals(event.optString("turnId"))));
  assertEquals("Hello local voice.", streamedText.toString());
 }

 @Test public void http429PropagatesErrorCodeRetryAfterMsAndTurnId() throws Exception {
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    writeHttpResponse(out, 429, "application/json", "{\"ok\":false,\"error\":\"too_many_concurrent_turns\"}", "Retry-After: 3\r\n");
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch errorSeen = new CountDownLatch(1);
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     errorSeen.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);
  bridge.start(new AlphaVoiceBridge.StartConfig("sess-429", "staging", "cred-1", "voice-a", false, false, false));
  bridge.commit("sess-429", "turn-429", new JSONArray(), "hello", "voice-a", false, 64);

  assertTrue(errorSeen.await(5, TimeUnit.SECONDS));
  int errIdx = firstEventIndex(events, "error");
  assertTrue(errIdx >= 0);
  JSONObject err = events.get(errIdx);
  assertEquals("too_many_concurrent_turns", err.getString("code"));
  assertEquals(429, err.getInt("status"));
  assertEquals("turn-429", err.getString("turnId"));
  assertEquals(3000L, err.getLong("retryAfterMs"));
 }

 @Test public void http401ReportsCredentialRefusalAndEmitsStatus401() throws Exception {
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    writeHttpResponse(out, 401, "application/json", "{\"error\":\"unauthorized\"}", null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch errorSeen = new CountDownLatch(1);
  AtomicInteger refusedCalls = new AtomicInteger();
  AlphaVoiceBridge.Host host = new TestHost(origin, "revoked-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void reportCredentialRefused(String environment, String credentialId, String reason) {
    refusedCalls.incrementAndGet();
   }
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     errorSeen.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);
  bridge.start(new AlphaVoiceBridge.StartConfig("sess-401", "staging", "cred-1", "voice-a", false, false, false));
  bridge.commit("sess-401", "turn-401", new JSONArray(), "hello", "voice-a", false, 64);

  assertTrue(errorSeen.await(5, TimeUnit.SECONDS));
  assertEquals(1, refusedCalls.get());
  int errIdx = firstEventIndex(events, "error");
  assertTrue(errIdx >= 0);
  assertEquals("unauthorized", events.get(errIdx).getString("code"));
  assertEquals(401, events.get(errIdx).getInt("status"));
  assertEquals("turn-401", events.get(errIdx).getString("turnId"));
 }

 @Test public void expiredCredentialFailsClosedWithSignedOutStatus401() throws Exception {
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch errorSeen = new CountDownLatch(1);
  AlphaVoiceBridge.Host host = new TestHost("http://127.0.0.1:1", "expired-token", System.currentTimeMillis() - 10_000L, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     errorSeen.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);
  bridge.start(new AlphaVoiceBridge.StartConfig("sess-exp", "staging", "cred-1", "voice-a", false, false, false));

  assertTrue(errorSeen.await(5, TimeUnit.SECONDS));
  int errIdx = firstEventIndex(events, "error");
  assertTrue(errIdx >= 0);
  assertEquals("signed-out", events.get(errIdx).getString("code"));
  assertEquals(401, events.get(errIdx).getInt("status"));
 }

 // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
 @Test public void zeroRttAutoCommitAdoptsTurnSupportsBargeInAndDisconnect() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch sttResumeSeen = new CountDownLatch(1);
  CountDownLatch autoSttFinalSeen = new CountDownLatch(1);
  CountDownLatch audioStartTurn1 = new CountDownLatch(1);
  CountDownLatch audioEndTurn1 = new CountDownLatch(1);
  CountDownLatch bargeInTurn1 = new CountDownLatch(1);
  CountDownLatch cancelTurn1Seen = new CountDownLatch(1);
  CountDownLatch disconnectTurn2Seen = new CountDownLatch(1);
  AtomicReference<JSONObject> disconnectEvent = new AtomicReference<>();
  AtomicBoolean receivedCommitFrame = new AtomicBoolean(false);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   upgradeWebSocket(headers, out);
   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String t = msg.optString("t");
     if ("hello".equals(t)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     } else if ("commit".equals(t)) {
      receivedCommitFrame.set(true);
     } else if ("context".equals(t)) {
      String tid = msg.optString("turnId");
      if ("auto-turn-1".equals(tid)) {
       writeServerWsText(out, "{\"t\":\"stt_resume\"}");
       writeServerWsText(out, "{\"t\":\"stt_final\",\"text\":\"tell me the news\",\"endOfTurn\":true,\"turnId\":\"auto-turn-1\",\"autoCommitted\":true}");
       writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"auto-turn-1\",\"delta\":\"Top story today \"}");
       byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(192, 0.2f);
       writeServerWsFrame(out, 2, AlphaVoiceWire.encodeAudioFrame("auto-turn-1", pcm));
       writeServerWsFrame(out, 2, AlphaVoiceWire.encodeAudioFrame("auto-turn-1", pcm));
      } else if ("auto-turn-2".equals(tid)) {
       writeServerWsText(out, "{\"t\":\"stt_final\",\"text\":\"stale draft\",\"turnId\":\"auto-turn-1\",\"autoCommitted\":true}");
       writeServerWsText(out, "{\"t\":\"error\",\"code\":\"insufficient_credits\",\"turnId\":\"auto-turn-1\"}");
       writeServerWsText(out, "{\"t\":\"stt_final\",\"text\":\"second question\",\"endOfTurn\":true,\"turnId\":\"auto-turn-2\",\"autoCommitted\":true}");
       writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"auto-turn-2\",\"delta\":\"Starting\"}");
       break;
      }
     } else if ("cancel".equals(t) && "auto-turn-1".equals(msg.optString("turnId"))) {
      cancelTurn1Seen.countDown();
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) readySeen.countDown();
    if ("sttResume".equals(type)) sttResumeSeen.countDown();
    if ("sttFinal".equals(type) && payload.optBoolean("autoCommitted", false) && "auto-turn-1".equals(payload.optString("turnId"))) {
     autoSttFinalSeen.countDown();
    }
    if ("audioStart".equals(type) && "auto-turn-1".equals(payload.optString("turnId"))) audioStartTurn1.countDown();
    if ("audioEnd".equals(type) && "auto-turn-1".equals(payload.optString("turnId"))) audioEndTurn1.countDown();
    if ("bargeIn".equals(type) && "auto-turn-1".equals(payload.optString("turnId"))) bargeInTurn1.countDown();
    if ("error".equals(type) && "auto-turn-2".equals(payload.optString("turnId"))) {
     disconnectEvent.set(payload);
     disconnectTurn2Seen.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-auto", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected WS ready", readySeen.await(5, TimeUnit.SECONDS));

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "prior"));
  bridge.updateContext("sess-auto", "auto-turn-1", messages, "voice-a", true, 128);

  assertTrue("Expected sttResume event", sttResumeSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected autoCommitted sttFinal event", autoSttFinalSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected auto-committed audioStart", audioStartTurn1.await(5, TimeUnit.SECONDS));
  assertFalse("Expected zero client commit frames for 0-RTT auto-commit", receivedCommitFrame.get());

  bridge.commit("sess-auto", "auto-turn-1", messages, null, "voice-a", true, 128);
  assertEquals("Send must keep the automatic reply playing", 1L, audioEndTurn1.getCount());

  AlphaDebugAudioFeed.shared().injectSpeechBurst(420, 0.65f, "wait stop");
  assertTrue("Expected bargeIn with adopted auto-turn-1 turnId", bargeInTurn1.await(5, TimeUnit.SECONDS));
  assertTrue("Expected audioEnd with adopted auto-turn-1 turnId", audioEndTurn1.await(5, TimeUnit.SECONDS));
  assertTrue("Expected WS cancel frame for adopted auto-turn-1", cancelTurn1Seen.await(5, TimeUnit.SECONDS));
  assertFalse("Send must not submit the adopted turn again", receivedCommitFrame.get());

  bridge.updateContext("sess-auto", "auto-turn-2", messages, "voice-a", true, 128);
  assertTrue("Expected mid-turn disconnect error for adopted auto-turn-2", disconnectTurn2Seen.await(5, TimeUnit.SECONDS));
  assertEquals("disconnect", disconnectEvent.get().getString("code"));
  assertEquals("auto-turn-2", disconnectEvent.get().getString("turnId"));
  assertFalse(events.stream().anyMatch(event -> "stale draft".equals(event.optString("text")) ||
   "insufficient_credits".equals(event.optString("code"))));
  assertEquals(null, serverFailure.get());
 }

 @Test public void truncatedHttpNdjsonStreamsEmitDisconnectErrorForFallbackAndTextTurn() throws Exception {
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    String tid = parsed.optString("turnId");
    writeHttpResponse(out, 200, "application/x-ndjson", "{\"t\":\"llm_delta\",\"turnId\":\"" + tid + "\",\"delta\":\"Partial\"}\n", null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch fallbackErrLatch = new CountDownLatch(1);
  CountDownLatch textErrLatch = new CountDownLatch(1);
  AtomicReference<JSONObject> fallbackErr = new AtomicReference<>();
  AtomicReference<JSONObject> textErr = new AtomicReference<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     String tid = payload.optString("turnId");
     if ("trunc-voice".equals(tid)) {
      fallbackErr.set(payload);
      fallbackErrLatch.countDown();
     } else if ("trunc-text".equals(tid)) {
      textErr.set(payload);
      textErrLatch.countDown();
     }
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-trunc", "staging", "cred-1", "voice-a", false, false, false));
  bridge.commit("sess-trunc", "trunc-voice", new JSONArray(), "hello", "voice-a", false, 64);
  assertTrue("Expected disconnect error on truncated HTTP voice turn", fallbackErrLatch.await(5, TimeUnit.SECONDS));
  assertEquals("disconnect", fallbackErr.get().getString("code"));

  bridge.streamTextTurn("text:trunc-text", "staging", "cred-1", "trunc-text", "hello", new JSONArray(), null, 64);
  assertTrue("Expected disconnect error on truncated HTTP text turn", textErrLatch.await(5, TimeUnit.SECONDS));
  assertEquals("disconnect", textErr.get().getString("code"));
 }

 @Test public void preReadyRingBufferCoalescesIntoBurstFramesOnWsConnect() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch burstFrameSeen = new CountDownLatch(1);
  CountDownLatch captureLevels = new CountDownLatch(3);
  AtomicInteger maxBinaryFrameBytes = new AtomicInteger(0);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   assertTrue("Expected multiple audio frames before WS upgrade", captureLevels.await(4, TimeUnit.SECONDS));
   upgradeWebSocket(headers, out);
   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     if ("hello".equals(msg.optString("t"))) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     }
    } else if (frame.opcode == 2) {
     int len = frame.payload.length;
     maxBinaryFrameBytes.accumulateAndGet(len, Math::max);
     if (len > AlphaVoiceWire.PCM_FRAME_BYTES) {
      burstFrameSeen.countDown();
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("level".equals(payload.optString("type"))) captureLevels.countDown();
    if ("ready".equals(payload.optString("type"))) readySeen.countDown();
   }
  };
  bridge = new AlphaVoiceBridge(host);

  AlphaDebugAudioFeed.shared().injectSpeechBurst(240, 0.35f, null);
  bridge.start(new AlphaVoiceBridge.StartConfig("sess-burst", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected WS ready", readySeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected coalesced pre-ready binary frame (>640 B)", burstFrameSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Speech already streamed is still buffered until commit", bridge.setMuted("sess-burst", true));
  assertFalse(bridge.setMuted("sess-burst", true, true));
  assertTrue("Expected coalesced frame <= 8192 B, got " + maxBinaryFrameBytes.get(),
   maxBinaryFrameBytes.get() > AlphaVoiceWire.PCM_FRAME_BYTES
    && maxBinaryFrameBytes.get() <= AlphaVoiceWire.BURST_FLUSH_FRAME_BYTES);
 }

 @Test public void prewarmCachesCredentialAcrossTextTurnsAndInvalidatesOn401() throws Exception {
  AtomicInteger turnStatus = new AtomicInteger(200);
  CountDownLatch healthSeen = new CountDownLatch(1);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if ("/health".equals(path)) {
    healthSeen.countDown();
    writeHttpResponse(out, 200, "application/json", "{\"ok\":true}", null);
    return;
   }
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    String tid = parsed.optString("turnId");
    if (turnStatus.get() == 401) {
     writeHttpResponse(out, 401, "application/json", "{\"error\":\"unauthorized\"}", null);
     return;
    }
    writeHttpResponse(out, 200, "application/x-ndjson",
     "{\"t\":\"done\",\"turnId\":\"" + tid + "\",\"transcript\":\"hi\",\"text\":\"ok\"}\n", null);
    return;
   }
   writeHttpResponse(out, 404, "text/plain", "not found", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AtomicInteger credentialReads = new AtomicInteger();
  CountDownLatch done1 = new CountDownLatch(1);
  CountDownLatch done2 = new CountDownLatch(1);
  CountDownLatch err3 = new CountDownLatch(1);
  CountDownLatch done4 = new CountDownLatch(1);
  AlphaVoiceBridge.Host host = new TestHost(origin, "cached-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public AlphaVoiceBridge.CredentialInfo readCredentialInfo(String environment, String credentialId, long admittedEpoch) {
    credentialReads.incrementAndGet();
    return super.readCredentialInfo(environment, credentialId, admittedEpoch);
   }
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    String tid = payload.optString("turnId");
    if ("turnDone".equals(type) && "cache-1".equals(tid)) done1.countDown();
    if ("turnDone".equals(type) && "cache-2".equals(tid)) done2.countDown();
    if ("error".equals(type) && "cache-3".equals(tid)) err3.countDown();
    if ("turnDone".equals(type) && "cache-4".equals(tid)) done4.countDown();
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.prewarm("staging", "cred-1");
  assertTrue("Expected /health prewarm call", healthSeen.await(5, TimeUnit.SECONDS));

  bridge.streamTextTurn("text:1", "staging", "cred-1", "cache-1", "hi", new JSONArray(), null, 64);
  assertTrue(done1.await(5, TimeUnit.SECONDS));
  bridge.streamTextTurn("text:2", "staging", "cred-1", "cache-2", "hi again", new JSONArray(), null, 64);
  assertTrue(done2.await(5, TimeUnit.SECONDS));
  assertEquals("Expected prewarmed credential reused across text turns", 1, credentialReads.get());

  turnStatus.set(401);
  bridge.streamTextTurn("text:3", "staging", "cred-1", "cache-3", "revoked", new JSONArray(), null, 64);
  assertTrue(err3.await(5, TimeUnit.SECONDS));

  turnStatus.set(200);
  bridge.streamTextTurn("text:4", "staging", "cred-1", "cache-4", "fresh", new JSONArray(), null, 64);
  assertTrue(done4.await(5, TimeUnit.SECONDS));
  assertEquals("Expected 401 to invalidate cached credential", 2, credentialReads.get());
 }

 @Test public void wsUpgrade402AndWsInvalidCredentialsEmitExpectedStatusAndReportRefusal() throws Exception {
  AtomicBoolean sendUpgrade402 = new AtomicBoolean(true);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   if (sendUpgrade402.get()) {
    writeHttpResponse(out, 402, "application/json", "{\"error\":\"insufficient_credits\"}", null);
    return;
   }
   upgradeWebSocket(headers, out);
   WsFrame frame = readClientWsFrame(in);
   if (frame != null && frame.opcode == 1) {
    writeServerWsText(out, "{\"t\":\"error\",\"code\":\"invalid_credentials\",\"message\":\"revoked\"}");
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch err402 = new CountDownLatch(1);
  CountDownLatch err401 = new CountDownLatch(1);
  AtomicInteger refusedCalls = new AtomicInteger();
  AtomicReference<JSONObject> err402Payload = new AtomicReference<>();
  AtomicReference<JSONObject> err401Payload = new AtomicReference<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void reportCredentialRefused(String environment, String credentialId, String reason) {
    refusedCalls.incrementAndGet();
   }
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     if (payload.optInt("status", 0) == 402) {
      err402Payload.set(payload);
      err402.countDown();
     } else if (payload.optInt("status", 0) == 401) {
      err401Payload.set(payload);
      err401.countDown();
     }
    }
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-402", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected immediate 402 insufficient_credits on WS upgrade", err402.await(5, TimeUnit.SECONDS));
  assertEquals("insufficient_credits", err402Payload.get().getString("code"));
  assertEquals("Alpha Cloud couldn’t authorize this voice session.", err402Payload.get().getString("message"));
  assertEquals(402, err402Payload.get().getInt("status"));

  sendUpgrade402.set(false);
  bridge.start(new AlphaVoiceBridge.StartConfig("sess-4401", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected 401 error on WS invalid_credentials frame", err401.await(5, TimeUnit.SECONDS));
  assertEquals("invalid_credentials", err401Payload.get().getString("code"));
  assertEquals(401, err401Payload.get().getInt("status"));
  assertTrue("Expected reportCredentialRefused called", refusedCalls.get() >= 1);
 }

 @Test public void listeningNoiseGateSilencesAmbientNoiseFlushesPreRollOnSpeechAndClosesAfterHangover() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch ambientFramesSeen = new CountDownLatch(10);
  CountDownLatch speechFramesSeen = new CountDownLatch(1);
  CountDownLatch postHangoverSilenceSeen = new CountDownLatch(3);
  AtomicBoolean ambientPhase = new AtomicBoolean(true);
  AtomicBoolean sawSpeechOnWire = new AtomicBoolean(false);
  AtomicInteger nonZeroDuringAmbient = new AtomicInteger();
  ByteArrayOutputStream speechWireBytes = new ByteArrayOutputStream();

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   upgradeWebSocket(headers, out);
   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
    } else if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     if ("hello".equals(msg.optString("t"))) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     }
    } else if (frame.opcode == 2) {
     boolean hasSignal = false;
     for (byte b : frame.payload) {
      if (b != 0) {
       hasSignal = true;
       break;
      }
     }
     if (ambientPhase.get()) {
      if (hasSignal) nonZeroDuringAmbient.incrementAndGet();
      ambientFramesSeen.countDown();
     } else if (hasSignal) {
      synchronized (speechWireBytes) {
       speechWireBytes.write(frame.payload);
      }
      sawSpeechOnWire.set(true);
      speechFramesSeen.countDown();
     } else if (sawSpeechOnWire.get()) {
      postHangoverSilenceSeen.countDown();
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch ambientLevelSeen = new CountDownLatch(2);
  bridge = new AlphaVoiceBridge(new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) readySeen.countDown();
    if ("level".equals(type) && payload.optDouble("peak", 0.0d) > 0.02d) ambientLevelSeen.countDown();
   }
  });

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-gate", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected WS ready", readySeen.await(5, TimeUnit.SECONDS));

  AlphaDebugAudioFeed.shared().injectSpeechBurst(240, 0.08f, null);
  assertTrue("Expected capture loop to process ambient noise", ambientLevelSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected WS silence keepalive frames during ambient noise", ambientFramesSeen.await(5, TimeUnit.SECONDS));
  assertEquals("Ambient noise must be gated to zeroed silence on WS", 0, nonZeroDuringAmbient.get());
  assertFalse("Ambient noise must not populate turnAudioBackup", bridge.setMuted("sess-gate", true));

  ambientPhase.set(false);
  bridge.setMuted("sess-gate", false);
  byte[] foregroundSpeech = AlphaDebugAudioFeed.synthesizeSpeechBurst(240, 0.45f);
  AlphaDebugAudioFeed.shared().injectPcm16(foregroundSpeech, null);

  assertTrue("Expected foreground speech to open gate and stream over WS", speechFramesSeen.await(5, TimeUnit.SECONDS));
  assertTrue("Expected gate to close back to silence after hangover", postHangoverSilenceSeen.await(5, TimeUnit.SECONDS));
  byte[] streamed;
  synchronized (speechWireBytes) {
   streamed = speechWireBytes.toByteArray();
  }
  assertTrue("Expected pre-roll flush to preserve first syllable without clipping",
   okio.ByteString.of(streamed).indexOf(foregroundSpeech, 0) >= 0);
  assertTrue("Foreground speech must be recorded in turnAudioBackup", bridge.setMuted("sess-gate", true));
 }

 @Test public void openingANewSpeechHostOnlyPurgesItsOwnStaleDrafts() throws IOException {
  var context = RuntimeEnvironment.getApplication();
  for (var owner : AlphaLocalSpeechPlugin.Storage.values()) {
   var draft = java.io.File.createTempFile(owner.recordingPrefix, ".m4a", context.getCacheDir());
   try {
    for (var other : AlphaLocalSpeechPlugin.Storage.values()) {
     if (other == owner) continue;
     assertFalse(owner.playbackPrefix.startsWith(other.playbackPrefix));
     new ai.eliza.voice.LocalVoiceRecording(context, other.recordingPrefix, event -> {});
     assertTrue(draft.isFile());
    }
    new ai.eliza.voice.LocalVoiceRecording(context, owner.recordingPrefix, event -> {});
    assertFalse(draft.exists());
   } finally {
    if (draft.exists()) draft.delete();
   }
  }
 }

 @Test public void headlessLocalSpeechRoutesEventsThroughBargeInHooks() throws Exception {
  List<String> emittedNames = new CopyOnWriteArrayList<>();
  List<JSONObject> emittedPayloads = new CopyOnWriteArrayList<>();
  BiConsumer<String, JSONObject> sink = (event, data) -> {
   emittedNames.add(event);
   emittedPayloads.add(data);
  };
  Consumer<Boolean> keepScreenOn = on -> {};
  AlphaLocalSpeechPlugin local = new AlphaCoreSpeechHost.HeadlessLocalSpeech(
   RuntimeEnvironment.getApplication(), sink, keepScreenOn, AlphaLocalSpeechPlugin.Storage.OVERLAY
  );

  Field capField = AlphaLocalSpeechPlugin.class.getDeclaredField("activeLocalCaptureId");
  capField.setAccessible(true);
  capField.set(local, "cap-headless-1");

  Field echoField = AlphaLocalSpeechPlugin.class.getDeclaredField("activeLocalEchoCancelled");
  echoField.setAccessible(true);
  echoField.setBoolean(local, true);

  Method notifyMethod = AlphaLocalSpeechPlugin.class.getDeclaredMethod("notifyListeners", String.class, JSObject.class, boolean.class);
  notifyMethod.setAccessible(true);

  notifyMethod.invoke(local, "playbackSegmentStarted", new JSObject(), false);
  ShadowSystemClock.advanceBy(Duration.ofMillis(350));

  JSONArray vadEdges = new JSONArray().put(new JSONObject().put("type", "speech-start"));
  JSObject loudFrame = new JSObject()
   .put("captureId", "cap-headless-1")
   .put("vad", vadEdges)
   .put("peak", 0.65d);
  notifyMethod.invoke(local, "liveCaptureFrames", loudFrame, false);
  notifyMethod.invoke(local, "liveCaptureFrames", loudFrame, false);

  assertTrue("Expected HeadlessLocalSpeech to emit liveCaptureBargeIn", emittedNames.contains("liveCaptureBargeIn"));
  int idx = emittedNames.indexOf("liveCaptureBargeIn");
  assertEquals("cap-headless-1", emittedPayloads.get(idx).getString("captureId"));
  assertEquals("voiceOnset", emittedPayloads.get(idx).getString("reason"));
 }

 @Test public void localBargeInGateArmsOnSentenceOneWithoutResettingHoldoffOnAppendedSentences() {
  AlphaLocalSpeechPlugin.LocalBargeInGate gate = new AlphaLocalSpeechPlugin.LocalBargeInGate();
  assertTrue(gate.onPlaybackStarted(1_000L));
  assertFalse(gate.observe(true, true, false, 0.25d, 1_100L));
  assertFalse(gate.onPlaybackStarted(1_200L));
  assertFalse(gate.observe(true, true, false, 0.14d, 1_250L));
  assertTrue(gate.observe(true, false, false, 0.14d, 1_346L));
  assertFalse(gate.observe(true, false, false, 0.14d, 1_442L));

  gate.onPlaybackStopped();
  gate.onCaptureReset();
  assertTrue(gate.onPlaybackStarted(2_000L));
  assertFalse(gate.observe(false, true, false, 0.30d, 2_250L));
  assertFalse(gate.observe(false, false, false, 0.30d, 2_346L));
  assertFalse(gate.observe(true, false, false, 0.25d, 2_400L));
  assertFalse(gate.observe(true, false, false, 0.03d, 2_496L));
 }

 @Test public void echoCancelledUplinkContinuesDuringSpeakingAndForwardsTranscriptsWhileNonAecSuppressesUplink() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch audioStartSeen = new CountDownLatch(1);
  CountDownLatch uplinkDuringSpeaking = new CountDownLatch(1);
  CountDownLatch sttInterimDuringSpeaking = new CountDownLatch(1);
  CountDownLatch sttFinalDuringSpeaking = new CountDownLatch(1);
  CountDownLatch cancelKeepSttSeen = new CountDownLatch(1);
  AtomicBoolean playbackStartedOnClient = new AtomicBoolean(false);
  AtomicBoolean cancelDiscardFlag = new AtomicBoolean(true);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   upgradeWebSocket(headers, out);
   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
     continue;
    }
    if (frame.opcode == 2) {
     if (playbackStartedOnClient.get() && frame.payload.length >= AlphaVoiceWire.PCM_FRAME_BYTES) {
      uplinkDuringSpeaking.countDown();
     }
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String t = msg.optString("t");
     if ("hello".equals(t)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     } else if ("commit".equals(t)) {
      String tid = msg.optString("turnId");
      byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(600, 0.2f);
      byte[] bin = AlphaVoiceWire.encodeAudioFrame(tid, pcm);
      writeServerWsFrame(out, 2, bin);
      writeServerWsFrame(out, 2, bin);
      writeServerWsText(out, "{\"t\":\"stt_interim\",\"text\":\"actually wait\"}");
      writeServerWsText(out, "{\"t\":\"stt_final\",\"text\":\"actually wait check tomorrow\",\"endOfTurn\":true}");
     } else if ("cancel".equals(t)) {
      cancelDiscardFlag.set(msg.optBoolean("discardAudio", true));
      cancelKeepSttSeen.countDown();
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) readySeen.countDown();
    if ("audioStart".equals(type)) {
     playbackStartedOnClient.set(true);
     audioStartSeen.countDown();
    }
    if ("sttInterim".equals(type) && "actually wait".equals(payload.optString("text"))) sttInterimDuringSpeaking.countDown();
    if ("sttFinal".equals(type) && "actually wait check tomorrow".equals(payload.optString("text"))) sttFinalDuringSpeaking.countDown();
   }
  };
  bridge = new AlphaVoiceBridge(host);

  AlphaVoiceBridge.StartResult started = bridge.start(
   new AlphaVoiceBridge.StartConfig("sess-duplex", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue("Expected echoCancelled on emulator debug feed", started.echoCancelled);
  assertTrue("Expected WS ready", readySeen.await(5, TimeUnit.SECONDS));

  bridge.commit("sess-duplex", "duplex-turn-1", new JSONArray(), "tell me a long story", "voice-a", true, 256);
  assertTrue("Expected audioStart", audioStartSeen.await(5, TimeUnit.SECONDS));

  AlphaDebugAudioFeed.shared().injectSpeechBurst(240, 0.04f, null);
  assertTrue("Expected echo-cancelled uplink PCM to keep streaming during speaking", uplinkDuringSpeaking.await(5, TimeUnit.SECONDS));
  assertTrue("Expected sttInterim forwarded while speaking", sttInterimDuringSpeaking.await(5, TimeUnit.SECONDS));
  assertTrue("Expected sttFinal forwarded while speaking", sttFinalDuringSpeaking.await(5, TimeUnit.SECONDS));

  bridge.cancel("sess-duplex", "duplex-turn-1", false);
  assertTrue("Expected cancel frame", cancelKeepSttSeen.await(5, TimeUnit.SECONDS));
  assertFalse("Expected cancel frame to preserve live STT socket when discardAudio is false", cancelDiscardFlag.get());

  bridge.destroy();
  bridge = null;
  server.close();
  server = null;

  CountDownLatch nonAecReady = new CountDownLatch(1);
  CountDownLatch nonAecAudioStart = new CountDownLatch(1);
  AtomicBoolean nonAecSpeaking = new AtomicBoolean(false);
  AtomicInteger nonAecUplinkDuringSpeaking = new AtomicInteger(0);

  ShadowBuild.setFingerprint("google/stallion/stallion:15/BP1A/9999:user/release-keys");
  ShadowBuild.setModel("Alpha_Phone_Pixel_10a");
  ShadowBuild.setProduct("alpha_stallion_phone");
  ShadowBuild.setHardware("stallion");
  ShadowBuild.setDevice("stallion");
  AlphaDebugAudioFeed.shared().clear();

  String nonAecOrigin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   upgradeWebSocket(headers, out);
   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
     continue;
    }
    if (frame.opcode == 2 && nonAecSpeaking.get()) {
     nonAecUplinkDuringSpeaking.incrementAndGet();
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String t = msg.optString("t");
     if ("hello".equals(t)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     } else if ("commit".equals(t)) {
      String tid = msg.optString("turnId");
      byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(600, 0.2f);
      byte[] bin = AlphaVoiceWire.encodeAudioFrame(tid, pcm);
      writeServerWsFrame(out, 2, bin);
      writeServerWsFrame(out, 2, bin);
     }
    }
   }
  });

  List<JSONObject> nonAecEvents = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host nonAecHost = new TestHost(nonAecOrigin, "valid-token", Long.MAX_VALUE, nonAecEvents, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) nonAecReady.countDown();
    if ("audioStart".equals(type)) {
     nonAecSpeaking.set(true);
     nonAecAudioStart.countDown();
    }
   }
  };
  bridge = new AlphaVoiceBridge(nonAecHost);
  AlphaVoiceBridge.StartResult nonAecStarted = bridge.start(
   new AlphaVoiceBridge.StartConfig("sess-no-aec", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertFalse("Expected non-AEC session on physical props without hardware AEC", nonAecStarted.echoCancelled);
  assertTrue("Expected non-AEC WS ready", nonAecReady.await(5, TimeUnit.SECONDS));

  bridge.commit("sess-no-aec", "no-aec-turn-1", new JSONArray(), "speak", "voice-a", true, 256);
  assertTrue("Expected non-AEC audioStart", nonAecAudioStart.await(5, TimeUnit.SECONDS));
  Thread.sleep(60);
  nonAecUplinkDuringSpeaking.set(0);
  Thread.sleep(120);
  assertEquals("Expected uplink PCM suppressed during speaking when !echoCancelled && !outputMuted", 0, nonAecUplinkDuringSpeaking.get());
 }

 @Test public void playbackVolumeScaleTracksStreamMusicVolumeSafely() {
  assertEquals(1.0f, AlphaVoiceBridge.playbackVolumeScale(null), 1e-4f);
  AudioManager manager = RuntimeEnvironment.getApplication().getSystemService(AudioManager.class);
  assertNotNull(manager);
  int maxVol = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
  assertTrue(maxVol > 0);
  int original = manager.getStreamVolume(AudioManager.STREAM_MUSIC);
  try {
   manager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
   assertEquals(0f, AlphaVoiceBridge.playbackVolumeScale(manager), 1e-4f);
   int lowVol = Math.max(1, maxVol / 4);
   manager.setStreamVolume(AudioManager.STREAM_MUSIC, lowVol, 0);
   assertEquals((float) lowVol / (float) maxVol, AlphaVoiceBridge.playbackVolumeScale(manager), 1e-4f);
   manager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0);
   assertEquals(1.0f, AlphaVoiceBridge.playbackVolumeScale(manager), 1e-4f);
  } finally {
   manager.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0);
  }
 }

 @Test public void staleCancelPreservesNextArmedContextAndPluginDefaultsDiscardAudioTrue() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch audioStartTurn1 = new CountDownLatch(1);
  CountDownLatch cancelTurn1Seen = new CountDownLatch(1);
  CountDownLatch turn2AutoCommitted = new CountDownLatch(1);
  CountDownLatch turn2DeltaSeen = new CountDownLatch(1);
  AtomicBoolean receivedDiscardAudioField = new AtomicBoolean(false);

  String origin = startLoopbackServer((path, headers, body, in, out) -> {
   if (!"/api/v1/alpha/voice/stream".equals(path)) {
    writeHttpResponse(out, 404, "text/plain", "not found", null);
    return;
   }
   upgradeWebSocket(headers, out);
   while (!Thread.currentThread().isInterrupted()) {
    WsFrame frame = readClientWsFrame(in);
    if (frame == null || frame.opcode == 8) break;
    if (frame.opcode == 9) {
     writeServerWsFrame(out, 10, frame.payload);
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String t = msg.optString("t");
     if ("hello".equals(t)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"pcm16Input\":true,\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     } else if ("commit".equals(t) && "scope-turn-1".equals(msg.optString("turnId"))) {
      byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(400, 0.2f);
      writeServerWsFrame(out, 2, AlphaVoiceWire.encodeAudioFrame("scope-turn-1", pcm));
     } else if ("cancel".equals(t) && "scope-turn-1".equals(msg.optString("turnId"))) {
      receivedDiscardAudioField.set(msg.has("discardAudio"));
      cancelTurn1Seen.countDown();
      writeServerWsText(out, "{\"t\":\"stt_final\",\"turnId\":\"scope-turn-2\",\"autoCommitted\":true,\"text\":\"wait check tomorrow\",\"endOfTurn\":true}");
      writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"scope-turn-2\",\"delta\":\"Checking tomorrow.\"}");
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) readySeen.countDown();
    if ("audioStart".equals(type) && "scope-turn-1".equals(payload.optString("turnId"))) audioStartTurn1.countDown();
    if ("sttFinal".equals(type) && "scope-turn-2".equals(payload.optString("turnId"))) turn2AutoCommitted.countDown();
    if ("llmDelta".equals(type) && "scope-turn-2".equals(payload.optString("turnId"))) turn2DeltaSeen.countDown();
   }
  };
  bridge = new AlphaVoiceBridge(host);

  bridge.start(new AlphaVoiceBridge.StartConfig("sess-scope", "staging", "cred-1", "voice-a", false, true, false));
  assertTrue("Expected WS ready", readySeen.await(5, TimeUnit.SECONDS));

  bridge.commit("sess-scope", "scope-turn-1", new JSONArray(), "first", "voice-a", true, 128);
  assertTrue("Expected turn 1 audioStart", audioStartTurn1.await(5, TimeUnit.SECONDS));

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "first"));
  bridge.updateContext("sess-scope", "scope-turn-2", messages, "voice-a", true, 128);

  PermissionHost plugin = new PermissionHost();
  Field bridgeField = AlphaCloudSpeechPlugin.class.getDeclaredField("voiceBridge");
  bridgeField.setAccessible(true);
  bridgeField.set(plugin, bridge);
  PluginCall cancelCall = new PluginCall(
   null, "ElizaCloudSpeech", "cancel-default", "cancelVoice",
   new JSObject().put("sessionId", "sess-scope").put("turnId", "scope-turn-1")
  ) {
   @Override public void resolve() {}
   @Override public void resolve(JSObject data) {}
   @Override public void reject(String msg, String code, Exception ex, JSObject data) {}
  };
  plugin.cancelVoice(cancelCall);

  assertTrue("Expected WS cancel for turn 1", cancelTurn1Seen.await(5, TimeUnit.SECONDS));
  assertFalse("Expected omitted discardAudio to default to true (wire omits discardAudio)", receivedDiscardAudioField.get());
  assertTrue("Expected armed turn 2 sttFinal accepted after stale turn 1 cancel", turn2AutoCommitted.await(5, TimeUnit.SECONDS));
  assertTrue("Expected armed turn 2 llmDelta accepted after stale turn 1 cancel", turn2DeltaSeen.await(5, TimeUnit.SECONDS));
 }

 @Test public void playbackOutputEnvelopeDoesNotCompoundVolumeScaleAcrossChunks() throws Exception {
  AudioManager manager = RuntimeEnvironment.getApplication().getSystemService(AudioManager.class);
  assertNotNull(manager);
  int maxVol = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
  assertTrue(maxVol > 0);
  int original = manager.getStreamVolume(AudioManager.STREAM_MUSIC);
  int lowVol = Math.max(1, maxVol / 4);
  float expectedScale = (float) lowVol / (float) maxVol;
  manager.setStreamVolume(AudioManager.STREAM_MUSIC, lowVol, 0);
  try {
   List<JSONObject> events = new CopyOnWriteArrayList<>();
   bridge = new AlphaVoiceBridge(new TestHost("http://127.0.0.1:1", "valid-token", Long.MAX_VALUE, events, null, null, null));
   bridge.start(new AlphaVoiceBridge.StartConfig("sess-vol", "staging", "cred-1", "voice-a", false, true, false));

   Field activeSessionField = AlphaVoiceBridge.class.getDeclaredField("activeSession");
   activeSessionField.setAccessible(true);
   Object session = activeSessionField.get(bridge);
   assertNotNull(session);

   Class<?> sessionClass = session.getClass();
   Field speakingField = sessionClass.getDeclaredField("speaking");
   speakingField.setAccessible(true);
   ((AtomicBoolean) speakingField.get(session)).set(true);

   Field rawRmsField = sessionClass.getDeclaredField("playbackOutputRms");
   rawRmsField.setAccessible(true);
   Field updatedField = sessionClass.getDeclaredField("playbackOutputUpdatedNs");
   updatedField.setAccessible(true);
   Method rawMethod = sessionClass.getDeclaredMethod("rawPlaybackOutputRms");
   rawMethod.setAccessible(true);
   Method scaledMethod = sessionClass.getDeclaredMethod("currentPlaybackOutputRms");
   scaledMethod.setAccessible(true);

   rawRmsField.setFloat(session, 0.24f);
   updatedField.setLong(session, System.nanoTime());

   for (int i = 0; i < 5; i++) {
    float existingRaw = (Float) rawMethod.invoke(session);
    rawRmsField.setFloat(session, Math.max(0.01f, existingRaw));
    updatedField.setLong(session, System.nanoTime());
   }
   float storedRaw = rawRmsField.getFloat(session);
   float scaledOut = (Float) scaledMethod.invoke(session);
   assertTrue("Expected stored playbackOutputRms to stay unscaled (~0.24), got " + storedRaw, storedRaw > 0.20f);
   assertEquals(storedRaw * expectedScale, scaledOut, 0.01f);
  } finally {
   manager.setStreamVolume(AudioManager.STREAM_MUSIC, original, 0);
  }
 }

 private static void upgradeWebSocket(String[] headers, OutputStream out) throws Exception {
  String wsKey = findHeader(headers, "sec-websocket-key");
  if (wsKey == null) {
   writeHttpResponse(out, 400, "text/plain", "missing key", null);
   throw new IOException("missing sec-websocket-key");
  }
  String accept = Base64.getEncoder().encodeToString(
   MessageDigest.getInstance("SHA-1").digest((wsKey + WS_GUID).getBytes(StandardCharsets.US_ASCII))
  );
  String upgrade = "HTTP/1.1 101 Switching Protocols\r\n"
   + "Upgrade: websocket\r\n"
   + "Connection: Upgrade\r\n"
   + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
  out.write(upgrade.getBytes(StandardCharsets.US_ASCII));
  out.flush();
 }

 private static int firstEventIndex(List<JSONObject> events, String type) {
  for (int i = 0; i < events.size(); i++) {
   if (type.equals(events.get(i).optString("type"))) return i;
  }
  return -1;
 }

 private static final class WsFrame {
  final int opcode;
  final byte[] payload;

  WsFrame(int opcode, byte[] payload) {
   this.opcode = opcode;
   this.payload = payload;
  }
 }

 private static WsFrame readClientWsFrame(InputStream in) throws IOException {
  int b0 = in.read();
  if (b0 < 0) return null;
  int b1 = in.read();
  if (b1 < 0) return null;
  int opcode = b0 & 0x0f;
  boolean masked = (b1 & 0x80) != 0;
  long len = b1 & 0x7f;
  if (len == 126) {
   int hi = in.read();
   int lo = in.read();
   if (hi < 0 || lo < 0) return null;
   len = ((hi & 0xff) << 8) | (lo & 0xff);
  } else if (len == 127) {
   len = 0;
   for (int i = 0; i < 8; i++) {
    int part = in.read();
    if (part < 0) return null;
    len = (len << 8) | (part & 0xff);
   }
  }
  byte[] mask = new byte[4];
  if (masked) {
   if (readFully(in, mask, 4) < 4) return null;
  }
  byte[] payload = new byte[(int) len];
  if (len > 0 && readFully(in, payload, (int) len) < len) return null;
  if (masked) {
   for (int i = 0; i < payload.length; i++) {
    payload[i] = (byte) (payload[i] ^ mask[i % 4]);
   }
  }
  return new WsFrame(opcode, payload);
 }

 private static int readFully(InputStream in, byte[] dst, int length) throws IOException {
  int total = 0;
  while (total < length) {
   int n = in.read(dst, total, length - total);
   if (n <= 0) break;
   total += n;
  }
  return total;
 }

 private static void writeServerWsText(OutputStream out, String text) throws IOException {
  writeServerWsFrame(out, 1, text.getBytes(StandardCharsets.UTF_8));
 }

 private static void writeServerWsFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
  ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 10);
  frame.write(0x80 | (opcode & 0x0f));
  if (payload.length < 126) {
   frame.write(payload.length);
  } else if (payload.length <= 65_535) {
   frame.write(126);
   frame.write((payload.length >> 8) & 0xff);
   frame.write(payload.length & 0xff);
  } else {
   frame.write(127);
   long len = payload.length;
   for (int shift = 56; shift >= 0; shift -= 8) {
    frame.write((int) ((len >>> shift) & 0xff));
   }
  }
  frame.write(payload);
  out.write(frame.toByteArray());
  out.flush();
 }

 private static String findHeader(String[] lines, String name) {
  for (int i = 1; i < lines.length; i++) {
   int colon = lines[i].indexOf(':');
   if (colon > 0 && name.equalsIgnoreCase(lines[i].substring(0, colon).trim())) {
    return lines[i].substring(colon + 1).trim();
   }
  }
  return null;
 }

 private interface LoopbackHandler {
  void handle(String path, String[] headers, String body, InputStream in, OutputStream out) throws Exception;
 }

 private String startLoopbackServer(LoopbackHandler handler) throws IOException {
  server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
  int port = server.getLocalPort();
  serverThread = new Thread(() -> {
   while (!server.isClosed()) {
    try {
     Socket socket = server.accept();
     Thread worker = new Thread(() -> serveConnection(socket, handler, serverFailure), "voice-test-http");
     worker.setDaemon(true);
     worker.start();
    } catch (IOException closed) {
     break;
    }
   }
  }, "voice-test-accept");
  serverThread.setDaemon(true);
  serverThread.start();
  return "http://127.0.0.1:" + port;
 }

 private static void serveConnection(Socket socket, LoopbackHandler handler, AtomicReference<Throwable> failureSink) {
  try (Socket client = socket) {
   client.setSoTimeout(5_000);
   InputStream raw = new BufferedInputStream(client.getInputStream());
   StringBuilder headerBuf = new StringBuilder();
   int b;
   while ((b = raw.read()) != -1) {
    headerBuf.append((char) b);
    int len = headerBuf.length();
    if (len >= 4
     && headerBuf.charAt(len - 4) == '\r'
     && headerBuf.charAt(len - 3) == '\n'
     && headerBuf.charAt(len - 2) == '\r'
     && headerBuf.charAt(len - 1) == '\n') {
     break;
    }
   }
   String[] lines = headerBuf.toString().split("\r\n");
   if (lines.length == 0 || lines[0].isBlank()) return;
   String[] requestLine = lines[0].split(" ");
   String path = requestLine.length > 1 ? requestLine[1] : "/";
   if ("websocket".equalsIgnoreCase(findHeader(lines, "upgrade"))) {
    client.setSoTimeout(30_000);
   }
   int contentLength = 0;
   String clHeader = findHeader(lines, "content-length");
   if (clHeader != null) {
    contentLength = Integer.parseInt(clHeader);
   }
   byte[] bodyBytes = new byte[contentLength];
   int read = contentLength > 0 ? readFully(raw, bodyBytes, contentLength) : 0;
   String body = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
   handler.handle(path, lines, body, raw, client.getOutputStream());
  } catch (SocketException | SocketTimeoutException ignored) {
  } catch (Exception unexpected) {
   if (failureSink != null) failureSink.compareAndSet(null, unexpected);
  }
 }

 private static void writeHttpResponse(
  OutputStream out,
  int status,
  String contentType,
  String body,
  String extraHeaders
 ) throws IOException {
  byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
  String headers = "HTTP/1.1 " + status + " OK\r\n"
   + "Content-Type: " + contentType + "\r\n"
   + "Content-Length: " + bytes.length + "\r\n"
   + (extraHeaders == null ? "" : extraHeaders)
   + "Connection: close\r\n\r\n";
  out.write(headers.getBytes(StandardCharsets.US_ASCII));
  out.write(bytes);
  out.flush();
 }

 private static class TestHost implements AlphaVoiceBridge.Host {
  private final String origin;
  private final String token;
  private final long expiresAt;
  private final List<JSONObject> events;
  private final CountDownLatch turnDoneLatch;
  private final CountDownLatch audioStartLatch;
  private final CountDownLatch bargeInLatch;
  private final AtomicLong epoch = new AtomicLong(1L);

  TestHost(
   String origin,
   String token,
   long expiresAt,
   List<JSONObject> events,
   CountDownLatch turnDoneLatch,
   CountDownLatch audioStartLatch,
   CountDownLatch bargeInLatch
  ) {
   this.origin = origin;
   this.token = token;
   this.expiresAt = expiresAt;
   this.events = events;
   this.turnDoneLatch = turnDoneLatch;
   this.audioStartLatch = audioStartLatch;
   this.bargeInLatch = bargeInLatch;
  }

  @Override public Context context() { return RuntimeEnvironment.getApplication(); }

  @Override public String cloudOrigin(String environment) { return origin; }

  @Override public AlphaVoiceBridge.CredentialInfo readCredentialInfo(String environment, String credentialId, long admittedEpoch) {
   if (admittedEpoch != epoch.get()) throw new SecurityException("stale epoch");
   return new AlphaVoiceBridge.CredentialInfo(token, expiresAt);
  }

  @Override public void reportCredentialRefused(String environment, String credentialId, String reason) {}

  @Override public long authorityEpoch() { return epoch.get(); }

  @Override public boolean sensitiveSurfaceActive() { return false; }

  @Override public boolean foreground() { return true; }

  @Override public void emit(String eventName, JSONObject payload) {
   events.add(payload);
   String type = payload.optString("type");
   if ("turnDone".equals(type) && turnDoneLatch != null) turnDoneLatch.countDown();
   if ("audioStart".equals(type) && audioStartLatch != null) audioStartLatch.countDown();
   if ("bargeIn".equals(type) && bargeInLatch != null) bargeInLatch.countDown();
  }
 }
}
