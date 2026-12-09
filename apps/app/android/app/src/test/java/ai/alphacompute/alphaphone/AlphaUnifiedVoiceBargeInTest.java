package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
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
import org.robolectric.shadows.ShadowAudioRecord;
import org.robolectric.shadows.ShadowBuild;

/**
 * End-to-end Robolectric verification of {@link AlphaUnifiedVoiceBridge},
 * {@link AlphaVoiceVad}, {@link AlphaDebugAudioFeed}, {@link AlphaDebugVoiceReceiver},
 * and {@link AlphaVoiceEmulator} over real loopback HTTP NDJSON and RFC 6455 WebSocket servers.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaUnifiedVoiceBargeInTest {
 private static final String WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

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

 @Test public void preReadyRingBufferSurvivesMuteAndStreamsHttpTurnInOrder() throws Exception {
  AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
  CountDownLatch requestSeen = new CountDownLatch(1);
  String origin = startLoopbackServer((path, headers, body, in, out) -> {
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
    writeHttpResponse(out, 200, "application/x-ndjson", ndjson, null);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable", null);
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch turnDoneLatch = new CountDownLatch(1);
  CountDownLatch speechCapturedLatch = new CountDownLatch(2);
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, turnDoneLatch, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("level".equals(payload.optString("type")) && payload.optDouble("peak", 0.0d) > 0.05d) {
     speechCapturedLatch.countDown();
    }
   }
  };
  bridge = new AlphaUnifiedVoiceBridge(host);

  AlphaDebugAudioFeed.shared().injectSpeechBurst(192, 0.35f, null);
  AlphaUnifiedVoiceBridge.StartResult started = bridge.start(
   new AlphaUnifiedVoiceBridge.StartConfig("sess-1", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue(started.echoCancelled);
  assertEquals(16_000, started.sampleRate);

  assertTrue("Expected capture loop to ingest injected audio", speechCapturedLatch.await(5, TimeUnit.SECONDS));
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

 @Test public void webSocketStreamFullDuplexTurnBargeInStaleCancelAndMidTurnDisconnect() throws Exception {
  CountDownLatch readySeen = new CountDownLatch(1);
  CountDownLatch binaryUplinkSeen = new CountDownLatch(1);
  CountDownLatch audioStartTurn1 = new CountDownLatch(1);
  CountDownLatch bargeInSeen = new CountDownLatch(1);
  CountDownLatch cancelFrameSeen = new CountDownLatch(1);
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
     if (frame.payload.length >= AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
      binaryFramesReceived.incrementAndGet();
      binaryUplinkSeen.countDown();
     }
     continue;
    }
    if (frame.opcode == 1) {
     JSONObject msg = new JSONObject(new String(frame.payload, StandardCharsets.UTF_8));
     String t = msg.optString("t");
     if ("hello".equals(t)) {
      writeServerWsText(out, "{\"t\":\"ready\",\"sampleRate\":24000,\"voiceId\":\"voice-a\",\"tts\":true}");
     } else if ("commit".equals(t)) {
      String tid = msg.optString("turnId");
      if ("ws-turn-1".equals(tid)) {
       writeServerWsText(out, "{\"t\":\"stt_final\",\"text\":\"tell me a story\",\"endOfTurn\":true}");
       writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"ws-turn-1\",\"delta\":\"Once upon a time \"}");
       byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(192, 0.2f);
       byte[] bin = AlphaUnifiedVoiceWire.encodeAudioFrame("ws-turn-1", pcm);
       writeServerWsFrame(out, 2, bin);
       writeServerWsFrame(out, 2, bin);
      } else if ("ws-turn-2".equals(tid)) {
       writeServerWsText(out, "{\"t\":\"cancelled\",\"turnId\":\"ws-turn-1\"}");
       writeServerWsText(out, "{\"t\":\"llm_delta\",\"turnId\":\"ws-turn-2\",\"delta\":\"Fresh reply.\"}");
       byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(96, 0.2f);
       writeServerWsFrame(out, 2, AlphaUnifiedVoiceWire.encodeAudioFrame("ws-turn-2", pcm));
       writeServerWsText(out, "{\"t\":\"turn_done\",\"turnId\":\"ws-turn-2\",\"transcript\":\"new question\",\"text\":\"Fresh reply.\"}");
      } else if ("ws-turn-3".equals(tid)) {
       dropTurn3Socket.set(true);
       break;
      }
     } else if ("cancel".equals(t)) {
      if ("ws-turn-1".equals(msg.optString("turnId"))) {
       cancelFrameSeen.countDown();
      }
     }
    }
   }
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, bargeInSeen) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    String type = payload.optString("type");
    if ("ready".equals(type)) readySeen.countDown();
    if ("audioStart".equals(type) && "ws-turn-1".equals(payload.optString("turnId"))) audioStartTurn1.countDown();
    if ("turnDone".equals(type) && "ws-turn-2".equals(payload.optString("turnId"))) turn2Done.countDown();
    if ("error".equals(type) && "ws-turn-3".equals(payload.optString("turnId"))) {
     disconnectError.set(payload);
     disconnectErrorSeen.countDown();
    }
   }
  };
  bridge = new AlphaUnifiedVoiceBridge(host);

  bridge.start(new AlphaUnifiedVoiceBridge.StartConfig("sess-ws", "staging", "cred-1", "voice-a", false, true, false));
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

  bridge.commit("sess-ws", "ws-turn-2", new JSONArray(), "new question", "voice-a", true, 128);
  assertTrue("Expected Turn 2 to complete despite stale ws-turn-1 cancelled ack", turn2Done.await(5, TimeUnit.SECONDS));

  bridge.commit("sess-ws", "ws-turn-3", new JSONArray(), "will disconnect", "voice-a", true, 128);
  assertTrue("Expected mid-turn WS disconnect to emit error instead of hanging", disconnectErrorSeen.await(5, TimeUnit.SECONDS));
  assertTrue(dropTurn3Socket.get());
  assertEquals("disconnect", disconnectError.get().getString("code"));
  assertEquals("ws-turn-3", disconnectError.get().getString("turnId"));
 }

 @Test public void streamUnifiedTextTurnStreamsLlmDeltasWithoutMicAndSupportsCancel() throws Exception {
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
      "{\"t\":\"llm_delta\",\"turnId\":\"text-turn-1\",\"delta\":\"Hello \"}\n"
       + "{\"t\":\"llm_delta\",\"turnId\":\"text-turn-1\",\"delta\":\"local voice.\"}\n"
       + "{\"t\":\"done\",\"turnId\":\"text-turn-1\",\"transcript\":\"hi\",\"text\":\"Hello local voice.\"}\n";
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
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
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
  bridge = new AlphaUnifiedVoiceBridge(host);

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
  AlphaUnifiedVoiceBridge.Host host = new TestHost(origin, "valid-token", Long.MAX_VALUE, events, null, null, null) {
   @Override public void emit(String eventName, JSONObject payload) {
    super.emit(eventName, payload);
    if ("error".equals(payload.optString("type"))) {
     errorSeen.countDown();
    }
   }
  };
  bridge = new AlphaUnifiedVoiceBridge(host);
  bridge.start(new AlphaUnifiedVoiceBridge.StartConfig("sess-429", "staging", "cred-1", "voice-a", false, false, false));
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
  assertEquals("turn-401", events.get(errIdx).getString("turnId"));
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
   String clHeader = findHeader(lines, "content-length");
   if (clHeader != null) {
    contentLength = Integer.parseInt(clHeader);
   }
   byte[] bodyBytes = new byte[contentLength];
   int read = contentLength > 0 ? readFully(raw, bodyBytes, contentLength) : 0;
   String body = new String(bodyBytes, 0, read, StandardCharsets.UTF_8);
   handler.handle(path, lines, body, raw, client.getOutputStream());
  } catch (Exception ignored) {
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
