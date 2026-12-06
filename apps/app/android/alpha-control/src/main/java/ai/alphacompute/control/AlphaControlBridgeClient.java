// spec/app/control/index.md, "The phone reports its native control tier, and losing access or privilege revokes any incompatible active lease, releases any virtual display, and halts pending work"
package ai.alphacompute.control;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.view.Display;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Verifies and binds the optional platform-signed AOSP AlphaControlBridge service (Tier 2, v1/v2).
 * Falls back cleanly to disconnected state on stock Android (Tier 1).
 */
public final class AlphaControlBridgeClient {
    /** Package name of the platform-signed AOSP control bridge. */
    public static final String BRIDGE_PACKAGE = "ai.alphacompute.controlbridge";

    /** Component class name of the platform-signed AOSP control bridge service. */
    public static final String BRIDGE_CLASS = "ai.alphacompute.control.AlphaControlBridgeService";

    /** Minimum supported AIDL wire protocol version (v1 backwards compatibility). */
    public static final int MIN_PROTOCOL_VERSION = 1;

    /** Latest supported AIDL wire protocol version (v2 adds trusted VirtualDisplay & per-display input). */
    public static final int EXPECTED_PROTOCOL_VERSION = 2;

    /** Capability bitmask for unthrottled display capture with captureSecureLayers=false. */
    public static final int CAP_CAPTURE_DISPLAY = 1;

    /** Capability bitmask for privileged INJECT_EVENTS key/motion injection. */
    public static final int CAP_INJECT_EVENTS = 2;

    /** Capability bitmask for owner-initiated AccessibilityService enable/disable toggle. */
    public static final int CAP_TOGGLE_ACCESSIBILITY = 4;

    /** Capability bitmask for managed trusted VirtualDisplay lifecycle and launch (v2). */
    public static final int CAP_VIRTUAL_DISPLAY = 8;

    /** Capability bitmask for per-display input injection targeting owned virtual displays (v2). */
    public static final int CAP_PER_DISPLAY_INPUT = 16;

    private static final int MAX_CAPTURE_BYTES = 1_400_000;

    private final Context appContext;
    private final Object bindLock = new Object();
    private final AtomicReference<IAlphaControlBridge> binderRef = new AtomicReference<>();
    private final AtomicReference<Integer> capabilitiesRef = new AtomicReference<>(0);
    private final AtomicReference<Integer> protocolVersionRef = new AtomicReference<>(0);
    private boolean bound;
    private CountDownLatch connectLatch = new CountDownLatch(1);

    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            IAlphaControlBridge proxy = IAlphaControlBridge.Stub.asInterface(service);
            int version = 0;
            int caps = 0;
            boolean valid = false;
            try {
                version = proxy == null ? 0 : proxy.getProtocolVersion();
                if (proxy != null && version >= MIN_PROTOCOL_VERSION && version <= EXPECTED_PROTOCOL_VERSION) {
                    caps = proxy.getCapabilities();
                    valid = true;
                }
            } catch (RemoteException | SecurityException unavailable) {
                valid = false;
            }
            CountDownLatch latch;
            synchronized (bindLock) {
                if (valid && bound) {
                    protocolVersionRef.set(version);
                    capabilitiesRef.set(caps);
                    binderRef.set(proxy);
                } else {
                    clearBindingState();
                }
                latch = connectLatch;
            }
            latch.countDown();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            synchronized (bindLock) {
                clearBindingState();
            }
        }

        @Override
        public void onBindingDied(ComponentName name) {
            releaseDeadBinding();
        }

        @Override
        public void onNullBinding(ComponentName name) {
            releaseDeadBinding();
        }
    };

    private void releaseDeadBinding() {
        CountDownLatch latch;
        synchronized (bindLock) {
            if (bound) {
                try {
                    appContext.unbindService(connection);
                } catch (IllegalArgumentException ignored) {
                    bound = false;
                }
                bound = false;
            }
            clearBindingState();
            latch = connectLatch;
        }
        latch.countDown();
    }

    /** Create a bridge client scoped to the application context. */
    public AlphaControlBridgeClient(Context context) {
        this.appContext = context.getApplicationContext();
    }

    private void clearBindingState() {
        binderRef.set(null);
        capabilitiesRef.set(0);
        protocolVersionRef.set(0);
    }

    /** Verify that the installed bridge APK is a system package signed with the platform certificate. */
    public static boolean isVerifiedPlatformBridgeInstalled(PackageManager pm) {
        if (pm == null) return false;
        try {
            PackageInfo info = pm.getPackageInfo(BRIDGE_PACKAGE, PackageManager.MATCH_SYSTEM_ONLY);
            if (info == null || info.applicationInfo == null) return false;
            int flags = info.applicationInfo.flags;
            boolean isSystem = (flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            if (!isSystem || !info.applicationInfo.enabled) return false;
            return pm.checkSignatures("android", BRIDGE_PACKAGE) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    /** Attempt to verify and bind the Tier-2 bridge, skipping blocking await if called on the main thread. */
    public boolean connect(long timeoutMs) {
        if (isConnected()) return true;
        if (!isVerifiedPlatformBridgeInstalled(appContext.getPackageManager())) return false;
        CountDownLatch latch;
        synchronized (bindLock) {
            if (isConnected()) return true;
            if (!bound) {
                connectLatch = new CountDownLatch(1);
                Intent intent = new Intent();
                intent.setComponent(new ComponentName(BRIDGE_PACKAGE, BRIDGE_CLASS));
                try {
                    bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE);
                } catch (SecurityException refused) {
                    bound = false;
                    return false;
                }
                if (!bound) return false;
            }
            latch = connectLatch;
        }
        if (isMainThread()) return isConnected();
        try {
            latch.await(Math.max(50L, timeoutMs), TimeUnit.MILLISECONDS);
            return isConnected();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static boolean isMainThread() {
        Looper main = Looper.getMainLooper();
        return main != null && Looper.myLooper() == main;
    }

    /** Disconnect from the bridge if bound. */
    public void disconnect() {
        CountDownLatch latch;
        synchronized (bindLock) {
            if (bound) {
                try {
                    appContext.unbindService(connection);
                } catch (IllegalArgumentException ignored) {
                    bound = false;
                }
                bound = false;
            }
            clearBindingState();
            latch = connectLatch;
        }
        latch.countDown();
    }

    /** Whether a protocol-verified platform bridge is currently connected. */
    public boolean isConnected() {
        IAlphaControlBridge proxy = binderRef.get();
        return proxy != null && proxy.asBinder().isBinderAlive();
    }

    /** Return the negotiated protocol version (0 if disconnected, 1 or 2 when connected). */
    public int protocolVersion() {
        return isConnected() ? protocolVersionRef.get() : 0;
    }

    /** Return the cached capability bitmask reported by the verified bridge. */
    public int capabilities() {
        return isConnected() ? capabilitiesRef.get() : 0;
    }

    /** Whether the connected bridge supports unthrottled display capture. */
    public boolean supportsCaptureDisplay() {
        return (capabilities() & CAP_CAPTURE_DISPLAY) != 0;
    }

    /** Whether the connected bridge supports privileged input injection. */
    public boolean supportsInjectEvents() {
        return (capabilities() & CAP_INJECT_EVENTS) != 0;
    }

    /** Whether the connected v2 bridge supports managed trusted VirtualDisplays. */
    public boolean supportsVirtualDisplay() {
        return protocolVersion() >= 2 && (capabilities() & CAP_VIRTUAL_DISPLAY) != 0;
    }

    /** Whether the connected v2 bridge supports per-display key/motion injection. */
    public boolean supportsPerDisplayInput() {
        return protocolVersion() >= 2 && (capabilities() & CAP_PER_DISPLAY_INPUT) != 0;
    }

    /** Capture display image bytes via the platform bridge (always non-secure layers only). */
    public byte[] captureDisplayBytes(int displayId, int maxWidth, int jpegQuality) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsCaptureDisplay()) return null;
        if (displayId != Display.DEFAULT_DISPLAY && !supportsVirtualDisplay()) return null;
        try (ParcelFileDescriptor pfd = proxy.captureDisplay(displayId, maxWidth, jpegQuality)) {
            if (pfd == null) return null;
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16_384];
                int read;
                int total = 0;
                while ((read = in.read(buf)) >= 0) {
                    total += read;
                    if (total > MAX_CAPTURE_BYTES) return null;
                    out.write(buf, 0, read);
                }
                return out.toByteArray();
            }
        } catch (RemoteException | IOException | SecurityException failed) {
            return null;
        }
    }

    /** Inject an allowlisted key event on the default display via the platform bridge. */
    public boolean injectKeyEvent(int keyCode, int metaState, int action) {
        return injectKeyEventOnDisplay(Display.DEFAULT_DISPLAY, keyCode, metaState, action);
    }

    /** Inject an allowlisted key event on a specific owned display (v2) or default display (v1/v2). */
    public boolean injectKeyEventOnDisplay(int displayId, int keyCode, int metaState, int action) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsInjectEvents()) return false;
        try {
            if (supportsPerDisplayInput()) {
                return proxy.injectKeyEventOnDisplay(displayId, keyCode, metaState, action);
            }
            if (displayId != Display.DEFAULT_DISPLAY) return false;
            return proxy.injectKeyEvent(keyCode, metaState, action);
        } catch (RemoteException | SecurityException failed) {
            return false;
        }
    }

    /** Inject a raw motion event on the default display via the platform bridge. */
    public boolean injectMotionEvent(int action, float x, float y, long downTime, long eventTime) {
        return injectMotionEventOnDisplay(Display.DEFAULT_DISPLAY, action, x, y, downTime, eventTime);
    }

    /** Inject a raw motion event on a specific owned display (v2) or default display (v1/v2). */
    public boolean injectMotionEventOnDisplay(
        int displayId, int action, float x, float y, long downTime, long eventTime
    ) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsInjectEvents()) return false;
        try {
            if (supportsPerDisplayInput()) {
                return proxy.injectMotionEventOnDisplay(displayId, action, x, y, downTime, eventTime);
            }
            if (displayId != Display.DEFAULT_DISPLAY) return false;
            return proxy.injectMotionEvent(action, x, y, downTime, eventTime);
        } catch (RemoteException | SecurityException failed) {
            return false;
        }
    }

    /** Create a trusted non-secure VirtualDisplay on the v2 platform bridge. */
    public int createVirtualDisplay(String name, int width, int height, int densityDpi) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsVirtualDisplay()) return Display.INVALID_DISPLAY;
        try {
            return proxy.createVirtualDisplay(name, width, height, densityDpi);
        } catch (RemoteException | SecurityException failed) {
            return Display.INVALID_DISPLAY;
        }
    }

    /** Release a previously created VirtualDisplay on the v2 platform bridge. */
    public boolean releaseVirtualDisplay(int displayId) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsVirtualDisplay() || displayId <= Display.DEFAULT_DISPLAY) return false;
        try {
            return proxy.releaseVirtualDisplay(displayId);
        } catch (RemoteException | SecurityException failed) {
            return false;
        }
    }

    /** Launch an allowlisted package/activity onto {@code displayId} via the v2 platform bridge. */
    public boolean launchPackageOnDisplay(int displayId, String packageName, String activityName) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsVirtualDisplay()) return false;
        try {
            return proxy.launchPackageOnDisplay(displayId, packageName, activityName == null ? "" : activityName);
        } catch (RemoteException | SecurityException failed) {
            return false;
        }
    }

    /** Return sorted active VirtualDisplay ids owned by the v2 platform bridge. */
    public int[] listVirtualDisplays() {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || !supportsVirtualDisplay()) return new int[0];
        try {
            int[] ids = proxy.listVirtualDisplays();
            return ids == null ? new int[0] : ids;
        } catch (RemoteException | SecurityException failed) {
            return new int[0];
        }
    }

    /** Toggle Alpha's own AccessibilityService on or off after explicit owner consent. */
    public boolean setAlphaAccessibilityEnabled(boolean enabled) {
        IAlphaControlBridge proxy = binderRef.get();
        if (proxy == null || (capabilities() & CAP_TOGGLE_ACCESSIBILITY) == 0) return false;
        try {
            return proxy.setAlphaAccessibilityEnabled(enabled);
        } catch (RemoteException | SecurityException failed) {
            return false;
        }
    }
}
