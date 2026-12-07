package ai.alphacompute.alphaphone;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Base64;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Translucent intake activity receiving SystemUI ADD_SCREENSHOT_TO_CHAT and Android ACTION_SEND
 * image handoffs and staging them into the unified Ask Alpha composer attachment pipeline.
 */
public final class AlphaScreenshotIntakeActivity extends Activity {
    private static final ExecutorService INTAKE_WORKER = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent incoming = getIntent();
        if (BuildConfig.ALPHA_CORE_HEADLESS
            || savedInstanceState != null
            || !PendingScreenshotHandoff.isSupportedAction(incoming)
            || !AlphaAssistActivity.unlocked(this)) {
            finish();
            return;
        }
        String sourcePackage = readStringExtra(incoming, PendingScreenshotHandoff.EXTRA_SOURCE_PACKAGE);
        if (PendingScreenshotHandoff.isBlockedSourcePackage(sourcePackage)) {
            finish();
            return;
        }
        Uri contentUri = PendingScreenshotHandoff.extractContentUri(incoming);
        if (contentUri == null) {
            finish();
            return;
        }
        String intentType = incoming.getType();
        String subject = readStringExtra(incoming, Intent.EXTRA_SUBJECT);
        try {
            INTAKE_WORKER.execute(() -> readAndHandoff(contentUri, intentType, subject, sourcePackage));
        } catch (RuntimeException unavailable) {
            finish();
        }
    }

    private void readAndHandoff(Uri contentUri, String intentType, String subject, String sourcePackage) {
        String nonce = null;
        try {
            ContentResolver resolver = getContentResolver();
            String resolvedType = null;
            try {
                resolvedType = resolver.getType(contentUri);
            } catch (RuntimeException ignored) {
                resolvedType = null;
            }
            String mimeType = PendingScreenshotHandoff.resolveAllowedMimeType(resolvedType, intentType);
            if (mimeType == null) {
                return;
            }
            String queriedName = queryDisplayName(resolver, contentUri);
            String name = PendingScreenshotHandoff.sanitizeDisplayName(queriedName, subject, mimeType);
            byte[] bytes;
            try (InputStream stream = resolver.openInputStream(contentUri)) {
                bytes = PendingScreenshotHandoff.readBoundedBytes(
                    stream,
                    PendingScreenshotHandoff.MAX_IMAGE_BYTES
                );
            }
            if (bytes == null || bytes.length == 0) {
                return;
            }
            String encoded = Base64.encodeToString(bytes, Base64.NO_WRAP);
            PendingScreenshotHandoff.StagedScreenshot staged = new PendingScreenshotHandoff.StagedScreenshot(
                "screenshot-" + UUID.randomUUID(),
                name,
                mimeType,
                encoded,
                sourcePackage == null ? "" : sourcePackage.trim(),
                System.currentTimeMillis()
            );
            if (isDestroyed() || isFinishing()) {
                return;
            }
            nonce = PendingScreenshotHandoff.offer(staged);
        } catch (IOException | RuntimeException ignored) {
            nonce = null;
        } finally {
            final String handoffNonce = nonce;
            runOnUiThread(() -> {
                try {
                    if (handoffNonce != null) {
                        if (isDestroyed()
                            || isFinishing()
                            || !MainActivity.openScreenshotIntake(this, handoffNonce)) {
                            PendingScreenshotHandoff.clearIfNonce(handoffNonce);
                        }
                    }
                } finally {
                    finish();
                }
            });
        }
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
