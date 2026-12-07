package ai.alphacompute.ipc;

import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Bounded inline-or-ParcelFileDescriptor payload transfer helpers avoiding Android's 1 MiB Binder transaction limit. */
public final class PfdStreams {
    private static final int COPY_BUFFER_BYTES = 16_384;
    private static final int PIPE_WRITER_MAX_THREADS = 16;
    private static final int PIPE_WRITER_QUEUE_CAPACITY = 64;
    private static final long DAEMON_POOL_KEEP_ALIVE_SECONDS = 30L;
    private static final ExecutorService PIPE_WRITERS = newBoundedDaemonPool(
        PIPE_WRITER_MAX_THREADS,
        PIPE_WRITER_QUEUE_CAPACITY,
        "AlphaIpcPipeWriter"
    );

    interface PipeChannel {
        ParcelFileDescriptor readEnd();
        void writeAndClose(byte[] data) throws IOException;
        void closeBoth();
    }

    @FunctionalInterface
    interface PipeFactory {
        PipeChannel createPipe() throws IOException;
    }

    private static final class AndroidPipeChannel implements PipeChannel {
        private final ParcelFileDescriptor readEnd;
        private final ParcelFileDescriptor writeEnd;

        AndroidPipeChannel(ParcelFileDescriptor readEnd, ParcelFileDescriptor writeEnd) {
            this.readEnd = readEnd;
            this.writeEnd = writeEnd;
        }

        @Override public ParcelFileDescriptor readEnd() {
            return readEnd;
        }

        @Override public void writeAndClose(byte[] data) throws IOException {
            try (ParcelFileDescriptor.AutoCloseOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)) {
                writeAll(out, data);
            }
        }

        @Override public void closeBoth() {
            closeQuietly(readEnd);
            closeQuietly(writeEnd);
        }
    }

    /** Thrown when a Binder payload exceeds its configured maximum byte budget. */
    public static final class PayloadTooLargeException extends IOException {
        public PayloadTooLargeException(String message) {
            super(message);
        }
    }

    /** Framed payload carrying either an inline byte array (<= 64 KiB) or a readable {@link ParcelFileDescriptor}. */
    public record Payload(byte[] inlineBody, ParcelFileDescriptor bodyFd) implements Closeable {
        @Override public void close() {
            closeQuietly(bodyFd);
        }
    }

    private static final class TrackedPfdTask implements Runnable, Closeable {
        private final ParcelFileDescriptor bodyFd;
        private final Runnable action;
        private final Runnable onAbandoned;
        private final AtomicBoolean claimed = new AtomicBoolean(false);

        TrackedPfdTask(ParcelFileDescriptor bodyFd, Runnable action, Runnable onAbandoned) {
            this.bodyFd = bodyFd;
            this.action = action;
            this.onAbandoned = onAbandoned;
        }

        @Override public void run() {
            if (!claimed.compareAndSet(false, true)) return;
            action.run();
        }

        @Override public void close() {
            if (!claimed.compareAndSet(false, true)) return;
            closeQuietly(bodyFd);
            if (onAbandoned != null) {
                onAbandoned.run();
            }
        }
    }

    private PfdStreams() {}

    /** Creates a bounded daemon thread pool whose threads reclaim after idle periods. */
    public static ExecutorService newBoundedDaemonPool(int maxThreads, int queueCapacity, String namePrefix) {
        if (maxThreads <= 0) throw new IllegalArgumentException("maxThreads must be positive");
        if (queueCapacity <= 0) throw new IllegalArgumentException("queueCapacity must be positive");
        String prefix = namePrefix == null || namePrefix.isEmpty() ? "AlphaIpcWorker" : namePrefix;
        AtomicInteger sequence = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
            maxThreads,
            maxThreads,
            DAEMON_POOL_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(queueCapacity),
            task -> {
                Thread thread = new Thread(task, prefix + "-" + sequence.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }
        );
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Wraps an async task carrying an inbound {@link ParcelFileDescriptor} so queued tasks close the descriptor if dropped on shutdown. */
    public static Runnable pfdTask(ParcelFileDescriptor bodyFd, Runnable action, Runnable onAbandoned) {
        if (action == null) throw new IllegalArgumentException("action must be non-null");
        return new TrackedPfdTask(bodyFd, action, onAbandoned);
    }

    /** Closes any unexecuted {@link Closeable} tasks returned by {@link ExecutorService#shutdownNow()}. */
    public static int shutdownAndClosePending(ExecutorService executor) {
        if (executor == null) return 0;
        List<Runnable> dropped = executor.shutdownNow();
        int closed = 0;
        for (Runnable pending : dropped) {
            if (pending instanceof Closeable closeable) {
                try {
                    closeable.close();
                } catch (IOException | RuntimeException ignored) {
                }
                closed++;
            }
        }
        return closed;
    }

    /** Closes {@code fd} without throwing, safe on {@code null} or already-closed descriptors. */
    public static void closeQuietly(ParcelFileDescriptor fd) {
        if (fd == null) return;
        try {
            fd.close();
        } catch (IOException | RuntimeException ignored) {
        }
    }

    /** Whether {@code data} exceeds {@link AlphaIpcContract#INLINE_BODY_LIMIT_BYTES} and must stream over a pipe FD. */
    public static boolean shouldUsePfd(byte[] data) {
        return data != null && data.length > AlphaIpcContract.INLINE_BODY_LIMIT_BYTES;
    }

    /** Packs {@code data} inline when within 64 KiB or streams it asynchronously through a {@link ParcelFileDescriptor} pipe. */
    public static Payload pack(byte[] data) throws IOException {
        return pack(data, AlphaIpcContract.MAX_PFD_BODY_BYTES);
    }

    /** Packs {@code data} with a custom upper byte bound. */
    public static Payload pack(byte[] data, int maxBytes) throws IOException {
        return pack(data, maxBytes, PfdStreams::createAndroidPipe, PIPE_WRITERS);
    }

    private static PipeChannel createAndroidPipe() throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        if (pipe == null || pipe.length < 2 || pipe[0] == null || pipe[1] == null) {
            if (pipe != null) {
                for (ParcelFileDescriptor end : pipe) closeQuietly(end);
            }
            throw new IOException("Failed to create IPC pipe");
        }
        return new AndroidPipeChannel(pipe[0], pipe[1]);
    }

    static Payload pack(byte[] data, int maxBytes, PipeFactory pipeFactory, Executor writerExecutor) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes must be non-negative");
        if (data == null) return new Payload(null, null);
        if (data.length > maxBytes) {
            throw new PayloadTooLargeException("Payload size " + data.length + " exceeds limit " + maxBytes);
        }
        if (!shouldUsePfd(data)) {
            return new Payload(data, null);
        }
        return pipe(data, pipeFactory, writerExecutor);
    }

    /** Opens a one-way pipe when the protocol always transfers data outside the Binder message. */
    public static Payload pipe(byte[] data) throws IOException {
        return pipe(data, PfdStreams::createAndroidPipe, PIPE_WRITERS);
    }

    private static Payload pipe(byte[] data, PipeFactory pipeFactory, Executor writerExecutor) throws IOException {
        PipeChannel pipe = pipeFactory.createPipe();
        if (pipe == null) {
            throw new IOException("Failed to create IPC pipe");
        }
        try {
            writerExecutor.execute(() -> {
                try {
                    pipe.writeAndClose(data);
                } catch (IOException ignored) {
                }
            });
        } catch (RejectedExecutionException saturated) {
            pipe.closeBoth();
            throw new IOException("IPC pipe writer pool saturated", saturated);
        } catch (Throwable failed) {
            pipe.closeBoth();
            throw failed;
        }
        return new Payload(null, pipe.readEnd());
    }

    /** Unpacks a Binder payload from either {@code inlineBody} or {@code bodyFd}, enforcing {@code maxBytes} and closing {@code bodyFd}. */
    public static byte[] unpack(byte[] inlineBody, ParcelFileDescriptor bodyFd, int maxBytes) throws IOException {
        try {
            if (maxBytes < 0) {
                throw new IllegalArgumentException("maxBytes must be non-negative");
            }
            if (bodyFd != null) {
                if (inlineBody != null && inlineBody.length > 0) {
                    throw new IOException("Payload must specify either inlineBody or bodyFd, not both");
                }
                try (ParcelFileDescriptor.AutoCloseInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(bodyFd)) {
                    return readBounded(in, maxBytes);
                }
            }
            if (inlineBody == null) return null;
            if (inlineBody.length > maxBytes) {
                throw new PayloadTooLargeException("Inline payload size " + inlineBody.length + " exceeds limit " + maxBytes);
            }
            return inlineBody;
        } finally {
            closeQuietly(bodyFd);
        }
    }

    /** Reads all bytes from {@code input} up to {@code maxBytes}, failing closed with {@link PayloadTooLargeException} if exceeded. */
    public static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes must be non-negative");
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, COPY_BUFFER_BYTES));
        byte[] buffer = new byte[COPY_BUFFER_BYTES];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new PayloadTooLargeException("Stream exceeded maximum allowed bytes: " + maxBytes);
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    /** Writes {@code data} in bounded slices to {@code output} and flushes. */
    public static void writeAll(OutputStream output, byte[] data) throws IOException {
        int offset = 0;
        while (offset < data.length) {
            int length = Math.min(COPY_BUFFER_BYTES, data.length - offset);
            output.write(data, offset, length);
            offset += length;
        }
        output.flush();
    }

    /** Splits {@code data} into chunks of at most {@code maxChunkBytes} for streaming Binder callbacks. */
    public static List<byte[]> chunkBytes(byte[] data, int maxChunkBytes) {
        if (maxChunkBytes <= 0) throw new IllegalArgumentException("maxChunkBytes must be positive");
        if (data == null || data.length == 0) return List.of();
        List<byte[]> chunks = new ArrayList<>((data.length + maxChunkBytes - 1) / maxChunkBytes);
        for (int offset = 0; offset < data.length; offset += maxChunkBytes) {
            int end = Math.min(data.length, offset + maxChunkBytes);
            chunks.add(Arrays.copyOfRange(data, offset, end));
        }
        return chunks;
    }
}
