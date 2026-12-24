import type { NotificationsNativePlugin, PendingNoticeTap } from "@elizaos/os-bridges";
import { Effect } from "effect";
import { type DigestResult, type PhoneWorkflowSpec, type WorkflowPhoneReview, workflowSha } from "@elizaos/plugin-workflow-client";
import type { NativeDigestSnapshot } from "../../src/platform/hosted-digests.vibe";
import { answered, type Faked, rejection } from "./phone.ts";
import { type Route, readJsonBody } from "./routes.ts";
import { textReview } from "./text-review.ts";

const record = {
  id: "monthly-statement",
  versionId: "monthly-statement-v3",
  name: "Monthly statement",
  description: "",
  active: false,
  removed: false,
  steps: [{ label: "Supplied text" }],
};
const removed = {
  ...record,
  id: "retired-brief",
  versionId: "retired-brief-v2",
  name: "Retired brief",
  removed: true,
  triggerCleanup: "complete",
};
const startedAt = "2026-11-24T07:00:00.000Z";
const receipt = {
  id: "monthly-statement-r1", workflowId: record.id, workflowVersionId: record.versionId,
  status: "finished", startedAt, finished: true, output: "Your statement is ready.",
};

type Statement = typeof record & { triggerCleanup?: "complete"; metadata?: { elizaPhoneWorkflowSpec: string } };

/** The workflow endpoint stores the phone specification as JSON within its metadata. */
export function editableStatement(world: WorkflowsScene) {
  const spec: PhoneWorkflowSpec = {
    version: 1, name: world.statement.name, description: world.statement.description, trigger: { kind: "manual" },
    steps: [{ id: "source", kind: "Read", operation: "supplied_text", text: "Reviewed statement text" }],
  };
  world.statement.metadata = { elizaPhoneWorkflowSpec: JSON.stringify(spec) };
  return spec;
}

/** The agent's manual and timed workflows, including Calendar when a device can read it. */
const catalog = {
  specVersion: 1, maximumSteps: 32, maximumSpecBytes: 65_536, catalogRevision: "fake-catalog-1", compilerRevision: "fake-compiler-1",
  triggers: [{ kind: "manual", available: true }, { kind: "time", available: true }],
  palette: [
    { kind: "Read", operations: [{ id: "supplied_text", available: true }, { id: "calendar_range", available: true }] },
    { kind: "If", operations: [{ id: "contains", available: true }] },
    { kind: "Write", operations: [{ id: "compose_draft", available: true }, { id: "model_draft", available: true }] },
  ],
};

async function digest(spec: unknown): Promise<string> {
  const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(spec) ?? ""));
  return Array.from(new Uint8Array(bytes), (byte) => byte.toString(16).padStart(2, "0")).join("");
}

const approvalNode = "preview";
const approvalDigest = "a".repeat(64);
const executionPath = `/api/workflow/executions/${receipt.id}`;

export async function workflowNoteOffer(world: WorkflowsScene, agentId: string) {
  return workflowPhoneOffer(world, agentId, "create_note");
}

export async function workflowPhoneOffer(world: WorkflowsScene, agentId: string, kind: "create_note" | "post_notification" | "speak_text") {
  const words = "A reviewed note.";
  const title = kind === "post_notification" ? "A reviewed notification" : "Statement saved by Workflows";
  const operation = kind === "speak_text" ? { type: kind, text: words } as const : { type: kind, title, body: words };
  const offer = textReview(agentId, kind === "create_note" ? "workflow-note-proposal" : "workflow-" + kind + "-proposal", operation);
  const { installationId, enrollmentId } = offer.proposal.payload;
  const step = kind === "post_notification" ? { id: approvalNode, kind: "Notify", operation: "app_notification", source: "source", title } as const
    : kind === "speak_text" ? { id: approvalNode, kind: "Speak", operation: "read_aloud", source: "source" } as const
    : { id: approvalNode, kind: "Write", operation: "save_note", source: "source", title } as const;
  const spec: WorkflowPhoneReview["spec"] = {
    device: { installationId, enrollmentId },
    version: 1, name: record.name, description: "", trigger: { kind: "manual" },
    steps: [{ id: "source", kind: "Read", operation: "supplied_text", text: words }, step],
  };
  const specDigest = await Effect.runPromise(workflowSha(spec));
  const scope = { runId: receipt.id, workflowId: record.id, versionId: record.versionId, specDigest };
  world.phoneReview = { ...scope, spec, status: "running", finished: false, cancellationRequestedAt: null };
  const settled = Promise.withResolvers<void>();
  world.deviceReceipt = settled.promise;
  offer.workflow = { binding: { ...scope, stepId: approvalNode }, offered: () => world.stage === "Device", answered: settled.resolve };
  return offer;
}

type PromptTiming =
  | { triggerType: "once"; scheduledAtIso: string }
  | { triggerType: "cron"; cronExpression: string }
  | { triggerType: "event"; eventKind: string };

type Prompt = PromptTiming & {
  id: string;
  displayName: string;
  instructions: string;
  enabled: boolean;
  revision: number;
  timezone: string;
  program?: "communications-recap-v1";
  deliveryConversationId?: string;
};

type PostApprovalNotice = Parameters<NotificationsNativePlugin["postWorkflowApproval"]>[0];
type PostResultNotice = Parameters<NotificationsNativePlugin["postWorkflow"]>[0];

export interface NativeApprovalNotices {
  readonly posted: PostApprovalNotice[];
  readonly results: PostResultNotice[];
  readonly consumed: string[];
  readonly withdrawn: string[];
  pending?: PendingNoticeTap;
  tap(request: PostApprovalNotice): void;
  tapResult(request: PostResultNotice, question?: boolean): void;
}

export function nativeApprovalNotices(): NativeApprovalNotices {
  return { posted: [], results: [], consumed: [], withdrawn: [], tap() {}, tapResult() {} };
}

// spec/app/workflows/approvals.md, "Story: Open the run a notice names"
type WorkflowHostScope = { kind: "signedOut" } | { kind: "owned"; userId: string; organizationId: string; agentId: string; epoch: number };

/**
 * The Workflow notice calls of Alpha's `ElizaNotifications`, which the native plugin always declares. A journey without
 * `scene` gets them unimplemented: Capacitor reads a plugin's methods once for the life of the page, and Alpha keeps
 * that registration across the journeys of a file, so the methods are declared all the same.
 */
export const workflowNoticesHost = (scene: NativeApprovalNotices | undefined, scope: () => WorkflowHostScope): Faked => (emit) => {
  if (scene === undefined) {
    const declared = workflowNoticesHost(nativeApprovalNotices(), scope)(emit) as Record<string, unknown>;
    return Object.fromEntries(Object.keys(declared).map((method) =>
      [method, () => Promise.reject(rejection(`ElizaNotifications.${method} is not implemented`, "UNIMPLEMENTED"))]));
  }
  scene.tap = (request) => {
    scene.pending = { ...request.route, operationId: request.id, bindingHash: request.bindingHash, token: "tap-1", retained: true };
    emit("pendingWorkflowTap", {});
  };
  scene.tapResult = (request, question = false) => {
    const pending = { ...request.route, operationId: request.operationId, bindingHash: request.bindingHash, retained: true };
    scene.pending = question ? {
      ...pending, token: "tap-result-question", question: true,
      notice: { id: request.operationId, revision: "native-result-revision", source: "alpha", appLabel: "Alpha", title: "Workflow finished", text: "Open the run to see its result." },
    } : { ...pending, token: "tap-result" };
    emit("pendingWorkflowTap", {});
  };
  return {
    workflowApprovalScope: () => Promise.resolve(scope()),
    workflowPresentationCapabilities: () => Promise.resolve({ protocol: 2 }),
    noticeOwner: () => Promise.resolve({ withdrawn: 0, suspended: [] }),
    postWorkflowApproval: (notice: PostApprovalNotice) => {
      if (!/^[a-f0-9]{64}$/.test(notice.route.scope)) return Promise.reject(rejection("Invalid notice scope"));
      if (!scene.posted.some(({ id }) => id === notice.id)) scene.posted.push(notice);
      return Promise.resolve({ status: "succeeded" });
    },
    postWorkflow: (notice: PostResultNotice) => {
      if (!scene.results.some(({ operationId }) => operationId === notice.operationId)) scene.results.push(notice);
      return Promise.resolve({ status: "succeeded" });
    },
    withdrawWorkflowApproval: ({ id }: { id: string }) => { scene.withdrawn.push(id); return Promise.resolve(); },
    pendingWorkflowTap: () => Promise.resolve(scene.pending ?? {}),
    consumeWorkflowTap: ({ token, noticeRevision, unavailable }: { token: string; noticeRevision?: string; unavailable?: boolean }) => {
      if (scene.pending?.token !== token || (!unavailable && scene.pending.notice?.revision !== noticeRevision)) {
        return Promise.reject(rejection("Workflow tap changed"));
      }
      delete scene.pending;
      scene.consumed.push(token);
      return Promise.resolve();
    },
  };
};

export interface NativeDigestScene {
  snapshot: NativeDigestSnapshot;
  incoming: readonly DigestResult[] | undefined;
  readonly manualLeases: string[];
  /** How Android answers a change of the background checks or of their notifications: it saves it, or never says; unset, it refuses. */
  settings?: "Saves" | "Unanswered";
  /** The result notification the owner tapped, until Alpha settles it. */
  notice?: Record<string, unknown>;
  /** The resident restarts once between opening the result and settling its notification. */
  restartBeforeSettlement?: string;
  readonly settlementLeases?: (string | undefined)[];
}

// spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
const keepsDigestSetting = (native: NativeDigestScene, lease: string, change: Partial<NativeDigestSnapshot>, emit: (event: string, data: unknown) => void): Promise<void> => {
  if (native.settings === "Unanswered") return new Promise(() => undefined);
  if (native.settings === undefined || lease !== native.snapshot.lease) return Promise.reject(rejection("Digest setting not saved"));
  native.snapshot = { ...native.snapshot, ...change };
  emit("changed", {});
  return Promise.resolve();
};

// spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"
export const alphaHostedDigests = (native: NativeDigestScene): Faked => (emit) => ({
  read: () => Promise.resolve({ snapshot: native.snapshot }),
  peekNotice: () => Promise.resolve({ notice: native.notice ?? null }),
  settleNotice: ({ token, lease, questionLease }: { token: string; lease?: string; questionLease?: string }) => {
    const ask = native.notice?.mode === "ask";
    const offered = ask ? questionLease : lease;
    native.settlementLeases?.push(offered);
    if (native.restartBeforeSettlement !== undefined) {
      native.snapshot = { ...native.snapshot, lease: native.restartBeforeSettlement };
      delete native.restartBeforeSettlement;
      emit("changed", {});
    }
    if (native.notice?.token !== token || offered !== native.snapshot.lease || (ask ? lease : questionLease) !== undefined) {
      return Promise.reject(rejection("Digest notice or view changed"));
    }
    delete native.notice;
    return Promise.resolve();
  },
  setBackground: ({ enabled, lease }: { enabled: boolean; lease: string }) => keepsDigestSetting(native, lease, { backgroundEnabled: enabled }, emit),
  enableNotifications: ({ lease }: { lease: string }) => keepsDigestSetting(native, lease, { noticesAllowed: true }, emit),
  syncManual: ({ lease }: { lease: string }) => answered(() => {
    if (lease !== native.snapshot.lease) throw rejection("Digest lease changed");
    native.manualLeases.push(lease);
    if (native.incoming !== undefined) {
      native.snapshot = { ...native.snapshot, rows: native.incoming };
      native.incoming = undefined;
      emit("changed", {});
    }
  }),
});

/** A scheduled item the agent keeps for the owner, as `/api/scheduled-tasks` serves it. */
interface ScheduledTask {
  taskId: string;
  kind: string;
  ownerVisible: boolean;
  promptInstructions: string;
  state: { status: string; firedAt?: string; lastDecisionLog?: string };
  trigger: { kind: "once"; atIso: string } | { kind: "cron"; expression: string; tz: string };
  metadata: { recordKey?: string; checkin?: string };
}

export interface WorkflowsScene {
  catalogGeneration?: 1;
  catalogManualOnly?: boolean;
  generatedDraft?: PhoneWorkflowSpec;
  readonly prompts: Map<string, Prompt>;
  readonly tasks: ScheduledTask[];
  readonly taskActions: Array<{ taskId: string; verb: string }>;
  beforePromptList?: () => Promise<void>;
  beforeTaskRead?: () => Promise<void>;
  failTaskFire?: string;
  /** Each task change the agent applied, by its task, its verb and the body that names its idempotency key. */
  readonly taskReceipts: Set<string>;
  /** Each prompt the agent was told to run now, and the runs it has finished. */
  readonly promptExecutions: string[];
  readonly promptRuns: Array<{ startedAt: number; finishedAt: number; status: string }>;
  /** Prompt edits, prompt runs, task changes and digest schedule changes are never answered: lost on the way, or lost after the agent took them. */
  unanswered?: "Request" | "Answer";
  readonly promptEdits: Record<string, unknown>[];
  readonly admissions: Array<{ submission: string; version: string }>;
  /** Each lifecycle change the agent applied, in order: what it did and the version it was asked on. */
  readonly changes: Array<{ operation: string; version: string }>;
  /** Monthly statement as the agent has it now. */
  statement: Statement;
  /** Workflows the typed builder saved, as the agent lists them, and each save's receipt by its mutation. */
  readonly created: Statement[];
  readonly saves: Map<string, Record<string, unknown>>;
  readonly phoneWrites: Array<{ target: string | undefined; body: Record<string, unknown> }>;
  beforeStatementRead?: () => Promise<void>;
  beforePhoneWrite?: () => Response | undefined;
  beforeSaveReply?: (stage: "save" | "check", reply: Response) => Promise<Response>;
  readonly decisions: Array<{ version: string; digest: string; approved: boolean }>;
  run: boolean;
  stage: "Running" | "Waiting" | "Device" | "Done" | "Stopped";
  readonly stops: string[];
  refuseStop?: boolean;
  refuseRun?: boolean;
  olderExecutions?: number;
  executionListReads: number;
  phoneReview?: WorkflowPhoneReview;
  deviceReceipt?: Promise<void>;
  stopReply?: Promise<Response>;
  receiptReads: number;
  approvalTitle: string;
  failingPrompts: boolean;
  /** The agent's hosted digests, none unless set: its results, and, where set, the schedules and reviewed sources it keeps, each change it was asked for applied to them. */
  hosted?: { entries: DigestResult[]; reads: number; acknowledgements: string[]; loops?: Record<string, unknown>[]; sources?: Record<string, unknown>[] };
  nativeDigests?: NativeDigestScene;
  nativeNotices?: NativeApprovalNotices;
}

export const workflowsScene = (): WorkflowsScene => ({
  prompts: new Map([["desk-check", {
    id: "desk-check", displayName: "Desk check", instructions: "Check the desk", enabled: true, revision: 1,
    triggerType: "cron", cronExpression: "0 9 * * *", timezone: "UTC",
  }], ["doc-review", {
    id: "doc-review", displayName: "Document review", instructions: "Review the supplied text only.", enabled: false, revision: 1,
    triggerType: "cron", cronExpression: "0 9 * * 1", timezone: "UTC",
  }]]),
  // spec/app/workflows/list.md, "Story: Find a workflow"
  tasks: [{
    taskId: "check-the-draft", kind: "personal-assistant.reminder", ownerVisible: true, promptInstructions: "Check the draft",
    state: { status: "scheduled" }, trigger: { kind: "once", atIso: "2026-12-01T10:00:00.000Z" }, metadata: {},
  }, {
    taskId: "weekly", kind: "recap", ownerVisible: true, promptInstructions: "Weekly review",
    state: { status: "scheduled" }, trigger: { kind: "cron", expression: "0 8 * * *", tz: "UTC" }, metadata: { recordKey: "weekly-review" },
  }],
  taskActions: [], taskReceipts: new Set(), promptExecutions: [], promptRuns: [],
  promptEdits: [],
  phoneWrites: [], admissions: [], changes: [], stops: [], statement: { ...record }, created: [], saves: new Map(), decisions: [], run: false, stage: "Done", executionListReads: 0, receiptReads: 0, approvalTitle: "Review the statement preview", failingPrompts: false,
});

function execution(world: WorkflowsScene) {
  return {
    ...receipt,
    finished: world.stage === "Done" || world.stage === "Stopped",
    status: world.stage === "Stopped" ? "cancelled" : world.stage === "Done" ? "finished" : world.stage === "Waiting" ? "waiting-approval" : "running",
    output: world.stage === "Done" ? receipt.output : "",
    ...(world.stage === "Done" ? {
      stoppedAt: "2026-11-24T07:02:00.000Z",
      events: [{
        type: "NodeFinished", timestamp: "2026-11-24T07:01:00.000Z", nodeId: approvalNode,
        runId: receipt.id, workflowId: record.id,
      }],
    } : {}),
  };
}

function review(world: WorkflowsScene) {
  return {
    runId: receipt.id, workflowId: record.id, workflowVersionId: record.versionId,
    finished: world.stage === "Done" || world.stage === "Stopped", cancellationRequested: world.stage === "Stopped",
    approvals: world.stage === "Stopped" ? [] : [{
      runId: receipt.id, workflowId: record.id, workflowVersionId: record.versionId,
      nodeId: approvalNode, iteration: 0, requestDigest: approvalDigest,
      status: world.stage === "Done" || world.stage === "Device" ? "approved" : "pending", expiresAt: 60_000,
      title: world.approvalTitle, operation: "Show preview", summary: "Review this month's statement preview.",
      target: "Monthly statement", account: "This phone", supported: true,
    }],
  };
}

/**
 * The boundaries exercised by Workflows, with one current definition, removed history and an agent-run receipt. Of the
 * notice inbox it answers only the Workflow read (eliza's workflowApprovalOffers) and leaves every other read to the
 * routes after it, such as Reminders'.
 */
export function workflowRoutes(world: WorkflowsScene): Route[] {
  return [
    (request, url) => {
      if (request.method !== "GET") return;
      const runs = /^\/api\/triggers\/([^/]+)\/runs$/.exec(url.pathname);
      if (runs && world.prompts.has(decodeURIComponent(runs[1] ?? ""))) return Response.json({ runs: world.promptRuns });
      const task = world.tasks.find((one) => url.pathname === `/api/scheduled-tasks/${one.taskId}`);
      if (task !== undefined) {
        const reply = Response.json({ task });
        return world.beforeTaskRead?.().then(() => reply) ?? reply;
      }
      const prompt = url.pathname.startsWith("/api/triggers/") ? world.prompts.get(decodeURIComponent(url.pathname.slice("/api/triggers/".length))) : undefined;
      if (prompt !== undefined) return Response.json({ trigger: prompt });
      switch (url.pathname) {
        case "/api/notifications": {
          if (url.searchParams.get("nativeTransport") !== "true" || world.nativeNotices === undefined) return;
          const route = { workflowId: record.id, runId: receipt.id, versionId: record.versionId };
          const notifications = world.run && world.stage === "Waiting" ? [{
            category: "workflow", expiresAt: 60_000, data: { ...route, kind: "approval", proposalId: `${approvalNode}:0` },
          }] : world.run && world.stage === "Done" ? [{
            category: "workflow", title: "Monthly statement finished", body: "Open the run to see what it did.",
            data: { ...route, kind: "result" },
          }] : [];
          return Response.json({ serviceStatus: "ready", nativeEpoch: "workflow-fixture", throughSequence: notifications.length,
            nextSequence: notifications.length, complete: true, notifications });
        }
        case "/api/workflow/status": return Response.json({
          engine: "eliza-typed", status: "ready", manualSubmissionProtocol: 1, approvalReceiptProtocol: 1, approvalPresentationProtocol: 1, metadataMutationProtocol: 1,
          lifecycleMutationProtocol: 1, typedAuthoringProtocol: 1, typedScheduleProtocol: 1, generatedWorkflowProtocol: 1, hostedDigestProtocol: 1, hostedDigestSourcePauseProtocol: 1,
        });
        case "/api/workflow/hosted/loops": return Response.json({ loops: (world.hosted?.loops ?? []).map((loop) =>
          loop.id === world.statement.id && world.statement.removed ? { ...loop, removed: true } : loop) });
        case "/api/workflow/hosted/sources": return Response.json({ sources: world.hosted?.sources ?? [] });
        case "/api/workflow/hosted/results": {
          if (world.hosted === undefined) return Response.json({ entries: [] });
          world.hosted.reads += 1;
          return Response.json({ entries: world.hosted.entries.filter((row) => !world.hosted?.acknowledgements.includes(row.runId)) });
        }
        case "/api/triggers": {
          const reply = world.failingPrompts ? Response.json({}, { status: 503 }) : Response.json({ triggers: [...world.prompts.values()] });
          return world.beforePromptList?.().then(() => reply) ?? reply;
        }
        case "/api/scheduled-tasks": return Response.json({ tasks: world.tasks });
        case "/api/workflow/workflows": return Response.json({ workflows: [...world.statement.removed ? [] : [world.statement], ...world.created] });
        case "/api/workflow/phone/catalog": return Response.json({
          ...catalog, generationProtocol: world.catalogGeneration,
          triggers: world.catalogManualOnly ? catalog.triggers.filter(({ kind }) => kind === "manual") : catalog.triggers,
        });
        case "/api/workflow/removed-workflows": return Response.json({ workflows: world.statement.removed ? [world.statement, removed] : [removed] });
        case `/api/workflow/workflows/${record.id}`: {
          const current = Response.json(world.statement);
          return world.beforeStatementRead?.().then(() => current) ?? current;
        }
        case `/api/workflow/workflows/${removed.id}`: return Response.json(removed);
        case `/api/workflow/workflows/${record.id}/executions`: {
          world.executionListReads += 1;
          const earlier = Array.from({ length: world.olderExecutions ?? 0 }, (_, index) => ({
            ...receipt, id: `earlier-statement-${index + 1}`,
            startedAt: new Date(Date.parse(receipt.startedAt) - (index + 1) * 86_400_000).toISOString(),
          }));
          return Response.json({ executions: world.run ? [execution(world), ...earlier] : earlier });
        }
        case `/api/workflow/workflows/${removed.id}/executions`: return Response.json({ executions: [] });
        case executionPath:
          world.receiptReads += 1;
          return Response.json({ execution: execution(world) });
        case `${executionPath}/approvals`: return Response.json(review(world));
        case `${executionPath}/phone-review`: return world.phoneReview === undefined ? Response.json({}, { status: 404 }) : Response.json(world.phoneReview);
      }
      const saved = world.created.find((one) => url.pathname === `/api/workflow/workflows/${one.id}`);
      if (saved !== undefined) return Response.json(saved);
      if (world.created.some((one) => url.pathname === `/api/workflow/workflows/${one.id}/executions`)) return Response.json({ executions: [] });
      const mutation = url.pathname.startsWith("/api/workflow/phone/mutations/") ? url.pathname.slice("/api/workflow/phone/mutations/".length) : undefined;
      if (mutation !== undefined) {
        const reply = Response.json({ mutationId: mutation, receipt: world.saves.get(mutation) ?? null });
        return world.beforeSaveReply?.("check", reply) ?? reply;
      }
    },
    (request, url) => {
      if (request.method !== "PUT" || !url.pathname.startsWith("/api/triggers/")) return;
      const id = decodeURIComponent(url.pathname.slice("/api/triggers/".length));
      const current = world.prompts.get(id);
      if (!current) return Response.json({}, { status: 404 });
      return readJsonBody(request).then((body) => {
        if (world.unanswered === "Request") return Response.json({}, { status: 503 });
        world.promptEdits.push(body);
        if (current.revision !== body.expectedRevision) return Response.json({}, { status: 409 });
        if (typeof body.enabled === "boolean" && Object.keys(body).length === 2) {
          const trigger = { ...current, enabled: body.enabled, revision: current.revision + 1 };
          world.prompts.set(id, trigger);
          return Response.json({ trigger });
        }
        const timing: PromptTiming | undefined =
          body.triggerType === "once" && typeof body.scheduledAtIso === "string" ? { triggerType: "once", scheduledAtIso: body.scheduledAtIso }
            : body.triggerType === "cron" && typeof body.cronExpression === "string" ? { triggerType: "cron", cronExpression: body.cronExpression }
              : body.triggerType === "event" && typeof body.eventKind === "string" ? { triggerType: "event", eventKind: body.eventKind }
                : undefined;
        if (!timing || typeof body.displayName !== "string" || typeof body.instructions !== "string" || typeof body.timezone !== "string") {
          return Response.json({}, { status: 400 });
        }
        const trigger = {
          id, displayName: body.displayName, instructions: body.instructions, timezone: body.timezone,
          enabled: current.enabled, revision: current.revision + 1, ...timing,
        };
        world.prompts.set(id, trigger);
        return Response.json({ trigger });
      });
    },
    (request, url) => {
      if (request.method !== "POST") return;
      if (url.pathname === `${executionPath}/cancel`) {
        world.stops.push(receipt.id);
        if (!world.run || world.stage === "Done" || world.stage === "Stopped") return Response.json({}, { status: 409 });
        if (world.stopReply !== undefined) return world.stopReply;
        if (world.refuseStop) return Response.json({}, { status: 409 });
        world.stage = "Stopped";
        return Response.json({ execution: { ...execution(world), cancellationRequested: true } }, { status: 202 });
      }
      const execute = /^\/api\/triggers\/([^/]+)\/execute$/.exec(url.pathname);
      if (execute !== null) {
        world.promptExecutions.push(decodeURIComponent(execute[1] ?? ""));
        return world.unanswered === undefined ? Response.json({ ok: true, result: { status: "success" } }) : Response.json({}, { status: 503 });
      }
      const receiptOf = /^\/api\/scheduled-tasks\/([^/]+\/[a-z]+)\/receipt$/.exec(url.pathname);
      if (receiptOf !== null) {
        return readJsonBody(request).then((body) => Response.json({ recorded: world.taskReceipts.has(`${receiptOf[1]}/${JSON.stringify(body)}`) }));
      }
      const applyTask = (id: string, verb: string) => {
        const task = world.tasks.find((one) => one.taskId === id);
        if (task === undefined) return Response.json({ error: "not_found" }, { status: 404 });
        world.taskActions.push({ taskId: id, verb });
        if (verb === "fire") {
          if (task.state.status !== "scheduled") return Response.json({ fire: { kind: "raced" } });
          if (world.failTaskFire !== undefined) {
            task.state = { status: "failed", lastDecisionLog: `dispatch_failed: ${world.failTaskFire}` };
            return Response.json({ fire: { kind: "dispatch_failed", task, error: world.failTaskFire } });
          }
          task.state = { status: "fired", firedAt: "2026-11-27T13:05:00.000Z", lastDecisionLog: "fired" };
          return Response.json({ fire: { kind: "fired", task } });
        }
        if (verb === "reopen") {
          if (task.state.status === "dismissed" || task.state.status === "scheduled") return Response.json({ error: "not_applicable" }, { status: 409 });
          task.state = { status: "scheduled", lastDecisionLog: "reopened" };
          return Response.json({ task });
        }
        if (verb === "snooze") {
          task.state = { status: "scheduled", firedAt: "2026-11-27T13:15:00.000Z", lastDecisionLog: "snoozed" };
          return Response.json({ task });
        }
        const next = verb === "complete" ? "completed" : verb === "dismiss" ? "dismissed" : "skipped";
        task.state = { status: next, lastDecisionLog: next };
        return Response.json({ task });
      };
      const taskHit = /^\/api\/scheduled-tasks\/([^/]+)\/(fire|reopen|snooze|complete|dismiss|skip)$/.exec(url.pathname);
      if (taskHit !== null) {
        const [, id = "", verb = ""] = taskHit;
        return readJsonBody(request).then((body) => {
          if (world.unanswered === "Request") return Response.json({}, { status: 503 });
          const applied = applyTask(decodeURIComponent(id), verb);
          if (applied.ok) world.taskReceipts.add(`${id}/${verb}/${JSON.stringify(body)}`);
          return world.unanswered === undefined ? applied : Response.json({}, { status: 503 });
        });
      }
      if (url.pathname === "/api/workflow/hosted/results/ack" && world.hosted !== undefined) {
        const hosted = world.hosted;
        return readJsonBody(request).then((body) => {
          const result = hosted.entries.find((row) => row.runId === body.runId && row.cursor === body.cursor);
          if (result === undefined || typeof body.clientId !== "string") return Response.json({}, { status: 404 });
          hosted.acknowledgements.push(result.runId);
          return Response.json({ acknowledged: result.cursor });
        });
      }
      const loops = world.hosted?.loops;
      if (url.pathname === "/api/workflow/hosted/loops" && loops !== undefined) {
        return readJsonBody(request).then((body) => {
          if (typeof body.mutationId !== "string" || body.confirmed !== true || typeof body.spec !== "object" || body.spec === null) return Response.json({}, { status: 400 });
          if (world.unanswered === "Request") return Response.json({}, { status: 503 });
          const at = loops.findIndex((loop) => loop.id === body.id);
          if (body.id !== undefined && (at < 0 || loops[at]?.versionId !== body.expectedVersionId)) return Response.json({}, { status: 409 });
          const spec = body.spec as { enabled?: unknown };
          const workflowId = typeof body.id === "string" ? body.id : `digest-${String(loops.length + 1)}`;
          const versionId = `${workflowId}-v${String(world.changes.length + 2)}`;
          world.changes.push({ operation: at < 0 ? "create" : spec.enabled === true ? "resume" : "pause", version: typeof body.expectedVersionId === "string" ? body.expectedVersionId : "" });
          const next = { id: workflowId, versionId, name: at >= 0 ? loops[at]?.name : (body.spec as { template?: unknown }).template === "evening" ? "Evening digest" : "Morning digest", active: spec.enabled === true, removed: false, spec: body.spec };
          if (at < 0) loops.push(next);
          else loops[at] = next;
          return Response.json({ receipt: { mutationId: body.mutationId, workflowId, versionId } });
        });
      }
      // spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"; spec/app/workflows/generate.md, "Story: Have the agent draft a workflow"
      const generating = url.pathname === "/api/workflow/phone/generate";
      if (generating || url.pathname === "/api/workflow/phone/validate") {
        return readJsonBody(request).then(async (body) => {
          if (body.catalogRevision !== catalog.catalogRevision || body.compilerRevision !== catalog.compilerRevision) return Response.json({}, { status: 409 });
          const spec = generating ? world.generatedDraft : body.spec;
          if (generating && spec === undefined) return Response.json({}, { status: 422 });
          return Response.json({ spec, specDigest: await digest(spec), catalogRevision: catalog.catalogRevision, compilerRevision: catalog.compilerRevision, active: false });
        });
      }
      const target = /^\/api\/workflow\/workflows\/([^/]+)\/phone-spec$/u.exec(url.pathname)?.[1];
      if (target !== undefined || url.pathname === "/api/workflow/phone/workflows") {
        return readJsonBody(request).then(async (body) => {
          world.phoneWrites.push({ target, body });
          const interrupted = world.beforePhoneWrite?.();
          if (interrupted) return interrupted;
          const spec = body.spec as PhoneWorkflowSpec | undefined;
          if (typeof body.mutationId !== "string" || typeof spec?.name !== "string" || body.compilerRevision !== catalog.compilerRevision) return Response.json({}, { status: 400 });
          const specDigest = await digest(body.spec);
          const existing = world.saves.get(body.mutationId);
          if (existing !== undefined) return Response.json({ receipt: existing });
          const current = target === world.statement.id ? world.statement : world.created.find((row) => row.id === target);
          if (target !== undefined && (!current || current.removed || current.versionId !== body.expectedVersionId ||
            (current === world.statement && world.run && !execution(world).finished))) {
            return Response.json({ code: "WORKFLOW_TYPED_NOT_APPLIED", workflowId: target, mutationId: body.mutationId,
              expectedVersionId: body.expectedVersionId }, { status: 409 });
          }
          const id = target ?? `saved-${world.created.length + 1}`;
          const versionId = current ? `${id}-edit-${world.saves.size + 1}` : `${id}-v1`;
          const saved = { ...record, id, versionId, name: spec.name, description: spec.description,
            metadata: { elizaPhoneWorkflowSpec: JSON.stringify(spec) } };
          if (current) Object.assign(current, saved);
          else world.created.push(saved);
          const receipt = {
            mutationId: body.mutationId, workflowId: id, operation: current ? "edit" : "create", previousVersionId: body.expectedVersionId ?? null, versionId,
            specDigest, compilerRevision: catalog.compilerRevision, appliedAt: "2026-11-24T09:00:00.000Z",
          };
          world.saves.set(body.mutationId, receipt);
          const reply = Response.json({ receipt });
          return world.beforeSaveReply?.("save", reply) ?? reply;
        });
      }
      if (url.pathname === `${executionPath}/approvals/${approvalNode}/0`) {
        return readJsonBody(request).then(async (body) => {
          if (world.stage !== "Waiting" || body.expectedVersionId !== record.versionId || body.requestDigest !== approvalDigest || typeof body.approved !== "boolean") {
            return Response.json({}, { status: 409 });
          }
          world.decisions.push({ version: body.expectedVersionId, digest: body.requestDigest, approved: body.approved });
          if (!body.approved) {
            world.stage = "Done";
            const out = review(world);
            const first = out.approvals[0];
            if (first !== undefined) first.status = "rejected";
            return Response.json(out, { status: 202 });
          }
          world.stage = world.phoneReview === undefined ? "Done" : "Device";
          await world.deviceReceipt;
          return Response.json(review(world), { status: 202 });
        });
      }
      if (url.pathname !== `/api/workflow/workflows/${record.id}/run`) return;
      return readJsonBody(request).then((body) => {
        if (world.refuseRun || typeof body.submissionId !== "string" || body.expectedVersionId !== world.statement.versionId || world.statement.removed) return Response.json({}, { status: 409 });
        world.admissions.push({ submission: body.submissionId, version: body.expectedVersionId });
        world.run = true;
        return Response.json({ submissionId: body.submissionId, execution: execution(world) });
      });
    },
    (request, url) => {
      const [path, mutationId] = url.pathname.split("/lifecycle-mutations/");
      if (request.method === "GET" && mutationId !== undefined && path === `/api/workflow/workflows/${record.id}`) return Response.json({ mutationId, receipt: null });
      const active = path === `/api/workflow/workflows/${record.id}/activate`;
      if (request.method !== "POST" || (!active && path !== `/api/workflow/workflows/${record.id}/deactivate`)) return;
      return readJsonBody(request).then((body) => {
        if (body.expectedVersionId !== world.statement.versionId || world.statement.removed) return Response.json({}, { status: 409 });
        world.changes.push({ operation: active ? "activate" : "deactivate", version: world.statement.versionId });
        world.statement = { ...world.statement, active };
        return Response.json(world.statement);
      });
    },
    (request, url) => {
      if (request.method !== "POST" || url.pathname !== `/api/workflow/workflows/${record.id}/lifecycle`) return;
      return readJsonBody(request).then((body) => {
        const { mutationId, expectedVersionId, operation } = body;
        if (typeof mutationId !== "string" || (operation !== "remove" && operation !== "restore")) return Response.json({}, { status: 400 });
        const before = world.statement;
        if (expectedVersionId !== before.versionId || (operation === "remove") === before.removed) {
          return Response.json({ code: "WORKFLOW_LIFECYCLE_NOT_APPLIED", workflowId: record.id, mutationId, expectedVersionId }, { status: 409 });
        }
        const versionId = `${record.id}-v${4 + world.changes.length}`;
        world.changes.push({ operation, version: expectedVersionId });
        world.statement = operation === "remove"
          ? { ...before, versionId, active: false, removed: true, triggerCleanup: "complete" }
          : { ...record, versionId, active: false, removed: false };
        return Response.json({
          mutationId,
          receipt: { workflowId: record.id, previousVersionId: expectedVersionId, mutationId, operation, versionId, appliedAt: "2026-11-24T08:00:00.000Z" },
        });
      });
    },
  ];
}
