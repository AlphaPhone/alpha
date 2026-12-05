// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
import { describe, expect, it } from "vitest";
import {
  AlphaControlCoordinator,
  CONTROL_ACTION_NAME,
  type DiscoveredAppFunction,
  type ObservedUiNode,
  controlActions,
  controlProvider,
} from "../src/plugins/control.ts";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

const emptyMessage = (text: string) => ({ content: { text } }) as unknown as Parameters<AgentAction["handler"]>[1];
const emptyState = {} as unknown as NonNullable<Parameters<AgentAction["handler"]>[2]>;
const fakeRuntime = {} as unknown as AgentRuntimeLike;
const FIREFOX = "org.mozilla.firefox";

const autoplaySwitch = (text: string): ObservedUiNode => ({
  nodeId: "autoplay_toggle",
  role: "Switch",
  text,
  bounds: { left: 20, top: 200, right: 400, bottom: 260 },
  clickable: true,
  editable: false,
  scrollable: false,
  sensitive: false,
});

const observeFirefox = (coordinator: AlphaControlCoordinator, nodes: readonly ObservedUiNode[], nowMs: number) => {
  const observed = coordinator.observe({
    tier: "TierPrivileged",
    capabilities: ["ui.observe.v1", "ui.act.v1", "app.functions.v2", "ui.virtual_display.v1"],
    packageName: FIREFOX,
    activityName: "org.mozilla.fenix.SettingsActivity",
    protection: "ScreenClear",
    windowCount: 1,
    nodes,
  }, nowMs);
  if (!observed.ok) throw new Error(`observation refused: ${observed.code}`);
  return observed.snapshotId;
};

describe("Native app control v2 (spec/app/control/index.md, \"Story: Control a third-party app within an owner-approved lease\")", () => {
  // spec/app/control/index.md, "The control state tracks the active capability tier, latest observation, dual-mode bounded lease, single in-flight operation, reconciliation flag, takeover pause, and kill-switch"
  it("tells the agent only the foreground app's AppFunctions, within its context budget", async () => {
    const coordinator = new AlphaControlCoordinator();
    for (let i = 0; i < 40; i += 1) {
      const pkg = `com.other.app${i}`;
      const bloatedFns: DiscoveredAppFunction[] = Array.from({ length: 16 }, (_, idx) => ({
        functionId: `tool_${idx}.runAction`,
        packageName: pkg,
        description: "Very detailed tool schema description ".repeat(10),
        parameters: ["argA", "argB", "argC", "argD"],
      }));
      coordinator.registerDiscoveredFunctions(pkg, bloatedFns);
    }
    coordinator.registerDiscoveredFunctions(FIREFOX, [
      { functionId: "browser.openTab", packageName: FIREFOX, description: "Open an HTTPS URL in a new tab.", parameters: ["url"] },
      { functionId: "browser.toggleAutoplay", packageName: FIREFOX, parameters: ["enabled"] },
    ]);
    observeFirefox(coordinator, Array.from({ length: 150 }, (_, idx) => ({
      ...autoplaySwitch(`Interactive Control Element Number ${idx} ${"details ".repeat(30)}`),
      nodeId: `n_${idx}`,
    })), 1_000);

    const context = (await controlProvider(coordinator, () => 1_000).get(fakeRuntime, emptyMessage("context"), emptyState)).text ?? "";

    expect(context.length).toBeLessThan(10_000);
    expect(context).toContain("browser.openTab");
    expect(context).toContain("browser.toggleAutoplay");
    expect(context).not.toContain("com.other.app0");
    expect(context).not.toContain("tool_0.runAction");
  });

  // spec/app/control/index.md, "The phone finishes an in-flight operation only with observed post-action readback for UI steps, and preemption flags state reconciliation before any retry"; spec/app/control/index.md, "Detecting sign-in, payment, permission, or ambiguous targets pauses actuation for human takeover, revokes a virtual-display lease while surfacing its job to the foreground, and requires reconciliation before resuming"
  it("acts on a virtual display only with readback, and a takeover revokes the headless grant", async () => {
    const clock = { now: 10_000 };
    const coordinator = new AlphaControlCoordinator();
    const [action] = controlActions(coordinator, () => clock.now, 5_000);
    expect(action.name).toBe(CONTROL_ACTION_NAME);
    const before = observeFirefox(coordinator, [autoplaySwitch("Autoplay: On")], clock.now);

    const onAccessibility = new AlphaControlCoordinator();
    onAccessibility.observe({ tier: "TierAccessibility", packageName: FIREFOX, protection: "ScreenClear", nodes: [] }, clock.now);
    expect(onAccessibility.grantLease({
      packageName: FIREFOX, maxOps: 4, durationMs: 60_000, mode: "ModeVirtualDisplay", displayId: 7,
    }, clock.now)).toMatchObject({ ok: false, code: "INVALID_EXECUTION_MODE" });

    expect(coordinator.grantLease({
      packageName: FIREFOX, maxOps: 6, durationMs: 60_000, mode: "ModeVirtualDisplay", displayId: 7,
    }, clock.now)).toMatchObject({ ok: true, lease: { mode: "ModeVirtualDisplay", displayId: 7 } });

    const clicked = action.handler(fakeRuntime, emptyMessage("turn off autoplay"), emptyState, {
      parameters: { op: { type: "ui_click", snapshotId: before, expectedPackage: FIREFOX, nodeId: "autoplay_toggle" } },
    });
    const pending = coordinator.nextPending(clock.now);
    expect(pending?.op.type).toBe("ui_click");
    expect(coordinator.recordReceipt({ opId: pending!.opId, outcome: "done" }, clock.now + 100))
      .toMatchObject({ ok: false, code: "READBACK_REQUIRED" });
    const after = observeFirefox(coordinator, [autoplaySwitch("Autoplay: Off")], clock.now + 120);
    expect(coordinator.recordReceipt({ opId: pending!.opId, outcome: "done", postSnapshotId: after }, clock.now + 130).ok).toBe(true);
    expect(await clicked).toMatchObject({ success: true, data: { status: "done", postSnapshotId: after } });

    clock.now += 200;
    expect(coordinator.pauseForTakeover("TakeoverPayment", clock.now)).toMatchObject({
      ok: true,
      surfacedToForeground: true,
      effects: [
        { tag: "PauseForTakeover", reason: "TakeoverPayment", surfaceToForeground: true },
        { tag: "ReleaseVirtualDisplay", displayId: 7 },
      ],
    });
    expect(coordinator.snapshot(clock.now)).toMatchObject({
      takeover: "TakeoverPayment",
      needsReconcile: true,
      lease: { status: "LeaseRevoked", mode: "ModeForeground", displayId: 0 },
    });
    expect(coordinator.resumeAfterTakeover()).toMatchObject({ ok: false, code: "RECONCILIATION_REQUIRED" });

    const reconciled = observeFirefox(coordinator, [autoplaySwitch("Autoplay: Off")], clock.now + 100);
    expect(coordinator.resumeAfterTakeover().ok).toBe(true);
    expect(await action.handler(fakeRuntime, emptyMessage("scroll"), emptyState, {
      parameters: { op: { type: "ui_scroll", snapshotId: reconciled, expectedPackage: FIREFOX, direction: "down" } },
    })).toMatchObject({ success: false, data: { code: "LEASE_REQUIRED" } });
  });

  // spec/app/control/index.md, "The kill-switch immediately revokes any active lease, clears any in-flight operation, releases any virtual display, and signals the native bridge and overlay"
  it("releases the virtual display and revokes the lease when the owner stops control", () => {
    const coordinator = new AlphaControlCoordinator();
    observeFirefox(coordinator, [], 1_000);
    coordinator.grantLease({ packageName: FIREFOX, maxOps: 4, durationMs: 60_000, mode: "ModeVirtualDisplay", displayId: 5 }, 1_000);

    const stopped = coordinator.stop("owner_stop", 1_000);
    expect(stopped.state).toMatchObject({ killed: true, lease: { status: "LeaseRevoked", mode: "ModeForeground", displayId: 0 } });
    expect(stopped.effects).toContainEqual({ tag: "ReleaseVirtualDisplay", displayId: 5 });
  });
});
