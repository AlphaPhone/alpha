package ai.alphacompute.control;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import java.io.File;
import java.lang.reflect.Method;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Capability probe and RAM-coordinated launcher for Android Virtualization Framework (AVF)
 * Linux Terminal ({@code com.android.virtualization.terminal}) and pKVM ({@code pvmfw}).
 *
 * <p>On 8 GB-tier devices (such as Pixel 10a) or when available memory is low, this bridge
 * invokes the caller's local LLM eviction hook before starting {@code VmTerminalApp} so
 * resident local model weights are released prior to crosvm guest RAM allocation.
 */
public final class AvfTerminalBridge {
    public static final String TERMINAL_PACKAGE = "com.android.virtualization.terminal";
    public static final String FEATURE_VIRTUALIZATION_FRAMEWORK = "android.software.virtualization_framework";
    public static final int CAPABILITY_PROTECTED_VM = 1;
    public static final int CAPABILITY_NON_PROTECTED_VM = 2;
    public static final long CONSTRAINED_RAM_CEILING_MB = 9_216L;
    public static final long VM_SAFE_AVAILABLE_RAM_MB = 3_584L;

    /** Resolution state for the AVF Linux Terminal workload on this device. */
    public enum Availability {
        READY("ready", "Ready"),
        NEEDS_ENABLE_IN_DEVELOPER_OPTIONS("needs_enable", "Enable in Developer Options"),
        NOT_INSTALLED("not_installed", "Not installed"),
        UNSUPPORTED_DEVICE("unsupported", "Unsupported");

        private final String wireValue;
        private final String label;

        Availability(String wireValue, String label) {
            this.wireValue = wireValue;
            this.label = label;
        }

        public String wireValue() {
            return wireValue;
        }

        public String label() {
            return label;
        }
    }

    /** Result of inspecting a single package via {@link PackageManager}. */
    public record PackageProbe(boolean installed, boolean enabled, boolean launchable) {
        public static PackageProbe absent() {
            return new PackageProbe(false, false, false);
        }
    }

    /** Point-in-time memory reading from {@link ActivityManager.MemoryInfo}. */
    public record MemorySnapshot(long totalRamMb, long availableRamMb, boolean lowMemory, long thresholdMb) {
        public static MemorySnapshot unknown() {
            return new MemorySnapshot(0L, -1L, false, 0L);
        }
    }

    /** Real Android OS probe and activity launch seam (overridable in JVM unit tests). */
    public interface Environment {
        int sdkInt();
        boolean hasVirtualizationFeature();
        int vmCapabilities();
        boolean hasKvmDevice();
        String systemProperty(String key);
        PackageProbe probePackage(String packageName);
        MemorySnapshot memorySnapshot();
        boolean startTerminalActivity();
        boolean openDeveloperOptions();
    }

    /** Immutable AVF hardware, {@code pvmfw}, terminal package, and RAM guard status snapshot. */
    public record Status(
        Availability availability,
        int sdkInt,
        boolean avfFeatureSupported,
        boolean protectedVmSupported,
        boolean nonProtectedVmSupported,
        boolean kvmDevicePresent,
        boolean terminalInstalled,
        boolean terminalEnabled,
        boolean terminalLaunchable,
        long totalRamMb,
        long availableRamMb,
        boolean lowMemory,
        boolean requiresLocalLlmEviction
    ) {
        public String statusLabel() {
            return availability.label();
        }

        public String summaryLine() {
            String hypervisor = protectedVmSupported
                ? "pKVM + pvmfw"
                : (nonProtectedVmSupported || kvmDevicePresent || avfFeatureSupported) ? "AVF" : "No AVF";
            return switch (availability) {
                case READY -> requiresLocalLlmEviction
                    ? hypervisor + " - Evicts local model before VM start"
                    : hypervisor + " - Debian terminal ready";
                case NEEDS_ENABLE_IN_DEVELOPER_OPTIONS ->
                    hypervisor + " - Enable Linux development environment";
                case NOT_INSTALLED ->
                    hypervisor + " - Terminal package absent";
                case UNSUPPORTED_DEVICE ->
                    "Requires Android Virtualization Framework";
            };
        }

        public JSONObject toJson() throws JSONException {
            return new JSONObject()
                .put("packageName", TERMINAL_PACKAGE)
                .put("availability", availability.wireValue())
                .put("statusLabel", statusLabel())
                .put("summary", summaryLine())
                .put("sdkInt", sdkInt)
                .put("avfFeatureSupported", avfFeatureSupported)
                .put("protectedVmSupported", protectedVmSupported)
                .put("nonProtectedVmSupported", nonProtectedVmSupported)
                .put("kvmDevicePresent", kvmDevicePresent)
                .put("terminalInstalled", terminalInstalled)
                .put("terminalEnabled", terminalEnabled)
                .put("terminalLaunchable", terminalLaunchable)
                .put("totalRamMb", totalRamMb)
                .put("availableRamMb", availableRamMb)
                .put("lowMemory", lowMemory)
                .put("requiresLocalLlmEviction", requiresLocalLlmEviction);
        }
    }

    /** Result of a RAM-coordinated AVF Linux Terminal launch attempt. */
    public record LaunchOutcome(
        boolean ok,
        boolean launched,
        boolean openedDeveloperOptions,
        boolean evictedLocalLlm,
        Status status,
        String error
    ) {
        public JSONObject toJson() throws JSONException {
            JSONObject out = new JSONObject()
                .put("ok", ok)
                .put("launched", launched)
                .put("openedDeveloperOptions", openedDeveloperOptions)
                .put("evictedLocalLlm", evictedLocalLlm)
                .put("status", status.toJson());
            if (error != null && !error.isEmpty()) {
                out.put("error", error);
            }
            return out;
        }
    }

    private final Environment env;

    public AvfTerminalBridge(Environment env) {
        this.env = Objects.requireNonNull(env, "env");
    }

    /** Creates an {@link AvfTerminalBridge} backed by live Android OS APIs on {@code context}. */
    public static AvfTerminalBridge forAndroid(Context context) {
        Objects.requireNonNull(context, "context");
        return new AvfTerminalBridge(new AndroidEnvironment(context.getApplicationContext()));
    }

    /** Returns true when local LLM weights must be evicted prior to starting a Linux VM. */
    public static boolean shouldEvictLocalLlm(long totalRamMb, long availableRamMb, boolean lowMemory) {
        if (lowMemory) return true;
        if (totalRamMb > 0L && totalRamMb <= CONSTRAINED_RAM_CEILING_MB) return true;
        return availableRamMb >= 0L && availableRamMb < VM_SAFE_AVAILABLE_RAM_MB;
    }

    /** Probes live AVF hypervisor capabilities, {@code pvmfw} support, terminal package state, and RAM budget. */
    public Status probe() {
        int sdk = env.sdkInt();
        boolean avfFeature = env.hasVirtualizationFeature();
        int caps = env.vmCapabilities();
        boolean kvm = env.hasKvmDevice();
        boolean protectedVm = (caps & CAPABILITY_PROTECTED_VM) != 0
            || isTruthyProperty(env.systemProperty("ro.boot.hypervisor.protected_vm.supported"));
        boolean nonProtectedVm = (caps & CAPABILITY_NON_PROTECTED_VM) != 0
            || isTruthyProperty(env.systemProperty("ro.boot.hypervisor.vm.supported"));
        PackageProbe pkg = env.probePackage(TERMINAL_PACKAGE);
        MemorySnapshot mem = env.memorySnapshot();
        if (mem == null) mem = MemorySnapshot.unknown();
        if (pkg == null) pkg = PackageProbe.absent();

        boolean virtualizationCapable = avfFeature || protectedVm || nonProtectedVm || kvm;
        Availability availability;
        if (!virtualizationCapable) {
            availability = Availability.UNSUPPORTED_DEVICE;
        } else if (!pkg.installed()) {
            availability = Availability.NOT_INSTALLED;
        } else if (!pkg.enabled() || !pkg.launchable()) {
            availability = Availability.NEEDS_ENABLE_IN_DEVELOPER_OPTIONS;
        } else {
            availability = Availability.READY;
        }

        boolean requiresEviction = shouldEvictLocalLlm(mem.totalRamMb(), mem.availableRamMb(), mem.lowMemory());
        return new Status(
            availability,
            sdk,
            avfFeature,
            protectedVm,
            nonProtectedVm,
            kvm,
            pkg.installed(),
            pkg.enabled(),
            pkg.launchable(),
            mem.totalRamMb(),
            mem.availableRamMb(),
            mem.lowMemory(),
            requiresEviction
        );
    }

    /**
     * Proactively runs {@code onBeforeLaunchEvict} when RAM guardrails require freeing local LLM weights,
     * then starts {@code com.android.virtualization.terminal} (or Developer Options if installed but disabled).
     * {@code evictedLocalLlm} is true only when {@code onBeforeLaunchEvict} confirms eviction by returning true.
     */
    public LaunchOutcome prepareAndLaunch(BooleanSupplier onBeforeLaunchEvict) {
        Status status = probe();
        if (status.availability() == Availability.UNSUPPORTED_DEVICE) {
            return new LaunchOutcome(false, false, false, false, status, "AVF_UNSUPPORTED");
        }
        if (status.availability() == Availability.NOT_INSTALLED) {
            return new LaunchOutcome(false, false, false, false, status, "TERMINAL_NOT_INSTALLED");
        }
        if (status.availability() == Availability.NEEDS_ENABLE_IN_DEVELOPER_OPTIONS) {
            boolean opened = env.openDeveloperOptions();
            return new LaunchOutcome(
                opened,
                false,
                opened,
                false,
                status,
                opened ? null : "DEVELOPER_OPTIONS_UNAVAILABLE"
            );
        }

        boolean evicted = false;
        if (status.requiresLocalLlmEviction() && onBeforeLaunchEvict != null) {
            try {
                evicted = onBeforeLaunchEvict.getAsBoolean();
            } catch (RuntimeException ignored) {
                evicted = false;
            }
        }
        boolean launched = env.startTerminalActivity();
        return new LaunchOutcome(
            launched,
            launched,
            false,
            evicted,
            status,
            launched ? null : "TERMINAL_LAUNCH_FAILED"
        );
    }

    private static boolean isTruthyProperty(String raw) {
        if (raw == null) return false;
        String trimmed = raw.trim();
        return "1".equals(trimmed) || "true".equalsIgnoreCase(trimmed);
    }

    private static final class AndroidEnvironment implements Environment {
        private final Context appContext;

        AndroidEnvironment(Context appContext) {
            this.appContext = appContext;
        }

        @Override public int sdkInt() {
            return Build.VERSION.SDK_INT;
        }

        @Override public boolean hasVirtualizationFeature() {
            try {
                PackageManager pm = appContext.getPackageManager();
                return pm != null && pm.hasSystemFeature(FEATURE_VIRTUALIZATION_FRAMEWORK);
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        @Override public int vmCapabilities() {
            try {
                Object manager = appContext.getSystemService("virtualmachine");
                if (manager == null) {
                    Class<?> vmClass = Class.forName("android.system.virtualmachine.VirtualMachineManager");
                    manager = appContext.getSystemService(vmClass);
                }
                if (manager == null) return 0;
                Method getCapabilities = manager.getClass().getMethod("getCapabilities");
                Object result = getCapabilities.invoke(manager);
                return result instanceof Integer ? (Integer) result : 0;
            } catch (Throwable unavailable) {
                return 0;
            }
        }

        @Override public boolean hasKvmDevice() {
            try {
                return new File("/dev/kvm").exists();
            } catch (SecurityException denied) {
                return false;
            }
        }

        @Override public String systemProperty(String key) {
            try {
                Class<?> props = Class.forName("android.os.SystemProperties");
                Method get = props.getMethod("get", String.class, String.class);
                Object val = get.invoke(null, key, "");
                return val instanceof String ? (String) val : "";
            } catch (Throwable unavailable) {
                return "";
            }
        }

        @Override public PackageProbe probePackage(String packageName) {
            try {
                PackageManager pm = appContext.getPackageManager();
                if (pm == null) return PackageProbe.absent();
                ApplicationInfo info = pm.getApplicationInfo(packageName, 0);
                boolean enabled = info.enabled;
                boolean launchable = enabled && pm.getLaunchIntentForPackage(packageName) != null;
                return new PackageProbe(true, enabled, launchable);
            } catch (PackageManager.NameNotFoundException missing) {
                return PackageProbe.absent();
            } catch (RuntimeException unavailable) {
                return PackageProbe.absent();
            }
        }

        @Override public MemorySnapshot memorySnapshot() {
            try {
                ActivityManager am = appContext.getSystemService(ActivityManager.class);
                if (am == null) return MemorySnapshot.unknown();
                ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(info);
                long totalMb = info.totalMem > 0L ? info.totalMem / (1024L * 1024L) : 0L;
                long availMb = info.availMem >= 0L ? info.availMem / (1024L * 1024L) : -1L;
                long thresholdMb = info.threshold > 0L ? info.threshold / (1024L * 1024L) : 0L;
                return new MemorySnapshot(totalMb, availMb, info.lowMemory, thresholdMb);
            } catch (RuntimeException unavailable) {
                return MemorySnapshot.unknown();
            }
        }

        @Override public boolean startTerminalActivity() {
            try {
                PackageManager pm = appContext.getPackageManager();
                if (pm == null) return false;
                Intent launch = pm.getLaunchIntentForPackage(TERMINAL_PACKAGE);
                if (launch == null) return false;
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appContext.startActivity(launch);
                return true;
            } catch (RuntimeException failed) {
                return false;
            }
        }

        @Override public boolean openDeveloperOptions() {
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appContext.startActivity(intent);
                return true;
            } catch (RuntimeException failed) {
                return false;
            }
        }
    }
}
