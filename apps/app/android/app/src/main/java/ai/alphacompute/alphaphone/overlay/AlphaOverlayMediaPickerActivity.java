package ai.alphacompute.alphaphone.overlay;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.widget.Toast;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Translucent non-exported Activity launched by the floating overlay service to host
 * system Photo Library, Camera capture, and Document pickers cleanly with ActivityResult.
 */
public final class AlphaOverlayMediaPickerActivity extends Activity {
    private static final String TAG = "AlphaOverlayPicker";
    static final String EXTRA_MODE = "alpha_overlay_picker_mode";
    static final String EXTRA_TOKEN = "alpha_overlay_picker_token";
    static final String EXTRA_MAX_ITEMS = "alpha_overlay_picker_max_items";

    static final String MODE_PHOTOS = "photos";
    static final String MODE_CAMERA = "camera";
    static final String MODE_FILES = "files";

    private static final int REQ_PHOTOS = 4101;
    private static final int REQ_CAMERA = 4102;
    private static final int REQ_FILES = 4103;
    static final int REQ_CAMERA_PERMISSION = 4104;
    private static final String STATE_TOKEN = "picker_token";
    private static final String STATE_MODE = "picker_mode";
    private static final String STATE_CAMERA_PATH = "picker_camera_path";
    private static final String STATE_LAUNCHED = "picker_launched";
    private static final String STATE_AWAITING_CAMERA_PERM = "picker_awaiting_camera_perm";
    private static final String STATE_MAX_ITEMS = "picker_max_items";

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "alpha-overlay-picker-io");
        t.setDaemon(true);
        return t;
    });

    private String sessionToken = "";
    private String mode = "";
    private int maxItems = AlphaOverlayAttachments.MAX_ATTACHMENTS;
    private File pendingCameraFile;
    private boolean launched;
    private boolean awaitingCameraPermission;
    private boolean delivered;

    static Intent createIntent(Context context, String mode, String token, int maxItems) {
        Intent intent = new Intent(context, AlphaOverlayMediaPickerActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        intent.putExtra(EXTRA_MODE, mode);
        intent.putExtra(EXTRA_TOKEN, token);
        intent.putExtra(EXTRA_MAX_ITEMS, Math.max(1, Math.min(AlphaOverlayAttachments.MAX_ATTACHMENTS, maxItems)));
        return intent;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            sessionToken = savedInstanceState.getString(STATE_TOKEN, "");
            mode = savedInstanceState.getString(STATE_MODE, "");
            maxItems = savedInstanceState.getInt(STATE_MAX_ITEMS, AlphaOverlayAttachments.MAX_ATTACHMENTS);
            launched = savedInstanceState.getBoolean(STATE_LAUNCHED, false);
            awaitingCameraPermission = savedInstanceState.getBoolean(STATE_AWAITING_CAMERA_PERM, false);
            String cameraPath = savedInstanceState.getString(STATE_CAMERA_PATH, "");
            if (!cameraPath.isEmpty()) pendingCameraFile = new File(cameraPath);
        } else {
            Intent intent = getIntent();
            sessionToken = intent == null ? "" : nonNull(intent.getStringExtra(EXTRA_TOKEN));
            mode = intent == null ? "" : nonNull(intent.getStringExtra(EXTRA_MODE));
            maxItems = intent == null
                ? AlphaOverlayAttachments.MAX_ATTACHMENTS
                : Math.max(1, Math.min(AlphaOverlayAttachments.MAX_ATTACHMENTS,
                    intent.getIntExtra(EXTRA_MAX_ITEMS, AlphaOverlayAttachments.MAX_ATTACHMENTS)));
        }

        if (AlphaOverlayAttachments.peekPickerSession(sessionToken) == null) {
            delivered = true;
            finishWithoutAnimation();
            return;
        }
        if (!launched) {
            launched = true;
            launchPickerForMode();
        }
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_TOKEN, sessionToken);
        outState.putString(STATE_MODE, mode);
        outState.putInt(STATE_MAX_ITEMS, maxItems);
        outState.putBoolean(STATE_LAUNCHED, launched);
        outState.putBoolean(STATE_AWAITING_CAMERA_PERM, awaitingCameraPermission);
        if (pendingCameraFile != null) {
            outState.putString(STATE_CAMERA_PATH, pendingCameraFile.getAbsolutePath());
        }
    }

    private void launchPickerForMode() {
        try {
            switch (mode) {
                case MODE_PHOTOS -> launchPhotoPicker();
                case MODE_CAMERA -> launchCameraCapture();
                case MODE_FILES -> launchDocumentPicker();
                default -> deliverAndFinish(List.of());
            }
        } catch (RuntimeException failed) {
            Log.w(TAG, "Picker launch failed for mode " + mode + ": " + failed.getMessage());
            deletePendingCameraFile();
            deliverAndFinish(List.of());
        }
    }

    private void launchPhotoPicker() {
        Intent intent;
        if (Build.VERSION.SDK_INT >= 33) {
            intent = new Intent(MediaStore.ACTION_PICK_IMAGES);
            intent.setType("image/*");
            if (maxItems > 1) {
                intent.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, maxItems);
            }
            if (intent.resolveActivity(getPackageManager()) != null) {
                startActivityForResult(intent, REQ_PHOTOS);
                return;
            }
        }
        intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, maxItems > 1);
        startActivityForResult(intent, REQ_PHOTOS);
    }

    private void launchCameraCapture() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!awaitingCameraPermission) {
                awaitingCameraPermission = true;
                requestPermissions(new String[] { Manifest.permission.CAMERA }, REQ_CAMERA_PERMISSION);
            }
            return;
        }
        File dir = new File(getCacheDir(), "overlay-camera");
        if (!dir.exists() && !dir.mkdirs()) {
            deliverAndFinish(List.of());
            return;
        }
        File target = new File(dir, "capture_" + UUID.randomUUID() + ".jpg");
        pendingCameraFile = target;
        String authority = getPackageName() + ".browser.fileprovider";
        Uri outputUri = FileProvider.getUriForFile(this, authority, target);
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        intent.putExtra(MediaStore.EXTRA_OUTPUT, outputUri);
        intent.setClipData(ClipData.newRawUri("", outputUri));
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQ_CAMERA);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CAMERA_PERMISSION) return;
        awaitingCameraPermission = false;
        boolean granted = grantResults != null
            && grantResults.length > 0
            && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            try {
                launchCameraCapture();
            } catch (RuntimeException failed) {
                Log.w(TAG, "Camera launch failed after grant: " + failed.getMessage());
                deletePendingCameraFile();
                deliverAndFinish(List.of());
            }
        } else {
            try {
                Toast.makeText(getApplicationContext(), "Camera permission is required to take a photo.", Toast.LENGTH_SHORT).show();
            } catch (RuntimeException ignored) {
            }
            deliverAndFinish(List.of());
        }
    }

    private void launchDocumentPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, AlphaOverlayAttachments.PICKER_DOCUMENT_MIMES);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, maxItems > 1);
        startActivityForResult(intent, REQ_FILES);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) {
            deletePendingCameraFile();
            deliverAndFinish(List.of());
            return;
        }
        Context appCtx = getApplicationContext();
        String token = sessionToken;
        int limit = maxItems;
        if (requestCode == REQ_CAMERA) {
            File file = pendingCameraFile;
            pendingCameraFile = null;
            delivered = true;
            IO_EXECUTOR.execute(() -> {
                List<AlphaOverlayAttachments.AttachmentItem> items = new ArrayList<>();
                if (file != null && file.exists()) {
                    try {
                        long size = file.length();
                        if (size > 0L && size <= AlphaOverlayAttachments.IMAGE_INTAKE_MAX_BYTES) {
                            byte[] bytes = Files.readAllBytes(file.toPath());
                            AlphaOverlayAttachments.AttachmentItem item =
                                AlphaOverlayAttachments.fromJpegBytes(bytes, "camera_photo.jpg");
                            if (item != null) items.add(item);
                        }
                    } catch (IOException | RuntimeException ignored) {
                    } finally {
                        file.delete();
                    }
                }
                AlphaOverlayAttachments.completePickerSession(token, items);
                runOnUiThread(this::finishWithoutAnimation);
            });
            return;
        }

        List<Uri> uris = extractSelectedUris(data);
        if (uris.isEmpty()) {
            deliverAndFinish(List.of());
            return;
        }
        String prefix = requestCode == REQ_PHOTOS ? "photo" : "file";
        delivered = true;
        IO_EXECUTOR.execute(() -> {
            List<AlphaOverlayAttachments.AttachmentItem> items =
                AlphaOverlayAttachments.readMultipleUris(appCtx, uris, limit, prefix);
            AlphaOverlayAttachments.completePickerSession(token, items);
            runOnUiThread(this::finishWithoutAnimation);
        });
    }

    @Override protected void onDestroy() {
        if (!delivered && !isChangingConfigurations()) {
            deletePendingCameraFile();
            AlphaOverlayAttachments.completePickerSession(sessionToken, List.of());
        }
        super.onDestroy();
    }

    private void deliverAndFinish(List<AlphaOverlayAttachments.AttachmentItem> items) {
        if (!delivered) {
            delivered = true;
            AlphaOverlayAttachments.completePickerSession(sessionToken, items);
        }
        finishWithoutAnimation();
    }

    private void finishWithoutAnimation() {
        finish();
        overridePendingTransition(0, 0);
    }

    private void deletePendingCameraFile() {
        File file = pendingCameraFile;
        pendingCameraFile = null;
        if (file != null && file.exists()) {
            file.delete();
        }
    }

    static List<Uri> extractSelectedUris(Intent data) {
        List<Uri> uris = new ArrayList<>();
        if (data == null) return uris;
        ClipData clip = data.getClipData();
        if (clip != null && clip.getItemCount() > 0) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri uri = clip.getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        }
        if (uris.isEmpty() && data.getData() != null) {
            uris.add(data.getData());
        }
        return uris;
    }

    private static String nonNull(String value) {
        return value == null ? "" : value.trim();
    }
}
