package ai.alphacompute.ipc;

import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

public final class NotePlaybackGate {
    private static final Pattern REQUEST = Pattern.compile("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");

    public static boolean validRequestId(String id) {
        return id != null && REQUEST.matcher(id).matches();
    }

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
