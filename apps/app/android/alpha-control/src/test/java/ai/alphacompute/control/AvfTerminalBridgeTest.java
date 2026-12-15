package ai.alphacompute.control;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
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
    public void androidCapabilityBitsIdentifyEachVmTypeIndependently() {
        FakeEnvironment env = new FakeEnvironment();
        env.avfFeature = false;
        env.kvmDevice = false;
        AvfTerminalBridge bridge = new AvfTerminalBridge(env);

        env.capabilities = 1;
        AvfTerminalBridge.Status protectedOnly = bridge.probe();
        assertEquals(AvfTerminalBridge.Availability.READY, protectedOnly.availability());
        assertTrue(protectedOnly.protectedVmSupported());
        assertFalse(protectedOnly.nonProtectedVmSupported());

        env.capabilities = 2;
        AvfTerminalBridge.Status nonProtectedOnly = bridge.probe();
        assertEquals(AvfTerminalBridge.Availability.READY, nonProtectedOnly.availability());
        assertFalse(nonProtectedOnly.protectedVmSupported());
        assertTrue(nonProtectedOnly.nonProtectedVmSupported());
    }

    @Test
    public void publicFeatureAloneAllowsTerminalLaunchWithoutClaimingVmCapabilities() {
        FakeEnvironment env = new FakeEnvironment();
        env.capabilities = 0;
        env.kvmDevice = false;
        AvfTerminalBridge.LaunchOutcome outcome = new AvfTerminalBridge(env).prepareAndLaunch(() -> true);

        assertTrue(outcome.launched());
        assertFalse(outcome.status().protectedVmSupported());
        assertFalse(outcome.status().nonProtectedVmSupported());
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

    @Test
    public void alphaCliScriptPassesSyntaxCheckEnforcesConfigSecurityAndExitCodes() throws Exception {
        Path cli = Path.of("src/main/assets/alpha-cli.sh").toAbsolutePath();
        assertTrue("alpha-cli.sh asset missing: " + cli, Files.isRegularFile(cli));

        CliOutcome syntax = runProcess(List.of("sh", "-n", cli.toString()), Map.of());
        assertEquals("POSIX syntax check failed: " + syntax.stderr, 0, syntax.exitCode);

        Path tempDir = Files.createTempDirectory("alpha-cli-test-");
        Path captureFile = tempDir.resolve("curl-capture.txt");
        Path mockCurl = tempDir.resolve("mock-curl.sh");
        String mockCurlScript = "#!/bin/sh\n"
            + "set -eu\n"
            + "stdin_cfg=\"$(cat)\"\n"
            + "out_file=\"\"\n"
            + "method=\"GET\"\n"
            + "data=\"\"\n"
            + "url=\"\"\n"
            + "argv_all=\"$*\"\n"
            + "while [ \"$#\" -gt 0 ]; do\n"
            + "  case \"$1\" in\n"
            + "    -o) out_file=\"$2\"; shift 2 ;;\n"
            + "    -X) method=\"$2\"; shift 2 ;;\n"
            + "    --data-binary) data=\"$2\"; shift 2 ;;\n"
            + "    -w|-K|--connect-timeout|--max-time) shift 2 ;;\n"
            + "    -sS) shift ;;\n"
            + "    *) url=\"$1\"; shift ;;\n"
            + "  esac\n"
            + "done\n"
            + "printf 'METHOD=%s\\nURL=%s\\nDATA=%s\\nARGV=%s\\nSTDIN=%s\\n' \"$method\" \"$url\" \"$data\" \"$argv_all\" \"$stdin_cfg\" > \"" + captureFile + "\"\n"
            + "if [ \"${MOCK_CURL_RC:-0}\" -ne 0 ]; then\n"
            + "  exit \"${MOCK_CURL_RC}\"\n"
            + "fi\n"
            + "printf '%s' \"${MOCK_HTTP_BODY:-}\" > \"$out_file\"\n"
            + "printf '%s' \"${MOCK_HTTP_CODE:-200}\"\n";
        Files.write(mockCurl, mockCurlScript.getBytes(StandardCharsets.UTF_8));
        Files.setPosixFilePermissions(mockCurl, PosixFilePermissions.fromString("rwxr-xr-x"));

        String token = "a".repeat(64);
        Path goodCfg = tempDir.resolve("bridge.env");
        Files.write(goodCfg, ("ALPHA_BRIDGE_URL=http://127.0.0.1:43210\nALPHA_BRIDGE_TOKEN=" + token + "\n").getBytes(StandardCharsets.UTF_8));
        Files.setPosixFilePermissions(goodCfg, PosixFilePermissions.fromString("rw-------"));

        Map<String, String> baseEnv = new HashMap<>();
        baseEnv.put("ALPHA_BRIDGE_CONFIG", goodCfg.toString());
        baseEnv.put("ALPHA_CURL_BIN", mockCurl.toString());
        baseEnv.put("MOCK_HTTP_CODE", "200");
        baseEnv.put("MOCK_HTTP_BODY", "{\"ok\":true,\"apiVersion\":\"v1\"}");

        CliOutcome okVersion = runProcess(List.of("sh", cli.toString(), "version"), baseEnv);
        assertEquals(0, okVersion.exitCode);
        assertEquals("{\"ok\":true,\"apiVersion\":\"v1\"}", okVersion.stdout.trim());
        String captured = new String(Files.readAllBytes(captureFile), StandardCharsets.UTF_8);
        assertTrue(captured.contains("METHOD=GET"));
        assertTrue(captured.contains("URL=http://127.0.0.1:43210/v1/version"));
        assertTrue(captured.contains("Authorization: Bearer " + token));
        assertFalse(captured.contains("ARGV=" + token));
        for (String line : captured.split("\n")) {
            if (line.startsWith("ARGV=")) {
                assertFalse("Bearer token must not appear in curl argv", line.contains(token));
            }
        }

        Map<String, String> notifyEnv = new HashMap<>(baseEnv);
        notifyEnv.put("MOCK_HTTP_BODY", "{\"ok\":true,\"posted\":true}");
        CliOutcome okNotify = runProcess(
            List.of("sh", cli.toString(), "notify", "Hi \"Alpha\"\b\f\r\t\u0007\u001b", "Line1\\path\n\n"),
            notifyEnv
        );
        assertEquals(0, okNotify.exitCode);
        String notifyCapture = new String(Files.readAllBytes(captureFile), StandardCharsets.UTF_8);
        String dataLine = "";
        for (String line : notifyCapture.split("\n")) {
            if (line.startsWith("DATA=")) {
                dataLine = line.substring("DATA=".length());
            }
        }
        JSONObject sentNotify = new JSONObject(dataLine);
        assertEquals("Hi \"Alpha\"\b\f\r\t\u0007\u001b", sentNotify.getString("title"));
        assertEquals("Line1\\path\n\n", sentNotify.getString("body"));

        Map<String, String> backslashTokenEnv = new HashMap<>(baseEnv);
        backslashTokenEnv.put("ALPHA_BRIDGE_URL", "http://127.0.0.1:43210");
        backslashTokenEnv.put("ALPHA_BRIDGE_TOKEN", "abc\\def");
        CliOutcome backslashToken = runProcess(List.of("sh", cli.toString(), "version"), backslashTokenEnv);
        assertEquals(4, backslashToken.exitCode);

        Map<String, String> crTokenEnv = new HashMap<>(baseEnv);
        crTokenEnv.put("ALPHA_BRIDGE_URL", "http://127.0.0.1:43210");
        crTokenEnv.put("ALPHA_BRIDGE_TOKEN", "abc\rdef");
        CliOutcome crToken = runProcess(List.of("sh", cli.toString(), "version"), crTokenEnv);
        assertEquals(4, crToken.exitCode);

        CliOutcome badArgs = runProcess(List.of("sh", cli.toString(), "notify", "OnlyTitle"), baseEnv);
        assertEquals(2, badArgs.exitCode);
        CliOutcome unknownCmd = runProcess(List.of("sh", cli.toString(), "bogus"), baseEnv);
        assertEquals(2, unknownCmd.exitCode);

        Map<String, String> emptyEnv = new HashMap<>(baseEnv);
        emptyEnv.put("MOCK_HTTP_BODY", "{\"ok\":true,\"available\":false}");
        CliOutcome emptyOutcome = runProcess(List.of("sh", cli.toString(), "battery"), emptyEnv);
        assertEquals(1, emptyOutcome.exitCode);

        Map<String, String> deniedEnv = new HashMap<>(baseEnv);
        deniedEnv.put("MOCK_HTTP_CODE", "403");
        deniedEnv.put("MOCK_HTTP_BODY", "{\"ok\":false,\"code\":\"PERMISSION_DENIED\"}");
        CliOutcome deniedOutcome = runProcess(List.of("sh", cli.toString(), "screen"), deniedEnv);
        assertEquals(3, deniedOutcome.exitCode);

        Map<String, String> offlineEnv = new HashMap<>(baseEnv);
        offlineEnv.put("MOCK_CURL_RC", "7");
        CliOutcome offlineOutcome = runProcess(List.of("sh", cli.toString(), "version"), offlineEnv);
        assertEquals(4, offlineOutcome.exitCode);

        Map<String, String> badHostEnv = new HashMap<>(baseEnv);
        badHostEnv.put("ALPHA_BRIDGE_URL", "http://example.com:8080");
        badHostEnv.put("ALPHA_BRIDGE_TOKEN", token);
        CliOutcome badHostOutcome = runProcess(List.of("sh", cli.toString(), "version"), badHostEnv);
        assertEquals(4, badHostOutcome.exitCode);

        Path looseCfg = tempDir.resolve("loose.env");
        Files.write(looseCfg, ("ALPHA_BRIDGE_URL=http://127.0.0.1:43210\nALPHA_BRIDGE_TOKEN=" + token + "\n").getBytes(StandardCharsets.UTF_8));
        Files.setPosixFilePermissions(looseCfg, PosixFilePermissions.fromString("rw-r--r--"));
        Map<String, String> looseEnv = new HashMap<>(baseEnv);
        looseEnv.put("ALPHA_BRIDGE_CONFIG", looseCfg.toString());
        CliOutcome looseOutcome = runProcess(List.of("sh", cli.toString(), "version"), looseEnv);
        assertEquals(4, looseOutcome.exitCode);

        deleteTree(tempDir.toFile());
    }

    private record CliOutcome(int exitCode, String stdout, String stderr) {}

    private static CliOutcome runProcess(List<String> command, Map<String, String> extraEnv) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.environment().remove("ALPHA_BRIDGE_URL");
        pb.environment().remove("ALPHA_BRIDGE_TOKEN");
        pb.environment().putAll(extraEnv);
        Process process = pb.start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        return new CliOutcome(process.exitValue(), stdout, stderr);
    }

    private static void deleteTree(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteTree(child);
                }
            }
        }
        target.delete();
    }
}
