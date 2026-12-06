package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * Persistent foreground service keeping the native floating Ask Alpha overlay alive on Alpha NEXT
 * and serving as the {@code TYPE_APPLICATION_OVERLAY} fallback host when accessibility is disconnected.
 */
public final class AlphaFloatingOverlayService extends Service {
    private static final String TAG = "AlphaFloatingOverlaySvc";
    private static final String CHANNEL_ID = "alpha-floating-overlay";
    private static final int NOTIFICATION_ID = 4109;

    /** Starts {@link AlphaFloatingOverlayService} in the foreground when running headless {@code core} flavor. */
    public static boolean start(Context context) {
        if (context == null || !BuildConfig.ALPHA_CORE_HEADLESS) return false;
        Context appContext = context.getApplicationContext();
        Intent intent = new Intent(appContext, AlphaFloatingOverlayService.class);
        try {
            appContext.startForegroundService(intent);
            return true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Could not start floating overlay service: " + unavailable.getMessage());
            return false;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        promoteForeground();
        AlphaFloatingOverlayController.shared(this).attachFallbackService(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        promoteForeground();
        AlphaFloatingOverlayController.shared(this).attachFallbackService(this);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        AlphaFloatingOverlayController.shared(this).detachFallbackService(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    private void promoteForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Ask Alpha",
                NotificationManager.IMPORTANCE_MIN
            );
            channel.setDescription("Keeps Ask Alpha floating across apps");
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
        Notification notification = new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle("Ask Alpha")
            .setContentText("Ready on screen")
            .setOngoing(true)
            .build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }
}
