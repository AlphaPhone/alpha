package ai.alphacompute.alphaphone;

import static org.junit.Assert.*;

import ai.eliza.voice.LiveCaptureController;
import ai.eliza.voice.LiveSegmentPipe;
import java.util.ArrayList;
import java.util.List;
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
}
