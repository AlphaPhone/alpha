package ai.alphacompute.alphaphone;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Translucent intake activity receiving SystemUI ADD_SCREENSHOT_TO_CHAT and Android ACTION_SEND
 * image handoffs and staging them into the Ask Alpha composer attachment pipeline.
 */
public final class AlphaScreenshotIntakeActivity extends Activity {
    private static final ExecutorService SAVED_SCREENSHOTS = reader();
    private static final ExecutorService SHARED_IMAGES = reader();
    private static final long PROVIDER_DEADLINE_MS = 8_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final ArrayList<String> nonces = new ArrayList<>();
    private final HashMap<PendingScreenshotHandoff.Ticket, Future<?>> reading = new HashMap<>();

    private static ExecutorService reader() {
        return new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(PendingScreenshotHandoff.MAX_IMAGES));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent incoming = getIntent();
        setIntent(new Intent());
        if (savedInstanceState == null) accept(incoming, true);
        else finish();
    }

    @Override
    protected void onNewIntent(Intent incoming) {
        super.onNewIntent(incoming);
        accept(incoming, false);
    }

    /** MediaStore issues per-item grants. Android 16 can deny its launch-time caller snapshot under the window lock. */
    private boolean hasReadGrant(Uri source, boolean initial) {
        int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (Build.VERSION.SDK_INT >= 35 && !MediaStore.AUTHORITY.equals(source.getAuthority())) {
            var caller = initial ? getInitialCaller() : getCurrentCaller();
            return caller.checkContentUriPermission(source, read) == PackageManager.PERMISSION_GRANTED;
        }
        return checkUriPermission(source, android.os.Process.myPid(), android.os.Process.myUid(), read)
            == PackageManager.PERMISSION_GRANTED;
    }

    private void accept(Intent incoming, boolean initial) {
        try {
            if (BuildConfig.ALPHA_CORE_HEADLESS || isFinishing() || !AlphaAssistActivity.unlocked(this)) return;
            if (incoming == null) return;
            boolean automatic = incoming.getComponent() != null
                && (getPackageName() + ".AlphaSavedScreenshot").equals(incoming.getComponent().getClassName());
            Uri source = automatic ? PendingScreenshotHandoff.savedUri(incoming) : PendingScreenshotHandoff.sharedUri(incoming);
            if (source == null || !hasReadGrant(source, initial)) return;
            String origin = readStringExtra(incoming, PendingScreenshotHandoff.EXTRA_SOURCE_PACKAGE);
            if (PendingScreenshotHandoff.isBlockedSourcePackage(origin) || origin != null && origin.length() > 255) return;
            String type = incoming.getType();
            String subject = readStringExtra(incoming, Intent.EXTRA_SUBJECT);
            var ticket = PendingScreenshotHandoff.reserve(source, PendingScreenshotHandoff.Visit.current(this));
            if (ticket == null) return;
            var target = new WeakReference<>(this);
            var app = getApplicationContext();
            try {
                var worker = automatic ? SAVED_SCREENSHOTS : SHARED_IMAGES;
                reading.put(ticket, worker.submit(() -> {
                    String nonce = read(app, ticket, type, subject, origin);
                    MAIN.post(() -> {
                        var activity = target.get();
                        if (activity == null) PendingScreenshotHandoff.abandon(ticket);
                        else activity.complete(ticket, nonce);
                    });
                }));
                MAIN.postDelayed(() -> complete(ticket, null), ticket, PROVIDER_DEADLINE_MS);
            } catch (RuntimeException unavailable) {
                PendingScreenshotHandoff.abandon(ticket);
            }
        } catch (RuntimeException malformed) {
            return;
        } finally {
            if (reading.isEmpty()) finish();
        }
    }

    private static String read(android.content.Context app, PendingScreenshotHandoff.Ticket ticket,
                               String intentType, String subject, String sourcePackage) {
        try {
            int limit = PendingScreenshotHandoff.readLimit(ticket);
            if (limit == 0 || !AlphaAssistActivity.unlocked(app)) return null;
            ContentResolver resolver = app.getContentResolver();
            String mimeType = PendingScreenshotHandoff.resolveAllowedMimeType(resolver.getType(ticket.source), intentType);
            if (mimeType == null) return null;
            String name = PendingScreenshotHandoff.sanitizeDisplayName(queryDisplayName(resolver, ticket.source), subject, mimeType);
            byte[] bytes;
            try (InputStream stream = resolver.openInputStream(ticket.source)) {
                bytes = PendingScreenshotHandoff.readBoundedBytes(stream, limit);
            }
            if (bytes == null) return null;
            return PendingScreenshotHandoff.offer(ticket, new PendingScreenshotHandoff.StagedScreenshot(
                "screenshot-" + UUID.randomUUID(), name, mimeType, bytes, sourcePackage == null ? "" : sourcePackage.trim()
            ));
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }

    private void complete(PendingScreenshotHandoff.Ticket ticket, String nonce) {
        var worker = reading.remove(ticket);
        if (worker == null) return;
        MAIN.removeCallbacksAndMessages(ticket);
        if (nonce == null) {
            worker.cancel(true);
            PendingScreenshotHandoff.abandon(ticket);
        } else {
            nonces.add(nonce);
        }
        if (!reading.isEmpty()) return;
        if (!nonces.isEmpty() && (isDestroyed() || isFinishing() || !AlphaAssistActivity.unlocked(this)
            || !MainActivity.openScreenshotIntake(this, nonces))) {
            nonces.forEach(PendingScreenshotHandoff::clearIfNonce);
        }
        finish();
    }

    @Override
    protected void onDestroy() {
        reading.forEach((ticket, worker) -> {
            MAIN.removeCallbacksAndMessages(ticket);
            worker.cancel(true);
            PendingScreenshotHandoff.abandon(ticket);
        });
        if (!reading.isEmpty()) nonces.forEach(PendingScreenshotHandoff::clearIfNonce);
        reading.clear();
        super.onDestroy();
    }

    private static String queryDisplayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(
            uri,
            new String[] { OpenableColumns.DISPLAY_NAME },
            null,
            null,
            null
        )) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) {
                    return cursor.getString(column);
                }
            }
        } catch (RuntimeException ignored) {
            return null;
        }
        return null;
    }

    private static String readStringExtra(Intent intent, String key) {
        try {
            return intent.getStringExtra(key);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
