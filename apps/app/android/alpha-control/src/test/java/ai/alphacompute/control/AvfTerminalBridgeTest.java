package ai.alphacompute.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Test;

public final class AvfTerminalBridgeTest {
    private static final class FakeEnvironment implements AvfTerminalBridge.Environment {
        int sdk = 36;
        boolean avfFeature = true;
        int capabilities = AvfTerminalBridge.CAPABILITY_PROTECTED_VM | AvfTerminalBridge.CAPABILITY_NON_PROTECTED_VM;
        boolean kvmDevice = true;
        final Map<String, String> properties = new HashMap<>();
        AvfTerminalBridge.PackageProbe terminalProbe = new AvfTerminalBridge.PackageProbe(true, true, true);
        AvfTerminalBridge.MemorySnapshot memory = new AvfTerminalBridge.MemorySnapshot(8_192L, 2_414L, false, 512L);
        boolean launchSucceeds = true;
        boolean devOptionsSucceeds = true;
        final List<String> events = new ArrayList<>();

        @Override public int sdkInt() { return sdk; }
        @Override public boolean hasVirtualizationFeature() { return avfFeature; }
        @Override public int vmCapabilities() { return capabilities; }
        @Override public boolean hasKvmDevice() { return kvmDevice; }
        @Override public String systemProperty(String key) { return properties.getOrDefault(key, ""); }
        @Override public AvfTerminalBridge.PackageProbe probePackage(String packageName) {
            return AvfTerminalBridge.TERMINAL_PACKAGE.equals(packageName)
                ? terminalProbe
                : AvfTerminalBridge.PackageProbe.absent();
        }
        @Override public AvfTerminalBridge.MemorySnapshot memorySnapshot() { return memory; }
        @Override public boolean startTerminalActivity() {
            events.add("start_terminal");
            return launchSucceeds;
        }
        @Override public boolean openDeveloperOptions() {
            events.add("open_dev_options");
            return devOptionsSucceeds;
        }
    }

    @Test
    public void pixel10aEightGigabyteDeviceEvictsLocalLlmBeforeLaunchingTerminal() throws Exception {
        FakeEnvironment env = new FakeEnvironment();
        AvfTerminalBridge bridge = new AvfTerminalBridge(env);

        AvfTerminalBridge.Status status = bridge.probe();
        assertEquals(AvfTerminalBridge.Availability.READY, status.availability());
        assertTrue(status.avfFeatureSupported());
        assertTrue(status.protectedVmSupported());
        assertTrue(status.nonProtectedVmSupported());
        assertTrue(status.kvmDevicePresent());
        assertTrue(status.terminalInstalled());
        assertTrue(status.terminalEnabled());
        assertTrue(status.terminalLaunchable());
        assertTrue(status.requiresLocalLlmEviction());
        assertEquals("Ready", status.statusLabel());
        assertTrue(status.summaryLine().contains("pKVM + pvmfw"));

        AvfTerminalBridge.LaunchOutcome outcome = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertTrue(outcome.ok());
        assertTrue(outcome.launched());
        assertFalse(outcome.openedDeveloperOptions());
        assertTrue(outcome.evictedLocalLlm());
        assertNull(outcome.error());
        assertEquals(List.of("evict_local_llm", "start_terminal"), env.events);

        JSONObject json = outcome.toJson();
        assertTrue(json.getBoolean("ok"));
        assertTrue(json.getBoolean("launched"));
        assertTrue(json.getBoolean("evictedLocalLlm"));
        JSONObject statusJson = json.getJSONObject("status");
        assertEquals(AvfTerminalBridge.TERMINAL_PACKAGE, statusJson.getString("packageName"));
        assertEquals("ready", statusJson.getString("availability"));
        assertTrue(statusJson.getBoolean("protectedVmSupported"));
        assertTrue(statusJson.getBoolean("requiresLocalLlmEviction"));
    }

    @Test
    public void twelveGigabyteDeviceSkipsEvictionWithHeadroomButEvictsUnderPressure() {
        FakeEnvironment env = new FakeEnvironment();
        env.memory = new AvfTerminalBridge.MemorySnapshot(12_288L, 6_144L, false, 512L);
        AvfTerminalBridge bridge = new AvfTerminalBridge(env);

        AvfTerminalBridge.LaunchOutcome roomy = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertTrue(roomy.ok());
        assertTrue(roomy.launched());
        assertFalse(roomy.evictedLocalLlm());
        assertFalse(roomy.status().requiresLocalLlmEviction());
        assertEquals(List.of("start_terminal"), env.events);

        env.events.clear();
        env.memory = new AvfTerminalBridge.MemorySnapshot(12_288L, 2_048L, false, 512L);
        AvfTerminalBridge.LaunchOutcome tight = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertTrue(tight.ok());
        assertTrue(tight.evictedLocalLlm());
        assertEquals(List.of("evict_local_llm", "start_terminal"), env.events);

        env.events.clear();
        env.memory = new AvfTerminalBridge.MemorySnapshot(16_384L, 8_192L, true, 512L);
        AvfTerminalBridge.LaunchOutcome lowMem = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertTrue(lowMem.ok());
        assertTrue(lowMem.evictedLocalLlm());
        assertEquals(List.of("evict_local_llm", "start_terminal"), env.events);
    }

    @Test
    public void disabledTerminalOpensDeveloperOptionsWithoutEvicting() {
        FakeEnvironment env = new FakeEnvironment();
        env.terminalProbe = new AvfTerminalBridge.PackageProbe(true, false, false);
        AvfTerminalBridge bridge = new AvfTerminalBridge(env);

        AvfTerminalBridge.LaunchOutcome outcome = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertTrue(outcome.ok());
        assertFalse(outcome.launched());
        assertTrue(outcome.openedDeveloperOptions());
        assertFalse(outcome.evictedLocalLlm());
        assertEquals(AvfTerminalBridge.Availability.NEEDS_ENABLE_IN_DEVELOPER_OPTIONS, outcome.status().availability());
        assertEquals(List.of("open_dev_options"), env.events);
    }

    @Test
    public void missingPackageAndUnsupportedHardwareRefuseCleanlyAndSupportPropertyFallback() {
        FakeEnvironment env = new FakeEnvironment();
        env.capabilities = 0;
        env.kvmDevice = false;
        env.avfFeature = false;
        env.properties.put("ro.boot.hypervisor.protected_vm.supported", "1");
        env.properties.put("ro.boot.hypervisor.vm.supported", "true");
        env.terminalProbe = AvfTerminalBridge.PackageProbe.absent();
        AvfTerminalBridge bridge = new AvfTerminalBridge(env);

        AvfTerminalBridge.LaunchOutcome missing = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertFalse(missing.ok());
        assertEquals("TERMINAL_NOT_INSTALLED", missing.error());
        assertEquals(AvfTerminalBridge.Availability.NOT_INSTALLED, missing.status().availability());
        assertTrue(missing.status().protectedVmSupported());
        assertTrue(missing.status().nonProtectedVmSupported());
        assertTrue(env.events.isEmpty());

        env.properties.clear();
        AvfTerminalBridge.LaunchOutcome unsupported = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_local_llm");
            return true;
        });
        assertFalse(unsupported.ok());
        assertEquals("AVF_UNSUPPORTED", unsupported.error());
        assertEquals(AvfTerminalBridge.Availability.UNSUPPORTED_DEVICE, unsupported.status().availability());
        assertTrue(env.events.isEmpty());
    }

    @Test
    public void unconfirmedOrThrowingEvictionReportsFalseWithoutBlockingLaunch() {
        FakeEnvironment env = new FakeEnvironment();
        AvfTerminalBridge bridge = new AvfTerminalBridge(env);

        AvfTerminalBridge.LaunchOutcome unconfirmed = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_failed");
            return false;
        });
        assertTrue(unconfirmed.ok());
        assertTrue(unconfirmed.launched());
        assertFalse(unconfirmed.evictedLocalLlm());
        assertEquals(List.of("evict_failed", "start_terminal"), env.events);

        env.events.clear();
        AvfTerminalBridge.LaunchOutcome throwing = bridge.prepareAndLaunch(() -> {
            env.events.add("evict_threw");
            throw new IllegalStateException("broker unavailable");
        });
        assertTrue(throwing.ok());
        assertTrue(throwing.launched());
        assertFalse(throwing.evictedLocalLlm());
        assertEquals(List.of("evict_threw", "start_terminal"), env.events);
    }
}
