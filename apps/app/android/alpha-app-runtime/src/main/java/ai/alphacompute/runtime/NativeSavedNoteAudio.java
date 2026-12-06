package ai.alphacompute.runtime;

import java.util.function.BooleanSupplier;

/** The companion plugin that owns the retained recording and its foreground visit. */
public interface NativeSavedNoteAudio {
    record Window(byte[] wav, BooleanSupplier current) {}

    Window readWindow(String recordingId, String noteId, Long offsetMs, Long durationMs, BooleanSupplier retired) throws Exception;
}
