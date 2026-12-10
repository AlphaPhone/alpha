package ai.alphacompute.ipc;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.SystemClock;
import android.view.Display;

// spec/app/shell/index.md, "On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises"
/** Reports the activity's bottom bar ownership to signed Core from Android lifecycle callbacks. */
public final class ForegroundAppBar {
    private final Activity activity;
    private final Context context;
    private final IBinder token = new Binder();
    private Binding binding;
    private long topSinceNanos;

    public ForegroundAppBar(Activity activity) {
        this.activity = activity;
        this.context = activity.getApplicationContext();
    }

    public void setTopResumed(boolean topResumed) {
        boolean ownsSpace = topResumed && isOnMainDisplay() && !activity.isInMultiWindowMode();
        if (ownsSpace) {
            if (topSinceNanos == 0) topSinceNanos = SystemClock.elapsedRealtimeNanos();
            bind();
        } else {
            if (binding != null) {
                binding.send(false);
                unbind();
            }
            topSinceNanos = 0;
        }
    }

    @SuppressWarnings("deprecation")
    private boolean isOnMainDisplay() {
        return activity.getWindowManager().getDefaultDisplay().getDisplayId() == Display.DEFAULT_DISPLAY;
    }

    private void bind() {
        if (binding != null || !AlphaIpcContract.hasSameSignatureAsCore(context)) return;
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
            send(true);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            registry = null;
        }

        @Override public void onBindingDied(ComponentName name) {
            if (binding != this) return;
            unbind();
            bind();
        }

        @Override public void onNullBinding(ComponentName name) {
            if (binding == this) unbind();
        }

        private void send(boolean visible) {
            if (registry == null) return;
            try {
                registry.setForegroundAppBar(token, topSinceNanos, visible);
            } catch (RemoteException ignored) {
            }
        }
    }
}
