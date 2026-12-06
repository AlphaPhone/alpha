package ai.alphacompute.runtime;

import java.util.concurrent.atomic.AtomicLong;

public final class NotePlaybackGate {
    private final AtomicLong generation = new AtomicLong();

    public long capture() {
        return generation.get();
    }

    public boolean current(long captured) {
        return generation.get() == captured;
    }

    public void retire() {
        generation.incrementAndGet();
    }
}
