// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"; spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import {
  AlphaControlCoordinator,
  CONTROL_ACTION_NAME,
  CONTROL_CONTEXT_MAX_CHARS,
  type ControlOpPayload,
  type ControlReceiptRecord,
  type DiscoveredAppFunction,
  ReversibleProfileStore,
  builtInProfileSpec,
  classifyActionTier,
  controlActions,
  controlProvider,
  detectTakeoverFromObservation,
  formatCompactControlContext,
  parseControlOp,
  runPhoneUseLoop,
  selectPreferredActionTier,
} from "../src/plugins/control.ts";
import type { AgentAction, AgentRuntimeLike } from "../src/plugins/types.ts";

const emptyMessage = (text: string) => ({ content: { text } }) as unknown as Parameters<AgentAction["handler"]>[1];
const emptyState = {} as unknown as NonNullable<Parameters<AgentAction["handler"]>[2]>;
const fakeRuntime = {} as unknown as AgentRuntimeLike;

describe("Full APK Control (Phone Use) v2", () => {
  // spec/app/control/index.md, "The control state tracks the active capability tier, latest observation, dual-mode bounded lease, single in-flight operation, reconciliation flag, takeover pause, and kill-switch"
  it("scopes AppFunctions dynamically per foreground app and strictly stays under 10k chars", async () => {
    const coordinator = new AlphaControlCoordinator();
    for (let i = 0; i < 40; i += 1) {
      const pkg = `com.other.app${i}`;
      const bloatedFns: DiscoveredAppFunction[] = Array.from({ length: 16 }, (_, idx) => ({
        functionId: `tool_${idx}.runAction`,
        packageName: pkg,
        displayName: `Action ${idx}`,
        description: "Very detailed tool schema description ".repeat(10),
        parameters: ["argA", "argB", "argC", "argD"],
      }));
      coordinator.registerDiscoveredFunctions(pkg, bloatedFns);
    }
    coordinator.registerDiscoveredFunctions("org.mozilla.firefox", [
      {
        functionId: "browser.openTab",
        packageName: "org.mozilla.firefox",
        displayName: "Open Tab",
        description: "Open an HTTPS URL in a new browser tab.",
        parameters: ["url", "pinned"],
      },
      {
        functionId: "browser.toggleAutoplay",
        packageName: "org.mozilla.firefox",
        displayName: "Toggle Autoplay",
        description: "Enable or disable media autoplay.",
        parameters: ["enabled"],
      },
    ]);

    const hugeNodes = Array.from({ length: 150 }, (_, idx) => ({
      nodeId: `n_${idx}`,
      role: "Button",
      text: `Interactive Control Element Number ${idx} ${"details ".repeat(30)}`,
      bounds: { left: 0, top: idx * 20, right: 400, bottom: idx * 20 + 18 },
      clickable: true,
      editable: false,
      scrollable: false,
      sensitive: false,
    }));

    coordinator.observe({
      tier: "TierPrivileged",
      capabilities: ["ui.observe.v1", "ui.act.v1", "app.functions.v2", "ui.virtual_display.v1"],
      packageName: "org.mozilla.firefox",
      activityName: "org.mozilla.fenix.HomeActivity",
      webUri: "https://example.org",
      protection: "ScreenClear",
      windowCount: 1,
      nodes: hugeNodes,
    }, 1_000);

    const provider = controlProvider(coordinator, () => 1_000);
    const context = (await provider.get(fakeRuntime, emptyMessage("context"), emptyState)).text ?? "";

    expect(context.length).toBeGreaterThan(100);
    expect(context.length).toBeLessThan(10_000);
    expect(context.length).toBeLessThanOrEqual(CONTROL_CONTEXT_MAX_CHARS);
    expect(context).toContain("browser.openTab");
    expect(context).toContain("browser.toggleAutoplay");
    expect(context).not.toContain("com.other.app0");
    expect(context).not.toContain("tool_0.runAction");

    const tightContext = formatCompactControlContext({
      ...coordinator.snapshot(1_000),
      maxChars: 600,
    });
    expect(tightContext.length).toBeLessThanOrEqual(600);
  });

  // spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
  it("enforces the 4-tier action priority ladder and opt-in screenshot gate", () => {
    expect(classifyActionTier("app_launch_package")).toBe("direct_os");
    expect(classifyActionTier("profile_apply")).toBe("direct_os");
    expect(classifyActionTier("virtual_display_create")).toBe("direct_os");
    expect(classifyActionTier("app_functions_discover")).toBe("app_functions");
    expect(classifyActionTier("app_function_execute")).toBe("app_functions");
    expect(classifyActionTier("ui_click")).toBe("accessibility_tree");
    expect(classifyActionTier("ui_capture_screen")).toBe("screenshot_fallback");

    expect(selectPreferredActionTier({
      hasDirectOsTool: true,
      hasMatchingAppFunction: true,
      hasAccessibilityTarget: true,
      allowScreenshotFallback: true,
    })).toBe("direct_os");

    expect(selectPreferredActionTier({
      hasDirectOsTool: false,
      hasMatchingAppFunction: true,
      hasAccessibilityTarget: true,
      allowScreenshotFallback: true,
    })).toBe("app_functions");

    expect(selectPreferredActionTier({
      hasDirectOsTool: false,
      hasMatchingAppFunction: false,
      hasAccessibilityTarget: true,
      allowScreenshotFallback: true,
    })).toBe("accessibility_tree");

    expect(selectPreferredActionTier({
      hasDirectOsTool: false,
      hasMatchingAppFunction: false,
      hasAccessibilityTarget: false,
      allowScreenshotFallback: false,
    })).toBeNull();

    expect(selectPreferredActionTier({
      hasDirectOsTool: false,
      hasMatchingAppFunction: false,
      hasAccessibilityTarget: false,
      allowScreenshotFallback: true,
    })).toBe("screenshot_fallback");
  });

  // spec/app/control/index.md, "The phone finishes an in-flight operation only with observed post-action readback for UI steps, and preemption flags state reconciliation before any retry"
  it("runs autonomous multi-step Phone Use loop with AppFunctions -> AX progression, readback verification, and post-interrupt reconciliation", async () => {
    let clock = 10_000;
    const coordinator = new AlphaControlCoordinator();
    coordinator.observe({
      tier: "TierPrivileged",
      capabilities: ["ui.observe.v1", "ui.act.v1", "app.functions.v2", "ui.virtual_display.v1"],
      packageName: "org.mozilla.firefox",
      activityName: "org.mozilla.fenix.SettingsActivity",
      protection: "ScreenClear",
      windowCount: 1,
      nodes: [
        {
          nodeId: "autoplay_toggle",
          role: "Switch",
          text: "Autoplay: On",
          bounds: { left: 20, top: 200, right: 400, bottom: 260 },
          clickable: true,
          editable: false,
          scrollable: false,
          sensitive: false,
        },
      ],
    }, clock);

    const badVirtualOnAx = new AlphaControlCoordinator();
    badVirtualOnAx.observe({
      tier: "TierAccessibility",
      packageName: "org.mozilla.firefox",
      protection: "ScreenClear",
      nodes: [],
    }, clock);
    expect(badVirtualOnAx.grantLease({
      packageName: "org.mozilla.firefox",
      maxOps: 4,
      durationMs: 60_000,
      mode: "ModeVirtualDisplay",
      displayId: 7,
    }, clock)).toMatchObject({ ok: false, code: "INVALID_EXECUTION_MODE" });

    const granted = coordinator.grantLease({
      packageName: "org.mozilla.firefox",
      maxOps: 6,
      durationMs: 60_000,
      mode: "ModeVirtualDisplay",
      displayId: 7,
    }, clock);
    expect(granted.ok).toBe(true);

    const refusedShot = await runPhoneUseLoop<ControlOpPayload, ControlReceiptRecord>({
      coordinator,
      targetPackage: "org.mozilla.firefox",
      maxSteps: 3,
      allowScreenshotFallback: false,
      now: () => clock,
      planNextStep: () => ({ kind: "op", op: { type: "ui_capture_screen", maxWidth: 720, quality: 70 } }),
    });
    expect(refusedShot).toMatchObject({ status: "refused", refusalCode: "SCREENSHOT_FALLBACK_DISABLED" });

    let step = 0;
    const loopPromise = runPhoneUseLoop<ControlOpPayload, ControlReceiptRecord>({
      coordinator,
      targetPackage: "org.mozilla.firefox",
      maxSteps: 4,
      allowScreenshotFallback: false,
      now: () => clock,
      planNextStep: ({ compactContext, state }) => {
        expect(compactContext.length).toBeLessThan(10_000);
        step += 1;
        if (step === 1) {
          return { kind: "op", op: { type: "app_functions_discover", packageName: "org.mozilla.firefox" } };
        }
        if (step === 2) {
          return {
            kind: "op",
            op: {
              type: "ui_click",
              snapshotId: state.foreground.snapId,
              expectedPackage: "org.mozilla.firefox",
              nodeId: "autoplay_toggle",
            },
            verifyReadback: (after) => after.nodes.some((n) => n.text === "Autoplay: Off"),
          };
        }
        return { kind: "done", summary: "Turned off autoplay and verified readback.", verifiedByReadback: true };
      },
    });

    await Promise.resolve();
    const pending1 = coordinator.nextPending(clock);
    expect(pending1?.op.type).toBe("app_functions_discover");
    coordinator.recordReceipt({
      opId: pending1!.opId,
      outcome: "done",
      result: {
        packageName: "org.mozilla.firefox",
        functions: [
          { functionId: "browser.openTab", packageName: "org.mozilla.firefox", parameters: ["url"] },
        ],
      },
    }, clock + 50);

    await Effect.runPromise(Effect.sleep("10 millis"));
    const pending2 = coordinator.nextPending(clock);
    expect(pending2?.op.type).toBe("ui_click");
    const missingReadback = coordinator.recordReceipt({
      opId: pending2!.opId,
      outcome: "done",
    }, clock + 100);
    expect(missingReadback).toMatchObject({ ok: false, code: "READBACK_REQUIRED" });

    const obsAfter = coordinator.observe({
      tier: "TierPrivileged",
      packageName: "org.mozilla.firefox",
      activityName: "org.mozilla.fenix.SettingsActivity",
      protection: "ScreenClear",
      nodes: [
        {
          nodeId: "autoplay_toggle",
          role: "Switch",
          text: "Autoplay: Off",
          bounds: { left: 20, top: 200, right: 400, bottom: 260 },
          clickable: true,
          editable: false,
          scrollable: false,
          sensitive: false,
        },
      ],
    }, clock + 120);
    expect(obsAfter.ok).toBe(true);
    if (!obsAfter.ok) throw new Error("expected ok observation");
    coordinator.recordReceipt({
      opId: pending2!.opId,
      outcome: "done",
      postSnapshotId: obsAfter.snapshotId,
    }, clock + 130);

    const loopResult = await loopPromise;
    expect(loopResult.status).toBe("completed");
    expect(loopResult.tiersUsed).toEqual(["app_functions", "accessibility_tree"]);
    expect(coordinator.scopedAppFunctionsFor("org.mozilla.firefox").map((fn) => fn.functionId)).toEqual(["browser.openTab"]);

    coordinator.observe({
      tier: "TierPrivileged",
      packageName: "org.mozilla.firefox",
      activityName: "org.mozilla.fenix.HomeActivity",
      protection: "ScreenClear",
      nodes: [
        {
          nodeId: "pay_btn",
          role: "Button",
          text: "Pay now $19.99",
          bounds: { left: 10, top: 100, right: 300, bottom: 160 },
          clickable: true,
          editable: false,
          scrollable: false,
          sensitive: false,
        },
      ],
    }, clock + 200);
    expect(detectTakeoverFromObservation(coordinator.snapshot(clock + 200).foreground, 1)).toBe("TakeoverPayment");

    const takeoverRun = await runPhoneUseLoop<ControlOpPayload, {
      readonly opId: number;
      readonly outcome: "done" | "refused" | "preempted";
    }>({
      coordinator,
      targetPackage: "org.mozilla.firefox",
      maxSteps: 2,
      now: () => clock + 200,
      planNextStep: () => ({ kind: "done", summary: "should never reach", verifiedByReadback: true }),
    });
    expect(takeoverRun).toMatchObject({
      status: "paused_for_takeover",
      takeoverReason: "TakeoverPayment",
      surfacedToForeground: true,
    });
    expect(coordinator.snapshot(clock + 200)).toMatchObject({
      takeover: "TakeoverPayment",
      needsReconcile: true,
      lease: { mode: "ModeForeground", displayId: 0 },
    });

    expect(coordinator.resumeAfterTakeover()).toMatchObject({ ok: false, code: "RECONCILIATION_REQUIRED" });
    expect(coordinator.dispatch(
      { type: "ui_scroll", snapshotId: coordinator.snapshot(clock + 200).foreground.snapId, expectedPackage: "org.mozilla.firefox", direction: "down" },
      clock + 250,
    )).toMatchObject({ ok: false, code: "RECONCILIATION_REQUIRED" });

    coordinator.observe({
      tier: "TierPrivileged",
      packageName: "org.mozilla.firefox",
      activityName: "org.mozilla.fenix.HomeActivity",
      protection: "ScreenClear",
      nodes: [],
    }, clock + 300);
    expect(coordinator.resumeAfterTakeover().ok).toBe(true);
    expect(coordinator.snapshot(clock + 300)).toMatchObject({ needsReconcile: false, takeover: "TakeoverNone" });
    clock += 300;
  });

  // spec/app/control/index.md, "The kill-switch immediately revokes any active lease, clears any in-flight operation, releases any virtual display, and signals the native bridge and overlay"
  it("aborts Phone Use loop immediately on AbortSignal and app-switch", async () => {
    const coordinator = new AlphaControlCoordinator();
    coordinator.observe({
      tier: "TierPrivileged",
      packageName: "org.mozilla.firefox",
      protection: "ScreenClear",
      nodes: [],
    }, 1_000);
    coordinator.grantLease({
      packageName: "org.mozilla.firefox",
      maxOps: 4,
      durationMs: 60_000,
      mode: "ModeVirtualDisplay",
      displayId: 5,
    }, 1_000);

    const abortController = new AbortController();
    abortController.abort();
    const aborted = await runPhoneUseLoop<ControlOpPayload, { readonly opId: number; readonly outcome: "done" | "refused" | "preempted" }>({
      coordinator,
      targetPackage: "org.mozilla.firefox",
      maxSteps: 4,
      signal: abortController.signal,
      now: () => 1_000,
      planNextStep: () => ({ kind: "done", summary: "never", verifiedByReadback: true }),
    });
    expect(aborted.status).toBe("aborted");
    expect(coordinator.snapshot(1_000)).toMatchObject({
      killed: true,
      lease: { status: "LeaseRevoked", mode: "ModeForeground", displayId: 0 },
    });
  });

  // spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
  it("supports reversible OS profiles (read -> preview -> apply -> restore preserving manual edits) via store and DEVICE_CONTROL", async () => {
    const store = new ReversibleProfileStore({
      dnd_mode: "off",
      notification_silence: "disabled",
      screen_timeout_seconds: "60",
      home_shortcuts: "default_pack",
    });
    const coordinator = new AlphaControlCoordinator(store);
    coordinator.observe({
      tier: "TierPrivileged",
      packageName: "org.mozilla.firefox",
      protection: "ScreenClear",
      nodes: [],
    }, 1_000);
    const [action] = controlActions(coordinator, () => 2_000, 0);
    expect(action.name).toBe(CONTROL_ACTION_NAME);

    expect(parseControlOp({ type: "virtual_display_create", packageName: "org.mozilla.firefox", width: 1080, height: 2400, densityDpi: 420 })).toBeDefined();
    expect(parseControlOp({ type: "profile_preview", profileId: "recording" })).toBeDefined();
    expect(parseControlOp({ type: "profile_apply", profileId: "recording", durationMs: 2_700_000 })).toBeDefined();
    expect(parseControlOp({ type: "profile_restore", receiptId: "profile-1" })).toBeDefined();

    const previewRes = await action.handler(fakeRuntime, emptyMessage("preview recording"), emptyState, {
      parameters: { op: { type: "profile_preview", profileId: "recording" } },
    });
    expect(previewRes?.success).toBe(true);
    expect(store.readCurrent()).toMatchObject({ dnd_mode: "off", screen_timeout_seconds: "60" });

    const applyRes = await action.handler(fakeRuntime, emptyMessage("apply recording"), emptyState, {
      parameters: { op: { type: "profile_apply", profileId: "recording", durationMs: 2_700_000 } },
    });
    expect(applyRes?.success).toBe(true);
    const receiptId = (applyRes?.data as { receipt: { receiptId: string } }).receipt.receiptId;
    expect(store.readCurrent()).toMatchObject({
      dnd_mode: "alarms_only",
      notification_silence: "enabled",
      screen_timeout_seconds: "600",
      home_shortcuts: "recording_pack",
    });

    store.manualEdit("screen_timeout_seconds", "180");

    const restoreRes = await action.handler(fakeRuntime, emptyMessage("restore recording"), emptyState, {
      parameters: { op: { type: "profile_restore", receiptId } },
    });
    expect(restoreRes?.success).toBe(true);
    expect(store.readCurrent()).toEqual({
      dnd_mode: "off",
      notification_silence: "disabled",
      screen_timeout_seconds: "180",
      home_shortcuts: "default_pack",
    });

    store.manualEdit("dnd_mode", "total_silence");
    const repeatRestore = store.restore(receiptId);
    expect(repeatRestore).toMatchObject({ ok: true, alreadyRestored: true });
    expect(store.readCurrent().dnd_mode).toBe("total_silence");

    const focus = builtInProfileSpec("focus")!;
    store.apply(focus, 5_000, 1_000);
    expect(store.readCurrent().dnd_mode).toBe("priority");
    const expired = store.restoreExpired(6_000);
    expect(expired).toHaveLength(1);
    expect(store.readCurrent().dnd_mode).toBe("total_silence");
  });
});
