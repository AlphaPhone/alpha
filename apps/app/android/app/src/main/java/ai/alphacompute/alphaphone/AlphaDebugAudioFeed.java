package ai.alphacompute.alphaphone;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Debug-only in-memory PCM16 injection feed for deterministic emulator voice
 * and barge-in E2E tests. Strictly inert when {@code BuildConfig.DEBUG} is false.
 */
final class AlphaDebugAudioFeed {
 static final int SAMPLE_RATE = 16_000;
 static final int MAX_INJECT_BYTES = 2 * 1024 * 1024;
 static final int MIN_DURATION_MS = 64;
 static final int MAX_DURATION_MS = 10_000;

 interface InjectionListener {
  void onDebugSpeechInjected(byte[] pcm16, String transcript);
 }

 private static final AlphaDebugAudioFeed SHARED = new AlphaDebugAudioFeed();

 private final AlphaVoiceRingBuffer queue = new AlphaVoiceRingBuffer(MAX_INJECT_BYTES);
 private final CopyOnWriteArrayList<InjectionListener> listeners = new CopyOnWriteArrayList<>();
 private volatile boolean debugEnabled;
 private volatile boolean active;

 static AlphaDebugAudioFeed shared() {
  return SHARED;
 }

 AlphaDebugAudioFeed() {
  this(BuildConfig.DEBUG);
 }

 AlphaDebugAudioFeed(boolean debugEnabled) {
  this.debugEnabled = debugEnabled;
 }

 boolean isActive() {
  return debugEnabled && (active || queue.size() > 0);
 }

 void addListener(InjectionListener listener) {
  if (!debugEnabled || listener == null) return;
  listeners.addIfAbsent(listener);
 }

 void removeListener(InjectionListener listener) {
  if (listener != null) listeners.remove(listener);
 }

 void clear() {
  active = false;
  queue.clear();
 }

 void injectPcm16(byte[] pcm16, String transcript) {
  if (!debugEnabled || pcm16 == null || pcm16.length < 2) return;
  int len = Math.min(pcm16.length, MAX_INJECT_BYTES) & ~1;
  if (len < 2) return;
  active = true;
  queue.write(pcm16, 0, len);
  byte[] copy = Arrays.copyOf(pcm16, len);
  for (InjectionListener listener : listeners) {
   try {
    listener.onDebugSpeechInjected(copy, transcript);
   } catch (RuntimeException ignored) {
   }
  }
 }

 void injectSpeechBurst(int durationMs, float amplitude, String transcript) {
  if (!debugEnabled) return;
  byte[] pcm = synthesizeSpeechBurst(durationMs, amplitude);
  injectPcm16(pcm, transcript);
 }

 void injectSilence(int durationMs) {
  if (!debugEnabled) return;
  int clampedMs = Math.max(MIN_DURATION_MS, Math.min(MAX_DURATION_MS, durationMs));
  int samples = (SAMPLE_RATE * clampedMs) / 1_000;
  injectPcm16(new byte[samples * 2], null);
 }

 void injectFile(File file, String transcript) throws IOException {
  if (!debugEnabled || file == null || !file.isFile()) return;
  long size = file.length();
  if (size <= 0 || size > MAX_INJECT_BYTES + 1_024) {
   throw new IOException("Debug audio file size out of bounds");
  }
  byte[] raw = Files.readAllBytes(file.toPath());
  byte[] pcm16 = decodeWavOrRawPcm16(raw);
  injectPcm16(pcm16, transcript);
 }

 boolean pollFrame(byte[] destination, int length) {
  if (!debugEnabled || destination == null || length < 2) return false;
  if (queue.size() < 2) return false;
  byte[] chunk = queue.drainUpTo(length);
  if (chunk.length == 0) return false;
  System.arraycopy(chunk, 0, destination, 0, chunk.length);
  if (chunk.length < length) {
   Arrays.fill(destination, chunk.length, length, (byte) 0);
  }
  return true;
 }

 static byte[] synthesizeSpeechBurst(int durationMs, float amplitude) {
  int clampedMs = Math.max(MIN_DURATION_MS, Math.min(MAX_DURATION_MS, durationMs));
  float amp = Float.isFinite(amplitude) ? Math.max(0.01f, Math.min(0.95f, amplitude)) : 0.35f;
  int samples = (SAMPLE_RATE * clampedMs) / 1_000;
  byte[] out = new byte[samples * 2];
  for (int i = 0; i < samples; i++) {
   double t = (double) i / SAMPLE_RATE;
   double envelope = 0.72d + 0.28d * Math.sin(2.0d * Math.PI * 4.5d * t);
   double signal = 0.45d * Math.sin(2.0d * Math.PI * 440.0d * t)
    + 0.35d * Math.sin(2.0d * Math.PI * 880.0d * t)
    + 0.20d * Math.sin(2.0d * Math.PI * 1320.0d * t);
   double sampleVal = Math.max(-1.0d, Math.min(1.0d, signal * envelope * amp));
   short s = (short) Math.round(sampleVal * 32767.0d);
   out[i * 2] = (byte) (s & 0xff);
   out[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
  }
  return out;
 }

 static byte[] decodeWavOrRawPcm16(byte[] raw) {
  if (raw == null || raw.length < 2) return new byte[0];
  if (raw.length >= 44
   && raw[0] == 'R' && raw[1] == 'I' && raw[2] == 'F' && raw[3] == 'F'
   && raw[8] == 'W' && raw[9] == 'A' && raw[10] == 'V' && raw[11] == 'E') {
   int channels = 1;
   int sampleRate = SAMPLE_RATE;
   int bitsPerSample = 16;
   int dataOffset = -1;
   int dataLength = 0;
   int cursor = 12;
   while (cursor + 8 <= raw.length) {
    String id = new String(raw, cursor, 4, java.nio.charset.StandardCharsets.US_ASCII);
    int chunkSize = le32(raw, cursor + 4);
    int chunkStart = cursor + 8;
    if (chunkSize < 0 || chunkStart > raw.length) break;
    if ("fmt ".equals(id) && chunkStart + 16 <= raw.length) {
     channels = Math.max(1, le16(raw, chunkStart + 2));
     sampleRate = Math.max(8_000, le32(raw, chunkStart + 4));
     bitsPerSample = le16(raw, chunkStart + 14);
    } else if ("data".equals(id)) {
     dataOffset = chunkStart;
     dataLength = Math.min(chunkSize, raw.length - chunkStart);
     break;
    }
    int advance = chunkSize + (chunkSize & 1);
    if (advance < 0) break;
    cursor = chunkStart + advance;
   }
   if (dataOffset >= 0 && dataLength >= 2 && bitsPerSample == 16) {
    return resampleTo16kMono(raw, dataOffset, dataLength, sampleRate, channels);
   }
  }
  int aligned = raw.length & ~1;
  return Arrays.copyOf(raw, aligned);
 }

 private static byte[] resampleTo16kMono(byte[] raw, int offset, int length, int srcRate, int channels) {
  int frameBytes = channels * 2;
  int srcFrames = length / frameBytes;
  if (srcFrames <= 0) return new byte[0];
  if (srcRate == SAMPLE_RATE && channels == 1) {
   return Arrays.copyOfRange(raw, offset, offset + srcFrames * 2);
  }
  int dstFrames = Math.max(1, (int) Math.floor((double) srcFrames * SAMPLE_RATE / srcRate));
  byte[] out = new byte[dstFrames * 2];
  double ratio = (double) srcRate / SAMPLE_RATE;
  for (int i = 0; i < dstFrames; i++) {
   int srcIdx = Math.min(srcFrames - 1, (int) Math.floor(i * ratio));
   int pos = offset + srcIdx * frameBytes;
   int sum = 0;
   for (int ch = 0; ch < channels; ch++) {
    int lo = raw[pos + ch * 2] & 0xff;
    int hi = raw[pos + ch * 2 + 1];
    sum += (short) ((hi << 8) | lo);
   }
   short mono = (short) (sum / channels);
   out[i * 2] = (byte) (mono & 0xff);
   out[i * 2 + 1] = (byte) ((mono >> 8) & 0xff);
  }
  return out;
 }

 private static int le16(byte[] b, int o) {
  return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
 }

 private static int le32(byte[] b, int o) {
  return (b[o] & 0xff)
   | ((b[o + 1] & 0xff) << 8)
   | ((b[o + 2] & 0xff) << 16)
   | ((b[o + 3] & 0xff) << 24);
 }
}
