package ai.alphacompute.alphaphone.headless;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/** One outstanding read per source. A busy source cannot queue work or supply an earlier turn's answer. */
public final class BackgroundReading<T> {
    private final AtomicBoolean busy = new AtomicBoolean();
    private final Executor worker;

    public BackgroundReading(String name) {
        worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "alpha-read-" + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    public CompletableFuture<T> request(Supplier<T> read) {
        if (!busy.compareAndSet(false, true)) return CompletableFuture.completedFuture(null);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return read.get();
            } catch (RuntimeException unavailable) {
                return null;
            } finally {
                busy.set(false);
            }
        }, worker);
    }
}
