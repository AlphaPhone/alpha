package ai.alphacompute.alphaphone;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.OpenableColumns;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Translucent intake activity receiving SystemUI ADD_SCREENSHOT_TO_CHAT and Android ACTION_SEND
 * image handoffs and staging them into the Ask Alpha composer attachment pipeline.
 */
public final class AlphaScreenshotIntakeActivity extends Activity {
    private static final ExecutorService INTAKE_WORKER = new ThreadPoolExecutor(
        0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(PendingScreenshotHandoff.MAX_IMAGES)
    );

    private final ArrayList<String> nonces = new ArrayList<>();
    private int reading;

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

    private boolean readableFromCaller(Uri source, boolean initial) {
        int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        if (Build.VERSION.SDK_INT >= 35) {
            var caller = initial ? getInitialCaller() : getCurrentCaller();
            return caller.checkContentUriPermission(source, read) == PackageManager.PERMISSION_GRANTED;
        }
        return checkUriPermission(source, android.os.Process.myPid(), android.os.Process.myUid(), read)
            == PackageManager.PERMISSION_GRANTED;
    }

    private void accept(Intent incoming, boolean initial) {
        try {
            if (BuildConfig.ALPHA_CORE_HEADLESS || isFinishing() || !AlphaAssistActivity.unlocked(this)) return;
            Uri source = PendingScreenshotHandoff.sharedUri(incoming);
            if (source == null || !readableFromCaller(source, initial)) return;
            String origin = readStringExtra(incoming, PendingScreenshotHandoff.EXTRA_SOURCE_PACKAGE);
            if (PendingScreenshotHandoff.isBlockedSourcePackage(origin) || origin != null && origin.length() > 255) return;
            String type = incoming.getType();
            String subject = readStringExtra(incoming, Intent.EXTRA_SUBJECT);
            var ticket = PendingScreenshotHandoff.reserve(source, PendingScreenshotHandoff.Visit.current(this));
            if (ticket == null) return;
            try {
                INTAKE_WORKER.execute(() -> readAndHandoff(ticket, type, subject, origin));
                reading++;
            } catch (RuntimeException unavailable) {
                PendingScreenshotHandoff.abandon(ticket);
            }
        } catch (RuntimeException malformed) {
            return;
        } finally {
            if (reading == 0) finish();
        }
    }

    private void readAndHandoff(PendingScreenshotHandoff.Ticket ticket, String intentType, String subject, String sourcePackage) {
        String nonce = null;
        try {
            int limit = PendingScreenshotHandoff.readLimit(ticket);
            if (limit == 0 || !AlphaAssistActivity.unlocked(this)) return;
            ContentResolver resolver = getContentResolver();
            String mimeType = PendingScreenshotHandoff.resolveAllowedMimeType(resolver.getType(ticket.source), intentType);
            if (mimeType == null) return;
            String name = PendingScreenshotHandoff.sanitizeDisplayName(queryDisplayName(resolver, ticket.source), subject, mimeType);
            byte[] bytes;
            try (InputStream stream = resolver.openInputStream(ticket.source)) {
                bytes = PendingScreenshotHandoff.readBoundedBytes(stream, limit);
            }
            if (bytes == null) return;
            nonce = PendingScreenshotHandoff.offer(ticket, new PendingScreenshotHandoff.StagedScreenshot(
                "screenshot-" + UUID.randomUUID(), name, mimeType, bytes, sourcePackage == null ? "" : sourcePackage.trim()
            ));
        } catch (IOException | RuntimeException unavailable) {
            nonce = null;
        } finally {
            if (nonce == null) PendingScreenshotHandoff.abandon(ticket);
            String result = nonce;
            runOnUiThread(() -> complete(result));
        }
    }

    private void complete(String nonce) {
        if (nonce != null) nonces.add(nonce);
        if (--reading != 0) return;
        if (!nonces.isEmpty() && (isDestroyed() || isFinishing() || !AlphaAssistActivity.unlocked(this)
            || !MainActivity.openScreenshotIntake(this, nonces))) {
            nonces.forEach(PendingScreenshotHandoff::clearIfNonce);
        }
        finish();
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
