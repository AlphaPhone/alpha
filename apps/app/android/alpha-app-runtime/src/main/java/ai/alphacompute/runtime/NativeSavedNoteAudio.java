package ai.alphacompute.runtime;

import java.util.function.BooleanSupplier;

/** The companion plugin that owns the retained recording and its foreground visit. */
public interface NativeSavedNoteAudio {
    sealed interface Window permits Empty, Samples {
        BooleanSupplier current();
    }

    record Empty(BooleanSupplier current) implements Window {}
    record Samples(byte[] wav, BooleanSupplier current) implements Window {}

    Window readWindow(String recordingId, String noteId, Long offsetMs, Long durationMs, BooleanSupplier retired) throws Exception;
}
