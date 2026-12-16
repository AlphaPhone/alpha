package ai.alphacompute.alphaphone;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Wire protocol framing for Alpha's unified streaming voice endpoints:
 * {@code GET /api/v1/alpha/voice/stream} (full-duplex WebSocket) and
 * {@code POST /api/v1/alpha/voice/turn} (streaming HTTP NDJSON fallback).
 */
final class AlphaUnifiedVoiceWire {
 static final int INPUT_SAMPLE_RATE = 16_000;
 static final int DEFAULT_OUTPUT_SAMPLE_RATE = 24_000;
 static final int PCM_FRAME_MS = 20;
 static final int PCM_FRAME_BYTES = (INPUT_SAMPLE_RATE * 2 * PCM_FRAME_MS) / 1_000;
 static final int BURST_FLUSH_FRAME_BYTES = 8_192;
 static final int MAX_AUDIO_FRAME_BYTES = 131_072;
 static final int MAX_TURN_AUDIO_BYTES = 2 * 1024 * 1024;
 static final String STREAM_PATH = "/api/v1/alpha/voice/stream";
 static final String TURN_PATH = "/api/v1/alpha/voice/turn";

 static final class AudioFrame {
  final String turnId;
  final byte[] pcm16;

  AudioFrame(String turnId, byte[] pcm16) {
   this.turnId = turnId;
   this.pcm16 = pcm16;
  }
 }

 private AlphaUnifiedVoiceWire() {}

 static boolean isAllowedOrigin(String origin, boolean debugBuild) {
  if (origin == null || origin.isBlank()) return false;
  try {
   URI uri = new URI(origin);
   String scheme = uri.getScheme();
   String host = uri.getHost();
   if (host == null || host.isBlank() || uri.getRawUserInfo() != null
    || uri.getRawQuery() != null || uri.getRawFragment() != null) {
    return false;
   }
   if ("https".equals(scheme)) {
    return uri.getPort() == -1 || uri.getPort() == 443;
   }
   if (debugBuild && "http".equals(scheme)) {
    return "127.0.0.1".equals(host) || "localhost".equals(host) || "10.0.2.2".equals(host);
   }
   return false;
  } catch (Exception invalid) {
   return false;
  }
 }

 static String normalizeOrigin(String origin) {
  if (origin == null) return "";
  String trimmed = origin.trim();
  while (trimmed.endsWith("/")) {
   trimmed = trimmed.substring(0, trimmed.length() - 1);
  }
  return trimmed;
 }

 static String streamUrl(String origin) {
  String normalized = normalizeOrigin(origin);
  if (normalized.startsWith("https://")) {
   return "wss://" + normalized.substring("https://".length()) + STREAM_PATH;
  }
  if (normalized.startsWith("http://")) {
   return "ws://" + normalized.substring("http://".length()) + STREAM_PATH;
  }
  throw new IllegalArgumentException("Unsupported voice origin scheme");
 }

 static String turnUrl(String origin) {
  return normalizeOrigin(origin) + TURN_PATH;
 }

 static AudioFrame decodeAudioFrame(byte[] frame) {
  if (frame == null || frame.length < 4 || frame[0] != 0x01) {
   throw new IllegalArgumentException("Invalid binary voice audio frame");
  }
  int idLen = frame[1] & 0xff;
  int pcmOffset = 2 + idLen;
  int pcmLen = frame.length - pcmOffset;
  if (idLen < 1 || idLen > 64 || pcmLen < 2 || (pcmLen & 1) != 0 || pcmLen > MAX_AUDIO_FRAME_BYTES) {
   throw new IllegalArgumentException("Invalid binary voice audio payload");
  }
  String turnId = new String(frame, 2, idLen, StandardCharsets.UTF_8);
  byte[] pcm = Arrays.copyOfRange(frame, pcmOffset, frame.length);
  return new AudioFrame(turnId, pcm);
 }

 static byte[] encodeAudioFrame(String turnId, byte[] pcm16) {
  byte[] idBytes = turnId.getBytes(StandardCharsets.UTF_8);
  if (idBytes.length < 1 || idBytes.length > 64) {
   throw new IllegalArgumentException("Invalid turnId length");
  }
  byte[] frame = new byte[2 + idBytes.length + pcm16.length];
  frame[0] = 0x01;
  frame[1] = (byte) idBytes.length;
  System.arraycopy(idBytes, 0, frame, 2, idBytes.length);
  System.arraycopy(pcm16, 0, frame, 2 + idBytes.length, pcm16.length);
  return frame;
 }

 static String helloFrame(String voiceId, int outputSampleRate, int inputSampleRate, boolean tts) throws JSONException {
  JSONObject obj = new JSONObject()
   .put("t", "hello")
   .put("sampleRate", outputSampleRate)
   .put("inputSampleRate", inputSampleRate)
   .put("tts", tts);
  if (voiceId != null && !voiceId.isBlank()) obj.put("voiceId", voiceId.trim());
  return obj.toString();
 }

 static String contextFrame(
  String turnId,
  JSONArray messages,
  String voiceId,
  Boolean tts,
  Integer maxTokens
 ) throws JSONException {
  JSONObject obj = new JSONObject().put("t", "context");
  if (turnId != null && !turnId.isBlank()) obj.put("turnId", turnId.trim());
  if (messages != null) obj.put("messages", messages);
  if (voiceId != null && !voiceId.isBlank()) obj.put("voiceId", voiceId.trim());
  if (tts != null) obj.put("tts", tts);
  if (maxTokens != null && maxTokens > 0) obj.put("maxTokens", Math.min(1024, maxTokens));
  return obj.toString();
 }

 static String commitFrame(
  String turnId,
  JSONArray messages,
  String text,
  String voiceId,
  Boolean tts,
  Integer maxTokens
 ) throws JSONException {
  JSONObject obj = new JSONObject().put("t", "commit").put("turnId", turnId);
  if (messages != null) obj.put("messages", messages);
  if (text != null && !text.isBlank()) obj.put("text", text.trim());
  if (voiceId != null && !voiceId.isBlank()) obj.put("voiceId", voiceId.trim());
  if (tts != null) obj.put("tts", tts);
  if (maxTokens != null && maxTokens > 0) obj.put("maxTokens", Math.min(1024, maxTokens));
  return obj.toString();
 }

 static String cancelFrame(String turnId) throws JSONException {
  return cancelFrame(turnId, true);
 }

 static String cancelFrame(String turnId, boolean discardAudio) throws JSONException {
  JSONObject obj = new JSONObject().put("t", "cancel");
  if (turnId != null && !turnId.isBlank()) obj.put("turnId", turnId.trim());
  if (!discardAudio) obj.put("discardAudio", false);
  return obj.toString();
 }

 static String httpTurnBody(
  String turnId,
  byte[] pcm16,
  int inputSampleRate,
  String text,
  JSONArray messages,
  String voiceId,
  Boolean tts,
  int outputSampleRate,
  Integer maxTokens
 ) throws JSONException {
  JSONObject obj = new JSONObject()
   .put("turnId", turnId)
   .put("sampleRate", outputSampleRate);
  if (pcm16 != null && pcm16.length > 0) {
   int boundedLen = Math.min(pcm16.length, MAX_TURN_AUDIO_BYTES) & ~1;
   byte[] slice = boundedLen == pcm16.length ? pcm16 : Arrays.copyOfRange(pcm16, pcm16.length - boundedLen, pcm16.length);
   obj.put("audio", new JSONObject()
    .put("pcm16Base64", Base64.getEncoder().encodeToString(slice))
    .put("sampleRate", inputSampleRate));
  }
  if (text != null && !text.isBlank()) obj.put("text", text.trim());
  if (messages != null) obj.put("messages", messages);
  if (voiceId != null && !voiceId.isBlank()) obj.put("voiceId", voiceId.trim());
  if (tts != null) obj.put("tts", tts);
  if (maxTokens != null && maxTokens > 0) obj.put("maxTokens", Math.min(1024, maxTokens));
  return obj.toString();
 }
}
