package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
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
import org.robolectric.shadows.ShadowBuild;

/**
 * End-to-end Robolectric verification of {@link AlphaUnifiedVoiceBridge},
 * {@link AlphaVoiceVad}, {@link AlphaDebugAudioFeed}, {@link AlphaDebugVoiceReceiver},
 * and {@link AlphaVoiceEmulator} over a real loopback HTTP NDJSON server.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaUnifiedVoiceBargeInTest {
 private AlphaUnifiedVoiceBridge bridge;
 private ServerSocket server;
 private Thread serverThread;

 @Before public void setUp() {
  ShadowBuild.setFingerprint("google/sdk_phone64_arm64/emu64a:15/AP3A/1234:userdebug/dev-keys");
  ShadowBuild.setModel("Android SDK built for arm64");
  ShadowBuild.setProduct("sdk_phone64_arm64");
  ShadowBuild.setHardware("ranchu");
  ShadowBuild.setDevice("emu64a");
  Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO);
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
 }

 @Test public void preReadyRingBufferSurvivesMuteAndStreamsHttpTurnInOrder() throws Exception {
  AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
  CountDownLatch requestSeen = new CountDownLatch(1);
  String origin = startLoopbackServer((path, body, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    receivedBody.set(new JSONObject(body));
    requestSeen.countDown();
    byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(96, 0.2f);
    String ndjson =
     "{\"t\":\"transcript\",\"turnId\":\"turn-1\",\"text\":\"check my calendar\"}\n"
      + "{\"t\":\"llm_delta\",\"turnId\":\"turn-1\",\"delta\":\"You have \"}\n"
      + "{\"t\":\"llm_delta\",\"turnId\":\"turn-1\",\"delta\":\"two meetings.\"}\n"
      + "{\"t\":\"audio_chunk\",\"turnId\":\"turn-1\",\"sampleRate\":24000,\"pcm16Base64\":\""
      + Base64.getEncoder().encodeToString(pcm) + "\"}\n"
      + "{\"t\":\"done\",\"turnId\":\"turn-1\",\"transcript\":\"check my calendar\",\"text\":\"You have two meetings.\"}\n";
    writeHttpResponse(out, 200, "application/x-ndjson", ndjson);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable");
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch turnDoneLatch = new CountDownLatch(1);
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, turnDoneLatch, null, null);
  bridge = new AlphaUnifiedVoiceBridge(host);

  AlphaDebugAudioFeed.shared().injectSpeechBurst(192, 0.35f, null);
  AlphaUnifiedVoiceBridge.StartResult started = bridge.start(
   new AlphaUnifiedVoiceBridge.StartConfig("sess-1", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue(started.echoCancelled);
  assertEquals(16_000, started.sampleRate);

  Thread.sleep(220);
  bridge.setMuted("sess-1", true);

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi"));
  bridge.commit("sess-1", "turn-1", messages, null, "voice-a", true, 256);

  assertTrue(requestSeen.await(5, TimeUnit.SECONDS));
  assertTrue(turnDoneLatch.await(5, TimeUnit.SECONDS));

  JSONObject sent = receivedBody.get();
  assertNotNull(sent);
  assertEquals("turn-1", sent.getString("turnId"));
  String pcmB64 = sent.getJSONObject("audio").getString("pcm16Base64");
  byte[] sentPcm = Base64.getDecoder().decode(pcmB64);
  assertTrue("Expected non-empty pre-ready PCM16 preserved across setMuted(true)", sentPcm.length >= AlphaUnifiedVoiceWire.PCM_FRAME_BYTES);

  int llmIndex = firstEventIndex(events, "llmDelta");
  int audioStartIndex = firstEventIndex(events, "audioStart");
  int audioEndIndex = firstEventIndex(events, "audioEnd");
  int turnDoneIndex = firstEventIndex(events, "turnDone");
  assertTrue(llmIndex >= 0);
  assertTrue(audioStartIndex > llmIndex);
  assertTrue(audioEndIndex > audioStartIndex);
  assertTrue(turnDoneIndex > audioEndIndex);
 }

 @Test public void debugBroadcastTriggersLiveVoiceOnsetBargeInDuringPlayback() throws Exception {
  CountDownLatch playbackActive = new CountDownLatch(1);
  CountDownLatch bargeInSeen = new CountDownLatch(1);
  CountDownLatch secondTurnSeen = new CountDownLatch(1);
  AtomicReference<JSONObject> secondTurnBody = new AtomicReference<>();
  AtomicBoolean releaseFirstTurn = new AtomicBoolean(false);

  String origin = startLoopbackServer((path, body, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    String turnId = parsed.optString("turnId");
    if ("turn-barge-1".equals(turnId)) {
     String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nConnection: close\r\n\r\n";
     out.write(headers.getBytes(StandardCharsets.US_ASCII));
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
     "{\"t\":\"done\",\"turnId\":\"turn-barge-2\",\"transcript\":\"wait stop\",\"text\":\"Stopped.\"}\n");
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable");
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, playbackActive, bargeInSeen);
  bridge = new AlphaUnifiedVoiceBridge(host);

  AlphaUnifiedVoiceBridge.StartResult started = bridge.start(
   new AlphaUnifiedVoiceBridge.StartConfig("sess-barge", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue(started.echoCancelled);

  bridge.commit("sess-barge", "turn-barge-1", new JSONArray(), "Tell me a long story", "voice-a", true, 512);
  assertTrue("Expected agent TTS playback to start", playbackActive.await(5, TimeUnit.SECONDS));

  Context context = RuntimeEnvironment.getApplication();
  Intent inject = new Intent(AlphaDebugVoiceReceiver.ACTION_DEBUG_INJECT_VOICE_PCM)
   .putExtra("durationMs", 320)
   .putExtra("amplitude", 0.45f)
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

 @Test public void http401ReportsCredentialRefusalAndEmitsStatus401() throws Exception {
  String origin = startLoopbackServer((path, body, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    writeHttpResponse(out, 401, "application/json", "{\"error\":\"unauthorized\"}");
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable");
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch errorSeen = new CountDownLatch(1);
  AtomicInteger refusedCalls = new AtomicInteger();
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "revoked-token", Long.MAX_VALUE, events, null, null, null) {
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
  bridge = new AlphaUnifiedVoiceBridge(host);
  bridge.start(new AlphaUnifiedVoiceBridge.StartConfig("sess-401", "staging", "cred-1", "voice-a", false, false, false));
  bridge.commit("sess-401", "turn-401", new JSONArray(), "hello", "voice-a", false, 64);

  assertTrue(errorSeen.await(5, TimeUnit.SECONDS));
  assertEquals(1, refusedCalls.get());
  int errIdx = firstEventIndex(events, "error");
  assertTrue(errIdx >= 0);
  assertEquals("unauthorized", events.get(errIdx).getString("code"));
  assertEquals(401, events.get(errIdx).getInt("status"));
 }

 @Test public void expiredCredentialFailsClosedWithSignedOutStatus401() throws Exception {
  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch errorSeen = new CountDownLatch(1);
  AlphaUnifiedVoiceBridge.Host host = new TestHost("http://127.0.0.1:1", "expired-token", System.currentTimeMillis() - 10_000L, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     errorSeen.countDown();
    }
   }
  };
  bridge = new AlphaUnifiedVoiceBridge(host);
  bridge.start(new AlphaUnifiedVoiceBridge.StartConfig("sess-exp", "staging", "cred-1", "voice-a", false, false, false));

  assertTrue(errorSeen.await(5, TimeUnit.SECONDS));
  int errIdx = firstEventIndex(events, "error");
  assertTrue(errIdx >= 0);
  assertEquals("signed-out", events.get(errIdx).getString("code"));
  assertEquals(401, events.get(errIdx).getInt("status"));
 }

 private static int firstEventIndex(List<JSONObject> events, String type) {
  for (int i = 0; i < events.size(); i++) {
   if (type.equals(events.get(i).optString("type"))) return i;
  }
  return -1;
 }

 private interface LoopbackHandler {
  void handle(String path, String body, OutputStream out) throws Exception;
 }

 private String startLoopbackServer(LoopbackHandler handler) throws IOException {
  server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
  int port = server.getLocalPort();
  serverThread = new Thread(() -> {
   while (!server.isClosed()) {
    try {
     Socket socket = server.accept();
     Thread worker = new Thread(() -> serveConnection(socket, handler), "voice-test-http");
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

 private static void serveConnection(Socket socket, LoopbackHandler handler) {
  try (Socket client = socket) {
   client.setSoTimeout(5_000);
   InputStream raw = client.getInputStream();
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
   if (lines.length == 0) return;
   String[] requestLine = lines[0].split(" ");
   String path = requestLine.length > 1 ? requestLine[1] : "/";
   int contentLength = 0;
   for (int i = 1; i < lines.length; i++) {
    int colon = lines[i].indexOf(':');
    if (colon > 0 && "content-length".equalsIgnoreCase(lines[i].substring(0, colon).trim())) {
     contentLength = Integer.parseInt(lines[i].substring(colon + 1).trim());
    }
   }
   byte[] bodyBytes = new byte[contentLength];
   int read = 0;
   while (read < contentLength) {
    int n = raw.read(bodyBytes, read, contentLength - read);
    if (n <= 0) break;
    read += n;
   }
   String body = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
   handler.handle(path, body, client.getOutputStream());
  } catch (Exception ignored) {
  }
 }

 private static void writeHttpResponse(OutputStream out, int status, String contentType, String body) throws IOException {
  byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
  String headers = "HTTP/1.1 " + status + " OK\r\n"
   + "Content-Type: " + contentType + "\r\n"
   + "Content-Length: " + bytes.length + "\r\n"
   + "Connection: close\r\n\r\n";
  out.write(headers.getBytes(StandardCharsets.US_ASCII));
  out.write(bytes);
  out.flush();
 }

 private static class TestHost implements AlphaUnifiedVoiceBridge.Host {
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

  @Override public AlphaUnifiedVoiceBridge.CredentialInfo readCredentialInfo(String environment, String credentialId, long admittedEpoch) {
   if (admittedEpoch != epoch.get()) throw new SecurityException("stale epoch");
   return new AlphaUnifiedVoiceBridge.CredentialInfo(token, expiresAt);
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
