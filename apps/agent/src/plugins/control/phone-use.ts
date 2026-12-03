// spec/app/control/index.md, "Story: Control a third-party app within an owner-approved lease"
import type { ProfileReceipt } from "./profiles.ts";

/** Hard character budget for dynamic external-control prompt context (honors Shaw's <10k context discipline). */
export const CONTROL_CONTEXT_MAX_CHARS = 9_600;

/** Maximum AppFunctions surfaced per foreground package to avoid prompt bloat. */
export const MAX_SCOPED_APP_FUNCTIONS = 12;

/** Maximum interactive UI tree nodes summarized in compact control context. */
export const MAX_COMPACT_UI_NODES = 20;

/** Execution mode matching spec/app/control/index.md. */
export type ExecutionMode = "ModeForeground" | "ModeVirtualDisplay";

/** Human takeover trigger classification matching spec/app/control/index.md. */
export type TakeoverReason =
  | "TakeoverNone"
  | "TakeoverAuth"
  | "TakeoverPayment"
  | "TakeoverPermission"
  | "TakeoverAmbiguous";

/** Four-tier action priority ladder from the OS-level agent control plan. */
export type ActionTier =
  | "direct_os"
  | "app_functions"
  | "accessibility_tree"
  | "screenshot_fallback";

/** Compact discovered Android 16+/17 AppFunction schema descriptor scoped to one package. */
export interface DiscoveredAppFunction {
  readonly functionId: string;
  readonly packageName: string;
  readonly displayName?: string;
  readonly description?: string;
  readonly parameters: readonly string[];
}

/** Normalized UI node reported by the native accessibility service. */
export interface ObservedUiNode {
  readonly nodeId: string;
  readonly role: string;
  readonly resourceId?: string;
  readonly text?: string;
  readonly contentDescription?: string;
  readonly hintText?: string;
  readonly bounds: { readonly left: number; readonly top: number; readonly right: number; readonly bottom: number };
  readonly clickable: boolean;
  readonly editable: boolean;
  readonly scrollable: boolean;
  readonly sensitive: boolean;
}

/** Minimal observation snapshot needed for compact context and takeover checks. */
export interface CompactObservationView {
  readonly snapId: number;
  readonly packageName: string;
  readonly activityName: string;
  readonly webUri: string | null;
  readonly targetKind: "AllowedApp" | "BlockedApp" | "NoTarget";
  readonly protection: "ScreenClear" | "ScreenLocked" | "SecureFlag" | "PrivateTab" | "SensitiveView";
  readonly nodes: readonly ObservedUiNode[];
}

/** Input passed to `formatCompactControlContext`. */
export interface CompactContextInput {
  readonly tier: "TierNone" | "TierAccessibility" | "TierPrivileged";
  readonly foreground: CompactObservationView;
  readonly lease: {
    readonly status: "LeaseInactive" | "LeaseActive" | "LeaseRevoked";
    readonly packageName: string;
    readonly maxOps: number;
    readonly usedOps: number;
    readonly mode: ExecutionMode;
    readonly displayId: number;
  };
  readonly killed: boolean;
  readonly needsReconcile: boolean;
  readonly takeover: TakeoverReason;
  readonly appFunctions: readonly DiscoveredAppFunction[];
  readonly activeProfiles: readonly ProfileReceipt[];
  readonly maxChars?: number;
}

const AUTH_MARKERS = [
  "sign in", "log in", "login", "password", "passkey", "two-factor", "2fa",
  "verification code", "one-time code", "authenticate", "oauth", "verify identity",
] as const;

const PAYMENT_MARKERS = [
  "checkout", "pay now", "place order", "confirm purchase", "complete payment",
  "credit card", "debit card", "billing", "cvv", "wire transfer", "send money", "subscribe now",
] as const;

const PERMISSION_MARKERS = [
  "allow this app", "grant permission", "permission request", "allow access to",
  "install unknown apps", "accessibility permission", "device admin",
] as const;

/** Classify a control operation type into the 4-tier action priority ladder. */
export function classifyActionTier(opType: string): ActionTier {
  switch (opType) {
    case "app_launch_package":
    case "app_open_url":
    case "virtual_display_create":
    case "virtual_display_release":
    case "virtual_display_launch":
    case "profile_preview":
    case "profile_apply":
    case "profile_restore":
      return "direct_os";
    case "app_functions_discover":
    case "app_function_execute":
      return "app_functions";
    case "ui_capture_screen":
      return "screenshot_fallback";
    default:
      return "accessibility_tree";
  }
}

/**
 * Pick the highest-priority feasible action tier strictly following the 4-tier ladder:
 * Direct OS tools -> AppFunctions -> AccessibilityService UI tree -> opt-in screenshot fallback.
 */
export function selectPreferredActionTier(options: {
  readonly hasDirectOsTool: boolean;
  readonly hasMatchingAppFunction: boolean;
  readonly hasAccessibilityTarget: boolean;
  readonly allowScreenshotFallback: boolean;
}): ActionTier | null {
  if (options.hasDirectOsTool) return "direct_os";
  if (options.hasMatchingAppFunction) return "app_functions";
  if (options.hasAccessibilityTarget) return "accessibility_tree";
  if (options.allowScreenshotFallback) return "screenshot_fallback";
  return null;
}

/** Inspect foreground metadata, visible node labels, and candidate ambiguity for mandatory human takeover. */
export function detectTakeoverFromObservation(
  observation: Pick<CompactObservationView, "packageName" | "activityName" | "protection" | "nodes">,
  candidateMatchCount = 1,
): TakeoverReason {
  const pkg = observation.packageName.trim().toLowerCase();
  const act = observation.activityName.trim().toLowerCase();
  if (pkg.includes("permissioncontroller") || pkg.includes("packageinstaller") || act.includes("grantpermissions")) {
    return "TakeoverPermission";
  }
  if (act.includes("billing") || act.includes("purchase") || act.includes("payment") || act.includes("checkout")) {
    return "TakeoverPayment";
  }
  if (act.includes("login") || act.includes("signin") || act.includes("auth") || act.includes("credential")) {
    return "TakeoverAuth";
  }
  if (observation.protection === "SensitiveView") {
    return "TakeoverAuth";
  }
  for (const node of observation.nodes) {
    if (node.sensitive) return "TakeoverAuth";
    const text = [node.text, node.contentDescription, node.hintText]
      .filter((part): part is string => typeof part === "string" && part.length > 0)
      .join(" ")
      .toLowerCase();
    if (text === "") continue;
    if (PERMISSION_MARKERS.some((marker) => text.includes(marker))) return "TakeoverPermission";
    if (PAYMENT_MARKERS.some((marker) => text.includes(marker))) return "TakeoverPayment";
    if (AUTH_MARKERS.some((marker) => text.includes(marker))) return "TakeoverAuth";
  }
  if (candidateMatchCount > 1) {
    return "TakeoverAmbiguous";
  }
  return "TakeoverNone";
}

function clampText(text: string, maxLen: number): string {
  const normalized = text.replace(/\s+/g, " ").trim();
  return normalized.length <= maxLen ? normalized : `${normalized.slice(0, maxLen - 1)}…`;
}

/**
 * Format compact, dynamically-scoped control context strictly bounded below `CONTROL_CONTEXT_MAX_CHARS`
 * (<10k chars). Includes ONLY the active foreground app's AppFunctions + compact interactive UI tree.
 */
export function formatCompactControlContext(input: CompactContextInput): string {
  if (input.tier === "TierNone") {
    return "";
  }
  if (input.foreground.protection !== "ScreenClear") {
    return `External app control: screen protected (${input.foreground.protection}); observation withheld.`;
  }
  if (input.foreground.targetKind === "BlockedApp") {
    return `External app control: foreground package ${input.foreground.packageName} is blocked from automation.`;
  }
  const budget = Math.min(CONTROL_CONTEXT_MAX_CHARS, Math.max(512, input.maxChars ?? CONTROL_CONTEXT_MAX_CHARS));
  const remaining = input.lease.status === "LeaseActive" ? input.lease.maxOps - input.lease.usedOps : 0;
  const activePkg = input.foreground.packageName || input.lease.packageName || "";
  const lines: string[] = [
    `External app control: tier=${input.tier}, package=${input.foreground.packageName || "none"}, snapshotId=${input.foreground.snapId}, mode=${input.lease.mode}, displayId=${input.lease.displayId}`,
    `Lease: status=${input.lease.status}, target=${input.lease.packageName || "none"}, remainingOps=${remaining}, killed=${input.killed}, needsReconcile=${input.needsReconcile}, takeover=${input.takeover}`,
  ];
  if (input.foreground.webUri !== null) {
    lines.push(`Active web URL: ${clampText(input.foreground.webUri, 256)}`);
  }
  if (input.activeProfiles.length > 0) {
    const profileSummary = input.activeProfiles
      .slice(0, 4)
      .map((receipt) => `${receipt.profileId}(${receipt.receiptId})`)
      .join(", ");
    lines.push(`Active reversible profiles: ${profileSummary}`);
  }

  const scopedFunctions = activePkg === ""
    ? []
    : input.appFunctions
      .filter((fn) => fn.packageName === activePkg)
      .slice(0, MAX_SCOPED_APP_FUNCTIONS);
  if (scopedFunctions.length > 0) {
    lines.push(`AppFunctions (${activePkg}, Tier 2 preferred over UI scraping):`);
    for (const fn of scopedFunctions) {
      const params = fn.parameters.slice(0, 8).join(", ");
      const desc = fn.description ? ` - ${clampText(fn.description, 80)}` : "";
      lines.push(`- ${fn.functionId}(${params})${desc}`);
    }
  }

  const interactive = input.foreground.nodes
    .filter((node) => node.clickable || node.editable || node.scrollable)
    .slice(0, MAX_COMPACT_UI_NODES);
  if (interactive.length > 0) {
    lines.push("Visible interactive elements:");
    for (const node of interactive) {
      const rawLabel = node.text ?? node.contentDescription ?? node.hintText ?? node.resourceId ?? node.role;
      const label = clampText(rawLabel, 64);
      lines.push(`- ${node.nodeId} [${node.role}] "${label}" (${node.bounds.left},${node.bounds.top},${node.bounds.right},${node.bounds.bottom})`);
    }
  }

  const assembled: string[] = [];
  let usedChars = 0;
  for (const line of lines) {
    const nextSize = usedChars + (assembled.length > 0 ? 1 : 0) + line.length;
    if (nextSize > budget) break;
    assembled.push(line);
    usedChars = nextSize;
  }
  return assembled.join("\n");
}

/** Planner decision returned on each iteration of the autonomous Phone Use loop. */
export type PhoneUsePlanStep<Op> =
  | { readonly kind: "done"; readonly summary: string; readonly verifiedByReadback: boolean }
  | { readonly kind: "takeover"; readonly reason: Exclude<TakeoverReason, "TakeoverNone">; readonly detail: string }
  | {
    readonly kind: "op";
    readonly op: Op;
    readonly candidateMatchCount?: number;
    readonly verifyReadback?: (after: CompactObservationView) => boolean;
  };

/** Minimal execution receipt shape consumed by the Phone Use loop. */
export interface PhoneUseReceiptLike {
  readonly opId: number;
  readonly outcome: "done" | "refused" | "preempted";
  readonly refusalCode?: string;
  readonly postSnapshotId?: number;
  readonly result?: Record<string, unknown>;
}

/** Minimal coordinator interface driven by `runPhoneUseLoop` (avoids circular import with control.ts). */
export interface PhoneUseCoordinatorLike<Op extends { readonly type: string }, Receipt extends PhoneUseReceiptLike> {
  snapshot(nowMs: number): CompactContextInput & {
    readonly lease: CompactContextInput["lease"] & { readonly leaseId: number; readonly expiresAtMs: number };
  };
  dispatch(op: Op, nowMs: number):
    | { readonly ok: true; readonly pending: { readonly opId: number; readonly boundSnapId: number; readonly expectedPackage: string } }
    | { readonly ok: false; readonly code: string; readonly status: number };
  waitForReceipt(opId: number, timeoutMs: number): Promise<Receipt | undefined>;
  pauseForTakeover(reason: Exclude<TakeoverReason, "TakeoverNone">, nowMs: number):
    | { readonly ok: true; readonly surfacedToForeground: boolean }
    | { readonly ok: false };
  stop(reason: string, nowMs: number): unknown;
}

/** Final outcome returned by `runPhoneUseLoop`. */
export interface PhoneUseLoopResult<Receipt> {
  readonly status:
    | "completed"
    | "paused_for_takeover"
    | "aborted"
    | "needs_reconcile"
    | "refused"
    | "budget_exhausted";
  readonly summary: string;
  readonly stepsExecuted: number;
  readonly tiersUsed: readonly ActionTier[];
  readonly receipts: readonly Receipt[];
  readonly takeoverReason?: TakeoverReason;
  readonly surfacedToForeground?: boolean;
  readonly refusalCode?: string;
}

function checkLoopPreconditions<Op extends { readonly type: string }, Receipt extends PhoneUseReceiptLike>(
  coordinator: PhoneUseCoordinatorLike<Op, Receipt>,
  state: CompactContextInput,
  targetPackage: string,
  stepIndex: number,
  nowMs: number,
  tiersUsed: readonly ActionTier[],
  receipts: readonly Receipt[],
): PhoneUseLoopResult<Receipt> | undefined {
  if (state.killed) {
    return {
      status: "aborted",
      summary: "Stopped because the kill-switch is active.",
      stepsExecuted: receipts.length,
      tiersUsed,
      receipts,
    };
  }
  if (state.needsReconcile) {
    return {
      status: "needs_reconcile",
      summary: "Paused until a fresh screen observation reconciles post-interrupt state.",
      stepsExecuted: receipts.length,
      tiersUsed,
      receipts,
      refusalCode: "RECONCILIATION_REQUIRED",
    };
  }
  if (state.takeover !== "TakeoverNone") {
    return {
      status: "paused_for_takeover",
      summary: `Paused for human takeover (${state.takeover}).`,
      stepsExecuted: receipts.length,
      tiersUsed,
      receipts,
      takeoverReason: state.takeover,
    };
  }
  if (state.foreground.protection !== "ScreenClear" || state.foreground.targetKind === "BlockedApp") {
    const reason: Exclude<TakeoverReason, "TakeoverNone"> =
      state.foreground.packageName.includes("permissioncontroller")
        ? "TakeoverPermission"
        : "TakeoverAuth";
    const paused = coordinator.pauseForTakeover(reason, nowMs);
    return {
      status: "paused_for_takeover",
      summary: `Paused on protected/blocked screen (${state.foreground.protection}).`,
      stepsExecuted: receipts.length,
      tiersUsed,
      receipts,
      takeoverReason: reason,
      surfacedToForeground: paused.ok ? paused.surfacedToForeground : false,
    };
  }
  if (
    stepIndex > 0
    && state.foreground.packageName !== ""
    && state.foreground.packageName !== targetPackage
  ) {
    coordinator.stop("app_switched", nowMs);
    return {
      status: "aborted",
      summary: `Stopped immediately after foreground switched to ${state.foreground.packageName}.`,
      stepsExecuted: receipts.length,
      tiersUsed,
      receipts,
    };
  }
  const detectedTakeover = detectTakeoverFromObservation(state.foreground, 1);
  if (detectedTakeover !== "TakeoverNone") {
    const paused = coordinator.pauseForTakeover(detectedTakeover, nowMs);
    return {
      status: "paused_for_takeover",
      summary: `Paused for human takeover (${detectedTakeover}).`,
      stepsExecuted: receipts.length,
      tiersUsed,
      receipts,
      takeoverReason: detectedTakeover,
      surfacedToForeground: paused.ok ? paused.surfacedToForeground : false,
    };
  }
  return undefined;
}

/**
 * Bounded autonomous multi-step Phone Use loop enforcing:
 * 1. 4-tier priority ladder (with opt-in screenshot fallback gate),
 * 2. Compact per-foreground-app dynamic context (<10k chars),
 * 3. Instant Stop / AbortSignal / app-switch interruption,
 * 4. Automatic human takeover pause & virtual-display foreground surfacing,
 * 5. Observed-readback completion verification & post-interrupt reconciliation.
 */
export async function runPhoneUseLoop<
  Op extends { readonly type: string },
  Receipt extends PhoneUseReceiptLike,
>(options: {
  readonly coordinator: PhoneUseCoordinatorLike<Op, Receipt>;
  readonly targetPackage: string;
  readonly maxSteps: number;
  readonly allowScreenshotFallback?: boolean;
  readonly receiptTimeoutMs?: number;
  readonly signal?: AbortSignal;
  readonly now?: () => number;
  readonly planNextStep: (input: {
    readonly stepIndex: number;
    readonly compactContext: string;
    readonly state: CompactContextInput;
    readonly preferredTier: ActionTier | null;
    readonly receipts: readonly Receipt[];
  }) => Promise<PhoneUsePlanStep<Op>> | PhoneUsePlanStep<Op>;
}): Promise<PhoneUseLoopResult<Receipt>> {
  const now = options.now ?? (() => Date.now());
  const allowScreenshot = options.allowScreenshotFallback ?? false;
  const receiptTimeoutMs = options.receiptTimeoutMs ?? 10_000;
  const stepCap = Math.max(1, Math.min(12, Math.trunc(options.maxSteps)));
  const isAborted = () => options.signal?.aborted === true;
  const receipts: Receipt[] = [];
  const tiersUsed: ActionTier[] = [];
  let readbackObservedCount = 0;

  for (let stepIndex = 0; stepIndex < stepCap; stepIndex += 1) {
    if (isAborted()) {
      options.coordinator.stop("abort_signal", now());
      return {
        status: "aborted",
        summary: "Stopped immediately on abort signal.",
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
      };
    }

    const state = options.coordinator.snapshot(now());
    const halted = checkLoopPreconditions(
      options.coordinator,
      state,
      options.targetPackage,
      stepIndex,
      now(),
      tiersUsed,
      receipts,
    );
    if (halted !== undefined) return halted;

    const compactContext = formatCompactControlContext(state);
    const hasScopedFunctions = state.appFunctions.some((fn) => fn.packageName === options.targetPackage);
    const hasAxNodes = state.foreground.nodes.some((node) => node.clickable || node.editable || node.scrollable);
    const preferredTier = selectPreferredActionTier({
      hasDirectOsTool: state.foreground.packageName !== options.targetPackage,
      hasMatchingAppFunction: hasScopedFunctions,
      hasAccessibilityTarget: hasAxNodes,
      allowScreenshotFallback: allowScreenshot,
    });

    const plan = await options.planNextStep({
      stepIndex,
      compactContext,
      state,
      preferredTier,
      receipts,
    });

    if (isAborted()) {
      options.coordinator.stop("abort_signal", now());
      return {
        status: "aborted",
        summary: "Stopped immediately on abort signal.",
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
      };
    }

    if (plan.kind === "done") {
      if (!plan.verifiedByReadback && readbackObservedCount === 0 && receipts.length > 0) {
        return {
          status: "needs_reconcile",
          summary: "Cannot mark task complete without observed screen readback.",
          stepsExecuted: receipts.length,
          tiersUsed,
          receipts,
          refusalCode: "READBACK_REQUIRED",
        };
      }
      return {
        status: "completed",
        summary: plan.summary,
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
      };
    }

    if (plan.kind === "takeover") {
      const paused = options.coordinator.pauseForTakeover(plan.reason, now());
      return {
        status: "paused_for_takeover",
        summary: plan.detail,
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        takeoverReason: plan.reason,
        surfacedToForeground: paused.ok ? paused.surfacedToForeground : false,
      };
    }

    if ((plan.candidateMatchCount ?? 1) > 1) {
      const paused = options.coordinator.pauseForTakeover("TakeoverAmbiguous", now());
      return {
        status: "paused_for_takeover",
        summary: "Multiple ambiguous targets matched; paused for owner disambiguation.",
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        takeoverReason: "TakeoverAmbiguous",
        surfacedToForeground: paused.ok ? paused.surfacedToForeground : false,
      };
    }

    const tier = classifyActionTier(plan.op.type);
    if (tier === "screenshot_fallback" && !allowScreenshot) {
      return {
        status: "refused",
        summary: "Screenshot fallback is opt-in only and disabled for this session.",
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        refusalCode: "SCREENSHOT_FALLBACK_DISABLED",
      };
    }

    const dispatched = options.coordinator.dispatch(plan.op, now());
    if (!dispatched.ok) {
      return {
        status: dispatched.code === "RECONCILIATION_REQUIRED" ? "needs_reconcile" : "refused",
        summary: `Step refused (${dispatched.code}).`,
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        refusalCode: dispatched.code,
      };
    }
    tiersUsed.push(tier);

    const receipt = await options.coordinator.waitForReceipt(dispatched.pending.opId, receiptTimeoutMs);
    if (receipt === undefined) {
      return {
        status: "needs_reconcile",
        summary: "Step timed out awaiting execution receipt; reconcile before retrying.",
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        refusalCode: "RECEIPT_TIMEOUT",
      };
    }
    receipts.push(receipt);

    if (receipt.outcome === "preempted") {
      return {
        status: "needs_reconcile",
        summary: `Interrupted (${receipt.refusalCode ?? "preempted"}); reconcile observed state before retrying.`,
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        refusalCode: receipt.refusalCode ?? "PREEMPTED",
      };
    }
    if (receipt.outcome === "refused") {
      return {
        status: "refused",
        summary: `Operation refused (${receipt.refusalCode ?? "refused"}).`,
        stepsExecuted: receipts.length,
        tiersUsed,
        receipts,
        refusalCode: receipt.refusalCode ?? "REFUSED",
      };
    }

    if (receipt.postSnapshotId !== undefined && receipt.postSnapshotId > dispatched.pending.boundSnapId) {
      readbackObservedCount += 1;
    }
    if (plan.verifyReadback !== undefined) {
      const afterState = options.coordinator.snapshot(now());
      if (!plan.verifyReadback(afterState.foreground)) {
        return {
          status: "needs_reconcile",
          summary: "Observed post-action readback did not verify expected state change.",
          stepsExecuted: receipts.length,
          tiersUsed,
          receipts,
          refusalCode: "READBACK_MISMATCH",
        };
      }
      readbackObservedCount += 1;
    }
  }

  return {
    status: "budget_exhausted",
    summary: `Reached bounded step limit (${stepCap}).`,
    stepsExecuted: receipts.length,
    tiersUsed,
    receipts,
  };
}
