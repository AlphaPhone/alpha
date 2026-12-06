package ai.alphacompute.ipc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.os.ParcelFileDescriptor;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** Unit tests for bounded payload framing and chunking in {@link PfdStreams}. */
public final class PfdStreamsTest {
    @Test public void inlineThresholdSwitchesAt64KiB() {
        assertFalse(PfdStreams.shouldUsePfd(null));
        assertFalse(PfdStreams.shouldUsePfd(new byte[AlphaIpcContract.INLINE_BODY_LIMIT_BYTES]));
        assertTrue(PfdStreams.shouldUsePfd(new byte[AlphaIpcContract.INLINE_BODY_LIMIT_BYTES + 1]));
    }

    @Test public void readBoundedEnforcesMaximumSize() throws IOException {
        byte[] payload = new byte[100_000];
        for (int index = 0; index < payload.length; index++) payload[index] = (byte) (index & 0xff);
        byte[] read = PfdStreams.readBounded(new ByteArrayInputStream(payload), 100_000);
        assertArrayEquals(payload, read);
        try {
            PfdStreams.readBounded(new ByteArrayInputStream(payload), 99_999);
            fail("Expected PayloadTooLargeException");
        } catch (PfdStreams.PayloadTooLargeException expected) {
            assertTrue(expected.getMessage().contains("99999"));
        }
    }

    @Test public void writeAllAndChunkBytesRoundTripExactPayload() throws IOException {
        byte[] source = new byte[1_100_000];
        for (int index = 0; index < source.length; index++) source[index] = (byte) ((index * 31) & 0xff);
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        PfdStreams.writeAll(sink, source);
        assertArrayEquals(source, sink.toByteArray());

        List<byte[]> chunks = PfdStreams.chunkBytes(source, AlphaIpcContract.MAX_STREAM_CHUNK_BYTES);
        assertEquals(34, chunks.size());
        ByteArrayOutputStream reassembled = new ByteArrayOutputStream();
        for (byte[] chunk : chunks) {
            assertTrue(chunk.length <= AlphaIpcContract.MAX_STREAM_CHUNK_BYTES);
            reassembled.write(chunk);
        }
        assertArrayEquals(source, reassembled.toByteArray());
    }

    @Test public void closeQuietlyAndNullPayloadCloseAreSafe() {
        PfdStreams.closeQuietly(null);
        PfdStreams.Payload payload = new PfdStreams.Payload(new byte[] { 1, 2, 3 }, null);
        payload.close();
        assertEquals(3, payload.inlineBody().length);
    }

    @Test public void packAndUnpackRejectNegativeMaxBytesAndOversizedInlinePayloads() throws IOException {
        try {
            PfdStreams.pack(null, -1);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("non-negative"));
        }
        try {
            PfdStreams.unpack(new byte[] { 1 }, null, -1);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("non-negative"));
        }
        byte[] inline = new byte[] { 7, 8, 9 };
        try (PfdStreams.Payload packed = PfdStreams.pack(inline, 3)) {
            assertArrayEquals(inline, packed.inlineBody());
            assertNull(packed.bodyFd());
            assertArrayEquals(inline, PfdStreams.unpack(packed.inlineBody(), null, 3));
        }
        try {
            PfdStreams.pack(inline, 2);
            fail("Expected PayloadTooLargeException");
        } catch (PfdStreams.PayloadTooLargeException expected) {
            assertTrue(expected.getMessage().contains("2"));
        }
        try {
            PfdStreams.unpack(inline, null, 2);
            fail("Expected PayloadTooLargeException");
        } catch (PfdStreams.PayloadTooLargeException expected) {
            assertTrue(expected.getMessage().contains("2"));
        }
    }

    @Test public void packClosesBothPipeEndsWhenWriterExecutorRejects() throws IOException {
        byte[] large = new byte[AlphaIpcContract.INLINE_BODY_LIMIT_BYTES + 128];
        for (int index = 0; index < large.length; index++) large[index] = (byte) (index & 0xff);
        AtomicBoolean closedBoth = new AtomicBoolean(false);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PfdStreams.PipeChannel fakePipe = new PfdStreams.PipeChannel() {
            @Override public ParcelFileDescriptor readEnd() { return null; }
            @Override public void writeAndClose(byte[] data) throws IOException { PfdStreams.writeAll(captured, data); }
            @Override public void closeBoth() { closedBoth.set(true); }
        };
        try {
            PfdStreams.pack(
                large,
                AlphaIpcContract.MAX_PFD_BODY_BYTES,
                () -> fakePipe,
                task -> {
                    throw new RejectedExecutionException("full");
                }
            );
            fail("Expected IOException");
        } catch (IOException expected) {
            assertTrue(closedBoth.get());
            assertTrue(expected.getMessage().contains("saturated"));
        }

        closedBoth.set(false);
        try (PfdStreams.Payload payload = PfdStreams.pack(large, AlphaIpcContract.MAX_PFD_BODY_BYTES, () -> fakePipe, Runnable::run)) {
            assertNull(payload.inlineBody());
            assertFalse(closedBoth.get());
            assertArrayEquals(large, captured.toByteArray());
        }
    }

    @Test public void shutdownAndClosePendingDrainsQueuedPfdTasksWithoutDoubleRunning() throws Exception {
        ExecutorService pool = PfdStreams.newBoundedDaemonPool(1, 4, "TestPfdPool");
        CountDownLatch blockerStarted = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicInteger executed = new AtomicInteger();
        AtomicInteger abandoned = new AtomicInteger();
        pool.execute(() -> {
            blockerStarted.countDown();
            try {
                releaseBlocker.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(blockerStarted.await(5, TimeUnit.SECONDS));

        Runnable queuedFirst = PfdStreams.pfdTask(null, executed::incrementAndGet, abandoned::incrementAndGet);
        Runnable queuedSecond = PfdStreams.pfdTask(null, executed::incrementAndGet, abandoned::incrementAndGet);
        pool.execute(queuedFirst);
        pool.execute(queuedSecond);

        int closed = PfdStreams.shutdownAndClosePending(pool);
        releaseBlocker.countDown();

        assertEquals(2, closed);
        assertEquals(0, executed.get());
        assertEquals(2, abandoned.get());
        ((Closeable) queuedFirst).close();
        assertEquals(2, abandoned.get());
    }

    @Test public void boundedDaemonPoolEnforcesCapacityAndUsesDaemonThreads() throws Exception {
        ExecutorService pool = PfdStreams.newBoundedDaemonPool(1, 1, "TestBounded");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean daemon = new AtomicBoolean(false);
        try {
            pool.execute(() -> {
                daemon.set(Thread.currentThread().isDaemon());
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            pool.execute(() -> {});
            try {
                pool.execute(() -> {});
                fail("Expected RejectedExecutionException");
            } catch (RejectedExecutionException expected) {
                assertNotNull(expected);
            }
            assertTrue(daemon.get());
        } finally {
            release.countDown();
            PfdStreams.shutdownAndClosePending(pool);
        }
    }
}
