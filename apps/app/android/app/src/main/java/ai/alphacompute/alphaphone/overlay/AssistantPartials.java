package ai.alphacompute.alphaphone.overlay;

import ai.eliza.voice.NativeAsr;
import ai.eliza.voice.VoiceAssets;
import android.content.Context;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One optional, offline assistant stream. Only the recorder queues work, and only one decode can be outstanding. */
final class AssistantPartials implements AutoCloseable {
    interface Decoder extends AutoCloseable {
        String decode(float[] pcm, boolean last);
        void cancel();
        @Override void close();
    }

    /** A private model keeps stream cancellation isolated from the shared offline decoder. */
    static Decoder open(Context context, int rate) throws Exception {
        NativeAsr model = VoiceAssets.install(context).openAsr();
        try {
            if (!model.supportsStreaming()) throw new UnsupportedOperationException();
            var stream = model.openStream(rate);
            return new Decoder() {
                @Override public String decode(float[] pcm, boolean last) {
                    if (pcm.length > 0) stream.feed(pcm);
                    return last ? stream.finish() : stream.partial();
                }
                @Override public void cancel() { stream.cancel(); }
                @Override public void close() {
                    try { stream.close(); } finally { model.close(); }
                }
            };
        } catch (Exception | LinkageError unsupported) {
            model.close();
            throw unsupported;
        }
    }

    private final Executor worker;
    private final Callable<Decoder> factory;
    private final BooleanSupplier current;
    private final Consumer<String> publish;
    private volatile Decoder decoder;
    private volatile boolean cancelled;
    private boolean failed;
    private int fed;
    private String previous = "";
    private CompletableFuture<Void> pending = CompletableFuture.completedFuture(null);

    AssistantPartials(Executor worker, Callable<Decoder> factory, BooleanSupplier current, Consumer<String> publish) {
        this.worker = worker;
        this.factory = factory;
        this.current = current;
        this.publish = publish;
    }

    /** Schedule at most one decode and retain the unread offset for a slow worker. */
    void offer(float[] samples, int count) {
        if (cancelled || !pending.isDone() || failed || count - fed < 12_000) return;
        float[] block = Arrays.copyOfRange(samples, fed, count);
        fed = count;
        try {
            pending = CompletableFuture.runAsync(() -> {
                try {
                    if (cancelled || !current.getAsBoolean()) return;
                    if (decoder == null) decoder = factory.call();
                    if (cancelled || !current.getAsBoolean()) return;
                    String text = decoder.decode(block, false);
                    if (!cancelled && text != null && !text.isBlank() && !text.equals(previous) && current.getAsBoolean()) {
                        previous = text;
                        publish.accept(text.trim());
                    }
                } catch (Exception | LinkageError unavailable) {
                    failed = true;
                } finally {
                    Arrays.fill(block, 0f);
                }
            }, worker);
        } catch (RejectedExecutionException stopped) {
            Arrays.fill(block, 0f);
            failed = true;
        }
    }

    /** After microphone release, return the final words or null to use the whole recording. */
    String finish(float[] audio) {
        pending.join();
        if (cancelled || failed || decoder == null || !current.getAsBoolean()) return null;
        float[] tail = Arrays.copyOfRange(audio, fed, audio.length);
        try {
            String result = decoder.decode(tail, true);
            return cancelled || !current.getAsBoolean() ? null : result;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        } finally {
            Arrays.fill(tail, 0f);
        }
    }

    void cancel() {
        cancelled = true;
        var active = decoder;
        if (active != null) {
            try { active.cancel(); } catch (RuntimeException | LinkageError ignored) {}
        }
    }

    @Override public void close() {
        pending.join();
        var active = decoder;
        decoder = null;
        previous = "";
        if (active != null) {
            try { active.close(); } catch (RuntimeException | LinkageError ignored) {}
        }
    }
}
