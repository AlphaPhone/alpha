package ai.alphacompute.runtime;

import ai.alphacompute.ipc.AlphaCameraCaptureHandoff;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaActionCallback;
import ai.alphacompute.ipc.IAlphaCameraCaptureSource;
import android.app.KeyguardManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.MediaStore;
import android.webkit.WebView;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

final class CameraCaptureSource extends IAlphaCameraCaptureSource.Stub implements AutoCloseable {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern PATH = Pattern.compile("content://media/([A-Za-z0-9_-]{1,80})/(images|video)/media/([1-9][0-9]{0,18})");
    private static final Pattern LIBRARY = Pattern.compile("m:([A-Za-z0-9_-]{1,80}):([iv]):([1-9][0-9]{0,18})");
    private static final Pattern OWNED = Pattern.compile("(v:)?([1-9][0-9]{0,18})");
    private static final String[] COLUMNS = {
        MediaStore.MediaColumns._ID, MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
        MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.GENERATION_MODIFIED,
        MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED, MediaStore.MediaColumns.RELATIVE_PATH,
    };
    private final Context context;
    private final String claim;
    private final Saved saved;
    private final boolean video;
    private final Origin origin;
    private final long expiresAt = SystemClock.elapsedRealtime() + AlphaCameraCaptureHandoff.SOURCE_TTL_MS;
    private ParcelFileDescriptor descriptor;
    private boolean taken;
    private boolean returnArmed;

    record Origin(WeakReference<AlphaBaseActivity> activity, WeakReference<WebView> page, long topLoss) {
        Origin(AlphaBaseActivity activity, WebView page, long topLoss) {
            this(new WeakReference<>(activity), new WeakReference<>(page), topLoss);
        }
    }

    private record Location(String volume, long row) {
        Uri uri(boolean video) {
            Uri table = video ? MediaStore.Video.Media.getContentUri(volume) : MediaStore.Images.Media.getContentUri(volume);
            return ContentUris.withAppendedId(table, row);
        }
    }

    private record Saved(Location location, long bytes, long generation) {}

    private CameraCaptureSource(Context context, Origin origin, String claim, Saved saved, boolean video,
        ParcelFileDescriptor descriptor) {
        this.context = context.getApplicationContext();
        this.origin = origin;
        this.claim = claim;
        this.saved = saved;
        this.video = video;
        this.descriptor = descriptor;
        MAIN.postDelayed(this::close, AlphaCameraCaptureHandoff.SOURCE_TTL_MS);
    }

    static CameraCaptureSource open(Context context, Origin origin, String claim, String kind, String selectionJson) {
        if (!AlphaCameraCaptureHandoff.CAMERA_PACKAGE.equals(context.getPackageName())
            || !AlphaIpcContract.hasSameSignatureAsCore(context)
            || !AlphaCameraCaptureHandoff.validClaim(claim) || !AlphaCameraCaptureHandoff.validKind(kind)
            || selectionJson == null || selectionJson.length() > 600) return null;
        ParcelFileDescriptor descriptor = null;
        try {
            JSONObject selection = new JSONObject(selectionJson);
            if (selection.length() != (selection.has("libraryId") ? 3 : 2) || !kind.equals(selection.opt("kind"))
                || !(selection.opt("path") instanceof String path)
                || selection.has("libraryId") && !(selection.opt("libraryId") instanceof String)) return null;
            boolean video = AlphaCameraCaptureHandoff.VIDEO.equals(kind);
            Location location = location(path, selection.optString("libraryId", ""), video);
            if (location == null) return null;
            ContentResolver resolver = context.getContentResolver();
            Saved before = inspect(resolver, location, video);
            if (before == null) return null;
            descriptor = resolver.openFileDescriptor(before.location().uri(video), "r");
            if (descriptor == null || descriptor.getStatSize() != before.bytes()
                || !before.equals(inspect(resolver, before.location(), video))) return null;
            CameraCaptureSource source = new CameraCaptureSource(context, origin, claim, before, video, descriptor);
            descriptor = null;
            return source;
        } catch (IOException | JSONException | RuntimeException unavailable) {
            return null;
        } finally {
            close(descriptor);
        }
    }

    private static Location location(String path, String libraryId, boolean video) {
        var raw = PATH.matcher(path);
        var canonical = LIBRARY.matcher(libraryId);
        var owned = OWNED.matcher(libraryId);
        if ((!path.isEmpty() && !raw.matches()) || (!libraryId.isEmpty() && !canonical.matches() && !owned.matches())) return null;
        Location pathLocation = null;
        Location libraryLocation = null;
        if (raw.matches()) {
            if (!raw.group(2).equals(video ? "video" : "images") || "internal".equals(raw.group(1))) return null;
            pathLocation = new Location(raw.group(1), Long.parseLong(raw.group(3)));
        }
        if (canonical.matches()) {
            if (!canonical.group(2).equals(video ? "v" : "i") || "internal".equals(canonical.group(1))
                || "external".equals(canonical.group(1))) return null;
            libraryLocation = new Location(canonical.group(1), Long.parseLong(canonical.group(3)));
        } else if (owned.matches()) {
            if ((owned.group(1) != null) != video) return null;
            long row = Long.parseLong(owned.group(2));
            libraryLocation = new Location(MediaStore.VOLUME_EXTERNAL, row);
        }
        if (pathLocation == null) return libraryLocation;
        if (libraryLocation == null) return pathLocation;
        if (pathLocation.row() != libraryLocation.row()) return null;
        if (MediaStore.VOLUME_EXTERNAL.equals(pathLocation.volume())) return libraryLocation;
        if (MediaStore.VOLUME_EXTERNAL.equals(libraryLocation.volume())) return pathLocation;
        return pathLocation.equals(libraryLocation) ? pathLocation : null;
    }

    private static Saved inspect(ContentResolver resolver, Location requested, boolean video) {
        try (Cursor row = resolver.query(requested.uri(video), COLUMNS, null, null, null)) {
            if (row == null || !row.moveToFirst()) return null;
            long id = row.getLong(0);
            String volume = row.getString(1);
            long bytes = row.getLong(4);
            long generation = row.getLong(5);
            if (id != requested.row() || volume == null || "internal".equals(volume) || "external".equals(volume)
                || (!MediaStore.VOLUME_EXTERNAL.equals(requested.volume()) && !requested.volume().equals(volume))
                || !AlphaCameraCaptureHandoff.CAMERA_PACKAGE.equals(row.getString(2))
                || !(video ? "video/mp4" : "image/jpeg").equals(row.getString(3))
                || bytes <= 0 || bytes > (video ? 100L * 1024 * 1024 : 32L * 1024 * 1024) || generation < 0
                || row.getInt(6) != 0 || row.getInt(7) != 0 || !"DCIM/Camera/".equals(row.getString(8))
                || row.moveToNext()) return null;
            return new Saved(new Location(volume, id), bytes, generation);
        }
    }

    @Override public synchronized ParcelFileDescriptor take(String requested) {
        if (descriptor == null) return null;
        if (SystemClock.elapsedRealtime() >= expiresAt || !unlocked()) {
            close();
            return null;
        }
        if (!claim.equals(requested) || !AlphaCameraCaptureHandoff.signedOnlyPackage(
            context, Binder.getCallingUid(), AlphaCameraCaptureHandoff.PHOTOS_PACKAGE)) return null;
        long identity = Binder.clearCallingIdentity();
        try {
            if (!saved.equals(inspect(context.getContentResolver(), saved.location(), video))
                || SystemClock.elapsedRealtime() >= expiresAt || !unlocked()) {
                close();
                return null;
            }
        } catch (RuntimeException unavailable) {
            close();
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
        ParcelFileDescriptor captured = descriptor;
        descriptor = null;
        taken = true;
        return captured;
    }

    @Override public synchronized boolean armReturn(String requested, String nonce, IAlphaActionCallback callback) {
        if (!taken || returnArmed || !claim.equals(requested) || claim.equals(nonce)
            || !AlphaCameraCaptureHandoff.validClaim(nonce) || callback == null
            || !AlphaCameraCaptureHandoff.signedOnlyPackage(context, Binder.getCallingUid(), AlphaCameraCaptureHandoff.PHOTOS_PACKAGE)
            || !unlocked()) return false;
        var activity = origin.activity().get();
        if (activity == null || origin.page().get() == null) return false;
        long loss = activity.cameraReturnEpoch(origin.topLoss());
        if (loss == 0) return false;
        returnArmed = true;
        var receipt = new ReturnReceipt(nonce, callback, loss);
        MAIN.postDelayed(receipt.timeout, AlphaCameraCaptureHandoff.RETURN_TTL_MS);
        MAIN.post(receipt);
        return true;
    }

    private final class ReturnReceipt implements Runnable {
        private final String nonce;
        private final IAlphaActionCallback callback;
        private final long loss;
        private final long deadline = SystemClock.elapsedRealtime() + AlphaCameraCaptureHandoff.RETURN_TTL_MS;
        private final Runnable timeout = () -> settle(false);
        private boolean settled;

        ReturnReceipt(String nonce, IAlphaActionCallback callback, long loss) {
            this.nonce = nonce;
            this.callback = callback;
            this.loss = loss;
        }

        @Override public void run() {
            if (settled) return;
            var activity = origin.activity().get();
            var page = origin.page().get();
            if (activity == null || page == null || activity.isFinishing() || activity.isDestroyed()
                || !unlocked() || !callback.asBinder().isBinderAlive() || SystemClock.elapsedRealtime() >= deadline) {
                settle(false);
                return;
            }
            activity.readCameraReturn(page, loss, returned -> {
                if (settled) return;
                if (returned) settle(SystemClock.elapsedRealtime() < deadline);
                else MAIN.postDelayed(this, 64L);
            });
        }

        private void settle(boolean returned) {
            if (settled) return;
            settled = true;
            MAIN.removeCallbacks(timeout);
            MAIN.removeCallbacks(this);
            try {
                callback.onResult(nonce, returned, returned ? AlphaCameraCaptureHandoff.RETURNED_RESULT : null,
                    returned ? null : AlphaIpcContract.FAIL_NOT_READY);
            } catch (RemoteException unavailable) {
            }
        }
    }

    private boolean unlocked() {
        var lock = context.getSystemService(KeyguardManager.class);
        var users = context.getSystemService(UserManager.class);
        var power = context.getSystemService(PowerManager.class);
        return lock != null && !lock.isKeyguardLocked() && !lock.isDeviceLocked()
            && users != null && users.isSystemUser() && users.isUserUnlocked() && power != null && power.isInteractive();
    }

    @Override public synchronized void close() {
        close(descriptor);
        descriptor = null;
    }

    private static void close(ParcelFileDescriptor descriptor) {
        if (descriptor == null) return;
        try {
            descriptor.close();
        } catch (IOException ignored) {
        }
    }
}
