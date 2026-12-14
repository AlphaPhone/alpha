package ai.alphacompute.alphaphone.overlay;

import ai.eliza.voice.NativeAsr;
import ai.eliza.voice.VoiceAssets;
import android.content.Context;
import java.util.Arrays;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
    private final AtomicReference<Decoder> decoder = new AtomicReference<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<Void> cancellation = new CompletableFuture<>();
    private volatile boolean failed;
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
        if (cancellation.isDone() || closed.get() || !pending.isDone() || failed || count - fed < 12_000) return;
        float[] block = Arrays.copyOfRange(samples, fed, count);
        fed = count;
        try {
            pending = CompletableFuture.runAsync(() -> {
                try {
                    if (cancellation.isDone() || closed.get() || !current.getAsBoolean()) return;
                    Decoder active = decoder.get();
                    if (active == null) {
                        active = factory.call();
                        decoder.set(active);
                        if (cancellation.isDone() || closed.get() || !current.getAsBoolean()) {
                            try { active.cancel(); } catch (RuntimeException | LinkageError ignored) {}
                            return;
                        }
                    }
                    if (cancellation.isDone() || closed.get() || !current.getAsBoolean()) return;
                    String text = active.decode(block, false);
                    if (!cancellation.isDone() && !closed.get() && text != null && !text.isBlank()
                        && !text.equals(previous) && current.getAsBoolean()) {
                        previous = text;
                        publish.accept(text.trim());
                    }
                } catch (Exception | LinkageError unavailable) {
                    failed = true;
                } finally {
                    Arrays.fill(block, 0f);
                    if (closed.get()) closeDecoder();
                }
            }, worker);
        } catch (RejectedExecutionException stopped) {
            Arrays.fill(block, 0f);
            failed = true;
        }
    }

    /** After microphone release, return the final words or null to use the whole recording. */
    String finish(float[] audio) {
        if (cancellation.isDone() || closed.get() || failed || !current.getAsBoolean()) return null;
        if (!awaitPending()) return null;
        Decoder active = decoder.get();
        if (cancellation.isDone() || closed.get() || failed || active == null || !current.getAsBoolean()) return null;
        float[] tail = Arrays.copyOfRange(audio, fed, audio.length);
        try {
            String result = active.decode(tail, true);
            return cancellation.isDone() || closed.get() || !current.getAsBoolean() ? null : result;
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        } finally {
            Arrays.fill(tail, 0f);
        }
    }

    private boolean awaitPending() {
        try {
            CompletableFuture.anyOf(pending, cancellation).get();
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            cancel();
            return false;
        } catch (ExecutionException ignored) {
            failed = true;
            return false;
        }
    }

    void cancel() {
        if (!cancellation.complete(null)) return;
        Decoder active = decoder.get();
        if (active != null) {
            try { active.cancel(); } catch (RuntimeException | LinkageError ignored) {}
        }
    }

    private void closeDecoder() {
        Decoder active = decoder.getAndSet(null);
        previous = "";
        if (active != null) {
            try { active.close(); } catch (RuntimeException | LinkageError ignored) {}
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        cancel();
        CompletableFuture<Void> inflight = pending;
        if (inflight.isDone()) {
            closeDecoder();
            return;
        }
        inflight.whenComplete((ignored, error) -> closeDecoder());
    }
}
