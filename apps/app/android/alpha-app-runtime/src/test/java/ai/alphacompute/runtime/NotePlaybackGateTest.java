package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.Test;

public final class NotePlaybackGateTest {
    @Test public void aHaltRetiresEarlierDiskPreparationEvenWhenTheSameAudioIsRequestedAgain() {
        var playback = new NotePlaybackGate();
        var installed = new ArrayList<String>();
        var earlierDisk = new CompletableFuture<String>();
        var laterDisk = new CompletableFuture<String>();
        var earlierGeneration = playback.capture();
        var earlierInstall = earlierDisk.thenAccept(path -> {
            if (playback.current(earlierGeneration)) installed.add(path);
        });

        playback.retire();
        var laterGeneration = playback.capture();
        var laterInstall = laterDisk.thenAccept(path -> {
            if (playback.current(laterGeneration)) installed.add(path);
        });
        earlierDisk.completeAsync(() -> "recording");
        earlierInstall.join();
        assertEquals(List.of(), installed);
        laterDisk.completeAsync(() -> "recording");
        laterInstall.join();
        assertEquals(List.of("recording"), installed);
    }
}
