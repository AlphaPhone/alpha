package ai.alphacompute.alphaphone;

import static org.junit.Assert.*;

import ai.eliza.voice.LiveCaptureController;
import ai.eliza.voice.LiveSegmentPipe;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaTalkTransportTest {
    private static final String SESSION = "00000000-0000-0000-0000-000000000001";

    private static final class Probe implements LiveSegmentPipe.Transport, LiveCaptureController.Pipe.Sink {
        final AlphaTalkTransport.InterimRequests previews = new AlphaTalkTransport.InterimRequests();
        final LiveSegmentPipe pipe = new LiveSegmentPipe(this, this, SESSION, null);
        final List<String> events = new ArrayList<>();
        final List<Long> frames = new ArrayList<>();
        long now;
        int asks;
        boolean revoked;
        boolean revokeDuringPreview;
        boolean discardDuringPreview;

        @Override public void check() {
            if (revoked) throw new SecurityException();
        }

        @Override public JSONObject post(JSONObject body) throws Exception {
            var samples = body.optJSONArray("frames");
            if (samples != null && samples.length() > 0) {
                long captured = samples.getJSONObject(0).getLong("timestamp");
                frames.add(captured);
                now = Math.max(now, captured);
            }
            return previews.post(body, () -> now, request -> {
                var answer = new JSONObject();
                if (request.optBoolean("soFar")) {
                    asks++;
                    assertFalse(request.optBoolean("close"));
                    assertFalse(request.getJSONArray("vad").toString().contains("speech-end"));
                    answer.put("soFar", new JSONObject().put("turnId", "one").put("text", "heard")
                        .put("heardMs", 768).put("levelDbfs", -20));
                    now += 1_200;
                    if (revokeDuringPreview) revoked = true;
                    if (discardDuringPreview) pipe.close(true, 768);
                }
                if (request.optBoolean("close")) answer.put("closed", true);
                if (request.optJSONArray("vad") != null && request.getJSONArray("vad").toString().contains("speech-end")) {
                    answer.put("final", new JSONObject().put("turnId", "one").put("text", "complete"));
                    pipe.close(false, now);
                }
                return new JSONObject().put("status", 200).put("body", answer.toString());
            });
        }

        void offer(long at, String edge) throws Exception {
            var vad = new JSONArray();
            if (edge != null) vad.put(new JSONObject().put("type", edge).put("timestampMs", at));
            assertTrue(pipe.offer(new JSONArray().put(new JSONObject().put("timestamp", at)), vad));
        }

        void run() throws Exception {
            offer(0, "speech-start");
            offer(768, null);
            offer(864, null);
            offer(960, "speech-end");
            var work = new java.util.ArrayDeque<Runnable>();
            assertTrue(pipe.start(work::add));
            now = 0;
            work.remove().run();
        }

        @Override public void soFar(JSONObject value) { events.add("preview:" + value.optString("text")); }
        @Override public void result(JSONObject value) { events.add("final:" + value.optString("text")); }
        @Override public void failed(String code) { events.add(code); }
    }

    @Test public void aSlowDecodeDefersTheNextPreviewButDoesNotDisableItOrLeakAcrossSegments() throws Exception {
        var previews = new AlphaTalkTransport.InterimRequests();
        var voice = new JSONObject().put("frames", new JSONArray().put(new JSONObject()));
        var begin = new JSONObject(voice.toString()).put("vad", new JSONArray().put(new JSONObject().put("type", "speech-start")));
        var end = new JSONObject(voice.toString()).put("vad", new JSONArray().put(new JSONObject().put("type", "speech-end")));
        assertFalse(previews.due(begin, 0));
        assertFalse(previews.due(voice, 749));
        var clock = new java.util.concurrent.atomic.AtomicLong(750);
        previews.post(new JSONObject(voice.toString()), clock::get, request -> {
            assertTrue(request.getBoolean("soFar"));
            clock.set(2000);
            return new JSONObject();
        });
        assertFalse(previews.due(voice, 2001));
        assertTrue(previews.due(voice, 2750));
        assertFalse(previews.due(end, 3500));
        assertFalse(previews.due(voice, 5000));
        assertFalse(previews.due(begin, 5100));
        assertFalse(previews.due(new JSONObject().put("close", true), 5900));
        assertFalse(previews.due(voice, 7000));
    }

    @Test public void slowPreviewCannotDelaySpeechEndWithAnImmediateSecondDecode() throws Exception {
        var probe = new Probe();
        probe.run();
        assertEquals(List.of("preview:heard", "final:complete"), probe.events);
        assertEquals(List.of(0L, 768L, 864L, 960L), probe.frames);
        assertEquals(1, probe.asks);
    }

    @Test public void cancellationAndChangedAuthoritySuppressTheInFlightPreviewAndFinal() throws Exception {
        var cancelled = new Probe();
        cancelled.discardDuringPreview = true;
        cancelled.run();
        assertEquals(1, cancelled.asks);
        assertTrue(cancelled.events.isEmpty());
        var retired = new Probe();
        retired.revokeDuringPreview = true;
        retired.run();
        assertEquals(1, retired.asks);
        assertEquals(List.of("TRANSPORT"), retired.events);
    }

    private static JSONArray pcmFrames(byte[] pcm16, long startTimestampMs) throws Exception {
        final int windowBytes = 512 * 2;
        JSONArray out = new JSONArray();
        int idx = 0;
        for (int offset = 0; offset + windowBytes <= pcm16.length; offset += windowBytes) {
            byte[] slice = new byte[windowBytes];
            System.arraycopy(pcm16, offset, slice, 0, windowBytes);
            out.put(new JSONObject()
                .put("pcm16", Base64.getEncoder().encodeToString(slice))
                .put("sampleRate", 16_000)
                .put("channels", 1)
                .put("samples", 512)
                .put("timestamp", startTimestampMs + idx * 32L));
            idx++;
        }
        return out;
    }

    private static byte[] synthesizeSine(int durationMs, double freqHz, float amplitude) {
        int samples = (16_000 * durationMs) / 1_000;
        byte[] out = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            double t = (double) i / 16_000.0d;
            short s = (short) Math.round(Math.max(-1.0d, Math.min(1.0d, amplitude * Math.sin(2.0d * Math.PI * freqHz * t))) * 32767.0d);
            out[i * 2] = (byte) (s & 0xff);
            out[i * 2 + 1] = (byte) ((s >> 8) & 0xff);
        }
        return out;
    }

    private static byte[] joined(byte[] first, byte[] second) {
        byte[] out = java.util.Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, out, first.length, second.length);
        return out;
    }

    @Test public void quietRoomNoiseSegmentIsGatedWithoutCallingResidentAsr() throws Exception {
        AtomicInteger residentCalls = new AtomicInteger();
        AlphaLocalSpeechGate gate = new AlphaLocalSpeechGate(() -> false);
        byte[] quietNoise = synthesizeSine(320, 600.0d, 0.008f);
        JSONArray frames = pcmFrames(quietNoise, 1_000L);

        JSONObject startBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(0)).put(frames.getJSONObject(1)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-start").put("timestampMs", 1_000L)));
        JSONObject midBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(2)).put(frames.getJSONObject(3)))
            .put("vad", new JSONArray());
        JSONObject endBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(4)).put(frames.getJSONObject(5)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-end").put("timestampMs", 1_192L)));

        AlphaLocalSpeechGate.Sender sender = body -> {
            residentCalls.incrementAndGet();
            return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
        };
        JSONObject r1 = gate.post(startBatch, sender);
        JSONObject r2 = gate.post(midBatch, sender);
        JSONObject r3 = gate.post(endBatch, sender);

        assertEquals(0, residentCalls.get());
        assertEquals(200, r1.getInt("status"));
        assertEquals(200, r2.getInt("status"));
        assertEquals(200, r3.getInt("status"));
        JSONObject finalObj = new JSONObject(r3.getString("body")).getJSONObject("final");
        assertEquals("", finalObj.getString("text"));
        assertEquals("gated", finalObj.getString("mode"));
        assertFalse(finalObj.getString("turnId").isEmpty());
    }

    @Test public void lowFrequencyHummingSegmentIsGatedWithoutCallingResidentAsr() throws Exception {
        AtomicInteger residentCalls = new AtomicInteger();
        AlphaLocalSpeechGate gate = new AlphaLocalSpeechGate(() -> false);
        byte[] hum = synthesizeSine(384, 150.0d, 0.35f);
        JSONArray frames = pcmFrames(hum, 2_000L);

        JSONObject startBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(0)).put(frames.getJSONObject(1)).put(frames.getJSONObject(2)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-start").put("timestampMs", 2_000L)));
        JSONObject endBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(3)).put(frames.getJSONObject(4)).put(frames.getJSONObject(5)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-end").put("timestampMs", 2_192L)));

        AlphaLocalSpeechGate.Sender sender = body -> {
            residentCalls.incrementAndGet();
            return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
        };
        gate.post(startBatch, sender);
        JSONObject endResponse = gate.post(endBatch, sender);

        assertEquals(0, residentCalls.get());
        JSONObject finalObj = new JSONObject(endResponse.getString("body")).getJSONObject("final");
        assertEquals("", finalObj.getString("text"));
        assertEquals("gated", finalObj.getString("mode"));
    }

    @Test public void foregroundSpeechSegmentFlushesBufferedFramesToResidentAsr() throws Exception {
        List<JSONObject> forwarded = new ArrayList<>();
        AlphaLocalSpeechGate gate = new AlphaLocalSpeechGate(() -> false);
        byte[] speech = AlphaDebugAudioFeed.synthesizeSpeechBurst(384, 0.35f);
        JSONArray frames = pcmFrames(speech, 3_000L);

        JSONObject startBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(0)).put(frames.getJSONObject(1)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-start").put("timestampMs", 3_000L)));
        JSONObject midBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(2)).put(frames.getJSONObject(3)).put(frames.getJSONObject(4)))
            .put("vad", new JSONArray());
        JSONObject endBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(5)).put(frames.getJSONObject(6)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-end").put("timestampMs", 3_224L)));

        AlphaLocalSpeechGate.Sender sender = body -> {
            forwarded.add(body);
            JSONObject resp = new JSONObject().put("ok", true);
            if (body.optJSONArray("vad") != null && body.optJSONArray("vad").toString().contains("speech-end")) {
                resp.put("final", new JSONObject().put("turnId", "t-1").put("text", "Open notes"));
            }
            return new JSONObject().put("status", 200).put("body", resp.toString());
        };
        gate.post(startBatch, sender);
        assertEquals(0, forwarded.size());
        gate.post(midBatch, sender);
        assertEquals(2, forwarded.size());
        JSONObject endResponse = gate.post(endBatch, sender);
        assertEquals(3, forwarded.size());
        assertEquals("Open notes", new JSONObject(endResponse.getString("body")).getJSONObject("final").getString("text"));
    }

    @Test public void speechAfterALongHumInTheSameSegmentStillReachesResidentAsrFromItsFirstWord() throws Exception {
        byte[] hum = synthesizeSine(2_880, 150.0d, 0.12f);
        byte[] risingHum = joined(hum, synthesizeSine(960, 196.0d, 0.12f));
        byte[] heard = joined(hum, AlphaDebugAudioFeed.synthesizeSpeechBurst(960, 0.35f));
        for (byte[] audio : new byte[][] {hum, risingHum, heard}) {
            List<JSONObject> forwarded = new ArrayList<>();
            AlphaLocalSpeechGate gate = new AlphaLocalSpeechGate(() -> false);
            JSONArray frames = pcmFrames(audio, 0L);
            for (int at = 0; at < frames.length(); at += 3) {
                JSONArray batch = new JSONArray();
                for (int i = at; i < at + 3; i++) batch.put(frames.getJSONObject(i));
                JSONArray vad = new JSONArray();
                if (at == 0) vad.put(new JSONObject().put("type", "speech-start").put("timestampMs", 0L));
                if (at + 3 >= frames.length()) vad.put(new JSONObject().put("type", "speech-end").put("timestampMs", at * 32L));
                gate.post(new JSONObject().put("sessionId", SESSION).put("frames", batch).put("vad", vad), body -> {
                    forwarded.add(body);
                    return new JSONObject().put("status", 200).put("body", "{\"ok\":true}");
                });
            }
            assertEquals(audio != heard, forwarded.isEmpty());
            if (audio != heard) continue;
            JSONObject first = forwarded.get(0);
            assertTrue(first.getJSONArray("vad").toString().contains("speech-start"));
            assertTrue(first.getJSONArray("frames").getJSONObject(0).getLong("timestamp") < 2_880L);
            assertEquals(1, forwarded.stream().filter(body -> body.optJSONArray("vad").toString().contains("speech-start")).count());
            assertTrue(forwarded.get(forwarded.size() - 1).getJSONArray("vad").toString().contains("speech-end"));
        }
    }

    @Test public void playbackBargeInBypassesIdleEnergyFloor() throws Exception {
        AtomicBoolean playbackActive = new AtomicBoolean(true);
        AtomicInteger residentCalls = new AtomicInteger();
        AlphaLocalSpeechGate gate = new AlphaLocalSpeechGate(playbackActive::get);
        byte[] aecAttenuatedBargeIn = AlphaDebugAudioFeed.synthesizeSpeechBurst(192, 0.012f);
        JSONArray frames = pcmFrames(aecAttenuatedBargeIn, 4_000L);

        JSONObject startBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(0)).put(frames.getJSONObject(1)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-start").put("timestampMs", 4_000L)));
        JSONObject endBatch = new JSONObject()
            .put("sessionId", SESSION)
            .put("frames", new JSONArray().put(frames.getJSONObject(2)).put(frames.getJSONObject(3)))
            .put("vad", new JSONArray().put(new JSONObject().put("type", "speech-end").put("timestampMs", 4_128L)));

        AlphaLocalSpeechGate.Sender sender = body -> {
            residentCalls.incrementAndGet();
            JSONObject resp = new JSONObject().put("ok", true);
            if (body.optJSONArray("vad") != null && body.optJSONArray("vad").toString().contains("speech-end")) {
                resp.put("final", new JSONObject().put("turnId", "t-2").put("text", "Wait"));
            }
            return new JSONObject().put("status", 200).put("body", resp.toString());
        };
        gate.post(startBatch, sender);
        JSONObject endResponse = gate.post(endBatch, sender);

        assertEquals(2, residentCalls.get());
        assertEquals("Wait", new JSONObject(endResponse.getString("body")).getJSONObject("final").getString("text"));
    }
}
