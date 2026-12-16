package ai.alphacompute.ipc;

import android.content.Context;
import android.content.pm.PackageManager;
import java.util.UUID;

public final class AlphaCameraCaptureHandoff {
    public static final String CAMERA_PACKAGE = "ai.alphacompute.camera";
    public static final String PHOTOS_PACKAGE = "ai.alphacompute.photos";
    public static final String PHOTOS_CAPTURE_HOST = "alpha-camera-capture.localhost";
    public static final String PHOTOS_CAPTURE_ACTIVITY = "ai.alphacompute.suiteapp.SuiteCameraCaptureActivity";
    public static final String PHOTO_LAYER = "photos-camera-photo";
    public static final String VIDEO_LAYER = "photos-camera-video";
    public static final String URI = "alpha://photos/camera-capture";
    public static final String CLAIM = "cameraCaptureClaim";
    public static final String SOURCE = "cameraCaptureSource";
    public static final String KIND = "cameraCaptureKind";
    public static final String RETURN_NONCE = "cameraCaptureReturnNonce";
    public static final String RETURN_CALLBACK = "cameraCaptureReturnCallback";
    public static final String READY = "camera-capture-ready";
    public static final String DRAWN_RESULT = "{\"cameraCapture\":\"drawn\"}";
    public static final String RETURNED_RESULT = "{\"cameraCapture\":\"returned\"}";
    public static final String PHOTO = "photo";
    public static final String VIDEO = "video";
    public static final long SOURCE_TTL_MS = 10_000L;
    public static final long RETURN_TTL_MS = 8_000L;

    private AlphaCameraCaptureHandoff() {}

    public static String kindFor(SuiteScreenObservation.Profile profile, String layer, String role, String label) {
        if (profile == null || !CAMERA_PACKAGE.equals(profile.app().applicationId())
            || !SuiteScreenObservation.APP_ACTION.equals(profile.carrier()) || !"camera-mode".equals(layer)
            || !"button".equals(role)) return null;
        if ("Open last photo".equals(label)) return PHOTO;
        if ("Open last video".equals(label)) return VIDEO;
        return null;
    }

    public static boolean validKind(String kind) {
        return PHOTO.equals(kind) || VIDEO.equals(kind);
    }

    public static boolean validClaim(String claim) {
        if (claim == null || claim.length() != 36) return false;
        try {
            return UUID.fromString(claim).toString().equals(claim);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public static boolean signedOnlyPackage(Context context, int uid, String expectedPackage) {
        PackageManager packages = context.getPackageManager();
        if (packages == null) return false;
        String[] known = packages.getPackagesForUid(uid);
        return known != null && known.length == 1 && expectedPackage.equals(known[0])
            && AlphaIpcContract.hasCoreSignature(context, expectedPackage);
    }
}
