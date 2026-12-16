package ai.alphacompute.ipc;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Display;

/**
 * Reports translucent Android system chooser sheets (such as the Sharesheet) launched by a signed
 * Alpha activity so Core can hide the floating Ask Alpha dock even when Accessibility is off.
 */
public final class ForegroundSystemSheet {
    static final long ARMING_TIMEOUT_MS = 2_000L;

    private final Activity activity;
    private final Context context;
    private final IBinder token = new Binder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Binding binding;
    private long activeSheetId;
    private boolean awaitingPause;
    private Runnable pendingArmingTimeout;

    public ForegroundSystemSheet(Activity activity) {
        this.activity = activity;
        this.context = activity.getApplicationContext();
    }

    /** True when {@code intent} launches Android's system chooser / Sharesheet. */
    public static boolean isSystemChooserIntent(Intent intent) {
        return intent != null && Intent.ACTION_CHOOSER.equals(intent.getAction());
    }

    /** Marks that {@code activity} is starting an Android system chooser sheet in front of itself. */
    public void onChooserLaunching() {
        if (!isOnMainDisplay()) return;
        if (activeSheetId > 0L) {
            release();
        }
        long sheetId = SystemClock.elapsedRealtimeNanos();
        if (sheetId <= 0L) return;
        activeSheetId = sheetId;
        awaitingPause = true;
        scheduleArmingTimeout(sheetId);
        bindOrClaim();
    }

    /** Confirms the launching activity yielded foreground to the translucent system sheet. */
    public void onActivityPaused() {
        if (activeSheetId <= 0L) return;
        awaitingPause = false;
        cancelArmingTimeout();
    }

    /** Releases the system-sheet hold as soon as the launching activity returns to foreground. */
    public void onActivityResumed() {
        release();
    }

    /** Releases any active system-sheet hold on stop, destroy, or failed chooser launch. */
    public void release() {
        cancelArmingTimeout();
        long previous = activeSheetId;
        activeSheetId = 0L;
        awaitingPause = false;
        if (binding != null) {
            if (previous > 0L) {
                binding.send(previous, false);
            }
            unbind();
        }
    }

    private void scheduleArmingTimeout(long sheetId) {
        cancelArmingTimeout();
        Runnable task = () -> {
            pendingArmingTimeout = null;
            if (awaitingPause && activeSheetId == sheetId) {
                release();
            }
        };
        pendingArmingTimeout = task;
        mainHandler.postDelayed(task, ARMING_TIMEOUT_MS);
    }

    private void cancelArmingTimeout() {
        if (pendingArmingTimeout != null) {
            mainHandler.removeCallbacks(pendingArmingTimeout);
            pendingArmingTimeout = null;
        }
    }

    @SuppressWarnings("deprecation")
    private boolean isOnMainDisplay() {
        return activity.getWindowManager().getDefaultDisplay().getDisplayId() == Display.DEFAULT_DISPLAY;
    }

    private void bindOrClaim() {
        if (binding != null) {
            if (activeSheetId > 0L) {
                binding.send(activeSheetId, true);
            }
            return;
        }
        if (!AlphaIpcContract.hasSameSignatureAsCore(context)) return;
        var next = new Binding();
        binding = next;
        try {
            if (context.bindService(new Intent(AlphaIpcContract.ACTION_CONTEXT_REGISTRY)
                .setPackage(AlphaIpcContract.CORE_PACKAGE), next, Context.BIND_AUTO_CREATE)) return;
        } catch (SecurityException ignored) {
        }
        unbind();
    }

    private void unbind() {
        Binding previous = binding;
        binding = null;
        if (previous == null) return;
        try {
            context.unbindService(previous);
        } catch (IllegalArgumentException ignored) {
        }
    }

    private final class Binding implements ServiceConnection {
        private IAlphaContextRegistry registry;

        @Override public void onServiceConnected(ComponentName name, IBinder remote) {
            if (binding != this) return;
            registry = IAlphaContextRegistry.Stub.asInterface(remote);
            if (activeSheetId > 0L) {
                send(activeSheetId, true);
            } else {
                unbind();
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            registry = null;
        }

        @Override public void onBindingDied(ComponentName name) {
            if (binding != this) return;
            unbind();
            if (activeSheetId > 0L) {
                bindOrClaim();
            }
        }

        @Override public void onNullBinding(ComponentName name) {
            if (binding == this) unbind();
        }

        private void send(long sheetId, boolean visible) {
            if (registry == null) return;
            try {
                registry.setForegroundSystemSheet(token, sheetId, visible);
            } catch (RemoteException ignored) {
            }
        }
    }
}
