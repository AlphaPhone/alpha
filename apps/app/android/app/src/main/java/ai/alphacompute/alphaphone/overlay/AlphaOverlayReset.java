package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Owner-private routing for a fresh overlay chat. Stores no messages or draft contents. */
public final class AlphaOverlayReset {
    private AlphaOverlayReset() {}

    public static final String PREPARE = "prepareOverlayChatReset";
    public static final String CONFIRM = "confirmOverlayChatReset";

    static Bundle result(String reason) {
        Bundle reply = new Bundle();
        reply.putBoolean("ok", reason == null);
        if (reason != null) reply.putString("reason", reason);
        return reply;
    }

    public static Bundle request(Context context, String method, String token) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Thread.currentThread().isInterrupted()
            || (!PREPARE.equals(method) && !CONFIRM.equals(method))) {
            return result("unavailable");
        }
        long deadline = SystemClock.elapsedRealtime() + 3_000;
        var queued = new AtomicBoolean(true);
        var task = new FutureTask<>(() -> {
            if (!queued.getAndSet(false) || SystemClock.elapsedRealtime() >= deadline) return result("unavailable");
            return AlphaFloatingOverlayController.shared(context).resetFromSettings(CONFIRM.equals(method), token);
        });
        if (Looper.myLooper() == Looper.getMainLooper()) task.run();
        else if (!new Handler(Looper.getMainLooper()).post(task)) return result("unavailable");
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (!queued.get()) return task.get();
                    return task.get(deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS);
                } catch (InterruptedException | TimeoutException stopped) {
                    if (stopped instanceof InterruptedException) interrupted = true;
                    if (queued.getAndSet(false)) return result("unavailable");
                }
            }
        } catch (ExecutionException unavailable) {
            return result("unavailable");
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    record Route(String generation, String conversation) {
        boolean fresh() { return conversation.isEmpty(); }
    }

    private static File directory(Context context) {
        return new File(context.getNoBackupFilesDir(), "overlay-current");
    }

    static boolean configured(Context context) {
        return directory(context).exists();
    }

    private static AtomicFile file(Context context, AlphaAgentService.Session owner) {
        if (owner == null || owner.epoch() <= 0 || owner.ownerScope() == null || owner.ownerScope().isBlank()) {
            throw new IllegalArgumentException("No active owner");
        }
        String name = UUID.nameUUIDFromBytes(owner.ownerScope().getBytes(StandardCharsets.UTF_8)).toString();
        return new AtomicFile(new File(directory(context), name));
    }

    static synchronized Route read(Context context, AlphaAgentService.Session owner) throws IOException {
        AtomicFile store = file(context, owner);
        if (!store.getBaseFile().exists() && !new File(store.getBaseFile() + ".bak").exists()) return null;
        String raw = new String(store.readFully(), StandardCharsets.UTF_8);
        int split = raw.indexOf('\n');
        if (split != 36 || raw.length() > 293 || raw.lastIndexOf('\n') != split) {
            throw new IOException("Invalid overlay route");
        }
        return new Route(raw.substring(0, split), raw.substring(split + 1));
    }

    static synchronized boolean begin(Context context, AlphaAgentService.Session owner, BooleanSupplier current) {
        return write(context, owner, new Route(UUID.randomUUID().toString(), ""), current);
    }

    static synchronized boolean bind(Context context, AlphaAgentService.Session owner, Route expected,
        String id, BooleanSupplier current) throws IOException {
        if (expected == null || !expected.equals(read(context, owner)) || id == null || id.isBlank() ||
            id.length() > 256 || id.contains("\n")) return false;
        return write(context, owner, new Route(expected.generation(), id), current);
    }

    private static boolean write(Context context, AlphaAgentService.Session owner, Route route, BooleanSupplier current) {
        try {
            AtomicFile store = file(context, owner);
            var stream = store.startWrite();
            try {
                stream.write((route.generation() + "\n" + route.conversation()).getBytes(StandardCharsets.UTF_8));
                if (!current.getAsBoolean()) {
                    store.failWrite(stream);
                    return false;
                }
                store.finishWrite(stream);
            } catch (IOException | RuntimeException failed) {
                store.failWrite(stream);
                return false;
            }
            return route.equals(read(context, owner));
        } catch (IOException | RuntimeException failed) {
            return false;
        }
    }
}
