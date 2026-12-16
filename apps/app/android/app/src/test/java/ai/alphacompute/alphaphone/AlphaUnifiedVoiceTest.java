package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaUnifiedVoiceTest {
 @Test public void ringBufferPreservesFifoWrapsAndRetainsPreRoll() {
  AlphaVoiceRingBuffer ring = new AlphaVoiceRingBuffer(16);
  byte[] first = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 };
  byte[] second = new byte[] { 11, 12, 13, 14, 15, 16, 17, 18, 19, 20 };
  ring.write(first, 0, first.length);
  ring.write(second, 0, second.length);
  assertEquals(16, ring.size());
  assertEquals(4, ring.droppedBytes());

  byte[] tail = ring.snapshotTail(6);
  assertArrayEquals(new byte[] { 15, 16, 17, 18, 19, 20 }, tail);

  byte[] peeked = ring.peekUpTo(6);
  assertArrayEquals(new byte[] { 5, 6, 7, 8, 9, 10 }, peeked);
  assertEquals(16, ring.size());
  assertEquals(4, ring.consume(4));
  assertEquals(12, ring.size());

  byte[] head = ring.drainUpTo(2);
  assertArrayEquals(new byte[] { 9, 10 }, head);
  assertEquals(10, ring.size());

  ring.retainOnlyTail(4);
  assertEquals(4, ring.size());
  assertArrayEquals(new byte[] { 17, 18, 19, 20 }, ring.drainAll());
  assertEquals(0, ring.size());
 }

 @Test public void vadTriggersBargeInOnSustainedSpeechAndIgnoresClicksOrSilence() {
  AlphaVoiceVad vad = new AlphaVoiceVad(4);
  byte[] silence = new byte[AlphaUnifiedVoiceWire.PCM_FRAME_BYTES];
  for (int i = 0; i < 6; i++) {
   AlphaVoiceVad.Decision quiet = vad.processPcm16(silence, 0, silence.length, true);
   assertFalse(quiet.bargeInTriggered);
  }

  byte[] burst = AlphaDebugAudioFeed.synthesizeSpeechBurst(256, 0.35f);
  AlphaVoiceVad.Decision click1 = vad.processPcm16(burst, 0, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true);
  assertFalse(click1.bargeInTriggered);
  AlphaVoiceVad.Decision afterClick = vad.processPcm16(silence, 0, silence.length, true);
  assertFalse(afterClick.bargeInTriggered);

  int triggers = 0;
  for (int offset = 0; offset + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= burst.length; offset += AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
   AlphaVoiceVad.Decision d = vad.processPcm16(burst, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true);
   if (d.bargeInTriggered) triggers++;
  }
  assertEquals(1, triggers);

  vad.onPlaybackStarted();
  int retriggered = 0;
  for (int offset = 0; offset + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= burst.length; offset += AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
   AlphaVoiceVad.Decision d = vad.processPcm16(burst, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true);
   if (d.bargeInTriggered) retriggered++;
  }
  assertEquals(1, retriggered);
 }

 @Test public void vadRejectsLoudspeakerEchoAndAecWarmupWhileAllowingHumanBargeIn() {
  AlphaVoiceVad vad = new AlphaVoiceVad();
  vad.onPlaybackStarted();

  byte[] warmupTransient = AlphaDebugAudioFeed.synthesizeSpeechBurst(160, 0.40f);
  int warmupTriggers = 0;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= warmupTransient.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   AlphaVoiceVad.Decision d = vad.processPcm16(warmupTransient, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.25f, (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS);
   if (d.bargeInTriggered) warmupTriggers++;
  }
  assertEquals(0, warmupTriggers);

  byte[] speakerEcho = AlphaDebugAudioFeed.synthesizeSpeechBurst(640, 0.25f);
  int echoTriggers = 0;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= speakerEcho.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   AlphaVoiceVad.Decision d = vad.processPcm16(speakerEcho, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.25f, 200L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS);
   if (d.bargeInTriggered) echoTriggers++;
  }
  assertEquals(0, echoTriggers);
  assertTrue(vad.echoFloorRms() > 0.02f);

  byte[] humanVoice = AlphaDebugAudioFeed.synthesizeSpeechBurst(320, 0.70f);
  int humanTriggers = 0;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= humanVoice.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   AlphaVoiceVad.Decision d = vad.processPcm16(humanVoice, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.25f, 900L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS);
   if (d.bargeInTriggered) humanTriggers++;
  }
  assertEquals(1, humanTriggers);
 }

 @Test public void vadSoftDucksBeforeConfirmingBargeInAndRestoresOnTransient() {
  AlphaVoiceVad vad = new AlphaVoiceVad();
  vad.onPlaybackStarted();
  byte[] transientBurst = AlphaDebugAudioFeed.synthesizeSpeechBurst(60, 0.70f);
  byte[] silence = new byte[AlphaUnifiedVoiceWire.PCM_FRAME_BYTES];
  boolean sawDuck = false;
  boolean sawHardCut = false;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= transientBurst.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   AlphaVoiceVad.Decision d = vad.processPcm16(transientBurst, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.20f, 300L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS);
   if (d.softDuck) sawDuck = true;
   if (d.bargeInTriggered) sawHardCut = true;
  }
  assertTrue(sawDuck);
  assertFalse(sawHardCut);
  AlphaVoiceVad.Decision restored = vad.processPcm16(silence, 0, silence.length, true, 0.20f, 400L);
  assertFalse(restored.softDuck);
  assertFalse(restored.bargeInTriggered);
 }

 @Test public void vadTriggersBargeInOnConversationalSpeechDuringPlaybackWhileRejectingResidualEcho() {
  AlphaVoiceVad vad = new AlphaVoiceVad();
  vad.onPlaybackStarted();

  byte[] residualEcho = AlphaDebugAudioFeed.synthesizeSpeechBurst(640, 0.06f);
  int echoTriggers = 0;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= residualEcho.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   AlphaVoiceVad.Decision d = vad.processPcm16(
    residualEcho, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.25f, 200L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS
   );
   if (d.bargeInTriggered) echoTriggers++;
  }
  assertEquals(0, echoTriggers);

  byte[] conversationalSpeech = AlphaDebugAudioFeed.synthesizeSpeechBurst(360, 0.16f);
  int bargeTriggers = 0;
  float maxFullRms = 0f;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= conversationalSpeech.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   AlphaVoiceVad.Decision d = vad.processPcm16(
    conversationalSpeech, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.08f, 900L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS
   );
   if (d.fullRms > maxFullRms) maxFullRms = d.fullRms;
   if (d.bargeInTriggered) bargeTriggers++;
  }
  assertTrue("Expected realistic conversational speech RMS (~0.04-0.07), got " + maxFullRms, maxFullRms >= 0.04f && maxFullRms <= 0.08f);
  assertEquals(1, bargeTriggers);

  vad.onPlaybackStarted();
  byte[] quietEcho = AlphaDebugAudioFeed.synthesizeSpeechBurst(320, 0.05f);
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= quietEcho.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   assertFalse(vad.processPcm16(
    quietEcho, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.15f, 200L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS
   ).bargeInTriggered);
  }
  byte[] normalVoice = AlphaDebugAudioFeed.synthesizeSpeechBurst(360, 0.18f);
  int normalTriggers = 0;
  for (int i = 0; i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= normalVoice.length; i++) {
   int offset = i * AlphaUnifiedVoiceWire.PCM_FRAME_BYTES;
   if (vad.processPcm16(
    normalVoice, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, true, 0.15f, 600L + (long) i * AlphaUnifiedVoiceWire.PCM_FRAME_MS
   ).bargeInTriggered) normalTriggers++;
  }
  assertEquals(1, normalTriggers);
 }

 @Test public void vadDetectsEndOfSpeechSilenceForHandsFreeHttpFallback() {
  AlphaVoiceVad vad = new AlphaVoiceVad();
  byte[] speech = AlphaDebugAudioFeed.synthesizeSpeechBurst(256, 0.35f);
  byte[] silence = new byte[AlphaUnifiedVoiceWire.PCM_FRAME_BYTES];
  for (int offset = 0; offset + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= speech.length; offset += AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
   AlphaVoiceVad.Decision d = vad.processPcm16(speech, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, false);
   assertFalse(d.endOfSpeechTriggered);
  }
  int endpoints = 0;
  for (int i = 0; i < AlphaVoiceVad.SILENCE_ENDPOINT_FRAMES + 4; i++) {
   AlphaVoiceVad.Decision d = vad.processPcm16(silence, 0, silence.length, false);
   if (d.endOfSpeechTriggered) endpoints++;
  }
  assertEquals(1, endpoints);
 }

 @Test public void vadSuppressesAmbientNoiseBelowThresholdAndDetectsForegroundSpeech() {
  assertEquals(0.042f, AlphaVoiceVad.MIN_SPEECH_RMS, 0.0001f);
  assertEquals(3.0f, AlphaVoiceVad.SPEECH_SNR_MULTIPLIER, 0.0001f);
  assertEquals(3, AlphaVoiceVad.SPEECH_ONSET_FRAMES);

  AlphaVoiceVad vad = new AlphaVoiceVad();
  byte[] ambientRoom = AlphaDebugAudioFeed.synthesizeSpeechBurst(400, 0.08f);
  for (int offset = 0; offset + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= ambientRoom.length; offset += AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
   AlphaVoiceVad.Decision d = vad.processPcm16(ambientRoom, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, false);
   assertFalse("Ambient room noise must not trigger listening speechFrame", d.speechFrame);
   assertFalse(d.endOfSpeechTriggered);
  }

  byte[] foreground = AlphaDebugAudioFeed.synthesizeSpeechBurst(240, 0.35f);
  int speechFrames = 0;
  for (int offset = 0; offset + AlphaUnifiedVoiceWire.PCM_FRAME_BYTES <= foreground.length; offset += AlphaUnifiedVoiceWire.PCM_FRAME_BYTES) {
   AlphaVoiceVad.Decision d = vad.processPcm16(foreground, offset, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES, false);
   if (d.speechFrame) speechFrames++;
  }
  assertTrue("Foreground speech must trigger multiple speech frames", speechFrames >= AlphaVoiceVad.SPEECH_ONSET_FRAMES);
 }

 @Test public void localVadBackupEndpointTriggersWhenServerSttIsSilent() {
  assertFalse(AlphaUnifiedVoiceBridge.shouldEmitLocalEndpoint(false, true, false, false));
  assertFalse(AlphaUnifiedVoiceBridge.shouldEmitLocalEndpoint(false, true, true, true));
  assertTrue(AlphaUnifiedVoiceBridge.shouldEmitLocalEndpoint(true, false, false, true));
  assertTrue(AlphaUnifiedVoiceBridge.shouldEmitLocalEndpoint(false, false, false, true));
  assertTrue(AlphaUnifiedVoiceBridge.shouldEmitLocalEndpoint(false, true, false, true));
 }

 @Test public void emulatorDetectionDistinguishesEmulatorFromPhysicalPhone() {
  assertTrue(AlphaVoiceEmulator.isEmulatorProps(
   "google/sdk_phone64_arm64/emu64a:15/AP3A/1234:userdebug/dev-keys",
   "Android SDK built for arm64",
   "sdk_phone64_arm64",
   "ranchu",
   "google",
   "emu64a"
  ));
  assertFalse(AlphaVoiceEmulator.isEmulatorProps(
   "google/stallion/stallion:15/BP1A/9999:user/release-keys",
   "Alpha_Phone_Pixel_10a",
   "alpha_stallion_phone",
   "stallion",
   "google",
   "stallion"
  ));
  assertTrue(AlphaVoiceEmulator.effectiveEchoCancelled(false, true, false));
  assertTrue(AlphaVoiceEmulator.effectiveEchoCancelled(true, false, false));
  assertFalse(AlphaVoiceEmulator.effectiveEchoCancelled(false, false, false));
 }

 @Test public void unifiedWireEncodesAndDecodesFramesAndValidatesOrigins() throws Exception {
  assertTrue(AlphaUnifiedVoiceWire.isAllowedOrigin("https://api.eliza.app", false));
  assertEquals(20, AlphaUnifiedVoiceWire.PCM_FRAME_MS);
  assertEquals(640, AlphaUnifiedVoiceWire.PCM_FRAME_BYTES);
  assertEquals(8_192, AlphaUnifiedVoiceWire.BURST_FLUSH_FRAME_BYTES);
  assertEquals(22, AlphaVoiceVad.SILENCE_ENDPOINT_FRAMES);
  assertFalse(AlphaUnifiedVoiceWire.isAllowedOrigin("http://127.0.0.1:8787", false));
  assertTrue(AlphaUnifiedVoiceWire.isAllowedOrigin("http://10.0.2.2:8787", true));
  assertFalse(AlphaUnifiedVoiceWire.isAllowedOrigin("http://evil.example", true));
  assertEquals("wss://api.eliza.app/api/v1/alpha/voice/stream", AlphaUnifiedVoiceWire.streamUrl("https://api.eliza.app/"));
  assertEquals("https://api.eliza.app/api/v1/alpha/voice/turn", AlphaUnifiedVoiceWire.turnUrl("https://api.eliza.app/"));

  byte[] pcm = new byte[] { 10, 20, 30, 40, 50, 60 };
  byte[] encoded = AlphaUnifiedVoiceWire.encodeAudioFrame("turn-42", pcm);
  AlphaUnifiedVoiceWire.AudioFrame decoded = AlphaUnifiedVoiceWire.decodeAudioFrame(encoded);
  assertEquals("turn-42", decoded.turnId);
  assertArrayEquals(pcm, decoded.pcm16);
  assertThrows(IllegalArgumentException.class, () -> AlphaUnifiedVoiceWire.decodeAudioFrame(new byte[] { 0x02, 1, 'a', 0, 0 }));

  JSONObject hello = new JSONObject(AlphaUnifiedVoiceWire.helloFrame("voice-a", 24_000, 16_000, true));
  assertEquals("hello", hello.getString("t"));
  assertEquals(24_000, hello.getInt("sampleRate"));
  assertEquals(16_000, hello.getInt("inputSampleRate"));

  JSONArray messages = new JSONArray().put(new JSONObject().put("role", "user").put("content", "Hello"));
  JSONObject commit = new JSONObject(AlphaUnifiedVoiceWire.commitFrame("turn-1", messages, "Hello", "voice-a", true, 512));
  assertEquals("commit", commit.getString("t"));
  assertEquals("turn-1", commit.getString("turnId"));
  assertEquals(512, commit.getInt("maxTokens"));

  JSONObject cancelDiscard = new JSONObject(AlphaUnifiedVoiceWire.cancelFrame("turn-1"));
  assertEquals("cancel", cancelDiscard.getString("t"));
  assertEquals("turn-1", cancelDiscard.getString("turnId"));
  assertFalse(cancelDiscard.has("discardAudio"));
  JSONObject cancelKeepStt = new JSONObject(AlphaUnifiedVoiceWire.cancelFrame("turn-1", false));
  assertEquals("cancel", cancelKeepStt.getString("t"));
  assertEquals("turn-1", cancelKeepStt.getString("turnId"));
  assertFalse(cancelKeepStt.getBoolean("discardAudio"));

  JSONObject turnBody = new JSONObject(AlphaUnifiedVoiceWire.httpTurnBody("turn-2", pcm, 16_000, null, messages, "voice-a", true, 24_000, 256));
  assertEquals("turn-2", turnBody.getString("turnId"));
  assertEquals(16_000, turnBody.getJSONObject("audio").getInt("sampleRate"));
 }

 @Test public void debugAudioFeedIsInertWhenDisabledAndDrivesVadWhenEnabled() {
  AlphaDebugAudioFeed releaseFeed = new AlphaDebugAudioFeed(false);
  AtomicInteger calls = new AtomicInteger();
  releaseFeed.addListener((pcm, transcript) -> calls.incrementAndGet());
  releaseFeed.injectSpeechBurst(400, 0.4f, "wait stop");
  assertFalse(releaseFeed.isActive());
  assertEquals(0, calls.get());
  assertFalse(releaseFeed.pollFrame(new byte[AlphaUnifiedVoiceWire.PCM_FRAME_BYTES], AlphaUnifiedVoiceWire.PCM_FRAME_BYTES));

  AlphaDebugAudioFeed debugFeed = new AlphaDebugAudioFeed(true);
  AtomicReference<String> seenTranscript = new AtomicReference<>();
  debugFeed.addListener((pcm, transcript) -> seenTranscript.set(transcript));
  debugFeed.injectSpeechBurst(320, 0.4f, "wait what time is it");
  assertTrue(debugFeed.isActive());
  assertEquals("wait what time is it", seenTranscript.get());

  AlphaVoiceVad vad = new AlphaVoiceVad(4);
  byte[] frame = new byte[AlphaUnifiedVoiceWire.PCM_FRAME_BYTES];
  boolean barged = false;
  while (debugFeed.pollFrame(frame, frame.length)) {
   if (vad.processPcm16(frame, 0, frame.length, true).bargeInTriggered) barged = true;
  }
  assertTrue(barged);
 }

 @Test public void debugAudioFeedDecodesAndResamplesWavFiles() {
  byte[] wav48k = buildPcm16Wav(48_000, 1, 480);
  byte[] resampled = AlphaDebugAudioFeed.decodeWavOrRawPcm16(wav48k);
  assertEquals(160 * 2, resampled.length);
 }

 private static byte[] buildPcm16Wav(int sampleRate, int channels, int frames) {
  int dataBytes = frames * channels * 2;
  byte[] wav = new byte[44 + dataBytes];
  System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, wav, 0, 4);
  putLe32(wav, 4, 36 + dataBytes);
  System.arraycopy("WAVE".getBytes(StandardCharsets.US_ASCII), 0, wav, 8, 4);
  System.arraycopy("fmt ".getBytes(StandardCharsets.US_ASCII), 0, wav, 12, 4);
  putLe32(wav, 16, 16);
  putLe16(wav, 20, 1);
  putLe16(wav, 22, channels);
  putLe32(wav, 24, sampleRate);
  putLe32(wav, 28, sampleRate * channels * 2);
  putLe16(wav, 32, channels * 2);
  putLe16(wav, 34, 16);
  System.arraycopy("data".getBytes(StandardCharsets.US_ASCII), 0, wav, 36, 4);
  putLe32(wav, 40, dataBytes);
  for (int i = 0; i < frames * channels; i++) {
   short val = (short) (i % 100);
   wav[44 + i * 2] = (byte) (val & 0xff);
   wav[44 + i * 2 + 1] = (byte) ((val >> 8) & 0xff);
  }
  return wav;
 }

 private static void putLe16(byte[] b, int o, int v) {
  b[o] = (byte) (v & 0xff);
  b[o + 1] = (byte) ((v >> 8) & 0xff);
 }

 private static void putLe32(byte[] b, int o, int v) {
  b[o] = (byte) (v & 0xff);
  b[o + 1] = (byte) ((v >> 8) & 0xff);
  b[o + 2] = (byte) ((v >> 16) & 0xff);
  b[o + 3] = (byte) ((v >> 24) & 0xff);
 }
}
