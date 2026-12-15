package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.os.agent.AgentService;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;

public final class AlphaResidentRecoveryEmulatorTest {
  // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
  @Test public void dedicatedEmulatorRestartsAfterChildExitAndHonorsStop() throws Exception {
    assumeTrue(BuildConfig.DEBUG && BuildConfig.ALPHA_CORE_HEADLESS && AlphaVoiceEmulator.isEmulator());
    assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("residentRecovery")));
    Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(context);
    assertFalse(AlphaAgentService.hasCloudCredentials(context));
    assertFalse(AlphaAgentService.hasDirectLlmConfig(context));
    var args = InstrumentationRegistry.getArguments();
    String boot = args.getString("residentRecoveryBoot");
    boolean warm = "true".equals(args.getString("warmStart"));
    if (boot != null || warm) {
      var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
      assertNotNull(boot);
      requireEmptyDevice(context, ui, boot);
      assertFalse(AlphaAgentService.isOwnerStopped(context));
      if (warm) {
        AlphaAgentService.ensureAgentStarted(context);
      } else {
        runner.stop();
        assertTrue(runner.settledForSignOut().get(15, TimeUnit.SECONDS));
      }
    }
    if (!warm) assertFalse(runner.isActive());
    var visit = boot == null ? null : AlphaAgentCredentials.preferenceVisit(context);
    if (boot != null) {
      assertNotNull(visit);
      assertTrue(visit.credential().isEmpty());
    }
    try {
      if (!warm) AlphaAgentService.startLocalForSelfTest(context);
      long first = awaitServing(runner, 0L);
      AlphaAgentService.startLocalForSelfTest(context);
      assertEquals(first, AgentService.channel().policy().servingEpoch());
      Field child = AlphaLocalAgentRunner.class.getDeclaredField("childProcess");
      child.setAccessible(true);
      Process original = (Process) child.get(runner);
      assertNotNull(original);
      assertTrue(original.isAlive());
      original.destroyForcibly();
      long next = awaitServing(runner, first);
      assertTrue(next > first);
      assertFalse(original.isAlive());
      assertTrue(((Process) child.get(runner)).isAlive());
    } finally {
      if (visit == null) runner.stop();
      else {
        assertEquals(visit, AlphaAgentCredentials.preferenceVisit(context));
        assertTrue(AlphaAgentService.stopForOwner(context));
      }
      try {
        assertTrue(runner.settledForSignOut().get(15, TimeUnit.SECONDS));
        if (visit != null) {
          assertTrue(AlphaAgentService.isOwnerStopped(context));
          AlphaAgentService.ensureAgentStarted(context);
        }
        SystemClock.sleep(4_000L);
        assertFalse(runner.isActive());
        assertTrue(AgentService.channel().policy().servingEpoch() <= 0L);
      } finally {
        if (visit != null) {
          assertEquals(visit, AlphaAgentCredentials.preferenceVisit(context));
          assertTrue(AlphaAgentService.clearOwnerStopped(context));
          assertFalse(AlphaAgentService.isOwnerStopped(context));
        }
      }
    }
  }

  private static final String SETTINGS = "ai.alphacompute.os.settings";

  // spec/app/account/index.md, "Only the owner can start the agent from Account when a retry needs their decision"
  @Test public void splitSettingsStartsOnlyTheCurrentStoppedDeviceAgent() throws Exception {
    var args = InstrumentationRegistry.getArguments();
    assumeTrue("true".equals(args.getString("ownerStart")));
    assertTrue(BuildConfig.DEBUG && BuildConfig.ALPHA_CORE_HEADLESS && AlphaVoiceEmulator.isEmulator());
    var instrumentation = InstrumentationRegistry.getInstrumentation();
    var context = instrumentation.getTargetContext();
    var ui = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
    String boot = args.getString("ownerStartBoot", "");
    requireEmptyDevice(context, ui, boot);
    var visit = AlphaAgentCredentials.preferenceVisit(context);
    assertNotNull(visit);
    assertTrue(visit.credential().isEmpty());
    var runner = AlphaLocalAgentRunner.shared(context);
    assertFalse(AlphaAgentService.isOwnerStopped(context));
    AlphaAgentService.ensureAgentStarted(context);
    long first = awaitServing(runner, 0L);
    var service = ui.getServiceInfo();
    int flags = service.flags;
    try {
      service.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
      ui.setServiceInfo(service);
      assertTrue(AlphaAgentService.stopForOwner(context));
      assertTrue(runner.settledForSignOut().get(15, TimeUnit.SECONDS));
      String previous = startReview(context);
      openAccount(ui, false);
      awaitAccount(ui, "Start agent", true);
      assertTrue(shell(ui, "am start -W --user 0 -a android.intent.action.MAIN -c android.intent.category.HOME").contains("Status: ok"));
      openAccount(ui, false);
      awaitAccount(ui, "Start agent", true);
      assertTrue(AlphaAgentService.isOwnerStopped(context));
      assertFalse(runner.isActive());

      assertTrue(awaitAccount(ui, "Refresh account status", true).target().performAction(AccessibilityNodeInfo.ACTION_CLICK));
      assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME));
      assertTrue(AlphaAgentService.stopForOwner(context));
      String current = startReview(context);
      assertFalse(previous.equals(current));
      assertFalse(AlphaAgentService.startSettingsAgent(context, previous, ""));
      assertTrue(AlphaAgentService.isOwnerStopped(context));
      assertFalse(runner.isActive());
      openAccount(ui, true);
      var start = awaitAccount(ui, "Start agent", true).target();
      assertTrue(AlphaAgentService.isOwnerStopped(context));
      assertTrue(start.performAction(AccessibilityNodeInfo.ACTION_CLICK));
      long next = awaitServing(runner, first);
      assertFalse(AlphaAgentService.isOwnerStopped(context));
      assertTrue(visit.equals(AlphaAgentCredentials.preferenceVisit(context)));
      assertTrue(runner.matchesOwner(AlphaAgentCredentials.owner(context)));
      var running = awaitAccount(ui, "Alpha is running on this device", false);
      assertTrue(find(running.root(), "Start agent") == null);
      assertFalse(AlphaAgentService.startSettingsAgent(context, current, ""));
      assertEquals(next, AgentService.channel().policy().servingEpoch());
    } finally {
      try {
        ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        if (visit.equals(AlphaAgentCredentials.preferenceVisit(context)) && AlphaAgentService.isOwnerStopped(context)) {
          AlphaAgentService.clearOwnerStopped(context);
          AlphaAgentService.ensureAgentStarted(context);
        }
      } finally {
        service.flags = flags;
        ui.setServiceInfo(service);
      }
    }
  }

  private static void requireEmptyDevice(Context context, UiAutomation ui, String boot) throws Exception {
    assertTrue("Wrong lab boot", boot.matches("[0-9a-f-]{36}") && boot.equals(shell(ui, "cat /proc/sys/kernel/random/boot_id")));
    assertEquals("0", shell(ui, "am get-current-user"));
    var users = shell(ui, "pm list users").lines().map(String::trim).filter(line -> line.startsWith("UserInfo{")).toList();
    assertEquals(1, users.size());
    assertTrue(users.get(0).startsWith("UserInfo{0:"));
    var accounts = shell(ui, "dumpsys account").lines().map(String::trim).filter(line -> line.startsWith("Accounts:")).toList();
    assertEquals(java.util.List.of("Accounts: 0"), accounts);
    assertTrue(AlphaIpcContract.isInteractiveAndUnlocked(context));
    assertTrue(AlphaAgentService.isLocalLlmMode(context));
    assertFalse(AlphaAgentService.hasCloudCredentials(context));
    assertFalse(AlphaAgentService.hasDirectLlmConfig(context));
  }

  private static String startReview(Context context) throws Exception {
    var status = AlphaAgentService.suiteStatus(context, SETTINGS);
    assertEquals("stopped", status.getString("state"));
    String ticket = status.getString("agentStartReview");
    assertFalse(ticket.isBlank());
    return ticket;
  }

  private static void openAccount(UiAutomation ui, boolean fresh) throws Exception {
    String flags = fresh ? "-f " + (Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK) + " " : "";
    assertTrue(shell(ui, "am start -W --user 0 " + flags + "-n " + SETTINGS + "/.AlphaSettingsHubActivity --es "
        + SETTINGS + ".EXTRA_ROUTE account").contains("Status: ok"));
  }

  private static String shell(UiAutomation ui, String command) throws Exception {
    try (var stream = new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
      return new String(stream.readAllBytes(), StandardCharsets.UTF_8).trim();
    }
  }

  private record AccountMatch(AccessibilityNodeInfo root, AccessibilityNodeInfo target) {}

  private static AccountMatch awaitAccount(UiAutomation ui, String text, boolean button) {
    long deadline = SystemClock.elapsedRealtime() + 30_000L;
    String waiting;
    do {
      if (Build.VERSION.SDK_INT >= 34) ui.clearCache();
      var root = ui.getRootInActiveWindow();
      var window = root == null ? null : root.getWindow();
      if (window == null || !window.isFocused() || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
          || !SETTINGS.equals(root.getPackageName())) waiting = "focused Settings window";
      else if (find(root, "Signed out") == null) waiting = "signed-out account";
      else if (find(root, "Alpha service") == null) waiting = "service row";
      else {
        var target = find(root, text);
        while (button && target != null && !target.isClickable()) target = target.getParent();
        if (target == null) waiting = "target";
        else if (!target.refresh()) waiting = "fresh node";
        else if (!target.isEnabled() || !target.isVisibleToUser() || (button && !target.isClickable())) waiting = "enabled control";
        else return new AccountMatch(root, target);
      }
      SystemClock.sleep(200L);
    } while (SystemClock.elapsedRealtime() < deadline);
    throw new AssertionError("Settings timed out waiting for " + text + " (" + waiting + ")");
  }

  private static AccessibilityNodeInfo find(AccessibilityNodeInfo node, String text) {
    if (node == null) return null;
    if (node.isVisibleToUser() && (text.equals(String.valueOf(node.getContentDescription()))
        || String.valueOf(node.getText()).contains(text))) return node;
    for (int i = 0; i < node.getChildCount(); i++) {
      var match = find(node.getChild(i), text);
      if (match != null) return match;
    }
    return null;
  }

  private static long awaitServing(AlphaLocalAgentRunner runner, long after) {
    long end = SystemClock.elapsedRealtime() + 120_000L;
    do {
      JSONObject status = runner.statusJson();
      long epoch = status.optLong("epoch");
      if (epoch > after && runner.isRunning() && AgentService.channel().policy().servingEpoch() == epoch) return epoch;
      if ("failed".equals(status.optString("state"))) break;
      SystemClock.sleep(200L);
    } while (SystemClock.elapsedRealtime() < end);
    JSONObject status = runner.statusJson();
    throw new AssertionError("Resident did not become ready after epoch " + after + " ("
        + status.optString("state") + ", " + status.optString("failure") + ")");
  }
}
