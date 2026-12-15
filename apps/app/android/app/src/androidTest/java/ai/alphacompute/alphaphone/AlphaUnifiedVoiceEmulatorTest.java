package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.platform.app.InstrumentationRegistry;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Live Android emulator instrumentation tests verifying immediate AudioRecord capture before
 * cloud readiness, full-duplex AudioTrack playback, and real manifest-registered
 * {@link AlphaDebugVoiceReceiver} broadcast-driven voice-onset barge-in.
 */
public final class AlphaUnifiedVoiceEmulatorTest {
 private static final String TAG = "AlphaVoiceEmulatorTest";
 private AlphaDebugVoiceActivity activity;
 private AlphaUnifiedVoiceBridge bridge;
 private ServerSocket server;
 private Thread serverThread;
 private final ExecutorService workers = Executors.newFixedThreadPool(4);
 private final List<Socket> clients = new CopyOnWriteArrayList<>();

 @Before public void setUp() throws InterruptedException {
  assertTrue("Expected test to run on an Android emulator", AlphaVoiceEmulator.isEmulator());
  AlphaDebugAudioFeed.shared().clear();
  var instrumentation = InstrumentationRegistry.getInstrumentation();
  var intent = new Intent(instrumentation.getTargetContext(), AlphaDebugVoiceActivity.class);
  activity = (AlphaDebugVoiceActivity) instrumentation.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  assertTrue("Voice test window did not gain focus", activity.awaitForeground());
 }

 @After public void tearDown() throws Exception {
  try {
   if (bridge != null) bridge.destroy();
  } finally {
   try {
    if (server != null) server.close();
    if (serverThread != null) serverThread.join(2_000);
    workers.shutdownNow();
    for (Socket client : clients) client.close();
    assertTrue("Loopback listener did not stop", serverThread == null || !serverThread.isAlive());
    assertTrue("Loopback workers did not stop", workers.awaitTermination(2, TimeUnit.SECONDS));
   } finally {
    AlphaDebugAudioFeed.shared().clear();
    if (activity != null) InstrumentationRegistry.getInstrumentation().runOnMainSync(activity::finishAndRemoveTask);
   }
  }
 }

 // spec/app/voice/index.md, "Story: Hold a spoken conversation"
 @Test public void emulatorStartsCaptureImmediatelyBeforeCloudReadyAndStreamsTurnInOrder() throws Exception {
  AtomicReference<JSONObject> receivedBody = new AtomicReference<>();
  CountDownLatch requestSeen = new CountDownLatch(1);
  String origin = startLoopbackServer((path, body, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    receivedBody.set(new JSONObject(body));
    requestSeen.countDown();
    byte[] pcm = AlphaDebugAudioFeed.synthesizeSpeechBurst(160, 0.2f);
    String ndjson =
     "{\"t\":\"transcript\",\"turnId\":\"emu-turn-1\",\"text\":\"check my schedule\"}\n"
      + "{\"t\":\"llm_delta\",\"turnId\":\"emu-turn-1\",\"delta\":\"You are free \"}\n"
      + "{\"t\":\"llm_delta\",\"turnId\":\"emu-turn-1\",\"delta\":\"this afternoon.\"}\n"
      + "{\"t\":\"audio_chunk\",\"turnId\":\"emu-turn-1\",\"sampleRate\":24000,\"pcm16Base64\":\""
      + Base64.getEncoder().encodeToString(pcm) + "\"}\n"
      + "{\"t\":\"done\",\"turnId\":\"emu-turn-1\",\"transcript\":\"check my schedule\",\"text\":\"You are free this afternoon.\"}\n";
    writeHttpResponse(out, 200, "application/x-ndjson", ndjson);
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable");
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  CountDownLatch turnDoneLatch = new CountDownLatch(1);
  CountDownLatch speechCapturedLatch = new CountDownLatch(1);
  bridge = new AlphaUnifiedVoiceBridge(new EmulatorHost(activity, origin, events, turnDoneLatch, null, null, speechCapturedLatch));

  long startBeginMs = SystemClock.elapsedRealtime();
  AlphaUnifiedVoiceBridge.StartResult started = bridge.start(
   new AlphaUnifiedVoiceBridge.StartConfig("emu-sess-1", "staging", "cred-1", "voice-a", false, true, false)
  );
  long startElapsedMs = SystemClock.elapsedRealtime() - startBeginMs;
  Log.i(TAG, "immediateStartMs=" + startElapsedMs + " echoCancelled=" + started.echoCancelled + " sampleRate=" + started.sampleRate);

  assertTrue("Expected immediate capture start before cloud ready (<1500ms), took " + startElapsedMs + "ms", startElapsedMs < 1_500L);
  assertTrue("Expected full-duplex echoCancelled=true on emulator", started.echoCancelled);
  assertEquals(16_000, started.sampleRate);

  Intent inject = new Intent(AlphaDebugVoiceReceiver.ACTION_DEBUG_INJECT_VOICE_PCM)
   .setPackage(activity.getPackageName())
   .putExtra("mode", "speech")
   .putExtra("durationMs", 256)
   .putExtra("amplitude", 0.35f);
  activity.sendBroadcast(inject);

  assertTrue("Expected capture loop to ingest injected broadcast audio", speechCapturedLatch.await(8, TimeUnit.SECONDS));
  bridge.setMuted("emu-sess-1", true);

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "hello"));
  bridge.commit("emu-sess-1", "emu-turn-1", messages, null, "voice-a", true, 256);

  assertTrue("Expected HTTP turn request", requestSeen.await(8, TimeUnit.SECONDS));
  assertTrue("Expected turnDone after real AudioTrack drain", turnDoneLatch.await(8, TimeUnit.SECONDS));

  JSONObject sent = receivedBody.get();
  assertNotNull(sent);
  byte[] sentPcm = Base64.getDecoder().decode(sent.getJSONObject("audio").getString("pcm16Base64"));
  assertTrue("Expected pre-ready PCM preserved across mute/Send", sentPcm.length >= AlphaUnifiedVoiceWire.PCM_FRAME_BYTES);

  int llmIndex = firstEventIndex(events, "llmDelta");
  int audioStartIndex = firstEventIndex(events, "audioStart");
  int audioEndIndex = firstEventIndex(events, "audioEnd");
  int turnDoneIndex = firstEventIndex(events, "turnDone");
  Log.i(TAG, "eventOrder llm=" + llmIndex + " audioStart=" + audioStartIndex + " audioEnd=" + audioEndIndex + " turnDone=" + turnDoneIndex);
  assertTrue(llmIndex >= 0);
  assertTrue(audioStartIndex > llmIndex);
  assertTrue(audioEndIndex > audioStartIndex);
  assertTrue(turnDoneIndex > audioEndIndex);
  assertTrue(activity.foreground());
 }

 // spec/app/voice/index.md, "Story: Mute, interrupt and stop"
 @Test public void liveBroadcastTriggersFullDuplexBargeInDuringRealAudioTrackPlayback() throws Exception {
  CountDownLatch playbackStarted = new CountDownLatch(1);
  CountDownLatch bargeInSeen = new CountDownLatch(1);
  CountDownLatch followUpTurnSeen = new CountDownLatch(1);
  AtomicReference<JSONObject> followUpBody = new AtomicReference<>();
  AtomicBoolean stopStreamingFirstTurn = new AtomicBoolean(false);

  String origin = startLoopbackServer((path, body, out) -> {
   if ("/api/v1/alpha/voice/turn".equals(path)) {
    JSONObject parsed = new JSONObject(body);
    if ("emu-barge-1".equals(parsed.optString("turnId"))) {
     String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/x-ndjson\r\nConnection: close\r\n\r\n";
     out.write(headers.getBytes(StandardCharsets.US_ASCII));
     out.flush();
     byte[] chunk = AlphaDebugAudioFeed.synthesizeSpeechBurst(128, 0.25f);
     String line = "{\"t\":\"audio_chunk\",\"turnId\":\"emu-barge-1\",\"sampleRate\":24000,\"pcm16Base64\":\""
      + Base64.getEncoder().encodeToString(chunk) + "\"}\n";
     for (int i = 0; i < 60 && !stopStreamingFirstTurn.get(); i++) {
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
    followUpBody.set(parsed);
    followUpTurnSeen.countDown();
    writeHttpResponse(out, 200, "application/x-ndjson",
     "{\"t\":\"done\",\"turnId\":\"emu-barge-2\",\"transcript\":\"wait what time is it\",\"text\":\"It is noon.\"}\n");
    return;
   }
   writeHttpResponse(out, 503, "text/plain", "ws unavailable");
  });

  List<JSONObject> events = new CopyOnWriteArrayList<>();
  bridge = new AlphaUnifiedVoiceBridge(new EmulatorHost(activity, origin, events, null, playbackStarted, bargeInSeen, null));

  AlphaUnifiedVoiceBridge.StartResult started = bridge.start(
   new AlphaUnifiedVoiceBridge.StartConfig("emu-sess-barge", "staging", "cred-1", "voice-a", false, true, false)
  );
  assertTrue(started.echoCancelled);

  bridge.commit("emu-sess-barge", "emu-barge-1", new JSONArray(), "Read me a long briefing", "voice-a", true, 512);
  assertTrue("Expected real AudioTrack playback to start", playbackStarted.await(8, TimeUnit.SECONDS));

  long injectAtMs = SystemClock.elapsedRealtime();
  Intent inject = new Intent(AlphaDebugVoiceReceiver.ACTION_DEBUG_INJECT_VOICE_PCM)
   .setPackage(activity.getPackageName())
   .putExtra("mode", "speech")
   .putExtra("durationMs", 450)
   .putExtra("amplitude", 0.65f)
   .putExtra("transcript", "wait what time is it");
  activity.sendBroadcast(inject);

  assertTrue("Expected live voice-onset barge-in during AudioTrack playback", bargeInSeen.await(8, TimeUnit.SECONDS));
  long bargeLatencyMs = SystemClock.elapsedRealtime() - injectAtMs;
  stopStreamingFirstTurn.set(true);
  Log.i(TAG, "liveBargeInLatencyMs=" + bargeLatencyMs);

  int audioEndIndex = firstEventIndex(events, "audioEnd");
  int bargeIndex = firstEventIndex(events, "bargeIn");
  assertTrue("Expected audioEnd emitted on barge-in", audioEndIndex >= 0);
  assertTrue("Expected bargeIn emitted", bargeIndex >= 0);
  assertEquals("voiceOnset", events.get(bargeIndex).getString("reason"));

  bridge.commit("emu-sess-barge", "emu-barge-2", new JSONArray(), null, "voice-a", false, 128);
  assertTrue("Expected follow-up turn commit", followUpTurnSeen.await(8, TimeUnit.SECONDS));
  byte[] preRoll = Base64.getDecoder().decode(followUpBody.get().getJSONObject("audio").getString("pcm16Base64"));
  Log.i(TAG, "bargeInPreRollBytes=" + preRoll.length);
  assertTrue("Expected non-empty barge-in pre-roll PCM16 retained for follow-up turn", preRoll.length >= AlphaUnifiedVoiceWire.PCM_FRAME_BYTES);
  assertTrue(activity.foreground());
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
  final ServerSocket listener = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
  server = listener;
  serverThread = new Thread(() -> {
   while (!listener.isClosed()) {
    try {
     Socket socket = listener.accept();
     clients.add(socket);
     workers.execute(() -> {
      try {
       serveConnection(socket, handler);
      } finally {
       clients.remove(socket);
      }
     });
    } catch (IOException closed) {
     break;
    }
   }
  }, "emu-voice-accept");
  serverThread.setDaemon(true);
  serverThread.start();
  return "http://127.0.0.1:" + listener.getLocalPort();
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

 private static final class EmulatorHost implements AlphaUnifiedVoiceBridge.Host {
  private final AlphaDebugVoiceActivity activity;
  private final String origin;
  private final List<JSONObject> events;
  private final CountDownLatch turnDoneLatch;
  private final CountDownLatch audioStartLatch;
  private final CountDownLatch bargeInLatch;
  private final CountDownLatch speechCapturedLatch;
  private final AtomicLong epoch = new AtomicLong(1L);

  EmulatorHost(
   AlphaDebugVoiceActivity activity,
   String origin,
   List<JSONObject> events,
   CountDownLatch turnDoneLatch,
   CountDownLatch audioStartLatch,
   CountDownLatch bargeInLatch,
   CountDownLatch speechCapturedLatch
  ) {
   this.activity = activity;
   this.origin = origin;
   this.events = events;
   this.turnDoneLatch = turnDoneLatch;
   this.audioStartLatch = audioStartLatch;
   this.bargeInLatch = bargeInLatch;
   this.speechCapturedLatch = speechCapturedLatch;
  }

  @Override public Context context() { return activity.getApplicationContext(); }

  @Override public String cloudOrigin(String environment) { return origin; }

  @Override public AlphaUnifiedVoiceBridge.CredentialInfo readCredentialInfo(String environment, String credentialId, long admittedEpoch) {
   if (admittedEpoch != epoch.get()) throw new SecurityException("stale epoch");
   return new AlphaUnifiedVoiceBridge.CredentialInfo("emulator-test-token", Long.MAX_VALUE);
  }

  @Override public void reportCredentialRefused(String environment, String credentialId, String reason) {}

  @Override public long authorityEpoch() { return epoch.get(); }

  @Override public boolean sensitiveSurfaceActive() { return false; }

  @Override public boolean foreground() { return activity.foreground(); }

  @Override public void emit(String eventName, JSONObject payload) {
   events.add(payload);
   String type = payload.optString("type");
   if ("turnDone".equals(type) && turnDoneLatch != null) turnDoneLatch.countDown();
   if ("audioStart".equals(type) && audioStartLatch != null) audioStartLatch.countDown();
   if ("bargeIn".equals(type) && bargeInLatch != null) bargeInLatch.countDown();
   if ("level".equals(type) && speechCapturedLatch != null && payload.optDouble("peak", 0.0d) > 0.05d) {
    speechCapturedLatch.countDown();
   }
  }
 }
}
