package ai.alphacompute.control;

import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.app.Service;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.input.InputManagerGlobal;
import android.media.ImageReader;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.InputEventInjectionSync;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.view.Display;
import android.view.IWindowManager;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.WindowManagerGlobal;
import android.window.ScreenCapture;
import android.window.ScreenCaptureInternal;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Platform-signed privileged bridge (v2) exposing narrowly scoped display capture,
 * trusted virtual display lifecycle, per-display input injection, and Alpha
 * accessibility toggling solely to verified preinstalled Alpha system packages.
 */
public final class AlphaControlBridgeService extends Service {
    /** Wire protocol version negotiated by AlphaControlBridgeClient. */
    public static final int PROTOCOL_VERSION = 2;

    /** Bitmask capability for unthrottled non-secure display capture. */
    public static final int CAPABILITY_CAPTURE_DISPLAY = 1;

    /** Bitmask capability for low-level key and motion injection. */
    public static final int CAPABILITY_INJECT_EVENTS = 2;

    /** Bitmask capability for toggling Alpha's accessibility service. */
    public static final int CAPABILITY_TOGGLE_ACCESSIBILITY = 4;

    /** Bitmask capability for managed trusted VirtualDisplay lifecycle and launch. */
    public static final int CAPABILITY_VIRTUAL_DISPLAY = 8;

    /** Bitmask capability for targeting input injection at a specific owned display. */
    public static final int CAPABILITY_PER_DISPLAY_INPUT = 16;

    /** Sole authorized client package name for automation, capture, and virtual displays. */
    public static final String ALPHA_PACKAGE = "ai.alphacompute.alphaphone";

    /** Native OS Settings package permitted solely to inspect bridge capabilities and toggle accessibility. */
    public static final String ALPHA_SETTINGS_PACKAGE = "ai.alphacompute.os.settings";

    /** Sole accessibility component that this bridge may toggle. */
    public static final String ALPHA_ACCESSIBILITY_COMPONENT =
            "ai.alphacompute.alphaphone/ai.alphacompute.control.AlphaAccessibilityService";

    /** Legacy shorthand form normalized away when toggling accessibility. */
    private static final String ALPHA_ACCESSIBILITY_SHORTHAND =
            "ai.alphacompute.alphaphone/.control.AlphaAccessibilityService";

    /** SHA-256 certificate digest of Alpha's canonical release signer. */
    static final byte[] ALPHA_SIGNER_SHA256 = new byte[] {
        (byte) 0xed, (byte) 0xbf, (byte) 0xca, (byte) 0xcb,
        (byte) 0x1d, (byte) 0xa6, (byte) 0x89, (byte) 0x00,
        (byte) 0x8b, (byte) 0xf4, (byte) 0xe7, (byte) 0xd6,
        (byte) 0x75, (byte) 0x17, (byte) 0x6c, (byte) 0x30,
        (byte) 0x2d, (byte) 0xec, (byte) 0xf8, (byte) 0x31,
        (byte) 0x61, (byte) 0xa8, (byte) 0x77, (byte) 0xeb,
        (byte) 0x8b, (byte) 0x1d, (byte) 0xe4, (byte) 0xff,
        (byte) 0xae, (byte) 0x04, (byte) 0x45, (byte) 0xed,
    };

    /**
     * SHA-256 certificate digest of the development signer permitted exclusively on
     * {@code userdebug}/{@code eng} builds ({@code Build.IS_DEBUGGABLE}).
     */
    static final String ALPHA_DEBUG_SIGNER_HEX =
            "227ddd0bf51116a69fb6f8f8ceb32ee2df9ed086471bceec4f9a26f48f31d5d5";

    /** Hardcoded guarantee that FLAG_SECURE and DRM layers are never captured. */
    static final boolean CAPTURE_SECURE_LAYERS = false;

    static final int MIN_CAPTURE_WIDTH = 360;
    static final int MAX_CAPTURE_WIDTH = 1440;
    static final int MIN_JPEG_QUALITY = 40;
    static final int MAX_JPEG_QUALITY = 85;

    static final int MAX_VIRTUAL_DISPLAYS = 4;
    static final int MIN_VIRTUAL_WIDTH = 360;
    static final int MAX_VIRTUAL_WIDTH = 1440;
    static final int MIN_VIRTUAL_HEIGHT = 640;
    static final int MAX_VIRTUAL_HEIGHT = 3200;
    static final int MIN_VIRTUAL_DENSITY_DPI = 120;
    static final int MAX_VIRTUAL_DENSITY_DPI = 640;

    /** Platform hidden DisplayManager flag enabling touch input on a virtual display. */
    static final int VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH = 1 << 6;

    /** Platform hidden DisplayManager flag destroying hosted tasks upon display release. */
    static final int VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;

    /** Platform hidden DisplayManager flag marking a virtual display as trusted. */
    static final int VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 << 10;

    private static final Pattern VIRTUAL_DISPLAY_NAME_PATTERN =
            Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,47}$");

    private static final Pattern PACKAGE_NAME_PATTERN =
            Pattern.compile("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$");

    private static final Pattern ACTIVITY_NAME_PATTERN =
            Pattern.compile("^[a-zA-Z0-9_.$]{1,220}$");

    private static final Set<String> BLOCKED_LAUNCH_PACKAGES;
    private static final Map<String, List<String>> BLOCKED_ACTIVITY_SUBSTRINGS;
    private static final Method SET_DISPLAY_ID_METHOD = resolveSetDisplayIdMethod();

    static {
        final Set<String> blocked = new HashSet<>();
        blocked.add("com.android.permissioncontroller");
        blocked.add("com.google.android.permissioncontroller");
        blocked.add("com.android.packageinstaller");
        blocked.add("com.google.android.packageinstaller");
        blocked.add("com.android.credentialmanager");
        blocked.add("com.android.vpndialogs");
        blocked.add("com.android.certinstaller");
        blocked.add("com.android.keychain");
        blocked.add("com.android.managedprovisioning");
        blocked.add("com.android.systemui");
        blocked.add("com.android.settings");
        blocked.add("com.google.android.apps.walletnfcrel");
        blocked.add("proton.android.pass");
        blocked.add("com.x8bit.bitwarden");
        blocked.add("com.onepassword.android");
        blocked.add("com.agilebits.onepassword");
        blocked.add("keepass2android.keepass2android");
        blocked.add("org.keepassxc.android");
        blocked.add("com.kunzisoft.keepass.free");
        blocked.add("com.kunzisoft.keepass.libre");
        blocked.add("com.lastpass.lpandroid");
        blocked.add("com.dashlane");
        blocked.add("com.nordpass.android.app.password.manager");
        blocked.add("com.google.android.apps.authenticator2");
        blocked.add("com.authy.authy");
        blocked.add("com.azure.authenticator");
        blocked.add("com.yubico.yubioath");
        blocked.add("com.beemdevelopment.aegis");
        blocked.add("ai.alphacompute.alphaphone");
        blocked.add("ai.alphacompute.calendar");
        blocked.add("ai.alphacompute.workflows");
        blocked.add("ai.alphacompute.wallet");
        blocked.add("ai.alphacompute.settings");
        blocked.add("ai.alphacompute.native.assistant");
        blocked.add("ai.alphacompute.native.calendar");
        blocked.add("ai.alphacompute.native.workflows");
        blocked.add("ai.alphacompute.native.wallet");
        blocked.add("ai.alphacompute.os.overlay");
        blocked.add("ai.alphacompute.os.settings");
        BLOCKED_LAUNCH_PACKAGES = Collections.unmodifiableSet(blocked);

        final Map<String, List<String>> activities = new HashMap<>();
        activities.put("com.android.vending",
                List.of("PurchaseActivity", "BillingActivity", "FinskyBilling", "AuthActivity", "VerifyApps"));
        activities.put("com.google.android.gms",
                List.of("Auth", "Account", "Credential", "Wallet", "TapAndPay", "Fido", "Security", "Lockscreen"));
        BLOCKED_ACTIVITY_SUBSTRINGS = Collections.unmodifiableMap(activities);
    }

    private static final class ManagedVirtualDisplay {
        final int displayId;
        final String name;
        final VirtualDisplay virtualDisplay;
        final ImageReader imageReader;

        ManagedVirtualDisplay(
                int displayId,
                String name,
                VirtualDisplay virtualDisplay,
                ImageReader imageReader) {
            this.displayId = displayId;
            this.name = name;
            this.virtualDisplay = virtualDisplay;
            this.imageReader = imageReader;
        }

        void release() {
            try {
                virtualDisplay.release();
            } finally {
                imageReader.close();
            }
        }
    }

    private final Object virtualDisplayLock = new Object();
    private final Map<Integer, ManagedVirtualDisplay> virtualDisplays = new ConcurrentHashMap<>();

    private final ExecutorService pipeWriter = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "alpha-bridge-capture");
        thread.setDaemon(true);
        return thread;
    });

    private final IAlphaControlBridge.Stub binder = new IAlphaControlBridge.Stub() {
        @Override
        public int getProtocolVersion() {
            enforceSettingsOrAlphaCaller();
            return PROTOCOL_VERSION;
        }

        @Override
        public int getCapabilities() {
            enforceSettingsOrAlphaCaller();
            return CAPABILITY_CAPTURE_DISPLAY
                    | CAPABILITY_INJECT_EVENTS
                    | CAPABILITY_TOGGLE_ACCESSIBILITY
                    | CAPABILITY_VIRTUAL_DISPLAY
                    | CAPABILITY_PER_DISPLAY_INPUT;
        }

        @Override
        public ParcelFileDescriptor captureDisplay(int displayId, int maxWidth, int jpegQuality) {
            enforceAlphaCaller();
            if (!isTargetDisplayAllowed(displayId, virtualDisplays.keySet())
                    || maxWidth <= 0
                    || jpegQuality <= 0) {
                return null;
            }
            final int boundedWidth = clampMaxWidth(maxWidth);
            final int boundedQuality = clampJpegQuality(jpegQuality);
            final long token = Binder.clearCallingIdentity();
            try {
                if (!isDeviceUnlocked()) {
                    return null;
                }
                return captureDisplayUnlocked(displayId, boundedWidth, boundedQuality);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean injectKeyEvent(int keyCode, int metaState, int action) {
            return injectKeyEventOnDisplay(Display.DEFAULT_DISPLAY, keyCode, metaState, action);
        }

        @Override
        public boolean injectMotionEvent(
                int action, float x, float y, long downTime, long eventTime) {
            return injectMotionEventOnDisplay(
                    Display.DEFAULT_DISPLAY, action, x, y, downTime, eventTime);
        }

        @Override
        public boolean setAlphaAccessibilityEnabled(boolean enabled) {
            enforceSettingsOrAlphaCaller();
            final long token = Binder.clearCallingIdentity();
            try {
                final ContentResolver resolver = getContentResolver();
                final String current = Settings.Secure.getString(
                        resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                final String updated = updateEnabledAccessibilityServices(current, enabled);
                final boolean wroteServices = Settings.Secure.putString(
                        resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, updated);
                if (!wroteServices) {
                    return false;
                }
                final int accessibilityEnabled = updated.isEmpty() ? 0 : 1;
                return Settings.Secure.putInt(
                        resolver, Settings.Secure.ACCESSIBILITY_ENABLED, accessibilityEnabled);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public int createVirtualDisplay(String name, int width, int height, int densityDpi) {
            enforceAlphaCaller();
            if (!isValidVirtualDisplayName(name)
                    || !isValidVirtualDisplayGeometry(width, height, densityDpi)) {
                return Display.INVALID_DISPLAY;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                if (!isDeviceUnlocked()) {
                    return Display.INVALID_DISPLAY;
                }
                return createVirtualDisplayUnlocked(name.trim(), width, height, densityDpi);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean releaseVirtualDisplay(int displayId) {
            enforceAlphaCaller();
            if (displayId <= Display.DEFAULT_DISPLAY) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                final ManagedVirtualDisplay removed;
                synchronized (virtualDisplayLock) {
                    removed = virtualDisplays.remove(displayId);
                }
                if (removed == null) {
                    return false;
                }
                removed.release();
                return true;
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean launchPackageOnDisplay(
                int displayId, String packageName, String activityName) {
            enforceAlphaCaller();
            if (!isTargetDisplayAllowed(displayId, virtualDisplays.keySet())
                    || !isValidPackageName(packageName)
                    || isBlockedLaunchTarget(packageName, activityName)) {
                return false;
            }
            final String trimmedActivity = activityName == null ? "" : activityName.trim();
            if (!trimmedActivity.isEmpty() && !isValidActivityClassName(trimmedActivity)) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                if (!isDeviceUnlocked()) {
                    return false;
                }
                return launchPackageOnDisplayUnlocked(
                        displayId, packageName.trim(), trimmedActivity);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public int[] listVirtualDisplays() {
            enforceAlphaCaller();
            return sortedDisplayIds(virtualDisplays.keySet());
        }

        @Override
        public boolean injectKeyEventOnDisplay(
                int displayId, int keyCode, int metaState, int action) {
            enforceAlphaCaller();
            if (!isTargetDisplayAllowed(displayId, virtualDisplays.keySet())
                    || !isAllowedKeyCode(keyCode)
                    || !isAllowedKeyAction(action)) {
                return false;
            }
            final int normalizedMeta = KeyEvent.normalizeMetaState(metaState);
            final long token = Binder.clearCallingIdentity();
            try {
                if (!isDeviceUnlocked()) {
                    return false;
                }
                final InputManagerGlobal inputManager = InputManagerGlobal.getInstance();
                if (inputManager == null) {
                    return false;
                }
                final long now = SystemClock.uptimeMillis();
                final KeyEvent event = new KeyEvent(
                        now,
                        now,
                        action,
                        keyCode,
                        0,
                        normalizedMeta,
                        KeyCharacterMapCompat.VIRTUAL_KEYBOARD,
                        0,
                        0,
                        InputDevice.SOURCE_KEYBOARD);
                if (displayId != Display.DEFAULT_DISPLAY && !applyEventDisplayId(event, displayId)) {
                    return false;
                }
                return inputManager.injectInputEvent(
                        event, InputEventInjectionSync.WAIT_FOR_FINISHED);
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }

        @Override
        public boolean injectMotionEventOnDisplay(
                int displayId, int action, float x, float y, long downTime, long eventTime) {
            enforceAlphaCaller();
            if (!isTargetDisplayAllowed(displayId, virtualDisplays.keySet())
                    || !isAllowedMotionAction(action)
                    || !isValidCoordinate(x, y)
                    || downTime <= 0L
                    || eventTime < downTime) {
                return false;
            }
            final long token = Binder.clearCallingIdentity();
            try {
                if (!isDeviceUnlocked()) {
                    return false;
                }
                final InputManagerGlobal inputManager = InputManagerGlobal.getInstance();
                if (inputManager == null) {
                    return false;
                }
                final MotionEvent event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0);
                try {
                    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    if (displayId != Display.DEFAULT_DISPLAY
                            && !applyEventDisplayId(event, displayId)) {
                        return false;
                    }
                    return inputManager.injectInputEvent(
                            event, InputEventInjectionSync.WAIT_FOR_FINISHED);
                } finally {
                    event.recycle();
                }
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
    };

    private static final class KeyCharacterMapCompat {
        static final int VIRTUAL_KEYBOARD = -1;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        releaseAllVirtualDisplays();
        pipeWriter.shutdownNow();
        super.onDestroy();
    }

    /** Releases every managed virtual display owned by this bridge service. */
    private void releaseAllVirtualDisplays() {
        final List<ManagedVirtualDisplay> snapshot;
        synchronized (virtualDisplayLock) {
            snapshot = new ArrayList<>(virtualDisplays.values());
            virtualDisplays.clear();
        }
        for (ManagedVirtualDisplay managed : snapshot) {
            try {
                managed.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** Creates and registers a trusted non-secure VirtualDisplay for background control. */
    private int createVirtualDisplayUnlocked(
            String sanitizedName, int width, int height, int densityDpi) {
        final DisplayManager displayManager = getSystemService(DisplayManager.class);
        if (displayManager == null) {
            return Display.INVALID_DISPLAY;
        }
        synchronized (virtualDisplayLock) {
            if (virtualDisplays.size() >= MAX_VIRTUAL_DISPLAYS) {
                return Display.INVALID_DISPLAY;
            }
            final ImageReader imageReader = ImageReader.newInstance(
                    width, height, PixelFormat.RGBA_8888, 2);
            final VirtualDisplay virtualDisplay;
            try {
                virtualDisplay = displayManager.createVirtualDisplay(
                        "alpha-vd-" + sanitizedName,
                        width,
                        height,
                        densityDpi,
                        imageReader.getSurface(),
                        virtualDisplayFlags());
            } catch (RuntimeException creationFailure) {
                imageReader.close();
                return Display.INVALID_DISPLAY;
            }
            if (virtualDisplay == null || virtualDisplay.getDisplay() == null) {
                if (virtualDisplay != null) {
                    virtualDisplay.release();
                }
                imageReader.close();
                return Display.INVALID_DISPLAY;
            }
            final int displayId = virtualDisplay.getDisplay().getDisplayId();
            if (displayId <= Display.DEFAULT_DISPLAY || virtualDisplays.containsKey(displayId)) {
                virtualDisplay.release();
                imageReader.close();
                return Display.INVALID_DISPLAY;
            }
            virtualDisplays.put(
                    displayId,
                    new ManagedVirtualDisplay(displayId, sanitizedName, virtualDisplay, imageReader));
            return displayId;
        }
    }

    /** Launches an allowlisted package or activity onto {@code displayId}. */
    private boolean launchPackageOnDisplayUnlocked(
            int displayId, String packageName, String activityName) {
        final Intent intent;
        if (!activityName.isEmpty()) {
            final String resolvedClass = activityName.startsWith(".")
                    ? packageName + activityName
                    : activityName;
            intent = new Intent(Intent.ACTION_MAIN);
            intent.setComponent(new ComponentName(packageName, resolvedClass));
        } else {
            final PackageManager pm = getPackageManager();
            if (pm == null) {
                return false;
            }
            intent = pm.getLaunchIntentForPackage(packageName);
            if (intent == null) {
                return false;
            }
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (displayId != Display.DEFAULT_DISPLAY) {
            intent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        }
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchDisplayId(displayId);
        try {
            startActivity(intent, options.toBundle());
            return true;
        } catch (ActivityNotFoundException | SecurityException | IllegalArgumentException failed) {
            return false;
        }
    }

    /**
     * Enforces that the IPC caller is exclusively the preinstalled system copy of
     * Alpha Core signed by Alpha's canonical certificate.
     */
    private void enforceAlphaCaller() {
        enforceCaller(false);
    }

    /**
     * Enforces that the IPC caller is exclusively preinstalled Alpha Core or native
     * Alpha OS Settings signed by Alpha's canonical certificate.
     */
    private void enforceSettingsOrAlphaCaller() {
        enforceCaller(true);
    }

    /** Returns true when {@code packageName} is permitted for the requested bridge surface. */
    static boolean isAuthorizedCallerPackage(String packageName, boolean allowSettings) {
        return ALPHA_PACKAGE.equals(packageName)
                || (allowSettings && ALPHA_SETTINGS_PACKAGE.equals(packageName));
    }

    /** Verifies single-package UID identity, system-partition residency, and Alpha certificate pinning. */
    private void enforceCaller(boolean allowSettings) {
        final int callingUid = Binder.getCallingUid();
        if (callingUid <= 0) {
            throw new SecurityException("Invalid calling UID");
        }
        final PackageManager pm = getPackageManager();
        final String[] callerPackages = pm.getPackagesForUid(callingUid);
        if (callerPackages == null || callerPackages.length != 1
                || !isAuthorizedCallerPackage(callerPackages[0], allowSettings)) {
            throw new SecurityException("Caller UID does not belong exclusively to Alpha");
        }
        final String callerPackage = callerPackages[0];
        final PackageInfo pkgInfo;
        try {
            pkgInfo = pm.getPackageInfo(
                    callerPackage,
                    PackageManager.MATCH_SYSTEM_ONLY | PackageManager.GET_SIGNING_CERTIFICATES);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new SecurityException("Preinstalled Alpha package not found", missing);
        }
        if (pkgInfo == null || pkgInfo.applicationInfo == null
                || pkgInfo.applicationInfo.uid != callingUid
                || !pkgInfo.applicationInfo.enabled) {
            throw new SecurityException("Alpha package UID or enabled state mismatch");
        }
        final int flags = pkgInfo.applicationInfo.flags;
        final boolean isSystem =
                (flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))
                        != 0;
        final boolean isSuspended = (flags & ApplicationInfo.FLAG_SUSPENDED) != 0;
        if (!isSystem || isSuspended) {
            throw new SecurityException("Alpha package must be an active system app");
        }
        final boolean matchesReleaseCert = pm.hasSigningCertificate(
                callerPackage, ALPHA_SIGNER_SHA256, PackageManager.CERT_INPUT_SHA256);
        final boolean isDebuggableBuild = isDebuggableBuild();
        final boolean matchesDebugCert = isDebuggableBuild
                && pm.hasSigningCertificate(
                        callerPackage,
                        decodeHexDigest(ALPHA_DEBUG_SIGNER_HEX),
                        PackageManager.CERT_INPUT_SHA256);
        if (pkgInfo.signingInfo == null
                || pkgInfo.signingInfo.hasMultipleSigners()
                || !isAuthorizedSigner(isDebuggableBuild, matchesReleaseCert, matchesDebugCert)) {
            throw new SecurityException("Alpha signing certificate verification failed");
        }
    }

    /**
     * Returns true only when the running OS build is a debuggable {@code userdebug} or
     * {@code eng} image and {@code Build.IS_DEBUGGABLE} is true (fails closed on {@code user}
     * builds or if the hidden field is unavailable).
     */
    static boolean isDebuggableBuild() {
        if (!"userdebug".equals(Build.TYPE) && !"eng".equals(Build.TYPE)) {
            return false;
        }
        try {
            return Build.class.getField("IS_DEBUGGABLE").getBoolean(null);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    /**
     * Authorizes the release signer unconditionally and the debug signer solely when
     * {@code isDebuggableBuild} is true; {@code user} builds accept only the release signer.
     */
    static boolean isAuthorizedSigner(
            boolean isDebuggableBuild, boolean matchesReleaseCert, boolean matchesDebugCert) {
        return matchesReleaseCert || (isDebuggableBuild && matchesDebugCert);
    }

    /** Decodes a 64-character lowercase hexadecimal SHA-256 digest into 32 bytes. */
    static byte[] decodeHexDigest(String hex) {
        if (hex == null || hex.length() != 64) {
            throw new IllegalArgumentException("Expected 64-char SHA-256 hex digest");
        }
        final byte[] out = new byte[32];
        for (int index = 0; index < 32; index++) {
            final int hi = Character.digit(hex.charAt(index * 2), 16);
            final int lo = Character.digit(hex.charAt(index * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex digit in SHA-256 digest");
            }
            out[index] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    /** Returns true only when keyguard is dismissed and the user storage is unlocked. */
    private boolean isDeviceUnlocked() {
        final KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        final UserManager userManager = getSystemService(UserManager.class);
        return keyguard != null
                && userManager != null
                && !keyguard.isKeyguardLocked()
                && !keyguard.isDeviceLocked()
                && userManager.isUserUnlocked();
    }

    /** Captures a display frame with secure and protected layers redacted into a JPEG pipe. */
    private ParcelFileDescriptor captureDisplayUnlocked(
            int displayId, int boundedWidth, int boundedQuality) {
        final IWindowManager windowManager = WindowManagerGlobal.getWindowManagerService();
        if (windowManager == null) {
            return null;
        }
        final int securePolicy = CAPTURE_SECURE_LAYERS
                ? ScreenCapture.ScreenCaptureParams.SECURE_CONTENT_POLICY_CAPTURE
                : ScreenCapture.ScreenCaptureParams.SECURE_CONTENT_POLICY_REDACT;
        final ScreenCaptureInternal.CaptureArgs captureArgs =
                new ScreenCaptureInternal.CaptureArgs.Builder<>()
                        .setSecureContentPolicy(securePolicy)
                        .setProtectedContentPolicy(
                                ScreenCapture.ScreenCaptureParams.PROTECTED_CONTENT_POLICY_REDACT)
                        .build();
        final ScreenCaptureInternal.SynchronousScreenCaptureListener listener =
                ScreenCaptureInternal.createSyncCaptureListener();
        try {
            windowManager.captureDisplay(displayId, captureArgs, listener);
        } catch (RemoteException remoteFailure) {
            return null;
        }
        final ScreenCaptureInternal.ScreenshotHardwareBuffer screenshot = listener.getBuffer();
        if (screenshot == null) {
            return null;
        }
        final HardwareBuffer hardwareBuffer = screenshot.getHardwareBuffer();
        if (hardwareBuffer == null) {
            return null;
        }
        if (screenshot.containsSecureLayers()) {
            hardwareBuffer.close();
            return null;
        }
        final Bitmap captured = screenshot.asBitmap();
        hardwareBuffer.close();
        if (captured == null) {
            return null;
        }
        final Bitmap software = captured.copy(Bitmap.Config.ARGB_8888, false);
        captured.recycle();
        if (software == null) {
            return null;
        }
        final Bitmap outputBitmap = scaleBitmapToMaxWidth(software, boundedWidth);
        if (outputBitmap != software) {
            software.recycle();
        }
        final ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException ioFailure) {
            outputBitmap.recycle();
            return null;
        }
        final ParcelFileDescriptor readEnd = pipe[0];
        final ParcelFileDescriptor writeEnd = pipe[1];
        pipeWriter.execute(() -> {
            try (OutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)) {
                outputBitmap.compress(Bitmap.CompressFormat.JPEG, boundedQuality, stream);
                stream.flush();
            } catch (IOException ignored) {
            } finally {
                outputBitmap.recycle();
            }
        });
        return readEnd;
    }

    /** Scales a bitmap down proportionally when wider than {@code maxWidth}. */
    private static Bitmap scaleBitmapToMaxWidth(Bitmap source, int maxWidth) {
        final int width = source.getWidth();
        final int height = source.getHeight();
        if (width <= 0 || height <= 0 || width <= maxWidth) {
            return source;
        }
        final int targetHeight = Math.max(1, Math.round((float) height * maxWidth / width));
        return Bitmap.createScaledBitmap(source, maxWidth, targetHeight, true);
    }

    /** Returns the platform VirtualDisplay flags for a trusted, private, non-secure display. */
    static int virtualDisplayFlags() {
        return DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                | VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
                | VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
                | VIRTUAL_DISPLAY_FLAG_TRUSTED;
    }

    /** Returns true only when {@code displayId} is DEFAULT_DISPLAY or an owned virtual display. */
    static boolean isTargetDisplayAllowed(int displayId, Collection<Integer> ownedDisplayIds) {
        if (displayId == Display.DEFAULT_DISPLAY) {
            return true;
        }
        return displayId > Display.DEFAULT_DISPLAY
                && ownedDisplayIds != null
                && ownedDisplayIds.contains(displayId);
    }

    /** Returns a deterministically sorted array of owned virtual display ids. */
    static int[] sortedDisplayIds(Collection<Integer> ownedDisplayIds) {
        if (ownedDisplayIds == null || ownedDisplayIds.isEmpty()) {
            return new int[0];
        }
        final int[] ids = new int[ownedDisplayIds.size()];
        int idx = 0;
        for (Integer id : ownedDisplayIds) {
            if (id != null && id > Display.DEFAULT_DISPLAY) {
                ids[idx++] = id;
            }
        }
        final int[] trimmed = idx == ids.length ? ids : Arrays.copyOf(ids, idx);
        Arrays.sort(trimmed);
        return trimmed;
    }

    /** Validates virtual display names as short alphanumeric/slug identifiers. */
    static boolean isValidVirtualDisplayName(String name) {
        return name != null && VIRTUAL_DISPLAY_NAME_PATTERN.matcher(name.trim()).matches();
    }

    /** Validates virtual display geometry within safe display memory bounds. */
    static boolean isValidVirtualDisplayGeometry(int width, int height, int densityDpi) {
        return width >= MIN_VIRTUAL_WIDTH
                && width <= MAX_VIRTUAL_WIDTH
                && height >= MIN_VIRTUAL_HEIGHT
                && height <= MAX_VIRTUAL_HEIGHT
                && densityDpi >= MIN_VIRTUAL_DENSITY_DPI
                && densityDpi <= MAX_VIRTUAL_DENSITY_DPI;
    }

    /** Validates an Android application package name. */
    static boolean isValidPackageName(String packageName) {
        if (packageName == null) {
            return false;
        }
        final String trimmed = packageName.trim();
        return trimmed.length() <= 160 && PACKAGE_NAME_PATTERN.matcher(trimmed).matches();
    }

    /** Validates an optional activity class name for explicit display launch. */
    static boolean isValidActivityClassName(String activityName) {
        return activityName != null && ACTIVITY_NAME_PATTERN.matcher(activityName.trim()).matches();
    }

    /** Returns true when {@code packageName} or {@code activityName} is blocked from bridge launch. */
    static boolean isBlockedLaunchTarget(String packageName, String activityName) {
        if (packageName == null) {
            return true;
        }
        final String pkg = packageName.trim();
        if (pkg.isEmpty() || BLOCKED_LAUNCH_PACKAGES.contains(pkg)) {
            return true;
        }
        final List<String> markers = BLOCKED_ACTIVITY_SUBSTRINGS.get(pkg);
        if (markers == null || activityName == null) {
            return false;
        }
        final String activity = activityName.trim().toLowerCase(Locale.ROOT);
        if (activity.isEmpty()) {
            return false;
        }
        for (String marker : markers) {
            if (activity.contains(marker.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** Resolves hidden platform {@code InputEvent.setDisplayId(int)} for per-display injection. */
    private static Method resolveSetDisplayIdMethod() {
        try {
            return InputEvent.class.getMethod("setDisplayId", int.class);
        } catch (NoSuchMethodException unavailable) {
            return null;
        }
    }

    /** Sets the target display id on an {@link InputEvent} when targeting a virtual display. */
    private static boolean applyEventDisplayId(InputEvent event, int displayId) {
        if (SET_DISPLAY_ID_METHOD == null) {
            return false;
        }
        try {
            SET_DISPLAY_ID_METHOD.invoke(event, displayId);
            return true;
        } catch (ReflectiveOperationException failed) {
            return false;
        }
    }

    /** Clamps requested capture width to the permitted range. */
    static int clampMaxWidth(int maxWidth) {
        return Math.max(MIN_CAPTURE_WIDTH, Math.min(MAX_CAPTURE_WIDTH, maxWidth));
    }

    /** Clamps requested JPEG quality to the permitted range. */
    static int clampJpegQuality(int jpegQuality) {
        return Math.max(MIN_JPEG_QUALITY, Math.min(MAX_JPEG_QUALITY, jpegQuality));
    }

    /** Returns true only for explicitly allowlisted navigation and editing keycodes. */
    static boolean isAllowedKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_DEL:
            case KeyEvent.KEYCODE_TAB:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SEARCH:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
                return true;
            default:
                return false;
        }
    }

    /** Returns true only for key down and key up actions. */
    static boolean isAllowedKeyAction(int action) {
        return action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP;
    }

    /** Returns true only for primary touch down, move, up, and cancel actions. */
    static boolean isAllowedMotionAction(int action) {
        return action == MotionEvent.ACTION_DOWN
                || action == MotionEvent.ACTION_MOVE
                || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_CANCEL;
    }

    /** Returns true when touch coordinates are finite and non-negative. */
    static boolean isValidCoordinate(float x, float y) {
        return Float.isFinite(x) && Float.isFinite(y) && x >= 0.0f && y >= 0.0f;
    }

    /**
     * Adds or removes strictly Alpha's accessibility component from a colon-delimited
     * {@code enabled_accessibility_services} value without modifying any other service.
     */
    static String updateEnabledAccessibilityServices(String currentValue, boolean enabled) {
        final List<String> entries = new ArrayList<>();
        if (currentValue != null && !currentValue.isEmpty()) {
            for (String raw : currentValue.split(":")) {
                final String entry = raw.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                if (ALPHA_ACCESSIBILITY_COMPONENT.equals(entry)
                        || ALPHA_ACCESSIBILITY_SHORTHAND.equals(entry)) {
                    continue;
                }
                if (!entries.contains(entry)) {
                    entries.add(entry);
                }
            }
        }
        if (enabled) {
            entries.add(ALPHA_ACCESSIBILITY_COMPONENT);
        }
        return String.join(":", entries);
    }
}
