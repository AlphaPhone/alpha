package ai.alphacompute.alphaphone.overlay;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.robolectric.util.ReflectionHelpers;

final class AlphaOverlayChatClientTestWait {
    private AlphaOverlayChatClientTestWait() {}

    // Both readiness and retry sleeps publish the latch that cancellation must wake.
    static void untilCancellable(AlphaOverlayChatClient client, long deadlineNanos) throws InterruptedException {
        AtomicReference<CountDownLatch> active = ReflectionHelpers.getField(client, "activeReadyLatch");
        while (System.nanoTime() < deadlineNanos) {
            if (active.get() != null) return;
            TimeUnit.MILLISECONDS.sleep(1);
        }
        throw new AssertionError("The turn never entered its cancellable wait");
    }
}
