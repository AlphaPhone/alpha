package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.PendingScreenshotHandoff;
import ai.alphacompute.alphaphone.overlay.AlphaOverlayAttachments.AttachmentItem;
import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Activity;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.SystemClock;
import java.util.HashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Only SystemUI can start this service. Its temporary read grants end together after the last read. */
public final class AlphaSavedScreenshotService extends Service {
    static final String CLAIM = "ai.alphacompute.extra.SCREENSHOT_CLAIM";
    static final String CAPTURED_AT = "ai.alphacompute.extra.SCREENSHOT_AT";
    private static final long LIFETIME_MS = 8_000;
    private static final ThreadPoolExecutor IMAGES = new ThreadPoolExecutor(
        0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(AlphaOverlayAttachments.MAX_ATTACHMENTS));
    private record Read(Future<?> worker, Consumer<AttachmentItem> accept, long expires) {}
    private final HashMap<Uri, Read> reading = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private int latestStart;

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        latestStart = startId;
        try {
            if (flags == 0 && intent != null) receive(intent);
        } catch (RuntimeException unavailable) {
            return START_NOT_STICKY;
        } finally {
            if (reading.isEmpty()) stopSelfResult(latestStart);
        }
        return START_NOT_STICKY;
    }

    private void receive(Intent intent) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Build.VERSION.SDK_INT < 33) return;
        Uri source = PendingScreenshotHandoff.savedUri(intent);
        if (source == null || reading.containsKey(source)) return;
        var claim = intent.getParcelableExtra(CLAIM, ResultReceiver.class);
        long capturedAt = intent.getLongExtra(CAPTURED_AT, -1);
        long age = SystemClock.elapsedRealtime() - capturedAt;
        if (claim == null || capturedAt < 0 || age < 0 || age >= LIFETIME_MS
            || !AlphaFloatingOverlayService.isForegroundPrimaryUser(this)
            || !AlphaIpcContract.isInteractiveAndUnlocked(this)
            || checkUriPermission(source, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                != PackageManager.PERMISSION_GRANTED) return;
        var editor = AlphaFloatingOverlayController.savedScreenshotEditor(capturedAt);
        if (editor == null) {
            claim.send(Activity.RESULT_CANCELED, null);
            return;
        }
        if (reading.size() >= AlphaOverlayAttachments.MAX_ATTACHMENTS) return;
        var accept = editor.reserveSavedScreenshot(capturedAt, intent.getStringExtra(PendingScreenshotHandoff.EXTRA_SOURCE_PACKAGE),
            () -> claim.send(Activity.RESULT_OK, null));
        if (accept != null) load(source, accept, capturedAt + LIFETIME_MS);
    }

    private void load(Uri source, Consumer<AttachmentItem> accept, long expires) {
        var app = getApplicationContext();
        try {
            var task = IMAGES.submit(() -> {
                AttachmentItem item = null;
                try {
                    if (SystemClock.elapsedRealtime() < expires && "image/png".equals(app.getContentResolver().getType(source))) {
                        item = AlphaOverlayAttachments.fromUri(app, source, "Screenshot.png");
                    }
                } finally {
                    var loaded = item;
                    main.post(() -> finish(source, accept, loaded));
                }
            });
            var read = new Read(task, accept, expires);
            reading.put(source, read);
            main.postDelayed(() -> finish(source, accept, null), read, Math.max(0, expires - SystemClock.elapsedRealtime()));
        } catch (RuntimeException rejected) {
            accept.accept(null);
        }
    }

    private void finish(Uri source, Consumer<AttachmentItem> accept, AttachmentItem item) {
        var read = reading.get(source);
        if (read == null || read.accept() != accept) return;
        reading.remove(source);
        main.removeCallbacksAndMessages(read);
        if (item == null) read.worker().cancel(true);
        try {
            accept.accept(SystemClock.elapsedRealtime() < read.expires() ? item : null);
        } finally {
            if (reading.isEmpty()) stopSelfResult(latestStart);
        }
    }

    @Override public void onDestroy() {
        for (var read : reading.values()) {
            main.removeCallbacksAndMessages(read);
            read.worker().cancel(true);
            read.accept().accept(null);
        }
        reading.clear();
        super.onDestroy();
    }
}
