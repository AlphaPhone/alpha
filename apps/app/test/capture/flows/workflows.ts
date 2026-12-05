import { createHash } from "node:crypto";
import { workflowSha } from "@elizaos/plugin-workflow-client";
import { Effect } from "effect";
import type { Page } from "playwright";
import { workflowNoteOffer, workflowPhoneOffer } from "../../fakes/workflows.ts";
import type { AreaFlows, Capture, Flow, Json, PhoneWorld } from "../flow.ts";

const statement = "monthly-statement";
const listed = (page: Page) => page.getByRole("list", { name: "Workflows" });
const row = (page: Page, name: string) => listed(page).getByRole("button", { name: new RegExp(`^${name}`) });
const actions = (page: Page, label = "Workflow actions") => page.locator(`summary[aria-label='${label}']`);
const review = (page: Page) => page.getByRole("group", { name: "Review workflow change" });

/** Opens Workflows from Home and waits for its list. */
async function workflowsList({ page, open }: Capture) {
  await open("Workflows");
  await page.getByRole("button", { name: "Filter workflows" }).waitFor();
  await listed(page).or(page.getByText(/No workflows|couldn’t be read|Connect your remote agent/)).first().waitFor();
}

/** Restarts the page, then comes back to the Workflows list from wherever Alpha reopens. */
async function restarted(capture: Capture) {
  const { page } = capture;
  await page.reload({ timeout: 120_000 });
  const filter = page.getByRole("button", { name: "Filter workflows" });
  const home = page.locator("[data-alpha-home-layer]:not([inert])");
  await filter.or(home).or(page.getByRole("heading", { name: /^(Add to Workflows|Workflows)$/ })).first().waitFor({ timeout: 60_000 });
  for (let step = 0; step < 4 && !(await filter.isVisible()); step += 1) {
    if (await home.first().isVisible()) await workflowsList(capture);
    else await capture.press("back");
    await page.waitForTimeout(500);
  }
  await filter.waitFor();
}

/** Opens the named row of the list and waits for its page. */
async function openRow(capture: Capture, name: string) {
  await row(capture.page, name).click();
  await capture.page.getByRole("heading", { name, exact: true }).first().waitFor();
}

/** Applies the type and status picked on the filter sheet. */
async function filter(page: Page, type: string, status: string) {
  await page.getByRole("button", { name: "Filter workflows" }).click();
  await page.getByRole("radio", { name: type, exact: true }).click();
  await page.getByRole("radio", { name: status, exact: true }).click();
  await page.getByRole("button", { name: "Done", exact: true }).click();
}

/** Presses every Retry and Refresh run status the page offers, once each. */
async function retryAll(page: Page) {
  const offered = page.getByRole("button", { name: /^(Retry|Refresh run status)$/ });
  for (let turn = 0; turn < 6 && (await offered.count()) > 0; turn += 1) {
    await offered.first().click().catch(() => undefined);
    await page.waitForTimeout(800);
  }
}

/** Answers `method` requests the page makes to the agent at a path `pattern` matches, from `reply`; `undefined` passes it on. */
async function agent(page: Page, method: string, pattern: RegExp, reply: (body: unknown, path: string) => { status?: number; json: unknown } | undefined) {
  await page.route((url) => url.pathname.startsWith("/agent/") && pattern.test(url.pathname.slice("/agent".length)), async (route) => {
    const request = route.request();
    if (request.method() !== method) return route.fallback();
    const answer = reply(request.postDataJSON() as unknown, new URL(request.url()).pathname.slice("/agent".length));
    return answer === undefined ? route.fallback() : route.fulfill({ status: answer.status ?? 200, json: answer.json });
  });
}

/** The agent's approvals and notices, their deadlines moved `lasts` ms past now, half an hour unless said (the fake keeps the journeys' clock, which starts at 0), and a denial named as eliza names it, until `expire` lets the fake's own deadlines through. */
async function unexpired(page: Page, lasts = 1_800_000) {
  const deadline = Date.now() + lasts;
  let renewing = true;
  await page.route((url) => url.pathname.startsWith("/agent/api/workflow/executions/") || url.pathname === "/agent/api/notifications", async (route) => {
    if (!renewing) return route.fallback();
    const response = await route.fetch();
    const text = await response.text();
    const renewed = text.startsWith("{") ? JSON.stringify(JSON.parse(text, (key, value: unknown) => (key === "expiresAt" && typeof value === "number" && value < 1e12 ? deadline : key === "status" && value === "rejected" ? "denied" : value))) : text;
    await route.fulfill({ response, body: renewed });
  });
  return { deadline, expire: () => { renewing = false; } };
}

/** A gate a held request waits behind until it is opened. */
function gate() {
  const { promise, resolve } = Promise.withResolvers<void>();
  return { held: promise, open: () => resolve() };
}

/** The last segment of an agent path, as the page encoded it. */
const lastSegment = (path: string) => decodeURIComponent(path.split("/").at(-1) ?? "");

/** Fails every `method` request to the agent at a path `pattern` matches with a 503, the agent's own refusal. */
const unavailable = (page: Page, method: string, pattern: RegExp) => agent(page, method, pattern, () => ({ status: 503, json: {} }));

/** One run of Monthly statement as the agent lists it. */
function run(at: number, extra: Record<string, unknown> = {}) {
  const id = `${statement}-h${String(at)}`;
  const startedAt = new Date(Date.UTC(2026, 10, 26 - at, 7, 0)).toISOString();
  return {
    id, workflowId: statement, workflowVersionId: `${statement}-v3`, status: "finished", startedAt, finished: true,
    output: `Statement ${String(at)} is ready.`, stoppedAt: startedAt,
    events: [{ type: "RunStarted", timestamp: startedAt, runId: id, workflowId: statement }, { type: "RunFinished", timestamp: startedAt, runId: id, workflowId: statement }],
    ...extra,
  };
}

const longOutput = [
  "Your statement for November is ready. Opening balance 4,812.20; closing balance 5,104.77.",
  "Largest outgoing: rent, 1,950.00 on the 1st. Largest incoming: salary, 3,400.00 on the 25th.",
  "Three subscriptions renewed this month: music, storage and the newspaper, 41.97 in all.",
  "A refund of 62.10 from the hardware store arrived on the 18th and is matched to its purchase on the 9th.",
  "Nothing looks unusual. The next statement is due on the 24th of December.",
].join("\n\n");

const history = [
  run(1, { output: longOutput }),
  run(2, { status: "failed", output: "", error: { message: "The statement source did not answer." } }),
  run(3, { status: "cancelled", output: "" }),
  run(4, { status: "running", finished: false, output: "", reconciliation: { state: "outcome-unknown", message: "The worker stopped." } }),
  run(5, { output: "" }),
  run(6, { workflowVersionId: `${statement}-v2`, output: "An older version's statement." }),
  ...Array.from({ length: 18 }, (_, at) => run(at + 7)),
];

const approvalsOf = (id: string, workflowId = statement, versionId = `${statement}-v3`) => ({ runId: id, workflowId, workflowVersionId: versionId, finished: true, cancellationRequested: false, approvals: [] });

/** A run of Retired brief, the removed workflow, as the agent lists it. */
const retiredRun = (at: number, extra: Record<string, unknown> = {}) =>
  run(at, { id: `retired-brief-h${String(at)}`, workflowId: "retired-brief", workflowVersionId: "retired-brief-v2", output: `Brief ${String(at)}: three headlines and the weather.`, events: [], ...extra });

/** A run the agent recorded for a scheduled time it could not keep, in its own sentences (eliza's plugin-workflows, service/workflows.vibe:29-30,1167). */
function notRun(at: number, status: "missed" | "overlap") {
  const scheduledAt = new Date(Date.UTC(2026, 10, 26 - at, 7, 0)).toISOString();
  const text = status === "missed" ? "The scheduled time passed while the agent was not running. This occurrence did not run and will not run later."
    : "An earlier run of this workflow was still active. This occurrence did not run.";
  return run(at, { id: `${statement}-o${String(Date.parse(scheduledAt))}`, startedAt: scheduledAt, stoppedAt: scheduledAt, events: [], output: { status, scheduledAt, text }, ...(status === "missed" ? { missedOccurrenceAt: scheduledAt } : {}) });
}

/** Serves `runs` as the history of `workflow`, each run's record, and its approvals. */
async function serveRuns(page: Page, runs: readonly Record<string, unknown>[], workflow = statement, versionId = `${statement}-v3`) {
  const byId = (path: string, at: number) => runs.find((one) => one.id === path.split("/").at(at));
  await agent(page, "GET", new RegExp(`^/api/workflow/workflows/${workflow}/executions$`), () => ({ json: { executions: runs } }));
  await agent(page, "GET", /^\/api\/workflow\/executions\/[^/]+$/, (_body, path) => {
    const found = byId(path, -1);
    return found === undefined ? undefined : { json: { execution: found } };
  });
  await agent(page, "GET", /^\/api\/workflow\/executions\/[^/]+\/approvals$/, (_body, path) => {
    const found = byId(path, -2);
    return found === undefined ? undefined : { json: approvalsOf(String(found.id), workflow, versionId) };
  });
}

/** The fake phone as Alpha's APK registers its plugins: without `ElizaReminders` and `AlphaConnection`, which `MainActivity.java:149-189` leaves out, and with its own Workflow notices. */
function alphaPhone(world: PhoneWorld) {
  const { Capacitor: capacitor } = globalThis as unknown as { Capacitor: { PluginHeaders?: readonly { name: string }[] } };
  let headers = capacitor.PluginHeaders;
  Object.defineProperty(capacitor, "PluginHeaders", {
    configurable: true,
    get: () => headers,
    set: (given: typeof headers) => { headers = given?.filter(({ name }) => name !== "ElizaReminders" && name !== "AlphaConnection"); },
  });
  world.workflows.nativeNotices = { posted: [], results: [], consumed: [], withdrawn: [], tap() {}, tapResult() {} };
}

/** Leaves Alpha for another app a moment and comes back, as switching apps does. */
async function away(page: Page) {
  const other = await page.context().newPage();
  await other.bringToFront();
  await other.waitForTimeout(2000);
  await page.bringToFront();
  await other.close();
}

const posted = (page: Page, list: "posted" | "results") =>
  page.waitForFunction((which) => ((globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.workflows.nativeNotices?.[which].length ?? 0) > 0, list, { timeout: 120_000 });

/** Raises Ask Alpha over Workflows and lowers it again: coming back to Workflows reads its list for whoever is signed in by then. */
async function glance({ page, press }: Capture) {
  await page.getByRole("button", { name: "Open conversation" }).click();
  await page.getByRole("textbox", { name: "Message Alpha" }).first().waitFor();
  await page.waitForTimeout(800);
  await press("back");
  await page.waitForTimeout(2500);
}

/** Sam signs in on this phone, whose agent keeps Sam's own rows; the answer signs the first owner in again, with theirs as they were. */
async function samSignsIn({ world, onPhone }: Capture) {
  const mine = { statement: world.workflows.statement, prompts: [...world.workflows.prompts], tasks: [...world.workflows.tasks], run: world.workflows.run, created: [...world.workflows.created] };
  const owned = async (agentId: string) => {
    world.notes.owner = agentId;
    await onPhone((phone, id) => { phone.notes.owner = id as string; }, agentId);
  };
  world.workflows.prompts.clear();
  world.workflows.prompts.set("garden-check", { id: "garden-check", displayName: "Sam’s garden check", instructions: "Check the greenhouse", enabled: true, revision: 1, triggerType: "cron", cronExpression: "0 18 * * *", timezone: "UTC" });
  world.workflows.tasks.length = 0;
  world.workflows.created.length = 0;
  world.workflows.created.push({ ...second, id: "garden-plan", versionId: "garden-plan-v1", name: "Sam’s garden plan" });
  world.workflows.run = false;
  world.workflows.statement = { ...mine.statement, name: "Sam’s old plan", active: false, removed: true, triggerCleanup: "complete" };
  await owned("agent-sam");
  return async () => {
    world.workflows.prompts.clear();
    world.workflows.created.length = 0;
    for (const [id, prompt] of mine.prompts) world.workflows.prompts.set(id, prompt);
    world.workflows.tasks.push(...mine.tasks);
    world.workflows.created.push(...mine.created);
    world.workflows.statement = mine.statement;
    world.workflows.run = mine.run;
    await owned("agent-owner");
  };
}

/** The phone's storage refusing to write what Alpha keeps under names starting `prefix`, as a full phone does, until the answer is called. */
async function storageFull(page: Page, prefix: string) {
  await page.evaluate((starts) => {
    const flags = globalThis as { alphaStorageFull?: boolean };
    const write = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
    flags.alphaStorageFull = true;
    Storage.prototype.setItem = function refuse(this: Storage, key: string, value: string) {
      if (flags.alphaStorageFull === true && key.startsWith(starts)) throw new DOMException("The phone's storage is full", "QuotaExceededError");
      write.call(this, key, value);
    };
  }, prefix);
  return () => page.evaluate(() => { (globalThis as { alphaStorageFull?: boolean }).alphaStorageFull = false; });
}

/** Android puts Alpha behind another app, or brings it back: the WebView's page turns hidden or visible, which a headless browser's never does. */
const behind = (page: Page, hidden: boolean) => page.evaluate((now) => {
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (now ? "hidden" : "visible") });
  document.dispatchEvent(new Event("visibilitychange"));
}, hidden);

/** Goes Back until Workflows shows its list. */
async function backToList({ page, press }: Capture) {
  const filterButton = page.getByRole("button", { name: "Filter workflows" });
  for (let turn = 0; turn < 4 && !(await filterButton.isVisible()); turn += 1) {
    await press("back");
    await page.waitForTimeout(800);
  }
  await filterButton.waitFor();
}

/** A second workflow the agent lists beside Monthly statement. */
const second = { id: "water-plants", versionId: "water-plants-v1", name: "Water the plants", description: "", active: false, removed: false, steps: [{ label: "Supplied text" }] };

/** Monthly statement at another version, as another phone's edit leaves it on the agent. */
function movedOn(world: Capture["world"], version: number) {
  world.workflows.statement = { ...world.workflows.statement, versionId: `${statement}-v${String(version)}` };
}

/** Proposes removing the open workflow, and confirms it. */
async function removing(page: Page, confirm = true) {
  await actions(page).click();
  await page.getByRole("button", { name: "Remove workflow" }).click();
  await review(page).waitFor();
  if (confirm) await review(page).getByRole("button", { name: "Remove" }).click();
}

/** What the agent's generator drafts from a description: a supplied text read, then drafted by Alpha and whatever `more` follows, with its digest as eliza signs it. */
function generated(...more: readonly { readonly id: string; readonly kind: string; readonly operation: string; readonly source: string }[]) {
  const spec = {
    version: 1, name: "Daily summary", description: "", trigger: { kind: "manual" },
    steps: [
      { id: "s1", kind: "Read", operation: "supplied_text", text: "Today’s calendar and open reminders." },
      { id: "s2", kind: "Write", operation: "model_draft", source: "s1", instruction: "Summarise them in three short lines." },
      ...more,
    ],
  };
  const specDigest = createHash("sha256").update(JSON.stringify(spec)).digest("hex");
  return { json: { spec, specDigest, catalogRevision: "fake-catalog-1", compilerRevision: "fake-compiler-1", active: false } };
}

/** The agent's step catalog with drafting from a description and the phone's own reads, notes, notices and speech offered, each with the device protocol it needs (eliza's plugin-workflows, service/workflows.vibe:106). */
const offering = (page: Page, maximumSteps = 32) =>
  agent(page, "GET", /^\/api\/workflow\/phone\/catalog$/, () => ({
    json: {
      specVersion: 1, maximumSteps, maximumSpecBytes: 65_536, catalogRevision: "fake-catalog-1", compilerRevision: "fake-compiler-1", generationProtocol: 1,
      triggers: [{ kind: "manual", available: true }, { kind: "time", available: true }],
      palette: [
        { kind: "Read", operations: [...["supplied_text", "selected_notes", "calendar_range"].map((id) => ({ id, available: true })), { id: "selected_reminders", available: true, requiredDeviceProtocol: 3 }] },
        { kind: "If", operations: [{ id: "contains", available: true }] },
        { kind: "Write", operations: ["compose_draft", "model_draft", "save_note"].map((id) => ({ id, available: true })) },
        { kind: "Notify", operations: [{ id: "app_notification", available: true, requiredDeviceProtocol: 2 }] },
        { kind: "Speak", operations: [{ id: "read_aloud", available: true, requiredDeviceProtocol: 2 }] },
      ],
    },
  }));

/** The catalog of an agent with no text model and no enrolled phone, as eliza's `phoneWorkflowCatalog(false, false)` builds it (plugin-workflows service/workflows.vibe:106-138), at the fake's revisions. */
const littleOffer = (() => {
  const device = (reason: string, requiredDeviceProtocol?: number) => ({ available: false, reason, ...(requiredDeviceProtocol === undefined ? {} : { requiredDeviceProtocol }) });
  return {
    specVersion: 1, catalogRevision: "fake-catalog-1", compilerRevision: "fake-compiler-1",
    maximumSteps: 32, maximumSpecBytes: 65_536, maximumOutputBytes: 65_536, maximumSavedNoteCharacters: 32_000, maximumNotificationBodyCharacters: 2000, maximumSpeechCharacters: 5000,
    triggers: [
      { kind: "manual", available: true },
      { kind: "time", available: true, label: "At a set local time while this agent is running" },
      ...["event", "message", "location", "email"].map((kind) => ({ kind, available: false, reason: "Consented provider event binding is not implemented" })),
    ],
    palette: [
      { kind: "Read", operations: [
        { id: "supplied_text", label: "Text explicitly supplied in this draft", available: true },
        { id: "selected_notes", label: "Selected Notes", ...device("Workflow-bound native read bridge required") },
        { id: "selected_reminders", label: "Today's reminders (open and completed today)", ...device("Workflow-bound reminder read bridge required", 3) },
        { id: "calendar_range", label: "Calendar range", ...device("Workflow-bound calendar grant required") },
        { id: "inbox", available: false, reason: "Workflow-bound account read grant required" },
        { id: "files", available: false, reason: "Workflow-bound selected-document grant required" },
      ] },
      { kind: "If", operations: [{ id: "contains", label: "Continue only if text contains", available: true }] },
      { kind: "Write", operations: [
        { id: "compose_draft", label: "Compose draft text", available: true },
        { id: "model_draft", label: "Ask the selected agent to draft text", available: false, reason: "Selected runtime has no text model handler" },
        { id: "save_note", label: "Save in Notes", ...device("Workflow-bound device approval bridge required") },
      ] },
      { kind: "Notify", operations: [{ id: "app_notification", label: "Show an app notification after review", ...device("Workflow device bridge required", 2) }] },
      { kind: "Speak", operations: [{ id: "read_aloud", label: "Read aloud after foreground review", ...device("Workflow device bridge required", 2) }] },
      ...["Send", "Do"].map((kind) => ({ kind, operations: [{ id: kind.toLowerCase(), available: false, reason: "No workflow-bound approved capability dispatcher for this operation" }] })),
    ],
  };
})();

/** Opens Add to Workflows and the typed builder under More options. */
async function builder(page: Page) {
  await page.getByRole("button", { name: "Add to Workflows" }).click();
  await page.getByRole("button", { name: /^(More|Fewer) options$/ }).waitFor();
  const more = page.getByRole("button", { name: "More options" });
  if (await more.isVisible()) await more.click();
  await page.getByRole("button", { name: /^Steps/ }).click();
  await page.getByLabel("Name", { exact: true }).waitFor();
}

/** Adds a step of `operation` with `text`, choosing it on the Step menu when it is not the one shown. */
async function step(page: Page, operation: string, text?: string) {
  const menu = page.getByRole("combobox", { name: "Step" });
  if (((await menu.textContent()) ?? "").trim() !== operation) {
    await menu.click();
    await page.getByRole("option", { name: operation, exact: true }).click();
  }
  if (text !== undefined) await page.getByRole("textbox").last().fill(text);
  await page.getByRole("button", { name: "Add step" }).click();
}

export const workflows: AreaFlows = {
  area: "workflows",
  flows: [
    {
      id: "list",
      title: "Find a workflow: the list and its filters",
      stories: ['spec/app/workflows/list.md, "Story: Find a workflow"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await workflowsList(capture);
        await shot("the list: a workflow, prompts, a reminder and a schedule");
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await shot("filter sheet");
        await page.getByRole("radio", { name: "Prompts", exact: true }).click();
        await page.getByRole("radio", { name: "Active", exact: true }).click();
        await shot("filter sheet with choices picked, not yet applied");
        await page.getByRole("button", { name: "Close filters" }).click();
        await shot("closed without Done: the list unchanged");
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("radio", { name: "Prompts", exact: true }).click();
        await page.getByRole("radio", { name: "Active", exact: true }).click();
        await page.getByRole("button", { name: "Done", exact: true }).click();
        await shot("prompts that are active");
        await filter(page, "Reminders", "Inactive");
        await shot("no matches");
        await filter(page, "All types", "Removed");
        await shot("removed workflows: history kept");
        await openRow(capture, "Retired brief");
        await shot("a removed workflow's page");
        await capture.press("back");
        await shot("back on the same filters");
        world.workflows.failingPrompts = true;
        await filter(page, "All types", "All");
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("button", { name: "Refresh list" }).click();
        await page.getByText("Automations could not refresh").waitFor();
        await shot("automations could not refresh, the rest still listed");
        world.workflows.failingPrompts = false;
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("button", { name: "Refresh list" }).click();
        await page.getByRole("switch", { name: "Turn Desk check off" }).click();
        await page.getByRole("switch", { name: "Turn Desk check on" }).waitFor();
        await shot("Desk check turned off from its row");
      },
    },
    {
      id: "list-empty-failed",
      title: "The list empty, and failing to read",
      stories: ['spec/app/workflows/list.md, "Story: Find a workflow"'],
      world(world) {
        world.workflows.prompts.clear();
        world.workflows.tasks.length = 0;
      },
      async run(capture) {
        const { page, shot } = capture;
        const failing = new Set<string>();
        let empty = true;
        await agent(page, "GET", /^\/api\/(workflow\/workflows|workflow\/removed-workflows|triggers|scheduled-tasks)$/, (_body, path) =>
          failing.has(path) ? { status: 503, json: {} } : empty && path.startsWith("/api/workflow/") ? { json: { workflows: [] } } : undefined);
        const refreshList = async () => {
          await page.getByRole("button", { name: "Filter workflows" }).click();
          await page.getByRole("button", { name: "Refresh list" }).click();
        };
        await workflowsList(capture);
        await page.getByText("No workflows yet").waitFor();
        await shot("no workflows yet");
        failing.add("/api/workflow/removed-workflows");
        await refreshList();
        await page.getByText("No workflows could be listed").waitFor();
        await shot("removed workflows unread: no workflows could be listed");
        for (const path of ["/api/workflow/workflows", "/api/triggers", "/api/scheduled-tasks"]) failing.add(path);
        await refreshList();
        await page.getByRole("button", { name: "Retry workflows" }).waitFor();
        await shot("workflows couldn't be read, retry offered");
        failing.clear();
        empty = false;
        await page.getByRole("button", { name: "Retry workflows" }).click();
        await row(page, "Monthly statement").waitFor();
        await shot("read again after the retry: the workflow listed");
      },
    },
    {
      id: "list-refresh-failed",
      title: "A refresh that failed over the rows read before",
      stories: ['spec/app/workflows/list.md, "Story: Find a workflow"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await row(page, "Desk check").waitFor();
        await shot("the rows read");
        await page.route((url) => /^\/agent\/api\/(workflow\/(workflows|removed-workflows)|triggers|scheduled-tasks)$/.test(url.pathname), (route) => route.abort("connectionreset"));
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("button", { name: "Refresh list" }).click();
        await page.getByRole("button", { name: "Retry workflows" }).waitFor();
        await page.waitForTimeout(800);
        await shot("the refresh failed: Workflows couldn't be read, the rows read before still listed");
      },
    },
    {
      id: "tasks-sent",
      title: "A reminder and a schedule that went off",
      stories: ['spec/app/workflows/list.md, "Story: Find a workflow"', 'spec/app/workflows/automations.md, "Story: Act on an automation"'],
      world(world) {
        for (const [task, status] of [["check-the-draft", "fired"], ["weekly", "acknowledged"]] as const) {
          const found = world.workflows.tasks.find(({ taskId }) => taskId === task);
          if (found !== undefined) found.state = { status };
        }
      },
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await row(page, "Check the draft").waitFor();
        await shot("the rows read Sent and Acknowledged");
        for (const name of ["Check the draft", "Weekly review"]) {
          await openRow(capture, name);
          await page.waitForTimeout(800);
          await shot(`${name}: its page`);
          await actions(page, "More automation actions").click();
          await shot(`${name}: every control still offered`);
          await backToList(capture);
        }
      },
    },
    {
      id: "signed-out",
      title: "Signed out: no one's rows, choices that need an agent",
      stories: [
        'spec/app/workflows/list.md, "Story: Keep the list to its owner"',
        'spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart"',
      ],
      world(world) {
        world.signedIn = false;
        world.residentAvailable = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await shot("signed out: no rows, connect your agent");
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await shot("Add to Workflows without an agent");
        await page.getByText("More options").click();
        await shot("more options without an agent");
        await capture.press("back");
        await shot("back on the empty list");
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("radio", { name: "Inactive", exact: true }).waitFor();
        await shot("the filter sheet signed out: All, Active and Inactive, no Removed");
      },
    },
    {
      id: "workflow",
      title: "Open a workflow, rename, turn on and off",
      stories: [
        'spec/app/workflows/index.md, "Story: Open a workflow"',
        'spec/app/workflows/index.md, "Story: Change a workflow"',
        'spec/app/workflows/steps.md, "Story: Describe a step"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await agent(page, "POST", /^\/api\/workflow\/workflows\/monthly-statement\/(activate|deactivate)$/, (_body, path) => {
          world.workflows.statement = { ...world.workflows.statement, active: path.endsWith("/activate") };
          return { json: world.workflows.statement };
        });
        await agent(page, "POST", /^\/api\/workflow\/workflows\/monthly-statement\/metadata$/, (body) => {
          const { mutationId, expectedVersionId, name, description } = body as Record<string, string>;
          const versionId = `${statement}-v9`;
          world.workflows.statement = { ...world.workflows.statement, name, versionId };
          return { json: { receipt: { mutationId, workflowId: statement, previousVersionId: expectedVersionId, versionId, name, description, active: world.workflows.statement.active, appliedAt: new Date().toISOString() } } };
        });
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("Monthly statement: its steps, never run");
        await actions(page).click();
        await shot("workflow actions");
        await page.getByRole("button", { name: "Change" }).click();
        await page.getByRole("textbox", { name: "Workflow name" }).fill("Monthly statement for the household account, read and summarised");
        await shot("renaming, a long name");
        await page.getByRole("button", { name: "Review", exact: true }).click();
        await shot("rename reviewed");
        await review(page).getByRole("button", { name: "Rename" }).click();
        await page.getByText(/Your agent didn’t apply|Waiting for your agent|household/).first().waitFor();
        await shot("after the rename");
        await page.getByRole("switch", { name: /^Turn .* on or off$/ }).click();
        await page.getByRole("switch", { name: /^Turn .* on or off$/, checked: true }).waitFor().catch(() => undefined);
        await shot("turned on with one tap");
        await page.getByRole("switch", { name: /^Turn .* on or off$/ }).click();
        await shot("turned off again");
      },
    },
    {
      id: "remove-restore",
      title: "Remove a workflow after its review, then restore it",
      stories: ['spec/app/workflows/index.md, "Story: Change a workflow"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await actions(page).click();
        await page.getByRole("button", { name: "Remove workflow" }).click();
        await shot("remove reviewed: keeps history, stops future runs");
        await review(page).getByRole("button", { name: "Cancel" }).click();
        await shot("review cancelled, nothing changed");
        await actions(page).click();
        await page.getByRole("button", { name: "Remove workflow" }).click();
        await review(page).getByRole("button", { name: "Remove" }).click();
        await page.getByRole("button", { name: "Run now" }).waitFor({ state: "detached" });
        await shot("removed: no Run now, history kept");
        await capture.press("back");
        await shot("the list without it");
        await filter(page, "All types", "Removed");
        await openRow(capture, "Monthly statement");
        await actions(page).click();
        await page.getByRole("button", { name: "Restore workflow" }).click();
        await shot("restore reviewed: comes back paused");
        await review(page).getByRole("button", { name: "Confirm restore" }).click();
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("restored, paused");
      },
    },
    {
      id: "change-unanswered",
      title: "A change with no answer, checked and let go",
      stories: [
        'spec/app/workflows/request.md, "Story: Ask the agent once"',
        'spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname.endsWith(`/workflows/${statement}/lifecycle`), (route) => route.abort("connectionreset"));
        await unavailable(page, "GET", /\/lifecycle-mutations\//);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await actions(page).click();
        await page.getByRole("button", { name: "Remove workflow" }).click();
        await review(page).getByRole("button", { name: "Remove" }).click();
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        await shot("the agent didn't confirm the change");
        await page.getByRole("button", { name: "Check change" }).click();
        await page.getByRole("button", { name: "Allow a different change" }).waitFor();
        await shot("checked: its record could not be read, let go offered");
        await page.getByRole("button", { name: "Allow a different change" }).click();
        await shot("let go: the workflow can be changed again");
        await actions(page).click();
        await page.getByRole("button", { name: "Remove workflow" }).click();
        await review(page).getByRole("button", { name: "Remove" }).click();
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        await restarted(capture);
        await openRow(capture, "Monthly statement");
        await page.waitForTimeout(2000);
        await shot("after a restart with a change unconfirmed");
      },
    },
    {
      id: "open-failed",
      title: "A workflow that cannot be opened, and runs that cannot be read",
      stories: ['spec/app/workflows/index.md, "Story: Open a workflow"', 'spec/app/workflows/sheet.md, "Story: See a workflow\'s history"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await unavailable(page, "GET", /^\/api\/workflow\/workflows\/monthly-statement(\/executions)?$/);
        await row(page, "Monthly statement").click();
        await page.getByText(/couldn’t be opened|couldn’t be read/).first().waitFor();
        await shot("the workflow couldn't be opened, history couldn't be read");
        await page.unrouteAll({ behavior: "ignoreErrors" });
        await retryAll(page);
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("opened after Retry");
      },
    },
    {
      id: "run-now-stop",
      title: "Run now, watch it run, stop it",
      stories: [
        'spec/app/workflows/runs.md, "Story: Run a workflow now"',
        'spec/app/workflows/runs.md, "Story: Stop a run"',
        'spec/app/workflows/runs.md, "Story: See how a workflow ran"',
        'spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart"',
      ],
      world(world) {
        world.workflows.stage = "Running";
      },
      async run(capture) {
        const { page, shot, world } = capture;
        let stopped = false;
        const cancelled = { id: `${statement}-r1`, workflowId: statement, workflowVersionId: `${statement}-v3`, status: "cancelled", startedAt: "2026-11-24T07:00:00.000Z", stoppedAt: "2026-11-24T07:01:30.000Z", finished: true, output: "", events: [] };
        await agent(page, "POST", /\/executions\/monthly-statement-r1\/cancel$/, () => {
          stopped = true;
          return { json: { execution: cancelled } };
        });
        await agent(page, "GET", /\/executions\/monthly-statement-r1$/, () => (stopped ? { json: { execution: cancelled } } : undefined));
        await agent(page, "GET", /\/workflows\/monthly-statement\/executions$/, () => (stopped ? { json: { executions: [cancelled] } } : undefined));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await shot("Run now widens into Confirm run");
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await shot("running: Stop offered, the run in its history");
        await restarted(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await shot("after a restart the run is still shown running");
        await page.getByRole("button", { name: "Running execution" }).click();
        await shot("the running run's sheet");
        await capture.press("back");
        await page.getByRole("button", { name: "Stop run" }).click();
        await page.getByRole("button", { name: /^Stopped/ }).or(page.getByText("Stopped")).first().waitFor();
        await shot("stopped");
        world.workflows.stage = "Done";
      },
    },
    {
      id: "run-unanswered",
      title: "Run now with no answer: check it, let it go, run again",
      stories: ['spec/app/workflows/request.md, "Story: Ask the agent once"', 'spec/app/workflows/runs.md, "Story: Run a workflow now"'],
      async run(capture) {
        const { page, shot } = capture;
        let lost = true;
        await page.route((url) => url.pathname.endsWith(`/workflows/${statement}/run`), (route) => (lost ? route.abort("connectionreset") : route.fallback()));
        await unavailable(page, "GET", /\/workflows\/monthly-statement\/submissions\//);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByText("Your agent didn’t confirm whether it started the run.").waitFor();
        await shot("the agent didn't confirm the run");
        await page.getByRole("button", { name: "Check run" }).click();
        await page.getByRole("button", { name: "Allow a new run" }).waitFor();
        await shot("checked: its record could not be read");
        await page.getByRole("button", { name: "Allow a new run" }).click();
        lost = false;
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("button", { name: /execution$/ }).first().waitFor();
        await shot("run again: it started and finished");
      },
    },
    {
      id: "history",
      title: "A workflow's history and each run's sheet",
      stories: [
        'spec/app/workflows/sheet.md, "Story: See a workflow\'s history"',
        'spec/app/workflows/sheet.md, "Story: Read a run\'s sheet"',
        'spec/app/workflows/runs.md, "Story: See how a workflow ran"',
        'spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await agent(page, "GET", /^\/api\/workflow\/workflows\/monthly-statement\/executions$/, () => ({ json: { executions: history } }));
        await agent(page, "GET", /^\/api\/workflow\/executions\/monthly-statement-h\d+$/, (_body, path) => {
          const found = history.find((one) => path.endsWith(`/${one.id}`));
          return found === undefined ? undefined : { json: { execution: found } };
        });
        await agent(page, "GET", /^\/api\/workflow\/executions\/monthly-statement-h\d+\/approvals$/, (_body, path) => ({ json: approvalsOf(path.split("/").at(-2) ?? "") }));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("region", { name: "Run history" }).waitFor();
        await shot("history: finished, failed, stopped, unknown");
        await page.mouse.wheel(0, 900);
        await shot("further down the history");
        await page.getByRole("button", { name: "More history" }).click();
        await page.mouse.wheel(0, 2000);
        await shot("the second page of history");
        await page.mouse.wheel(0, -4000);
        const runs = page.getByRole("region", { name: "Run history" }).getByRole("listitem");
        await runs.nth(0).getByRole("button").click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("a finished run with long output");
        await page.locator("details[aria-label='Workflow execution details'] summary").click();
        await page.mouse.wheel(0, 900);
        await shot("its details");
        await page.getByRole("button", { name: "Done", exact: true }).click();
        for (const [at, label] of [[1, "a failed run"], [2, "a stopped run"], [3, "a run whose outcome is unknown"], [4, "a finished run with no output"], [5, "a run of an older version"]] as const) {
          await runs.nth(at).getByRole("button").click();
          await page.getByRole("region", { name: "Run details" }).waitFor();
          await shot(label);
          await capture.press("back");
        }
        await runs.nth(0).getByRole("button").click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await restarted(capture);
        await shot("after a restart the run is closed, the list shown");
      },
    },
    {
      id: "history-empty",
      title: "A history that cannot be read, then none yet",
      stories: ['spec/app/workflows/sheet.md, "Story: See a workflow\'s history"'],
      async run(capture) {
        const { page, shot } = capture;
        await unavailable(page, "GET", /^\/api\/workflow\/workflows\/monthly-statement\/executions$/);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByText("Run history couldn’t be read.").waitFor();
        await shot("run history couldn't be read");
        await page.unrouteAll({ behavior: "ignoreErrors" });
        await retryAll(page);
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("read again: no runs yet");
      },
    },
    {
      id: "read-aloud-ask",
      title: "Read a run aloud, stop it, and ask Alpha about it",
      stories: ['spec/app/workflows/sheet.md, "Story: Read a run\'s sheet"', 'spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner"'],
      world(world) {
        world.workflows.run = true;
      },
      phone(world) {
        world.voice.holdPagePlayback = true;
        world.voice.playbackHold = () => new Promise(() => undefined);
      },
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Finished execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("a finished run: Ask Alpha and Read aloud");
        await page.getByRole("button", { name: "Read aloud" }).click();
        await page.getByRole("button", { name: "Stop reading" }).waitFor();
        await shot("reading aloud, Stop reading offered");
        await page.getByRole("button", { name: "Stop reading" }).click();
        await page.getByRole("button", { name: "Read aloud" }).waitFor();
        await shot("stopped: Read aloud offered again");
        await page.getByRole("button", { name: "Read aloud" }).click();
        await page.getByRole("button", { name: "Stop reading" }).waitFor();
        await page.getByRole("button", { name: "Done", exact: true }).click();
        await page.getByRole("button", { name: "Finished execution" }).waitFor();
        await shot("the sheet closed while reading: the speech silenced");
        await page.getByRole("button", { name: "Finished execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await page.getByRole("button", { name: "Ask Alpha" }).click();
        await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
        await shot("Ask Alpha with the run attached");
      },
    },
    {
      id: "approval",
      title: "Answer a run's approval on the phone",
      stories: [
        'spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"',
        'spec/app/workflows/approvals.md, "Story: Keep approvals to their owner and through a restart"',
        'spec/app/workflows/list.md, "Story: Find a workflow"',
      ],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await unexpired(page);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("the approval the run waits for");
        await page.getByRole("region", { name: "Workflow approval" }).locator("summary").click();
        await shot("its details");
        await capture.press("back");
        await capture.press("back");
        await row(page, "Monthly statement").getByText("Waiting for you").waitFor();
        await shot("the list says it waits for you");
        await restarted(capture);
        await row(page, "Monthly statement").waitFor();
        await page.waitForTimeout(1500);
        await shot("after a restart: the sheet closed, and what the list says of the waiting run");
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).waitFor();
        await shot("after a restart: the run's row says it waits for approval");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("after a restart it still waits");
        world.workflows.approvalTitle = "Review the revised statement preview";
        await page.getByRole("button", { name: "Approve", exact: true }).click();
        await page.getByText(/didn’t apply|Approved|revised/).first().waitFor();
        await shot("the asking moved on: not applied");
        await page.getByText("Review the revised statement preview").waitFor({ timeout: 30_000 });
        await shot("the revised asking");
        await page.getByRole("button", { name: "Approve", exact: true }).click();
        await page.getByText(/Approved|Finished/).first().waitFor({ timeout: 30_000 });
        await shot("approved");
      },
    },
    {
      id: "deny",
      title: "Deny a run's approval",
      stories: ['spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await unexpired(page);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await page.getByRole("button", { name: "Deny", exact: true }).click();
        await page.getByText(/Denied|Finished/).first().waitFor();
        await shot("denied");
      },
    },
    {
      id: "approval-notice",
      title: "Open the run an approval notice names: posted by Alpha once it reads the approval, for the agent's own list of notices is refused on the phone (RouteGate.java:192, apps/agent/host/routes.jsonl:33)",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await unexpired(page);
        await waitingPosted(capture);
        await shot("the approval notice posted, the list in view");
        await tapApproval(capture, "tap-1");
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("the notice opened its approval");
        await capture.press("back");
        await capture.press("back");
        world.workflows.stage = "Done";
        await tapApproval(capture, "tap-2");
        await page.getByText("This workflow approval is no longer available.").waitFor({ timeout: 30_000 });
        await shot("the notice tapped again after its run finished: no longer available");
      },
    },
    {
      id: "step-notice",
      title: "Open the running run the message a workflow posted names",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.stage = "Device";
        void workflowPhoneOffer(world.workflows, world.notes.owner, "post_notification").then((offer) => {
          world.telephony.textReview = offer;
        });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await deviceOffer(capture, "the notification the run posts, to review");
        await page.getByRole("button", { name: "Approve device action" }).click();
        await posted(page, "results");
        await shot("approved: the message is posted, its run still going");
        await capture.press("back");
        await capture.press("back");
        await page.getByRole("button", { name: "Filter workflows" }).waitFor();
        await shot("back on the list, the message among Android's notifications");
        await capture.onPhone((phone) => {
          const notices = phone.workflows.nativeNotices;
          const first = notices?.results[0];
          if (notices !== undefined && first !== undefined) notices.tapResult(first);
        });
        await page.getByRole("region", { name: "Run details" }).waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1500);
        await shot("its message tapped: the run opened, still running");
      },
    },
    {
      id: "device-action",
      title: "Confirm exactly what a workflow does on this phone",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        void workflowNoteOffer(world.workflows, world.notes.owner).then((offer) => {
          world.telephony.textReview = offer;
        });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("region", { name: "Run history" }).getByRole("button").first().click();
        await page.getByRole("region", { name: "Review device action" }).waitFor({ timeout: 60_000 });
        await shot("the phone's own step to review");
        await page.getByRole("region", { name: "Review device action" }).locator("summary").click();
        await shot("exactly what it saves");
        await page.getByRole("button", { name: "Approve device action" }).click();
        await page.getByRole("button", { name: "Approve device action" }).waitFor({ state: "detached" });
        await shot("approved on the phone");
      },
    },
    {
      id: "automation",
      title: "An automation: pause, edit, run now, delete",
      stories: [
        'spec/app/workflows/automations.md, "Story: See my automations"',
        'spec/app/workflows/automations.md, "Story: Act on an automation"',
        'spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await agent(page, "POST", /^\/api\/triggers\/[^/]+\/execute$/, () => ({ json: { ok: true, result: { status: "success" } } }));
        await agent(page, "DELETE", /^\/api\/triggers\/[^/]+$/, (_body, path) => {
          world.workflows.prompts.delete(decodeURIComponent(path.split("/").at(-1) ?? ""));
          return { json: { ok: true } };
        });
        await workflowsList(capture);
        await openRow(capture, "Desk check");
        await shot("Desk check: an agent automation");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        await shot("pause reviewed");
        await page.getByRole("button", { name: "Confirm Pause" }).click();
        await page.getByRole("switch", { name: "Turn Desk check on or off", checked: false }).waitFor();
        await shot("paused");
        await actions(page, "More automation actions").click();
        await shot("its actions");
        await page.getByRole("button", { name: "Edit prompt" }).click();
        await page.getByRole("textbox", { name: "Instructions" }).fill("Check the desk for anything left over from yesterday and tell me what to clear first.");
        await shot("editing its instructions");
        await page.getByRole("button", { name: "Review", exact: true }).click();
        await shot("the edit reviewed");
        await page.getByRole("button", { name: "Save changes" }).click();
        await page.getByRole("button", { name: "Save changes" }).waitFor({ state: "detached" });
        await shot("saved");
        await page.getByRole("button", { name: "Run now" }).click();
        await shot("run now reviewed");
        await page.getByRole("button", { name: "Confirm Run now" }).click();
        await page.getByText("The agent ran it.").waitFor();
        await shot("the agent ran it");
        await actions(page, "More automation actions").click();
        await page.getByRole("button", { name: "Delete prompt" }).click();
        await shot("delete reviewed");
        await page.getByRole("button", { name: "Confirm Delete prompt" }).click();
        await page.getByText("This item is no longer listed").waitFor();
        await shot("deleted");
      },
    },
    {
      id: "automation-refused",
      title: "An automation changed elsewhere: the change refused",
      stories: ['spec/app/workflows/automations.md, "Story: Act on an automation"', 'spec/app/workflows/automations.md, "Story: See my automations"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await workflowsList(capture);
        await openRow(capture, "Desk check");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        const prompt = world.workflows.prompts.get("desk-check");
        if (prompt !== undefined) world.workflows.prompts.set("desk-check", { ...prompt, instructions: "Edited elsewhere", revision: 3 });
        await page.getByRole("button", { name: "Confirm Pause" }).click();
        await page.getByText(/didn’t apply|didn’t confirm/).first().waitFor();
        await shot("the agent didn't apply the change");
        await capture.press("back");
        await openRow(capture, "Document review");
        await shot("a paused automation");
      },
    },
    {
      id: "automation-row-toggle",
      title: "A prompt turned off from its row: no review, and nothing said when it is refused or lost",
      stories: ['spec/app/workflows/automations.md, "Story: Act on an automation"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const power = page.getByRole("switch", { name: /^Turn Desk check/ });
        let sent = 0;
        let lost = false;
        await page.route((url) => url.pathname === "/agent/api/triggers/desk-check", (route) => {
          if (route.request().method() !== "PUT") return route.fallback();
          sent += 1;
          return lost ? route.abort("connectionreset") : route.fallback();
        });
        await workflowsList(capture);
        await power.waitFor();
        await shot("Desk check on, its switch in the row");
        const prompt = world.workflows.prompts.get("desk-check");
        if (prompt !== undefined) world.workflows.prompts.set("desk-check", { ...prompt, revision: 3 });
        await power.click();
        await page.waitForTimeout(2500);
        await shot(`changed elsewhere, so the agent refused: ${String(sent)} change sent without a review, still on, nothing said`);
        lost = true;
        await power.click();
        await page.waitForTimeout(2500);
        await shot(`the agent did not answer: ${String(sent)} changes sent, still on, nothing said`);
      },
    },
    {
      id: "automation-saved-timings",
      title: "Prompts saved to run once, and on an event, opened in the editor",
      stories: ['spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"'],
      world(world) {
        world.workflows.prompts.set("passport", { id: "passport", displayName: "Passport reminder", instructions: "Tell me to renew my passport.", enabled: true, revision: 1, triggerType: "once", scheduledAtIso: "2027-01-12T09:00:00.000Z", timezone: "UTC" });
        world.workflows.prompts.set("new-mail", { id: "new-mail", displayName: "When mail arrives", instructions: "Summarise the message.", enabled: true, revision: 1, triggerType: "event", eventKind: "MESSAGE_RECEIVED", timezone: "UTC" });
      },
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        for (const [name, what] of [["Passport reminder", "Once at its time"], ["When mail arrives", "On its event"]] as const) {
          await openRow(capture, name);
          await actions(page, "More automation actions").click();
          await page.getByRole("button", { name: "Edit prompt" }).click();
          await page.getByRole("textbox", { name: "Instructions" }).waitFor();
          await shot(`${name} in the editor: ${what}, only its name and instructions to change`);
          await page.getByRole("button", { name: "Cancel", exact: true }).click();
          await backToList(capture);
        }
      },
    },
    {
      id: "automation-unanswered",
      title: "An automation change with no answer, through a restart",
      stories: [
        'spec/app/workflows/automations.md, "Story: Keep automations through a restart and to their owner"',
        'spec/app/workflows/automations.md, "Story: Act on an automation"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname.endsWith("/api/triggers/desk-check"), (route) => (route.request().method() === "PUT" ? route.abort("connectionreset") : route.fallback()));
        await workflowsList(capture);
        await openRow(capture, "Desk check");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        await page.getByRole("button", { name: "Confirm Pause" }).click();
        await page.getByText("The agent didn’t confirm the change.").waitFor();
        await shot("the agent didn't confirm the change");
        await page.getByRole("button", { name: "Check change" }).click();
        await page.waitForTimeout(1500);
        await shot("checked against the list");
        const letGo = page.getByRole("button", { name: "Allow a different change" });
        if (await letGo.isVisible()) {
          await letGo.click();
          await shot("let go");
        }
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        await page.getByRole("button", { name: /^Confirm/ }).click();
        await page.getByText("The agent didn’t confirm the change.").waitFor();
        await restarted(capture);
        await openRow(capture, "Desk check");
        await page.waitForTimeout(2000);
        await shot("after a restart with a change unconfirmed");
      },
    },
    {
      id: "reminder",
      title: "An agent reminder and a schedule: snooze, done, dismiss, skip, run now",
      stories: ['spec/app/workflows/automations.md, "Story: Act on an automation"', 'spec/app/workflows/automations.md, "Story: See my automations"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const outcomes = ["dispatch_deferred", "raced", "skipped", "failed"];
        await agent(page, "POST", /^\/api\/scheduled-tasks\/[^/]+\/[a-z]+$/, (_body, path) => {
          const [, , , id = "", verb = ""] = path.split("/");
          const task = world.workflows.tasks.find((one) => one.taskId === id);
          if (task === undefined) return undefined;
          if (verb === "fire") return { json: { fire: { kind: outcomes.shift() ?? "fired" } } };
          const status = { complete: "completed", dismiss: "dismissed", skip: "skipped", reopen: "scheduled", snooze: "scheduled" }[verb] ?? task.state.status;
          task.state = { status };
          return { json: { task } };
        });
        const act = async (name: string, standing: string) => {
          await actions(page, "More automation actions").click();
          await page.getByRole("button", { name, exact: true }).click();
          await page.getByText(standing).first().waitFor();
        };
        await workflowsList(capture);
        await openRow(capture, "Check the draft");
        await shot("an agent reminder, due on its date");
        await actions(page, "More automation actions").click();
        await shot("its actions");
        await page.getByRole("button", { name: "Snooze 10 minutes" }).click();
        await page.getByText("Scheduled").first().waitFor();
        await shot("snoozed ten minutes");
        await act("Complete", "Completed");
        await actions(page, "More automation actions").click();
        await shot("marked done: only Reopen offered");
        await page.getByRole("button", { name: "Reopen" }).click();
        await page.getByText("Scheduled").first().waitFor();
        await shot("reopened");
        await act("Dismiss", "Dismissed");
        await shot("dismissed");
        await act("Reopen", "Scheduled");
        await act("Skip", "Skipped");
        await shot("skipped");
        await capture.press("back");
        await openRow(capture, "Weekly review");
        await shot("an agent schedule");
        for (const [answer, label] of [["The agent scheduled another attempt.", "run now: the agent scheduled another attempt"], ["Another run started first.", "run now: another run started first"], ["The agent skipped the run.", "run now: the agent skipped the run"], ["The agent couldn’t run it.", "run now: the agent couldn't run it"]] as const) {
          await page.getByRole("button", { name: "Run now" }).click();
          await page.getByRole("button", { name: "Confirm Run now" }).click();
          await page.getByText(answer).waitFor();
          await shot(label);
        }
      },
    },
    {
      id: "automation-new",
      title: "Create an automation on a schedule",
      stories: [
        'spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"',
        'spec/app/workflows/schedule.md, "Story: Say when it runs"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await agent(page, "POST", /^\/api\/triggers$/, (body) => {
          const form = body as { displayName: string; instructions: string; timezone: string; cronExpression: string };
          const trigger = { id: "morning-brief", displayName: form.displayName, instructions: form.instructions, enabled: false, revision: 1, triggerType: "cron" as const, cronExpression: form.cronExpression, timezone: form.timezone };
          world.workflows.prompts.set(trigger.id, trigger);
          return { json: { trigger } };
        });
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await shot("Add to Workflows");
        await page.getByRole("button", { name: /^Automation/ }).click();
        await shot("a new automation, every day");
        await page.getByRole("button", { name: "Custom", exact: true }).click();
        await page.getByRole("button", { name: "Wednesday" }).click();
        await page.getByRole("button", { name: "Friday" }).click();
        await page.getByLabel(/^Time in/).fill("07:45");
        await shot("custom days and a time");
        await page.getByRole("button", { name: "Weekends", exact: true }).click();
        await page.getByRole("textbox", { name: "Name" }).fill("Morning brief");
        await page.getByRole("textbox", { name: "Instructions" }).fill("Tell me the weather, my first meeting and anything urgent in my inbox.");
        await page.getByRole("button", { name: "Review", exact: true }).click();
        await shot("the new automation reviewed");
        await page.getByRole("button", { name: "Save automation" }).click();
        await page.getByRole("button", { name: "Save automation" }).waitFor({ state: "detached" });
        await shot("saved");
        await capture.press("back");
        await row(page, "Morning brief").waitFor();
        await shot("listed, turned off");
      },
    },
    {
      id: "automations-failed",
      title: "Automations that cannot be read",
      stories: ['spec/app/workflows/automations.md, "Story: See my automations"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await unavailable(page, "GET", /^\/api\/triggers\/desk-check$/);
        await row(page, "Desk check").click();
        await page.waitForTimeout(1500);
        await shot("Desk check whose record could not be read");
      },
    },
    {
      id: "builder",
      title: "Write a workflow step by step and save it",
      stories: [
        'spec/app/workflows/builder.md, "Story: Write a workflow step by step"',
        'spec/app/workflows/builder.md, "Story: Choose when a workflow runs"',
        'spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"',
        'spec/app/workflows/steps.md, "Story: Describe a step"',
        'spec/app/workflows/schedule.md, "Story: Say when it runs"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "More options" }).click();
        await shot("more options: Steps and Phone reminder");
        await page.getByRole("button", { name: /^Steps/ }).click();
        await page.getByLabel("Name", { exact: true }).waitFor();
        await shot("an empty builder");
        await page.getByLabel("Name", { exact: true }).fill("Water the plants");
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("the first step must read something");
        await page.keyboard.press("Escape");
        await step(page, "Supplied text", "Water the plants by the window, and the fern in the hall twice a week.");
        await shot("one step");
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("the steps offered after a read");
        await page.getByRole("option", { name: "Check for text", exact: true }).click();
        await page.getByRole("textbox").last().fill("fern");
        await page.getByRole("button", { name: "Add step" }).click();
        await step(page, "Compose text", "Today: ");
        await shot("three steps");
        await page.getByRole("button", { name: "Remove last step" }).click();
        await shot("the last step removed");
        await page.getByRole("button", { name: "Custom", exact: true }).click();
        await page.getByRole("button", { name: "Saturday" }).click();
        await page.getByLabel(/^Time in/).fill("08:30");
        await shot("custom days at a time");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).waitFor();
        await shot("the save of a Monday and Saturday workflow reviewed: the time, no days");
        await page.getByRole("button", { name: "Cancel" }).click();
        await page.getByRole("button", { name: "Every day", exact: true }).click();
        await page.getByRole("button", { name: "Review workflow" }).click();
        await shot("the save reviewed: scheduled, starts off");
        await page.getByRole("button", { name: "Cancel" }).click();
        await page.getByRole("button", { name: "Manual", exact: true }).click();
        await page.getByRole("button", { name: "Review workflow" }).click();
        await shot("the save reviewed: runs only by hand");
        await page.getByRole("button", { name: "Save workflow" }).click();
        await page.getByLabel("Name", { exact: true }).waitFor({ state: "detached" });
        await shot("saved: back on Add to Workflows");
        await capture.press("back");
        await row(page, "Water the plants").waitFor();
        await shot("listed with the others");
      },
    },
    {
      id: "builder-unanswered",
      title: "A save with no answer: check it and let it go",
      stories: ['spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"', 'spec/app/workflows/request.md, "Story: Ask the agent once"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname.endsWith("/api/workflow/phone/workflows"), (route) => (route.request().method() === "POST" ? route.abort("connectionreset") : route.fallback()));
        await unavailable(page, "GET", /^\/api\/workflow\/phone\/mutations\//);
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Evening wind-down");
        await step(page, "Supplied text", "Dim the lights.");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).click();
        await page.getByText("The agent didn’t confirm the save.").waitFor();
        await shot("the agent didn't confirm the save");
        await page.getByRole("button", { name: "Check save" }).click();
        await page.getByRole("button", { name: "Allow a different save" }).waitFor();
        await shot("checked: let go offered");
        await page.getByRole("button", { name: "Allow a different save" }).click();
        await shot("let go: the draft can be saved again");
      },
    },
    {
      id: "builder-found",
      title: "A save with no answer, checked and found applied",
      stories: ['spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"', 'spec/app/workflows/request.md, "Story: Ask the agent once"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname.endsWith("/api/workflow/phone/workflows"), async (route) => {
          if (route.request().method() !== "POST") return route.fallback();
          await route.fetch();
          return route.abort("connectionreset");
        });
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Evening wind-down");
        await step(page, "Supplied text", "Dim the lights.");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).click();
        await page.getByText("The agent didn’t confirm the save.").waitFor();
        await shot("the agent took the save, its answer lost");
        await page.getByRole("button", { name: "Check save" }).click();
        await page.getByText("The agent didn’t confirm the save.").waitFor({ state: "detached" });
        await page.waitForTimeout(1500);
        await shot("checked and found applied: the builder closed");
        await page.getByRole("button", { name: /^Steps/ }).click();
        await page.getByLabel("Name", { exact: true }).waitFor();
        await page.waitForTimeout(800);
        await shot("opened again: the draft cleared");
        await backToList(capture);
        await row(page, "Evening wind-down").waitFor();
        if ((await row(page, "Evening wind-down").count()) !== 1) throw new Error("the workflow is not listed once");
        await shot("the workflow listed once");
      },
    },
    {
      id: "builder-kept",
      title: "The draft kept on the phone, through a restart, then discarded",
      stories: [
        'spec/app/workflows/builder.md, "Story: Keep the draft on the phone"',
        'spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Sunday reset");
        await step(page, "Supplied text", "Plan the week ahead.");
        await page.getByRole("button", { name: "Review workflow" }).waitFor();
        await shot("a draft kept on the phone");
        await restarted(capture);
        await builder(page);
        await page.getByRole("listitem").filter({ hasText: "Supplied text" }).waitFor();
        await shot("after a restart the draft is back");
        await page.getByRole("button", { name: "Discard draft" }).click();
        await shot("discard asks once more");
        await page.getByRole("button", { name: "Confirm discard" }).click();
        await shot("discarded: an empty builder");
      },
    },
    {
      id: "builder-earlier",
      title: "The workflow draft from the earlier Alpha, which nothing on the phone can read",
      stories: ['spec/app/workflows/builder.md, "Story: Keep the workflow draft I was writing before this version"'],
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await earlierDraft(capture);
        await workflowsList(capture);
        await builder(page);
        await page.waitForTimeout(2500);
        await shot("after the update: an empty builder, the earlier draft not brought in");
      },
    },
    {
      id: "generate",
      title: "Have the agent draft a workflow, use it or close the prompt",
      stories: [
        'spec/app/workflows/generate.md, "Story: Have the agent draft a workflow"',
        'spec/app/workflows/builder.md, "Story: Use a draft the agent wrote"',
        'spec/app/workflows/generate.md, "Story: Close the prompt"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        let failing = true;
        await offering(page);
        await agent(page, "POST", /^\/api\/workflow\/phone\/generate$/, () => (failing ? { status: 502, json: { error: "The agent could not generate a valid draft" } } : generated()));
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Daily digest");
        await step(page, "Supplied text", "Today.");
        await page.getByRole("button", { name: "Describe to Alpha" }).click();
        await shot("the prompt to describe a workflow");
        await page.getByRole("dialog").getByRole("textbox").fill("Summarise my calendar and open reminders each day and keep it as a note.");
        await page.getByRole("button", { name: "Draft workflow" }).click();
        await page.getByText("The agent couldn’t draft that workflow.").waitFor();
        await shot("the agent couldn't draft it");
        failing = false;
        await page.getByRole("button", { name: "Draft workflow" }).click();
        await page.getByRole("button", { name: "Use draft" }).waitFor();
        await shot("the agent's draft");
        await page.getByRole("button", { name: "Discard" }).click();
        await shot("discarded, the prompt still open");
        await page.getByRole("button", { name: "Draft workflow" }).click();
        await page.getByRole("button", { name: "Use draft" }).click();
        await shot("the draft used");
        await page.getByRole("button", { name: "Describe to Alpha" }).click();
        await page.keyboard.press("Escape");
        await shot("the prompt closed");
      },
    },
    {
      id: "clock",
      title: "Describe an alarm, review it, hand it to Clock",
      stories: [
        'spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"',
        'spec/app/workflows/clock.md, "Story: Review, then hand over to Clock"',
        'spec/app/workflows/clock.md, "Story: Know what happened"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        const alarms = page.getByRole("dialog", { name: "Clock alarms" });
        await alarms.getByLabel("Alarm time").waitFor();
        await shot("Alarms: set an alarm");
        await alarms.getByLabel("Alarm time").fill("06:45");
        await alarms.getByLabel("Alarm label").fill("Morning run before the school drop-off, shoes by the door");
        for (const day of ["Mon", "Wed", "Fri"]) {
          const repeat = alarms.getByRole("button", { name: `Repeat on ${day}` });
          if (await repeat.isVisible()) await repeat.click();
        }
        await shot("a repeating alarm with a long label");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await shot("the alarm reviewed");
        await alarms.getByRole("button", { name: "Cancel Clock review" }).click();
        await page.waitForTimeout(500);
        await shot("the review cancelled: closed, the alarm as described");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await alarms.getByRole("region", { name: "Clock review" }).waitFor();
        await alarms.getByRole("button", { name: "Repeat on Sat" }).click();
        await page.waitForTimeout(500);
        await shot("a day changed under the open review: the review closed");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await alarms.getByRole("region", { name: "Clock review" }).waitFor();
        await shot("reviewed again, the changed days in it");
        await alarms.getByRole("button", { name: "Close Clock" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).waitFor();
        await shot("the page closed with the review open");
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByRole("button", { name: "Review Clock request" }).waitFor();
        await shot("reopened: the review ended with the page, the alarm still described");
        await alarms.getByRole("button", { name: "Snooze", exact: true }).click();
        await alarms.getByLabel("Snooze minutes").fill("15");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await shot("a snooze reviewed");
        await alarms.getByRole("button", { name: "Cancel Clock review" }).click();
        await alarms.getByRole("button", { name: "Dismiss", exact: true }).click();
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await shot("a dismiss reviewed");
        await alarms.getByRole("button", { name: "Confirm Clock request" }).click();
        await alarms.getByText(/Clock|Android|request/).last().waitFor();
        await page.waitForTimeout(1000);
        await shot("what Clock answered");
        await alarms.getByRole("button", { name: "Close Clock" }).click();
        await shot("back on Add to Workflows");
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByRole("button", { name: "Review Clock request" }).waitFor();
        await shot("reopened: the last handoff shown");
      },
    },
    {
      id: "clock-answers",
      title: "Clock opens, Android refuses, and a review closed by leaving",
      stories: [
        'spec/app/workflows/clock.md, "Story: Review, then hand over to Clock"',
        'spec/app/workflows/clock.md, "Story: Know what happened"',
      ],
      phone(world) {
        world.settings.clockAnswer = "opened";
      },
      async run(capture) {
        const { page, shot } = capture;
        const alarms = page.getByRole("dialog", { name: "Clock alarms" });
        const handOver = async (kind: string) => {
          await alarms.getByRole("button", { name: kind, exact: true }).click();
          await alarms.getByRole("button", { name: "Review Clock request" }).click();
        };
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await handOver("Show alarms");
        await shot("Show alarms reviewed");
        await alarms.getByRole("button", { name: "Confirm Clock request" }).click();
        await alarms.getByText("Clock opened.", { exact: false }).waitFor();
        await shot("Clock opened");
        await capture.onPhone((phone) => { phone.settings.clockAnswer = "denied"; });
        await alarms.getByRole("button", { name: "Set alarm", exact: true }).click();
        await alarms.getByLabel("Alarm time").fill("05:30");
        await alarms.getByLabel("Alarm label").fill("Early train");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await alarms.getByRole("button", { name: "Confirm Clock request" }).click();
        await alarms.getByText("Android didn’t allow this request.").waitFor();
        await shot("Android didn't allow the alarm");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await behind(page, true);
        await page.waitForTimeout(800);
        await behind(page, false);
        await page.waitForTimeout(800);
        await shot("the review ended when Alpha was hidden");
      },
    },
    {
      id: "list-restart",
      title: "The list's filters start afresh after a restart",
      stories: ['spec/app/workflows/list.md, "Story: Keep the list to its owner"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await filter(page, "Prompts", "Active");
        await shot("prompts that are active, before a restart");
        await restarted(capture);
        await page.getByRole("button", { name: "Filter workflows" }).getByText("All workflows").waitFor();
        await shot("after a restart: all workflows again");
      },
    },
    {
      id: "change-refused-resend",
      title: "A change refused, then one unconfirmed sent again",
      stories: [
        'spec/app/workflows/index.md, "Story: Change a workflow"',
        'spec/app/workflows/request.md, "Story: Ask the agent once"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        let mode: "refuse" | "lose" | "pass" = "refuse";
        let receipt: unknown = null;
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/lifecycle`, async (route) => {
          if (mode === "refuse") return route.fulfill({ status: 409, json: {} });
          if (mode === "lose") return route.abort("connectionreset");
          const response = await route.fetch();
          const body = (await response.json()) as { receipt?: unknown };
          receipt = body.receipt ?? null;
          return route.fulfill({ response, json: body });
        });
        await agent(page, "GET", /\/lifecycle-mutations\/[^/]+$/, (_body, path) => ({ json: { mutationId: lastSegment(path), receipt } }));
        const remove = async () => {
          await actions(page).click();
          await page.getByRole("button", { name: "Remove workflow" }).click();
          await review(page).getByRole("button", { name: "Remove" }).click();
        };
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await remove();
        await page.getByText("Your agent didn’t apply the change.").waitFor();
        await shot("the agent didn't apply the change");
        mode = "lose";
        await remove();
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        await page.getByRole("button", { name: "Check change" }).click();
        await page.getByRole("button", { name: "Review the same change" }).waitFor();
        await shot("not found on the same version: the same change offered again");
        await page.getByRole("button", { name: "Review the same change" }).click();
        await review(page).getByRole("button", { name: "Send again" }).waitFor();
        await shot("Alpha will send the same change again");
        mode = "pass";
        await review(page).getByRole("button", { name: "Send again" }).click();
        await page.getByRole("button", { name: "Run now" }).waitFor({ state: "detached" });
        await shot("sent again under its own number: removed");
      },
    },
    {
      id: "scheduled",
      title: "A scheduled workflow: turn it on, remove after an interrupted run",
      stories: ['spec/app/workflows/index.md, "Story: Change a workflow"'],
      world(world) {
        const spec = {
          version: 1, name: "Monthly statement", description: "", trigger: { kind: "time", localTime: "07:30", timeZone: "UTC", days: [1] },
          steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "The statement." }],
        };
        const scheduled = { ...world.workflows.statement, metadata: { elizaPhoneWorkflowSpec: JSON.stringify(spec) } };
        world.workflows.statement = scheduled;
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await agent(page, "POST", /^\/api\/workflow\/workflows\/monthly-statement\/(activate|deactivate)$/, (_body, path) => {
          world.workflows.statement = { ...world.workflows.statement, active: path.endsWith("/activate") };
          return { json: world.workflows.statement };
        });
        await serveRuns(page, [run(1, { status: "running", finished: false, output: "", reconciliation: { state: "outcome-unknown", message: "The worker stopped." } }), run(2)]);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("region", { name: "Run history" }).waitFor();
        await actions(page).click();
        await page.getByRole("button", { name: "Remove workflow" }).click();
        await shot("remove reviewed: a run was interrupted, its outcome unknown");
        await review(page).getByRole("button", { name: "Cancel" }).click();
        await page.getByRole("switch", { name: "Turn Monthly statement on or off" }).click();
        await review(page).waitFor();
        await shot("turning on a schedule reviewed: the phone must stay on");
        await review(page).getByRole("button", { name: "Turn on" }).click();
        await page.getByRole("switch", { name: "Turn Monthly statement on or off", checked: true }).waitFor();
        await shot("on: it runs on its schedule");
      },
    },
    {
      id: "missed-skipped",
      title: "Runs missed while the agent was not running, or skipped",
      stories: [
        'spec/app/workflows/runs.md, "Story: See how a workflow ran"',
        'spec/app/workflows/runs.md, "Story: Run a workflow now"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await serveRuns(page, [notRun(1, "missed"), notRun(2, "overlap"), run(3)]);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("region", { name: "Run history" }).waitFor();
        await shot("a missed run and a skipped run, Run now offered");
        await page.getByRole("button", { name: "Missed execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("the missed run's sheet");
        await capture.press("back");
        await page.getByRole("button", { name: "Skipped execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("the skipped run's sheet");
      },
    },
    {
      id: "run-refused-resend",
      title: "Run now refused, then one unconfirmed sent again",
      stories: [
        'spec/app/workflows/runs.md, "Story: Run a workflow now"',
        'spec/app/workflows/request.md, "Story: Ask the agent once"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        let mode: "refuse" | "lose" | "pass" = "refuse";
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/run`, (route) =>
          mode === "refuse" ? route.fulfill({ status: 409, json: {} }) : mode === "lose" ? route.abort("connectionreset") : route.fallback());
        await agent(page, "GET", /\/workflows\/monthly-statement\/submissions\/[^/]+$/, (_body, path) => ({ json: { submissionId: lastSegment(path), execution: null } }));
        const runNow = async () => {
          await page.getByRole("button", { name: "Run now" }).click();
          await page.getByRole("button", { name: "Confirm run" }).click();
        };
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await runNow();
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("refused by the agent: no run, Run now offered again");
        mode = "lose";
        await runNow();
        await page.getByRole("button", { name: "Check run" }).click();
        await page.getByRole("button", { name: "Review the same request" }).waitFor();
        await shot("not found: the same request offered again");
        await page.getByRole("button", { name: "Review the same request" }).click();
        await page.getByRole("button", { name: "Send again" }).waitFor();
        await shot("Send again under the same number");
        mode = "pass";
        await page.getByRole("button", { name: "Send again" }).click();
        await page.getByRole("button", { name: /execution$/ }).first().waitFor();
        await shot("sent again: the run started");
      },
    },
    {
      id: "stop-refused",
      title: "A stop the agent refused",
      stories: ['spec/app/workflows/runs.md, "Story: Stop a run"'],
      world(world) {
        world.workflows.stage = "Running";
      },
      async run(capture) {
        const { page, shot } = capture;
        await agent(page, "POST", /\/executions\/monthly-statement-r1\/cancel$/, () => ({ status: 409, json: {} }));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("button", { name: "Stop run" }).click();
        await page.waitForTimeout(1500);
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await shot("the stop refused: Stop offered again");
      },
    },
    {
      id: "history-removed",
      title: "A removed workflow keeps its runs",
      stories: ['spec/app/workflows/sheet.md, "Story: See a workflow\'s history"'],
      async run(capture) {
        const { page, shot } = capture;
        await serveRuns(page, [retiredRun(1), retiredRun(2, { status: "failed", output: "", error: { message: "The news source did not answer." } }), retiredRun(3)], "retired-brief", "retired-brief-v2");
        await workflowsList(capture);
        await filter(page, "All types", "Removed");
        await openRow(capture, "Retired brief");
        await page.getByRole("region", { name: "Run history" }).waitFor();
        await shot("a removed workflow keeps its runs");
        await page.getByRole("button", { name: "Failed execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("a removed workflow's failed run");
      },
    },
    {
      id: "sheet-states",
      title: "A run's output cut short, and a run that cannot be read",
      stories: ['spec/app/workflows/sheet.md, "Story: Read a run\'s sheet"'],
      async run(capture) {
        const { page, shot } = capture;
        let failing = false;
        await serveRuns(page, [run(1, { output: longOutput, truncated: true }), run(2)]);
        await agent(page, "GET", /^\/api\/workflow\/executions\/monthly-statement-h2$/, () => (failing ? { status: 503, json: {} } : undefined));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        const runs = page.getByRole("region", { name: "Run history" }).getByRole("listitem");
        await runs.nth(0).getByRole("button").click();
        await page.getByText("Only the start of the output is shown.").waitFor();
        await page.mouse.wheel(0, 600);
        await shot("output cut short");
        await page.getByRole("button", { name: "Done", exact: true }).click();
        failing = true;
        await runs.nth(1).getByRole("button").click();
        await page.getByText(/The run could not be (read|refreshed)\./).waitFor();
        await shot("the run couldn't be read, Retry offered");
        failing = false;
        await page.getByRole("button", { name: "Retry" }).click();
        await page.getByText(/The run could not be (read|refreshed)\./).waitFor({ state: "detached" });
        await shot("read after Retry");
      },
    },
    {
      id: "approval-expired",
      title: "An approval past its deadline, and one whose run ended",
      stories: ['spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        const deadlines = await unexpired(page);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("the approval, waiting");
        deadlines.expire();
        await away(page);
        await page.getByRole("region", { name: "Workflow approval" }).waitFor({ state: "detached", timeout: 30_000 });
        await shot("past its deadline: no longer offered");
        world.workflows.stage = "Done";
        await away(page);
        await page.getByText(/Finished|no longer/).first().waitFor({ timeout: 30_000 });
        await shot("its run ended: no longer waiting");
      },
    },
    {
      id: "device-notify",
      title: "Confirm a notification a workflow posts on this phone",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        void workflowPhoneOffer(world.workflows, world.notes.owner, "post_notification").then((offer) => {
          world.telephony.textReview = offer;
        });
      },
      phone: alphaPhone,
      async run(capture) {
        await deviceOffer(capture, "the notification to review");
        await capture.page.getByRole("button", { name: "Deny", exact: true }).click();
        await capture.page.getByRole("button", { name: "Approve device action" }).waitFor({ state: "detached" });
        await capture.shot("denied on the phone");
      },
    },
    {
      id: "device-speak",
      title: "Confirm words a workflow reads aloud on this phone",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        void workflowPhoneOffer(world.workflows, world.notes.owner, "speak_text").then((offer) => {
          world.telephony.textReview = offer;
        });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone((world) => {
          world.voice.holdPagePlayback = true;
          world.voice.playbackHold = () => new Promise(() => undefined);
        });
        await deviceOffer(capture, "the words to read aloud");
        await page.getByRole("button", { name: "Approve device action" }).click();
        await page.getByRole("button", { name: "Stop reading" }).waitFor({ timeout: 30_000 });
        await shot("reading aloud: Stop reading offered");
        await page.getByRole("button", { name: "Stop reading" }).click();
        await page.getByRole("button", { name: "Stop reading" }).waitFor({ state: "detached" });
        await shot("reading stopped");
      },
    },
    {
      id: "device-speak-ended",
      title: "Words a workflow reads aloud, read to their end",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        void workflowPhoneOffer(world.workflows, world.notes.owner, "speak_text").then((offer) => {
          world.telephony.textReview = offer;
        });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone((world) => {
          world.voice.holdPagePlayback = false;
          world.voice.playbackHold = () => new Promise<void>((resolve) => { (globalThis as { alphaReadToEnd?: () => void }).alphaReadToEnd = resolve; });
        });
        await deviceOffer(capture, "the words to read aloud");
        await page.getByRole("button", { name: "Approve device action" }).click();
        await page.getByRole("button", { name: "Stop reading" }).waitFor({ timeout: 30_000 });
        await page.waitForFunction(() => (globalThis as { alphaReadToEnd?: () => void }).alphaReadToEnd !== undefined, undefined, { timeout: 30_000 });
        await shot("reading aloud");
        await onPhone(() => { (globalThis as { alphaReadToEnd?: () => void }).alphaReadToEnd?.(); });
        await page.getByRole("button", { name: "Stop reading" }).waitFor({ state: "detached", timeout: 30_000 });
        await page.waitForTimeout(1500);
        await shot("read to their end: the reading confirmed");
      },
    },
    {
      id: "device-left",
      title: "A run left with its device review open, and opened again",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        offersDevice(world);
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        const review1 = page.getByRole("region", { name: "Review device action" });
        await deviceOffer(capture, "the device review, open");
        await capture.press("back");
        await page.getByRole("region", { name: "Run history" }).waitFor();
        await page.waitForTimeout(800);
        await shot("the run left: its review is gone");
        await page.getByRole("region", { name: "Run history" }).getByRole("button").first().click();
        await review1.or(page.getByRole("region", { name: "Run details" })).first().waitFor();
        await page.waitForTimeout(12_000);
        await shot("opened again: what the run shows");
      },
    },
    {
      id: "automations-states",
      title: "Automations loading, with an issue, an odd schedule, a turn-on review",
      stories: [
        'spec/app/workflows/automations.md, "Story: See my automations"',
        'spec/app/workflows/automations.md, "Story: Act on an automation"',
        'spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"',
      ],
      world(world) {
        world.workflows.tasks.push({
          taskId: "pay-invoice", kind: "personal-assistant.reminder", ownerVisible: true, promptInstructions: "Pay the plumber’s invoice",
          state: { status: "failed" }, trigger: { kind: "once", atIso: "2026-11-20T10:00:00.000Z" }, metadata: {},
        });
        world.workflows.prompts.set("inbox-sweep", {
          id: "inbox-sweep", displayName: "Inbox sweep", instructions: "Sweep the inbox for anything urgent.", enabled: true, revision: 1,
          triggerType: "cron", cronExpression: "*/15 9-17 * * 1-5", timezone: "UTC",
        });
      },
      async run(capture) {
        const { page, shot } = capture;
        const first = gate();
        let failingTasks = false;
        await page.route((url) => url.pathname === "/agent/api/triggers", async (route) => {
          await first.held;
          return route.fallback();
        });
        await agent(page, "GET", /^\/api\/scheduled-tasks$/, () => (failingTasks ? { status: 503, json: {} } : undefined));
        await capture.open("Workflows");
        await page.getByRole("button", { name: "Filter workflows" }).waitFor();
        await shot("the list loading");
        first.open();
        await row(page, "Pay the plumber").waitFor();
        await page.mouse.wheel(0, 600);
        await shot("a reminder that failed: an issue");
        await page.mouse.wheel(0, -600);
        await openRow(capture, "Inbox sweep");
        await actions(page, "More automation actions").click();
        await page.getByRole("button", { name: "Edit prompt" }).click();
        await shot("a saved schedule the editor cannot express");
        await page.getByRole("button", { name: "Cancel", exact: true }).click();
        await capture.press("back");
        await openRow(capture, "Document review");
        await page.getByRole("switch", { name: "Turn Document review on or off" }).click();
        await shot("turning on reviewed: the prompt named");
        let sent = 0;
        page.on("request", (request) => {
          if (request.method() !== "GET" && request.url().includes("/agent/api/triggers")) sent += 1;
        });
        await page.getByRole("button", { name: "Cancel", exact: true }).click();
        await page.waitForTimeout(1500);
        await shot(`the review cancelled: still Paused, ${String(sent)} changes sent to the agent`);
        await capture.press("back");
        await row(page, "Document review").waitFor();
        await shot("the list after the cancelled review: the row unchanged");
        failingTasks = true;
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("button", { name: "Refresh list" }).click();
        await page.getByText("Scheduled items could not refresh").waitFor();
        await openRow(capture, "Desk check");
        await shot("the list only partly read: Desk check's changes held");
      },
    },
    {
      id: "automations-removed-unread",
      title: "Removed workflows that cannot be read hold every automation's changes",
      stories: ['spec/app/workflows/automations.md, "Story: See my automations"', 'spec/app/workflows/automations.md, "Story: Act on an automation"'],
      async run(capture) {
        const { page, shot } = capture;
        await unavailable(page, "GET", /^\/api\/workflow\/removed-workflows$/);
        await workflowsList(capture);
        await row(page, "Desk check").waitFor();
        await page.waitForTimeout(1500);
        await shot("the list says nothing is unread");
        await openRow(capture, "Desk check");
        await page.waitForTimeout(2500);
        await shot("Desk check's changes held, nothing saying why");
        await backToList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.waitForTimeout(1500);
        await shot("Add to Workflows: no Automation offered");
        await backToList(capture);
        await filter(page, "All types", "Removed");
        await page.waitForTimeout(500);
        await shot("only under Removed does it say what could not be read");
      },
    },
    {
      id: "automations-empty",
      title: "No automations",
      stories: ['spec/app/workflows/automations.md, "Story: See my automations"'],
      world(world) {
        world.workflows.prompts.clear();
        world.workflows.tasks.length = 0;
      },
      async run(capture) {
        const { page, shot } = capture;
        await agent(page, "GET", /^\/api\/workflow\/(workflows|removed-workflows)$/, () => ({ json: { workflows: [] } }));
        await workflowsList(capture);
        await page.getByText("No workflows yet").waitFor();
        await shot("no automations and no workflows: the list is empty");
        await filter(page, "Prompts", "All");
        await page.getByText("No matches").waitFor();
        await shot("no automations under Prompts: No matches");
      },
    },
    {
      id: "builder-phone",
      title: "Steps from the phone: notes, calendars, notes saved, notices, speech",
      stories: [
        'spec/app/workflows/builder.md, "Story: Write a workflow step by step"',
        'spec/app/workflows/steps.md, "Story: Describe a step"',
      ],
      world(world) {
        void workflowNoteOffer(world.workflows, world.notes.owner).then((offer) => {
          world.telephony.textReview = offer;
        });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await capture.onPhone((world) => {
          world.calendar.granted = false;
          world.calendar.denies = true;
        });
        await offering(page);
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Evening plants");
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("first steps offered: text, notes, calendar, and no Reminders");
        await page.getByRole("option", { name: "Selected notes", exact: true }).click();
        await page.getByRole("button", { name: "Show notes" }).click();
        await page.getByRole("checkbox").or(page.getByText("No saved notes")).first().waitFor();
        await shot("the phone's notes to choose from");
        const note = page.getByRole("checkbox").first();
        if (await note.isVisible()) await note.click();
        await page.getByRole("button", { name: "Add step" }).click();
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("every step offered after a read");
        await page.getByRole("option", { name: "Calendar", exact: true }).click();
        await page.getByRole("button", { name: "Allow calendar access" }).click();
        await page.getByRole("button", { name: "Open Android permissions" }).waitFor();
        await shot("calendar access refused: sent to Android permissions");
        await step(page, "Save a note", "Plants watered");
        await step(page, "Notify me", "Water the plants tonight");
        await step(page, "Read aloud");
        await page.getByRole("list", { name: "Workflow steps" }).scrollIntoViewIfNeeded();
        await shot("notes, a saved note, a notice and speech");
      },
    },
    {
      id: "builder-limit",
      title: "A workflow at the agent's limit of thirty-two steps",
      stories: ['spec/app/workflows/builder.md, "Story: Write a workflow step by step"', 'spec/app/workflows/steps.md, "Story: Describe a step"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Thirty-two steps");
        await step(page, "Supplied text", "Today.");
        await step(page, "Compose text");
        const steps = page.getByRole("list", { name: "Workflow steps" }).getByRole("listitem");
        const add = page.getByRole("button", { name: "Add step" });
        while ((await steps.count()) < 32) {
          const before = await steps.count();
          await add.click();
          await steps.nth(before).waitFor();
        }
        await page.mouse.wheel(0, 6000);
        await shot("thirty-two steps: the agent's limit");
        if ((await add.count()) > 0 && (await add.isEnabled())) {
          await add.click();
          await page.waitForTimeout(1000);
        }
        await shot("a thirty-third step refused");
      },
    },
    {
      id: "builder-refused-resend",
      title: "A save refused, one sent again, and one through a restart",
      stories: [
        'spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"',
        'spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart"',
        'spec/app/workflows/request.md, "Story: Ask the agent once"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        let mode: "refuse" | "lose" | "pass" = "refuse";
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/workflows", (route) =>
          route.request().method() !== "POST" || mode === "pass" ? route.fallback() : mode === "refuse" ? route.fulfill({ status: 409, json: {} }) : route.abort("connectionreset"));
        const save = async () => {
          await page.getByRole("button", { name: "Review workflow" }).click();
          await page.getByRole("button", { name: "Save workflow" }).click();
        };
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Evening wind-down");
        await step(page, "Supplied text", "Dim the lights.");
        await save();
        await page.getByText("Your agent didn’t save this workflow.").waitFor();
        await shot("the save refused");
        mode = "lose";
        await save();
        await page.getByRole("button", { name: "Check save" }).click();
        await page.getByRole("button", { name: "Review the same save" }).waitFor();
        await shot("not found: the same save offered again");
        await page.getByRole("button", { name: "Review the same save" }).click();
        await page.getByRole("button", { name: "Send again" }).waitFor();
        await shot("Send again: the same save");
        mode = "pass";
        await page.getByRole("button", { name: "Send again" }).click();
        await page.getByLabel("Name", { exact: true }).waitFor({ state: "detached" });
        await shot("sent again: saved once");
        mode = "lose";
        await page.getByRole("button", { name: /^Steps/ }).click();
        await page.getByLabel("Name", { exact: true }).fill("Morning stretch");
        await step(page, "Supplied text", "Stretch for five minutes.");
        await save();
        await page.getByText("The agent didn’t confirm the save.").waitFor();
        await restarted(capture);
        await builder(page).catch(() => undefined);
        await page.getByLabel("Name", { exact: true }).waitFor();
        await page.waitForTimeout(2000);
        await shot("after a restart: the draft back, no unconfirmed save shown");
      },
    },
    {
      id: "generate-held",
      title: "Drafting in flight, cancelled, and a draft the agent refused (its 502, plugin-workflows workflows.vibe:363)",
      stories: [
        'spec/app/workflows/generate.md, "Story: Have the agent draft a workflow"',
        'spec/app/workflows/generate.md, "Story: Close the prompt"',
        'spec/app/workflows/builder.md, "Story: Use a draft the agent wrote"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const late = gate();
        let holding = true;
        await offering(page);
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/generate", async (route) => {
          if (!holding) return route.fulfill({ status: 502, json: { error: "Generated workflow used an unavailable operation" } });
          await late.held;
          return route.fulfill({ json: generated().json });
        });
        const describe = async () => {
          await page.getByRole("button", { name: "Describe to Alpha" }).click();
          await page.getByRole("dialog").getByRole("textbox").fill("Summarise my calendar and open reminders each day.");
          await page.getByRole("button", { name: "Draft workflow" }).click();
        };
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Daily digest");
        await step(page, "Supplied text", "Today.");
        await describe();
        await page.getByRole("status", { name: "Drafting workflow" }).or(page.getByLabel("Drafting workflow")).first().waitFor();
        await shot("drafting: the agent is asked");
        await page.keyboard.press("Escape");
        await page.getByRole("dialog").waitFor({ state: "detached" });
        await shot("cancelled while drafting");
        late.open();
        await page.waitForTimeout(1500);
        await shot("the late draft did not land");
        holding = false;
        await describe();
        await page.getByText("The agent couldn’t draft that workflow.").waitFor();
        await shot("the agent's model wrote a step it does not offer: the agent refused the draft, nothing to use");
        await page.keyboard.press("Escape");
        await page.getByRole("dialog").waitFor({ state: "detached" });
        await shot("my own steps as they were");
      },
    },
    {
      id: "open-newer",
      title: "Opening, and a newer version arriving while a change waits",
      stories: [
        'spec/app/workflows/index.md, "Story: Open a workflow"',
        'spec/app/workflows/index.md, "Story: Change a workflow"',
      ],
      world(world) {
        world.workflows.created.push({ ...second });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        const opening = gate();
        let lose = false;
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}`, async (route) => { await opening.held; return route.fallback(); });
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/lifecycle`, (route) => (lose ? route.abort("connectionreset") : route.fallback()));
        await agent(page, "GET", /\/lifecycle-mutations\/[^/]+$/, (_body, path) => ({ json: { mutationId: lastSegment(path), receipt: null } }));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.waitForTimeout(600);
        await shot("opening: the agent has not answered yet, nothing can be changed or run");
        opening.open();
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await removing(page, false);
        await shot("a removal under review");
        movedOn(world, 7);
        await review(page).getByRole("button", { name: "Remove" }).click();
        await page.getByText("Your agent didn’t apply the change.").waitFor();
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("a newer version had arrived: not applied, the review gone");
        await removing(page, false);
        await capture.press("home");
        await workflowsList(capture);
        await openRow(capture, "Water the plants");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("another workflow selected: the first one's review is closed");
        await capture.press("back");
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("back on the first: no review open");
        lose = true;
        await removing(page);
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        await capture.press("back");
        await openRow(capture, "Water the plants");
        await page.waitForTimeout(1500);
        await shot("another workflow while Monthly statement's change is kept");
        await capture.press("back");
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Check change" }).click();
        await page.getByRole("button", { name: "Review the same change" }).waitFor();
        movedOn(world, 8);
        await capture.press("back");
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Review the same change" }).waitFor({ state: "detached" });
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("a newer version withdrew the change offered for the old one");
        await removing(page);
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        movedOn(world, 9);
        await page.getByRole("button", { name: "Check change" }).click();
        await page.getByText("Your agent didn’t apply the change.").waitFor();
        await shot("checked: the workflow moved on, so it can never apply");
      },
    },
    {
      id: "change-restart",
      title: "A change on its way through a restart, and the next one",
      stories: ['spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const lost = gate();
        let asked = 0;
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/lifecycle`, async (route) => {
          asked += 1;
          await lost.held;
          return route.abort("connectionreset");
        });
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await removing(page, false);
        await restarted(capture);
        await shot("restarted with a removal under review: the list");
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("the review is forgotten");
        await removing(page);
        await page.getByText("Waiting for your agent…").waitFor();
        await shot("a removal on its way: Waiting for your agent");
        await restarted(capture);
        await openRow(capture, "Monthly statement");
        await page.waitForTimeout(2500);
        await shot("restarted with it on its way: no change shown, Remove offered afresh");
        await actions(page).click();
        await shot("its actions: every change offered as if none were on its way");
        await page.getByRole("button", { name: "Remove workflow" }).click();
        const before = asked;
        await review(page).getByRole("button", { name: "Remove" }).click();
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        await shot(asked === before ? "confirmed again: didn't confirm, though nothing was sent" : "confirmed again: the agent asked twice");
        lost.open();
        world.workflows.stage = "Done";
      },
    },
    {
      id: "owner-workflow",
      title: "Another owner signs in on a workflow with a change on its way",
      stories: [
        'spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart"',
        'spec/app/workflows/list.md, "Story: Keep the list to its owner"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/lifecycle`, (route) => route.abort("connectionreset"));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await removing(page);
        await page.getByText("Your agent didn’t confirm the change.").waitFor();
        await shot("my workflow, with a change the agent did not confirm");
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await shot("Sam signed in: my workflow closed, only Sam's rows");
        await openRow(capture, "Sam’s garden plan");
        await page.waitForTimeout(1500);
        await shot("Sam's workflow: no change of mine");
        await back();
        await glance(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await shot("signed in again: my change was let go, the workflow can be changed");
      },
    },
    {
      id: "owner-list",
      title: "Another owner sees only their own routines",
      stories: ['spec/app/workflows/list.md, "Story: Keep the list to its owner"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await filter(page, "Prompts", "Active");
        await shot("my list, filtered to the prompts that are active");
        const late = gate();
        let holding = true;
        await page.route((url) => url.pathname === "/agent/api/triggers", async (route) => {
          if (!holding) return route.fallback();
          const response = await route.fetch();
          await late.held;
          return route.fulfill({ response }).catch(() => undefined);
        });
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("button", { name: "Refresh list" }).click();
        await page.waitForTimeout(800);
        await shot("my list being read again, its answer late");
        holding = false;
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await shot("Sam signed in: only Sam's rows, under all workflows");
        late.open();
        await page.waitForTimeout(2000);
        await shot("my late answer came and was refused");
        await back();
        await glance(capture);
        await row(page, "Desk check").waitFor();
        await shot("signed in again: my rows, the filters afresh");
      },
    },
    {
      id: "list-kinds",
      title: "The list narrowed by each kind and standing, and Add to Workflows from it",
      stories: ['spec/app/workflows/list.md, "Story: Find a workflow"'],
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        for (const [type, status] of [["Workflows", "All"], ["Reminders", "All"], ["Schedules", "All"], ["All types", "Active"], ["All types", "Inactive"], ["Prompts", "Removed"]] as const) {
          await filter(page, type, status);
          await page.waitForTimeout(400);
          await shot(`${type}, ${status}`);
        }
        await filter(page, "All types", "Inactive");
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: /^Automation/ }).waitFor();
        await shot("Add to Workflows from the narrowed list");
        await capture.press("back");
        await page.getByRole("button", { name: "Filter workflows" }).waitFor();
        await shot("back on the same filters");
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("radio", { name: "Reminders", exact: true }).click();
        await capture.press("back");
        await page.waitForTimeout(500);
        await shot("Back closed the filter sheet: the list as it was");
      },
    },
    {
      id: "digest-notice",
      title: "A digest notice opens the exact saved result",
      stories: ['spec/app/workflows/list.md, "Story: Find a workflow"'],
      world(world) {
        world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [] };
      },
      phone(world) {
        const at = (hours: number) => new Date(Date.now() - hours * 3_600_000).toISOString();
        const digest = (cursor: number, output: string, hours: number) => ({ cursor, runId: `run-${String(cursor)}`, workflowId: "workflow", workflowVersionId: "version", templateVersion: "template",
          scheduledAt: at(hours), startedAt: at(hours), completedAt: at(hours), source: {}, status: "finished", output, error: null });
        (world.workflows as unknown as { nativeDigests: unknown }).nativeDigests = {
          snapshot: { rows: [digest(1, "Good morning. Today: the 1:1 with Maya at 10:00 and the design review at 3:00 PM.", 30), digest(2, "Good evening. Tomorrow starts with standup at 9:30.", 6)], backgroundEnabled: true, noticesAllowed: true, lease: "native-digest-lease", support: "nativeScheduled" },
          incoming: undefined,
          manualLeases: [],
        };
      },
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await capture.onPhone(() => {
          const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
          const ask = native.nativePromise.bind(native);
          const pending = { token: "digest-tap", mode: "open", runId: "run-1", workflowId: "workflow", workflowVersionId: "version", cursor: 1 };
          let settled = false;
          native.nativePromise = (plugin, method, options) => {
            if (plugin !== "AlphaHostedDigestDelivery") return ask(plugin, method, options);
            if (method === "peekNotice") return Promise.resolve({ notice: settled ? null : pending });
            if (method === "settleNotice") {
              settled = true;
              return Promise.resolve();
            }
            return ask(plugin, method, options);
          };
        });
        await page.getByRole("button", { name: "Filter workflows" }).click();
        await page.getByRole("radio", { name: "Reminders", exact: true }).click();
        await shot("a digest notice tapped while the filter sheet is open: the sheet keeps its place");
        await page.getByRole("button", { name: "Close filters" }).click();
        await page.getByText("Good morning. Today", { exact: false }).first().waitFor();
        await shot("the sheet closed: the exact result the notice named");
        await capture.press("back");
        await page.waitForTimeout(1200);
        await shot("Back keeps the digest history in view");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back again: the list");
      },
    },
    {
      id: "history-more-failed",
      title: "A further page of history that could not be read, asked for again",
      stories: ['spec/app/workflows/sheet.md, "Story: See a workflow\'s history"'],
      async run(capture) {
        const { page, shot } = capture;
        let failing = false;
        const first = gate();
        await serveRuns(page, history);
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/executions`, async (route) => { await first.held; return route.fallback(); });
        await agent(page, "GET", /^\/api\/auth\/me$/, () => (failing ? { status: 503, json: {} } : undefined));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.waitForTimeout(800);
        await shot("the history being read");
        first.open();
        await page.getByRole("region", { name: "Run history" }).getByRole("listitem").first().waitFor();
        await page.getByRole("button", { name: "More history" }).scrollIntoViewIfNeeded();
        await shot("the first page of twenty runs, More history offered");
        failing = true;
        await page.getByRole("button", { name: "More history" }).click();
        await page.getByText("Run history couldn’t be read.").waitFor();
        await page.waitForTimeout(800);
        await shot("the further page could not be read");
        await page.getByText("Run history couldn’t be read.").scrollIntoViewIfNeeded();
        await shot("what is said at the top of the history");
        failing = false;
        const again = page.getByRole("button", { name: "More history" });
        await shot((await again.isVisible()) ? "More history offered again" : "only Retry offered, which reads from the start");
        if (await again.isVisible()) await again.click();
        else await page.getByRole("button", { name: "Retry" }).click();
        await page.waitForTimeout(1500);
        await page.mouse.wheel(0, 6000);
        await shot("asked for again: the older runs");
      },
    },
    {
      id: "stop-states",
      title: "A stop on its way, lost, taken, and one that ends a waiting approval",
      stories: ['spec/app/workflows/runs.md, "Story: Stop a run"'],
      world(world) {
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        const held = gate();
        let mode: "hold" | "take" = "hold";
        const cancelled = { id: `${statement}-r1`, workflowId: statement, workflowVersionId: `${statement}-v3`, status: "cancelled", startedAt: "2026-11-24T07:00:00.000Z", stoppedAt: "2026-11-24T07:01:30.000Z", finished: true, output: "", events: [] };
        let stopped = false;
        await unexpired(page);
        await page.route((url) => url.pathname.endsWith(`/executions/${statement}-r1/cancel`), async (route) => {
          if (mode === "hold") {
            await held.held;
            return route.abort("connectionreset");
          }
          return route.fulfill({ json: { execution: { ...cancelled, status: "running", finished: false, stoppedAt: undefined } } });
        });
        await agent(page, "GET", /\/executions\/monthly-statement-r1$/, () => (stopped ? { json: { execution: cancelled } } : undefined));
        await agent(page, "GET", /\/executions\/monthly-statement-r1\/approvals$/, () => (stopped ? { json: { ...approvalsOf(`${statement}-r1`), cancellationRequested: true } } : undefined));
        await agent(page, "GET", /\/workflows\/monthly-statement\/executions$/, () => (stopped ? { json: { executions: [cancelled] } } : undefined));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("the run waits for an approval");
        await capture.press("back");
        await shot("a run that can be stopped, its approval waiting");
        await page.getByRole("button", { name: "Stop run" }).click();
        await page.waitForTimeout(800);
        await shot("the stop awaits its answer: Stop not offered meanwhile");
        held.open();
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await shot("the stop was lost: Stop offered again, nothing said");
        mode = "take";
        await page.getByRole("button", { name: "Stop run" }).click();
        await page.waitForTimeout(1500);
        await shot("the stop taken, the run still going: nothing says it was taken");
        stopped = true;
        world.workflows.stage = "Done";
        await page.getByRole("button", { name: "Stopped execution" }).waitFor({ timeout: 30_000 });
        await shot("the run stopped");
        await page.getByRole("button", { name: "Stopped execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("its sheet: no approval waits any more");
        await capture.press("back");
        await capture.press("back");
        await shot("the list after the stop");
      },
    },
    {
      id: "run-restart",
      title: "A Run now on its way through a restart, and the next one",
      stories: ['spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        const lost = gate();
        let asked = 0;
        await page.route((url) => url.pathname === `/agent/api/workflow/workflows/${statement}/run`, async (route) => {
          asked += 1;
          await lost.held;
          return route.abort("connectionreset");
        });
        const runNow = async () => {
          await page.getByRole("button", { name: "Run now" }).click();
          await page.getByRole("button", { name: "Confirm run" }).click();
        };
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await runNow();
        await page.getByText("Waiting for the agent to start the run…").waitFor();
        await shot("a Run now on its way");
        await restarted(capture);
        await openRow(capture, "Monthly statement");
        await page.waitForTimeout(2500);
        await shot("restarted with it on its way: no Run now kept, Run now offered afresh");
        const before = asked;
        await runNow();
        await page.getByText("Your agent didn’t confirm whether it started the run.").waitFor();
        await shot(asked === before ? "Run now again: didn't confirm, though nothing was sent" : "Run now again: the agent asked twice");
        lost.open();
      },
    },
    {
      id: "stop-restart",
      title: "A stop on its way through a restart",
      stories: ['spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart"', 'spec/app/workflows/runs.md, "Story: Stop a run"'],
      world(world) {
        world.workflows.stage = "Running";
      },
      async run(capture) {
        const { page, shot } = capture;
        const lost = gate();
        let asked = 0;
        await page.route((url) => url.pathname.endsWith(`/executions/${statement}-r1/cancel`), async (route) => {
          asked += 1;
          await lost.held;
          return route.abort("connectionreset");
        });
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("button", { name: "Stop run" }).click();
        await page.getByRole("button", { name: "Stop run" }).waitFor({ state: "detached" });
        await page.waitForTimeout(800);
        await shot("a stop on its way: Stop not offered meanwhile");
        await restarted(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await page.waitForTimeout(1500);
        await shot(`restarted with the stop unanswered: unknown, asked ${String(asked)} time, Stop offered again`);
        await page.getByRole("button", { name: "Running execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("the run's sheet says nothing of the stop");
        lost.open();
      },
    },
    {
      id: "owner-run",
      title: "Another owner signs in while my run is going",
      stories: [
        'spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart"',
        'spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner"',
      ],
      world(world) {
        world.workflows.stage = "Running";
      },
      async run(capture) {
        const { page, shot } = capture;
        let stops = 0;
        await page.route((url) => url.pathname.endsWith(`/executions/${statement}-r1/cancel`), (route) => {
          stops += 1;
          return route.fallback();
        });
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Run now" }).click();
        await page.getByRole("button", { name: "Confirm run" }).click();
        await page.getByRole("button", { name: "Running execution" }).click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await shot("my running run's sheet");
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await shot("Sam signed in: my run closed, nothing of mine shown");
        await openRow(capture, "Sam’s garden plan");
        await page.waitForTimeout(1500);
        await shot("Sam's workflow: no run, no history of mine");
        await back();
        await glance(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Stop run" }).waitFor();
        await shot(stops === 0 ? "signed in again: my run still going, its stop never reached the agent" : "signed in again: the agent was asked to stop my run");
      },
    },
    {
      id: "owner-sheet",
      title: "Another owner signs in while a run of mine is open",
      stories: ['spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner"'],
      phone(world) {
        world.voice.holdPagePlayback = true;
        world.voice.playbackHold = () => new Promise(() => undefined);
      },
      async run(capture) {
        const { page, shot } = capture;
        await serveRuns(page, history);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("region", { name: "Run history" }).getByRole("listitem").first().getByRole("button").click();
        await page.getByRole("region", { name: "Run details" }).waitFor();
        await page.getByRole("button", { name: "Read aloud" }).click();
        await page.getByRole("button", { name: "Stop reading" }).waitFor();
        await shot("my run open and read aloud");
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await shot("Sam signed in: the run closed and silenced, its history forgotten");
        await openRow(capture, "Sam’s garden plan");
        await page.waitForTimeout(1500);
        await shot("Sam's own workflow, no history of mine");
        await back();
        await glance(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("region", { name: "Run history" }).waitFor();
        await shot("signed in again: my history, read afresh, no run open");
      },
    },
    {
      id: "builder-sources",
      title: "Choosing notes and calendars from what the phone holds",
      stories: [
        'spec/app/workflows/builder.md, "Story: Write a workflow step by step"',
        'spec/app/workflows/steps.md, "Story: Describe a step"',
      ],
      world: offersDevice,
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await capture.onPhone((world) => { world.calendar.granted = true; });
        await offering(page);
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Morning read");
        await choose(page, "Selected notes");
        await page.getByRole("button", { name: "Show notes" }).click();
        await page.getByRole("checkbox", { name: "Enclave launch" }).click();
        await page.getByRole("checkbox", { name: "Groceries" }).click();
        await shot("two notes chosen");
        await page.getByRole("button", { name: "Add step" }).click();
        await page.getByRole("listitem").filter({ hasText: "Selected notes" }).waitFor();
        await shot("the step: it names no note");
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("the steps offered: no Reminders on this phone");
        await page.getByRole("option", { name: "Calendar", exact: true }).click();
        await page.getByRole("button", { name: "Allow calendar access" }).click();
        await page.getByRole("button", { name: "Show calendars" }).click();
        await page.getByText("Sources couldn’t be read.").waitFor();
        await shot("the phone's calendars could not be read");
        await capture.onPhone(calendarsListed, ["Home", "Work", "Family birthdays and school terms"]);
        await page.getByRole("button", { name: "Show calendars" }).click();
        await page.getByRole("checkbox", { name: "Work" }).click();
        await shot("calendars to choose from, one chosen, with dates to set");
        const day = (off: number) => new Date(Date.now() + off * 86_400_000).toISOString().slice(0, 10);
        await page.getByLabel("From", { exact: true }).fill(day(1));
        await page.getByLabel("Until", { exact: true }).fill(day(12));
        await page.getByRole("button", { name: "Add step" }).click();
        await page.getByText("Choose available calendars and a range of up to seven days.").waitFor();
        await shot("a range of eleven days refused");
        await page.getByLabel("Until", { exact: true }).fill(day(4));
        await shot("a range of three days");
        await page.getByRole("button", { name: "Add step" }).click();
        await page.getByRole("listitem").filter({ hasText: "Calendar" }).waitFor();
        await page.getByLabel("Name", { exact: true }).scrollIntoViewIfNeeded();
        await shot("the calendar step: it names no calendar or day");
      },
    },
    {
      id: "builder-listing",
      title: "The phone's notes and calendars being listed, calendar access asked for and given, and sixteen notes chosen",
      stories: ['spec/app/workflows/builder.md, "Story: Write a workflow step by step"', 'spec/app/workflows/steps.md, "Story: Describe a step"'],
      world(world) {
        offersDevice(world);
        const [first] = world.notes.notes;
        if (first === undefined) throw new Error("the agent keeps no note to copy");
        world.notes.notes = Array.from({ length: 18 }, (_, at) => ({ ...first, id: `trip-${String(at + 1)}`, title: `Trip note ${String(at + 1)}` }));
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const held = gate();
        await offering(page);
        await onPhone((world) => {
          world.calendar.granted = false;
          world.calendar.denies = false;
        });
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Trip plan");
        await choose(page, "Selected notes");
        await page.route((url) => url.pathname.startsWith("/agent/api/notes"), async (route) => {
          await held.held;
          return route.fallback();
        });
        await page.getByRole("button", { name: "Show notes" }).click();
        await page.getByLabel("Reading sources").waitFor();
        await shot("the notes being listed: a spinner, Show notes off");
        held.open();
        const note = (at: number) => page.getByRole("checkbox", { name: `Trip note ${String(at)}`, exact: true });
        await note(1).waitFor();
        for (let at = 1; at <= 16; at += 1) await note(at).click();
        await note(17).scrollIntoViewIfNeeded();
        if (await note(17).isEnabled()) throw new Error("a seventeenth note can be chosen");
        await shot("sixteen notes chosen: the seventeenth's checkbox is off");
        await choose(page, "Calendar");
        await page.getByRole("button", { name: "Allow calendar access" }).waitFor();
        await shot("calendar access not asked for yet: Allow calendar access");
        await onPhone((world) => { world.calendar.granted = true; });
        await page.getByRole("button", { name: "Allow calendar access" }).click();
        await page.getByRole("button", { name: "Show calendars" }).waitFor();
        await shot("Android gave access: Show calendars");
        await onPhone(calendarsListed, ["Home", "Work"]);
        await onPhone(() => {
          const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
          const ask = native.nativePromise.bind(native);
          native.nativePromise = (plugin, method, options) => plugin === "ElizaCalendar" && method === "workflowCalendars"
            ? new Promise((resolve) => { (globalThis as { alphaCalendarsListed?: () => void }).alphaCalendarsListed = () => { resolve(ask(plugin, method, options)); }; })
            : ask(plugin, method, options);
        });
        await page.getByRole("button", { name: "Show calendars" }).click();
        await page.getByLabel("Reading sources").waitFor();
        await shot("the calendars being listed: a spinner, Show calendars off");
        await onPhone(() => { (globalThis as { alphaCalendarsListed?: () => void }).alphaCalendarsListed?.(); });
        await page.getByRole("checkbox", { name: "Work" }).waitFor();
        await shot("the calendars listed");
      },
    },
    {
      id: "builder-none",
      title: "No notes and no calendars on the phone to choose from",
      stories: ['spec/app/workflows/builder.md, "Story: Write a workflow step by step"'],
      world(world) {
        offersDevice(world);
        world.notes.notes = [];
      },
      phone(world) {
        world.calendar.granted = true;
        world.notes.notes = [];
      },
      async run(capture) {
        const { page, shot } = capture;
        await offering(page);
        await workflowsList(capture);
        await builder(page);
        await choose(page, "Selected notes");
        await page.getByRole("button", { name: "Show notes" }).click();
        await page.getByText("No saved notes").waitFor();
        await shot("no saved notes");
        await capture.onPhone(calendarsListed, []);
        await choose(page, "Calendar");
        await page.getByRole("button", { name: "Allow calendar access" }).click();
        await page.getByRole("button", { name: "Show calendars" }).click();
        await page.getByText("No calendars found").waitFor();
        await shot("no calendars found");
      },
    },
    {
      id: "builder-steps",
      title: "Every kind of step described, with its limits",
      stories: [
        'spec/app/workflows/steps.md, "Story: Describe a step"',
        'spec/app/workflows/builder.md, "Story: Write a workflow step by step"',
        'spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"',
      ],
      world: offersDevice,
      async run(capture) {
        const { page, shot } = capture;
        await offering(page);
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("A name that runs on and on until it meets the eighty characters a name may have, and stops");
        await shot("a supplied text with nothing written: Add step not offered, the name held to eighty characters");
        await page.getByRole("textbox").last().fill("Water the plants by the window. ".repeat(140));
        await page.waitForTimeout(400);
        await shot("a supplied text held to four thousand characters");
        await page.getByRole("button", { name: "Add step" }).click();
        await page.getByRole("listitem").filter({ hasText: "Supplied text" }).waitFor();
        const texts: readonly (readonly [string, string | undefined, string])[] = [
          ["Check for text", "fern", "a check: the text to match"], ["Draft with Alpha", "Write three short lines a tired person can read.", "a draft by Alpha: its instructions"],
          ["Save a note", "Plants this week", "a note to save: its title"], ["Notify me", "Water the plants tonight", "a notice: its title"], ["Read aloud", undefined, "words read aloud"],
        ];
        for (const [operation, text, label] of texts) {
          await choose(page, operation);
          if (text !== undefined) await page.getByRole("textbox").last().fill(text);
          await shot(label);
          await page.getByRole("button", { name: "Add step" }).click();
          await page.getByRole("list", { name: "Workflow steps" }).getByRole("listitem").filter({ hasText: operation }).first().waitFor();
        }
        await choose(page, "Compose text");
        await page.getByLabel("Prefix").fill("Today: ");
        await page.getByLabel("Suffix").fill(" That is all.");
        await page.getByRole("combobox", { name: "Input from" }).click();
        await shot("a composed text: which earlier step it reads");
        await page.getByRole("option", { name: "Step 1" }).click();
        await shot("a composed text: prefix and suffix");
        await page.getByRole("button", { name: "Add step" }).click();
        await page.getByRole("list", { name: "Workflow steps" }).getByRole("listitem").filter({ hasText: "Compose text" }).waitFor();
        await page.getByLabel("Name", { exact: true }).scrollIntoViewIfNeeded();
        await shot("every step: only its kind is said, not what it reads, writes or tells");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).waitFor();
        await shot("the save reviewed: none of the steps is shown");
      },
    },
    {
      id: "builder-offer",
      title: "What the agent offers being read, and failing",
      stories: ['spec/app/workflows/builder.md, "Story: Write a workflow step by step"', 'spec/app/workflows/steps.md, "Story: Describe a step"'],
      async run(capture) {
        const { page, shot } = capture;
        const first = gate();
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/catalog", async (route) => {
          await first.held;
          return route.fulfill({ status: 503, json: {} });
        });
        await workflowsList(capture);
        await builder(page);
        await shot("what the agent offers is being read");
        first.open();
        await page.getByText("The agent’s workflow options couldn’t be read.").waitFor();
        await shot("what the agent offers could not be read");
      },
    },
    {
      id: "builder-little",
      title: "An agent with no text model and no phone to drive: only supplied text, a check and a composed text",
      stories: ['spec/app/workflows/builder.md, "Story: Write a workflow step by step"', 'spec/app/workflows/steps.md, "Story: Describe a step"'],
      async run(capture) {
        const { page, shot } = capture;
        await agent(page, "GET", /^\/api\/workflow\/phone\/catalog$/, () => ({ json: littleOffer }));
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Plant reminder");
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("the first step offered: supplied text alone");
        await page.keyboard.press("Escape");
        await step(page, "Supplied text", "Water the plants tonight");
        await page.getByRole("listitem").filter({ hasText: "Supplied text" }).waitFor();
        await page.getByRole("combobox", { name: "Step" }).click();
        await shot("after a read: a check and a composed text, nothing drafted, saved, notified or spoken");
        await page.keyboard.press("Escape");
        await page.getByLabel("Name", { exact: true }).scrollIntoViewIfNeeded();
        await shot("no Describe to Alpha, and the schedules the agent keeps");
      },
    },
    {
      id: "builder-storage",
      title: "A draft that cannot be kept, and one another window saved",
      stories: ['spec/app/workflows/builder.md, "Story: Keep the draft on the phone"'],
      async run(capture) {
        const { page, shot } = capture;
        const elsewhere = async (name: string) => {
          await page.evaluate((written) => {
            const key = Object.keys(localStorage).find((one) => one.startsWith("alpha/workflows/draft/") && !one.endsWith("/submit")) ?? "";
            const draft = JSON.parse(localStorage.getItem(key) ?? "{}") as { held?: number };
            localStorage.setItem(key, JSON.stringify({ ...draft, name: written, held: (draft.held ?? 0) + 1 }));
          }, name);
          await page.waitForTimeout(500);
        };
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Sunday reset");
        await page.waitForTimeout(800);
        const freed = await storageFull(page, "alpha/workflows/draft/");
        await step(page, "Supplied text", "Plan the week ahead.");
        await page.getByRole("button", { name: "Retry keeping draft" }).waitFor();
        await shot("the draft cannot be kept: Retry keeping draft, no words saying so");
        await freed();
        await page.getByRole("button", { name: "Retry keeping draft" }).click();
        await page.getByRole("button", { name: "Review workflow" }).waitFor();
        await shot("kept after Retry");
        await elsewhere("Sunday reset, from the other window");
        await page.getByLabel("Name", { exact: true }).fill("Sunday reset at home");
        await page.getByText("Another window saved a newer copy of this draft.").waitFor();
        await shot("another window saved it: Keep mine or Take saved");
        await page.getByRole("button", { name: "Keep mine" }).click();
        await page.getByRole("button", { name: "Keep mine" }).waitFor({ state: "detached" });
        await page.waitForTimeout(1500);
        await shot("mine kept");
        await elsewhere("The other window's second name");
        await page.getByLabel("Name", { exact: true }).fill("Sunday reset once more");
        await page.getByRole("button", { name: "Take saved" }).click();
        await page.waitForTimeout(1200);
        await shot("the saved one taken");
      },
    },
    {
      id: "builder-saving",
      title: "A save on its way, listed once, and a saved workflow that cannot be edited",
      stories: ['spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"'],
      async run(capture) {
        const { page, shot } = capture;
        const held = gate();
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/workflows", async (route) => {
          if (route.request().method() === "POST") await held.held;
          return route.fallback();
        });
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Evening wind-down");
        await step(page, "Supplied text", "Dim the lights.");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).click();
        await page.getByLabel("Saving workflow").waitFor();
        await shot("the save on its way: the draft locked");
        held.open();
        await page.getByLabel("Name", { exact: true }).waitFor({ state: "detached" }).catch(() => undefined);
        await page.waitForTimeout(800);
        await shot("saved");
        while (!(await page.getByRole("button", { name: "Filter workflows" }).isVisible())) {
          await capture.press("back");
          await page.waitForTimeout(500);
        }
        await row(page, "Evening wind-down").waitFor();
        await shot("the workflow listed once, turned off");
        await openRow(capture, "Evening wind-down");
        await page.getByRole("button", { name: "Run now" }).waitFor();
        await actions(page).click();
        await shot("a saved workflow: Change renames it, nothing edits its steps or schedule");
      },
    },
    {
      id: "builder-agent-updated",
      title: "A save not found after the agent was updated",
      stories: ['spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"'],
      async run(capture) {
        const { page, shot } = capture;
        let updated = false;
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/workflows", (route) =>
          route.request().method() !== "POST" ? route.fallback() : updated ? route.fulfill({ status: 409, json: {} }) : route.abort("connectionreset"));
        await agent(page, "GET", /^\/api\/workflow\/phone\/catalog$/, () => (updated ? { json: { specVersion: 1, maximumSteps: 32, maximumSpecBytes: 65_536, catalogRevision: "fake-catalog-2", compilerRevision: "fake-compiler-2",
          triggers: [{ kind: "manual", available: true }, { kind: "time", available: true }], palette: [
            { kind: "Read", operations: [{ id: "supplied_text", available: true }] }, { kind: "If", operations: [{ id: "contains", available: true }] },
            { kind: "Write", operations: [{ id: "compose_draft", available: true }, { id: "model_draft", available: true }] }] } } : undefined));
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Evening wind-down");
        await step(page, "Supplied text", "Dim the lights.");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).click();
        await page.getByText("The agent didn’t confirm the save.").waitFor();
        updated = true;
        await page.getByRole("button", { name: "Check save" }).click();
        await page.getByRole("button", { name: "Review the same save" }).or(page.getByText("Your agent didn’t save this workflow.")).first().waitFor();
        await shot("checked after the agent was updated: the same save offered, though it can never apply");
        const again = page.getByRole("button", { name: "Review the same save" });
        if (await again.isVisible()) {
          await again.click();
          await page.getByRole("button", { name: "Send again" }).click();
          await page.waitForTimeout(1500);
          await shot("sent again: what the agent's refusal is shown as");
        }
      },
    },
    {
      id: "builder-save-restart",
      title: "A save on its way through a restart, and the next one",
      stories: [
        'spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart"',
        'spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const lost = gate();
        let asked = 0;
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/workflows", async (route) => {
          if (route.request().method() !== "POST") return route.fallback();
          asked += 1;
          await lost.held;
          return route.abort("connectionreset");
        });
        const save = async () => {
          await page.getByRole("button", { name: "Review workflow" }).click();
          await page.getByRole("button", { name: "Save workflow" }).click();
        };
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Morning stretch");
        await step(page, "Supplied text", "Stretch for five minutes.");
        await save();
        await page.getByLabel("Saving workflow").waitFor();
        await shot("a save on its way");
        await restarted(capture);
        await builder(page);
        await page.getByRole("listitem").filter({ hasText: "Supplied text" }).waitFor();
        await page.waitForTimeout(1500);
        await shot("restarted with it on its way: the draft back and unlocked, the save not kept");
        await page.getByLabel("Name", { exact: true }).fill("Morning stretch, longer");
        await page.waitForTimeout(800);
        const before = asked;
        await save();
        await page.getByText("The agent didn’t confirm the save.").waitFor();
        await shot(asked === before ? "saved again: didn't confirm, though nothing was sent" : "saved again: the agent asked twice");
        lost.open();
      },
    },
    {
      id: "owner-builder",
      title: "Another owner's draft is their own",
      stories: ['spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname === "/agent/api/workflow/phone/workflows", (route) => (route.request().method() === "POST" ? route.abort("connectionreset") : route.fallback()));
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("My Sunday reset");
        await step(page, "Supplied text", "Plan the week ahead.");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).click();
        await page.getByText("The agent didn’t confirm the save.").waitFor();
        await shot("my draft, its save not confirmed");
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await shot("Sam signed in: my builder closed");
        await builder(page);
        await page.waitForTimeout(1500);
        await shot("Sam's own slot: an empty draft, no save");
        await page.getByLabel("Name", { exact: true }).fill("Sam’s seed list");
        await step(page, "Supplied text", "Order the seeds.");
        await page.getByRole("button", { name: "Review workflow" }).waitFor();
        await shot("Sam's draft kept in Sam's slot");
        await back();
        await glance(capture);
        await row(page, "Desk check").waitFor();
        await builder(page);
        await page.locator("input[value='My Sunday reset']").waitFor();
        await page.waitForTimeout(1000);
        await shot("signed in again: my draft, my save let go");
      },
    },
    {
      id: "builder-earlier-save",
      title: "The earlier Alpha's draft with a save it had sent, which nothing on the phone can read",
      stories: ['spec/app/workflows/builder.md, "Story: Keep the workflow draft I was writing before this version"'],
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await earlierDraft(capture, { mutationId: "7f1d8a2e-4c3b-4f60-9a51-2b6c7d8e9f01", specDigest: createHash("sha256").update(JSON.stringify(earlierSpec)).digest("hex"), compilerRevision: "fake-compiler-1" });
        await workflowsList(capture);
        await builder(page);
        await page.waitForTimeout(2500);
        await shot("after the update: an empty builder, and the save it had sent not asked after");
      },
    },
    {
      id: "generate-locked",
      title: "The draft behind Describe to Alpha cannot change while it is drafted",
      stories: ['spec/app/workflows/builder.md, "Story: Use a draft the agent wrote"'],
      async run(capture) {
        const { page, shot } = capture;
        await offering(page);
        await agent(page, "POST", /^\/api\/workflow\/phone\/generate$/, () => generated());
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Daily digest");
        await step(page, "Supplied text", "Today.");
        await page.getByRole("button", { name: "Describe to Alpha" }).click();
        await page.getByRole("dialog").getByRole("textbox").fill("Summarise my calendar each day.");
        await page.getByRole("button", { name: "Draft workflow" }).click();
        await page.getByRole("button", { name: "Use draft" }).waitFor();
        await shot("drafted: the sheet covers the builder, so nothing behind it can be changed meanwhile");
        for (let press = 0; press < 8; press += 1) await page.keyboard.press("Tab");
        await shot("the keyboard's focus stays on the sheet");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back closed the prompt: the drafted steps were never used");
      },
    },
    {
      id: "schedule-zone",
      title: "A schedule keeps its zone while the phone moves, and its days and times",
      stories: ['spec/app/workflows/schedule.md, "Story: Say when it runs"', 'spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"'],
      async run(capture) {
        const { page, shot } = capture;
        const session = await page.context().newCDPSession(page);
        await workflowsList(capture);
        await builder(page);
        await page.getByLabel("Name", { exact: true }).fill("Morning brief");
        await step(page, "Supplied text", "Good morning.");
        await shot("Manual: it has no time");
        await page.getByRole("button", { name: "Custom", exact: true }).click();
        await page.getByRole("button", { name: "Custom", exact: true }).scrollIntoViewIfNeeded();
        await shot("Custom starts on Monday, which cannot be taken away while it is the only day");
        await page.getByRole("button", { name: "Thursday" }).click();
        await page.getByRole("button", { name: "Monday" }).click();
        await shot("another day chosen, Monday taken away");
        for (const preset of ["Weekdays", "Weekends", "Every day"]) {
          await page.getByRole("button", { name: preset, exact: true }).click();
          await shot(preset);
        }
        await page.getByLabel(/^Time in/).fill("23:59");
        await page.waitForTimeout(800);
        await shot("every day at a minute to midnight, in the phone's zone");
        await session.send("Emulation.setTimezoneOverride", { timezoneId: "Asia/Tokyo" });
        await restarted(capture);
        await builder(page);
        await page.getByRole("listitem").filter({ hasText: "Supplied text" }).waitFor();
        await page.getByLabel(/^Time in/).scrollIntoViewIfNeeded();
        await shot("the phone is in Tokyo now: the zone reviewed is kept, and no note says the phone is elsewhere");
        await page.getByRole("button", { name: "Review workflow" }).click();
        await page.getByRole("button", { name: "Save workflow" }).waitFor();
        await shot("the review names the zone, with no note that the phone is elsewhere");
        await page.getByRole("button", { name: "Cancel" }).click();
        await page.getByRole("button", { name: "Discard draft" }).click();
        await page.getByRole("button", { name: "Confirm discard" }).click();
        await page.getByRole("button", { name: "Every day", exact: true }).click();
        await page.getByLabel(/^Time in/).scrollIntoViewIfNeeded();
        await shot("a schedule begun in Tokyo: no zone can be picked");
        await capture.press("back");
        await page.getByRole("button", { name: /^Automation/ }).click();
        await page.getByRole("textbox", { name: "Name" }).waitFor();
        await shot("an automation begun in Tokyo: its zone named, none to pick");
        await page.getByRole("button", { name: "Cancel", exact: true }).click();
        await capture.press("back");
        await openRow(capture, "Desk check");
        await actions(page, "More automation actions").click();
        await page.getByRole("button", { name: "Edit prompt" }).click();
        await page.getByRole("textbox", { name: "Instructions" }).fill("Check the desk and the window");
        await page.getByRole("button", { name: "Review", exact: true }).click();
        await page.getByRole("button", { name: "Save changes" }).waitFor();
        await shot("an edit reviewed in Tokyo: its schedule in UTC, with no note that the phone is elsewhere");
      },
    },
    {
      id: "automation-lost",
      title: "An automation change lost: found, settled by the list, or sent again",
      stories: ['spec/app/workflows/automations.md, "Story: Act on an automation"', 'spec/app/workflows/automations.md, "Story: See my automations"'],
      async run(capture) {
        const { page, shot } = capture;
        let mode: "lose" | "late" | "hold" | "pass" = "hold";
        let failingTasks = false;
        const held = gate();
        await agent(page, "GET", /^\/api\/scheduled-tasks$/, () => (failingTasks ? { status: 503, json: {} } : undefined));
        await page.route((url) => url.pathname === "/agent/api/triggers/desk-check", async (route) => {
          if (route.request().method() !== "PUT" || mode === "pass") return route.fallback();
          if (mode === "hold") await held.held;
          if (mode === "late") await route.fetch();
          return route.abort("connectionreset");
        });
        const flip = async () => {
          await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
          await page.getByRole("button", { name: /^Confirm (Pause|Enable)$/ }).click();
        };
        const unconfirmed = page.getByText("The agent didn’t confirm the change.");
        await workflowsList(capture);
        await openRow(capture, "Desk check");
        await flip();
        await page.getByText("Waiting for the agent…").waitFor();
        await shot("a change on its way: Waiting for the agent");
        mode = "lose";
        held.open();
        await unconfirmed.waitFor();
        await page.getByRole("button", { name: "Check change" }).click();
        await page.getByRole("button", { name: "Send again" }).waitFor();
        await shot("checked: not found, Send again or let it go");
        mode = "pass";
        await page.getByRole("button", { name: "Send again" }).click();
        await page.getByRole("switch", { name: "Turn Desk check on or off", checked: false }).waitFor();
        await shot("sent again under its own number: paused");
        mode = "late";
        await flip();
        await page.getByRole("switch", { name: "Turn Desk check on or off", checked: true }).waitFor();
        await page.waitForTimeout(800);
        await shot("its answer lost, but the list read again shows it applied: settled");
        for (const settle of ["Refresh", "Check change"]) {
          failingTasks = true;
          await flip();
          await unconfirmed.waitFor();
          await page.waitForTimeout(1200);
          await shot(`lost on a list that can only be partly read: kept until ${settle}`);
          failingTasks = false;
          await page.getByRole("button", { name: settle }).click();
          if (settle === "Refresh") {
            await page.waitForTimeout(3000);
            await shot("Refresh pressed once the whole list can be read: it reads this row only, the change still kept");
            await glance(capture);
          }
          await unconfirmed.waitFor({ state: "detached" });
          await page.waitForTimeout(800);
          await shot(settle === "Refresh" ? "the whole list read again, on coming back from Ask Alpha, shows it applied: settled" : "the agent's record found it: settled");
          if (settle === "Check change") break;
          await page.getByRole("button", { name: "Run now" }).waitFor();
        }
      },
    },
    {
      id: "automation-rows",
      title: "Rows that ended, changed under review, or are gone",
      stories: ['spec/app/workflows/automations.md, "Story: Act on an automation"', 'spec/app/workflows/automations.md, "Story: See my automations"'],
      world(world) {
        for (const status of ["expired", "failed", "dismissed"]) world.workflows.tasks.push({
          taskId: `ended-${status}`, kind: "personal-assistant.reminder", ownerVisible: true, promptInstructions: `A reminder that ${status === "expired" ? "expired" : status === "failed" ? "failed" : "was dismissed"}`,
          state: { status }, trigger: { kind: "once", atIso: "2026-11-20T10:00:00.000Z" }, metadata: {},
        });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await workflowsList(capture);
        await page.mouse.move(195, 420);
        await shot("rows that ended, the failed one marked only by its word");
        for (const name of ["A reminder that expired", "A reminder that failed", "A reminder that was dismissed"]) {
          await openRow(capture, name);
          await actions(page, "More automation actions").click();
          await shot(`${name}: only Reopen offered`);
          await backToList(capture);
        }
        await openRow(capture, "Check the draft");
        await actions(page, "More automation actions").click();
        await shot("a scheduled reminder: no Run now and no remove offered");
        await backToList(capture);
        await openRow(capture, "Weekly review");
        await actions(page, "More automation actions").click();
        await shot("a schedule: no remove and no edit offered");
        await backToList(capture);
        await openRow(capture, "Desk check");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        await page.getByRole("button", { name: "Confirm Pause" }).waitFor();
        await shot("a pause under review");
        const prompt = world.workflows.prompts.get("desk-check");
        if (prompt !== undefined) world.workflows.prompts.set("desk-check", { ...prompt, enabled: false, revision: 2 });
        await glance(capture);
        await shot("the row changed elsewhere: the review is gone");
        world.workflows.prompts.delete("desk-check");
        await glance(capture);
        await shot("the row is gone: no longer listed");
      },
    },
    {
      id: "automation-editor",
      title: "An automation's editor: its limits, a custom schedule, refused and lost, a phone reminder",
      stories: ['spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"'],
      async run(capture) {
        const { page, shot, world } = capture;
        let mode: "refuse" | "lose" | "pass" = "refuse";
        await page.route((url) => url.pathname === "/agent/api/triggers", (route) => {
          if (route.request().method() !== "POST") return route.fallback();
          if (mode === "refuse") return route.fulfill({ status: 409, json: {} });
          if (mode === "lose") return route.abort("connectionreset");
          const form = route.request().postDataJSON() as { displayName: string; instructions: string; timezone: string; cronExpression: string };
          const trigger = { id: "evening-check", displayName: form.displayName, instructions: form.instructions, enabled: false, revision: 1, triggerType: "cron" as const, cronExpression: form.cronExpression, timezone: form.timezone };
          world.workflows.prompts.set(trigger.id, trigger);
          return route.fulfill({ json: { trigger } });
        });
        const review1 = async () => {
          await page.getByRole("button", { name: "Review", exact: true }).click();
          await page.getByRole("button", { name: "Save automation" }).waitFor();
        };
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "More options" }).click();
        await shot("what can be added: an automation is a prompt, no reminder or workflow on the agent");
        await page.getByRole("button", { name: /^Automation/ }).click();
        await page.getByRole("button", { name: "Custom", exact: true }).click();
        await shot("custom: Monday, its last day, cannot be taken away; Review waits for the words");
        await page.getByRole("button", { name: "Thursday" }).click();
        await page.getByRole("textbox", { name: "Name" }).fill("Evening check");
        await page.getByRole("textbox", { name: "Instructions" }).fill("Tell me what is still open today. ".repeat(80));
        await page.waitForTimeout(400);
        await shot("instructions held to two thousand characters");
        await page.getByRole("textbox", { name: "Instructions" }).fill("Tell me what is still open today.");
        await review1();
        await shot("a custom schedule reviewed: its days, time and zone");
        await page.getByRole("button", { name: "Save automation" }).click();
        await page.getByText("The agent didn’t apply the change.").waitFor();
        await shot("the agent refused the new automation");
        mode = "lose";
        const opens = page.getByRole("button", { name: /^Automation/ });
        if (await opens.isVisible()) await opens.click();
        await shot("opened again: the words refused are gone");
        await page.getByRole("button", { name: "Custom", exact: true }).click();
        await page.getByRole("button", { name: "Thursday" }).click();
        await page.getByRole("textbox", { name: "Name" }).fill("Evening check");
        await page.getByRole("textbox", { name: "Instructions" }).fill("Tell me what is still open today.");
        await review1();
        await page.getByRole("button", { name: "Save automation" }).click();
        await page.getByText("The agent didn’t confirm the change.").waitFor();
        await shot("the new automation not confirmed");
        await page.getByRole("button", { name: "Check change" }).click();
        await page.getByRole("button", { name: "Send again" }).waitFor();
        await shot("not found: sent again or let go");
        mode = "pass";
        await page.getByRole("button", { name: "Send again" }).click();
        await page.getByRole("button", { name: "Send again" }).waitFor({ state: "detached" });
        await page.waitForTimeout(1000);
        await capture.press("back");
        await row(page, "Evening check").waitFor();
        await shot("listed once, turned off");
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        const more = page.getByRole("button", { name: "More options" });
        if (await more.isVisible()) await more.click();
        await page.getByRole("button", { name: "Phone reminder" }).click();
        await page.waitForTimeout(2000);
        await shot("a reminder is written in the phone's own Reminders");
      },
    },
    {
      id: "owner-automation",
      title: "Another owner signs in with an automation change on its way",
      stories: ['spec/app/workflows/automations.md, "Story: Keep automations through a restart and to their owner"'],
      async run(capture) {
        const { page, shot } = capture;
        await page.route((url) => url.pathname === "/agent/api/triggers/desk-check", (route) => (route.request().method() === "PUT" ? route.abort("connectionreset") : route.fallback()));
        await workflowsList(capture);
        await openRow(capture, "Desk check");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        await page.getByRole("button", { name: "Confirm Pause" }).click();
        await page.getByText("The agent didn’t confirm the change.").waitFor();
        await shot("my change, not confirmed");
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden check").waitFor();
        await shot("Sam signed in: only Sam's automations");
        await openRow(capture, "Sam’s garden check");
        await page.waitForTimeout(6000);
        await shot("Sam's automation: no change of mine");
        await backToList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.waitForTimeout(2000);
        await shot("what Sam is offered to add");
        await backToList(capture);
        await back();
        await glance(capture);
        await openRow(capture, "Desk check");
        await page.waitForTimeout(1500);
        await shot("signed in again: my change was let go");
      },
    },
    {
      id: "automation-restart",
      title: "An automation change on its way through a restart, and the editor forgotten",
      stories: ['spec/app/workflows/automations.md, "Story: Keep automations through a restart and to their owner"'],
      async run(capture) {
        const { page, shot } = capture;
        const lost = gate();
        await page.route((url) => url.pathname === "/agent/api/triggers/desk-check", async (route) => {
          if (route.request().method() !== "PUT") return route.fallback();
          await lost.held;
          return route.abort("connectionreset");
        });
        await workflowsList(capture);
        await openRow(capture, "Desk check");
        await actions(page, "More automation actions").click();
        await page.getByRole("button", { name: "Edit prompt" }).click();
        await page.getByRole("textbox", { name: "Instructions" }).fill("An edit never reviewed");
        await shot("an edit being written");
        await restarted(capture);
        await openRow(capture, "Desk check");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).waitFor();
        await shot("restarted: the editor is forgotten");
        await page.getByRole("switch", { name: "Turn Desk check on or off" }).click();
        await page.getByRole("button", { name: "Confirm Pause" }).click();
        await page.getByText("Waiting for the agent…").waitFor();
        await shot("a pause on its way");
        await restarted(capture);
        await openRow(capture, "Desk check");
        await page.waitForTimeout(2500);
        await shot("restarted with it on its way: no change kept, nothing offered to recover");
        lost.open();
      },
    },
    {
      id: "approval-decision",
      title: "A decision on its way, lost, checked and settled",
      stories: [
        'spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"',
        'spec/app/workflows/approvals.md, "Story: Open the run a notice names"',
      ],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        const held = gate();
        let mode: "hold" | "late" = "hold";
        let supported = true;
        await unexpired(page);
        await page.route((url) => url.pathname.endsWith("/approvals"), async (route) => {
          if (supported) return route.fallback();
          const text = await (await route.fetch()).text();
          return route.fulfill({ body: text.replaceAll('"supported":true', '"supported":false').replaceAll('"expiresAt":60000', `"expiresAt":${String(soon)}`), contentType: "application/json" });
        });
        const soon = Date.now() + 1_800_000;
        await page.route((url) => url.pathname.endsWith("/approvals/preview/0"), async (route) => {
          if (mode === "hold") await held.held;
          else await route.fetch();
          return route.abort("connectionreset");
        });
        const asking = page.getByRole("region", { name: "Workflow approval" });
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        supported = false;
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await asking.waitFor();
        await shot("an approval this phone cannot give: only Deny offered");
        supported = true;
        await page.getByRole("button", { name: "Approve", exact: true }).waitFor({ timeout: 30_000 });
        await page.getByRole("button", { name: "Approve", exact: true }).click();
        await page.getByText("Waiting for your agent…").waitFor();
        await shot("the decision on its way: Waiting for your agent");
        mode = "late";
        held.open();
        await page.getByText("The agent didn’t confirm the decision.").waitFor();
        await shot("the decision was lost: not confirmed, Check decision offered");
        await page.getByRole("button", { name: "Check decision" }).click();
        await page.getByRole("button", { name: "Approve", exact: true }).waitFor();
        await shot("checked: it never arrived, the approval waits again");
        await page.getByRole("button", { name: "Approve", exact: true }).click();
        await page.getByText("The agent didn’t confirm the decision.").waitFor();
        await page.getByRole("button", { name: "Check decision" }).click();
        await asking.getByText("Approved").waitFor();
        await shot("checked: the agent had taken it, approved");
      },
    },
    {
      id: "approval-denial-lost",
      title: "A denial lost, then settled by reading the approval again",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        let taken = false;
        const { deadline } = await unexpired(page);
        await page.route((url) => url.pathname.endsWith("/approvals"), async (route) => {
          if (!taken) return route.fallback();
          const text = await (await route.fetch()).text();
          return route.fulfill({ body: text.replaceAll('"status":"approved"', '"status":"denied"').replaceAll('"expiresAt":60000', `"expiresAt":${String(deadline)}`), contentType: "application/json" });
        });
        await page.route((url) => url.pathname.endsWith("/approvals/preview/0"), async (route) => {
          await route.fetch();
          taken = true;
          return route.abort("connectionreset");
        });
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("button", { name: "Deny", exact: true }).click();
        await page.getByText("The agent didn’t confirm the decision.").waitFor();
        await shot("the denial was lost");
        await page.getByRole("button", { name: "Check decision" }).click();
        await page.waitForTimeout(2000);
        await shot("checked: what the agent's record says of it");
      },
    },
    {
      id: "approval-unread",
      title: "A lost decision checked, and the agent's record of it not readable",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        let lost = false;
        await unexpired(page);
        await page.route((url) => url.pathname.endsWith("/approvals/preview/0"), async (route) => {
          lost = true;
          return route.abort("connectionreset");
        });
        await page.route((url) => url.pathname.endsWith("/approvals"), (route) => (lost ? route.abort("connectionreset") : route.fallback()));
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("button", { name: "Approve", exact: true }).click();
        await page.getByText("The agent didn’t confirm the decision.").waitFor();
        await page.getByRole("button", { name: "Check decision" }).click();
        await page.waitForTimeout(3000);
        await page.getByRole("button", { name: "Check decision" }).waitFor();
        await shot("checked, its record not readable: still not confirmed, Check decision again");
      },
    },
    {
      id: "approval-lapses",
      title: "An approval whose deadline passes while it is on screen",
      stories: ['spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        await workflowsList(capture);
        await unexpired(page, 30_000);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("button", { name: "Approve", exact: true }).waitFor();
        await shot("the approval, its deadline near");
        await page.getByText("The approval expired.").waitFor({ timeout: 90_000 });
        await shot("its deadline passed: The approval expired");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("the run's row after the deadline");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("the list: no longer waiting for you, the notice gone");
        world.workflows.stage = "Done";
      },
    },
    {
      id: "notice-unopened",
      title: "A notice whose approval could not be checked",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        let failing = false;
        await unexpired(page);
        await page.route((url) => url.pathname.startsWith("/agent/api/workflow/executions/"), (route) => (failing ? route.abort("connectionreset") : route.fallback()));
        await waitingPosted(capture);
        failing = true;
        await tapApproval(capture, "tap-unread");
        await page.waitForTimeout(6000);
        await shot("a notice whose approval could not be checked: nothing opens, nothing said");
      },
    },
    {
      id: "notice-lapsed",
      title: "A notice tapped in time, and read only after its deadline, Alpha having been closed in between",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
        world.workflows.created.push({ ...second });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        const { deadline } = await unexpired(page, 60_000);
        await waitingPosted(capture);
        await openRow(capture, "Water the plants");
        await tapApproval(capture, "tap-lapsed");
        await page.waitForTimeout(800);
        await keepsTap(page, "tap-lapsed");
        const at = page.url();
        await page.goto("about:blank");
        await page.waitForTimeout(Math.max(0, deadline - Date.now() + 1500));
        await page.goto(at, { waitUntil: "domcontentloaded", timeout: 300_000 });
        await page.getByText("This workflow approval is no longer available.").waitFor({ timeout: 120_000 });
        await shot("the tap read again past its deadline: said to be no longer available, not that its time passed");
      },
    },
    {
      id: "notice-restart",
      title: "A notice tapped after a restart, or while another workflow is open",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
        world.workflows.created.push({ ...second });
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        let reads = 0;
        let failFrom = Number.POSITIVE_INFINITY;
        await unexpired(page);
        await page.route((url) => /^\/agent\/api\/workflow\/executions\/[^/]+\/approvals$/.test(url.pathname), (route) => {
          reads += 1;
          return reads >= failFrom ? route.abort("connectionreset") : route.fallback();
        });
        await waitingPosted(capture);
        await openRow(capture, "Water the plants");
        await tapApproval(capture, "tap-elsewhere");
        await page.waitForTimeout(2500);
        await shot("tapped while another workflow is open: it waits for the list");
        await capture.press("back");
        await page.waitForTimeout(4000);
        await shot("back on the list: the notice tapped still opened nothing");
        await behind(page, true);
        await page.waitForTimeout(500);
        await behind(page, false);
        await page.getByRole("region", { name: "Workflow approval" }).waitFor({ timeout: 30_000 });
        await shot("only once Alpha came to the front again did its approval open");
        await keepsTap(page, "tap-restarted");
        reads = 0;
        failFrom = 4;
        await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
        await page.getByRole("region", { name: "Run details" }).waitFor({ timeout: 120_000 });
        await page.waitForTimeout(4000);
        await shot("tapped after a restart, its approval not readable once the run is open");
        failFrom = Number.POSITIVE_INFINITY;
        await page.getByRole("button", { name: "Approve", exact: true }).waitFor({ timeout: 20_000 }).catch(() => undefined);
        await shot("once the agent answers again");
      },
    },
    {
      id: "notice-cold",
      title: "A notice tapped while Alpha is closed starts Alpha, which reads its approval again",
      stories: ['spec/app/workflows/approvals.md, "Story: Open the run a notice names"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await unexpired(page);
        await waitingPosted(capture);
        await keepsTap(page, "tap-cold");
        await page.reload({ waitUntil: "domcontentloaded", timeout: 300_000 });
        await page.getByRole("button", { name: "Approve", exact: true }).waitFor({ timeout: 120_000 });
        await shot("Alpha started by the tap: the approval it names, read again, waiting");
      },
    },
    {
      id: "approval-restart",
      title: "A decision on its way through a restart",
      stories: ['spec/app/workflows/approvals.md, "Story: Keep approvals to their owner and through a restart"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        const held = gate();
        await unexpired(page);
        await page.route((url) => url.pathname.endsWith("/approvals/preview/0"), async (route) => {
          await held.held;
          return route.abort("connectionreset");
        });
        const open = async () => {
          await openRow(capture, "Monthly statement");
          await page.getByRole("button", { name: "Waiting for approval execution" }).click();
          await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        };
        await workflowsList(capture);
        await open();
        await page.getByRole("button", { name: "Approve", exact: true }).click();
        await page.getByText("Waiting for your agent…").waitFor();
        await shot("my decision on its way");
        await restarted(capture);
        await shot("restarted: the sheet closed, the list does not say it waits for me");
        await open();
        await page.waitForTimeout(1500);
        await shot("the approval after the restart: never decided, but not unsettled either");
        held.open();
      },
    },
    {
      id: "owner-approval",
      title: "Another owner signs in while an approval waits for me",
      stories: ['spec/app/workflows/approvals.md, "Story: Keep approvals to their owner and through a restart"'],
      world(world) {
        world.workflows.run = true;
        world.workflows.stage = "Waiting";
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await unexpired(page);
        await workflowsList(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("my approval waiting, with its notice");
        const back = await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await page.waitForTimeout(1000);
        await shot("Sam signed in: my approval and its notice are gone");
        await openRow(capture, "Sam’s garden plan");
        await page.waitForTimeout(1500);
        await shot("Sam's workflow: no approval of mine");
        await back();
        await glance(capture);
        await openRow(capture, "Monthly statement");
        await page.getByRole("button", { name: "Waiting for approval execution" }).click();
        await page.getByRole("region", { name: "Workflow approval" }).waitFor();
        await shot("signed in again: it still waits for me");
      },
    },
    {
      id: "owner-device",
      title: "Another owner signs in while a device offer of mine is open",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        offersDevice(world);
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await deviceOffer(capture, "the device offer my run makes, open");
        await samSignsIn(capture);
        await glance(capture);
        await row(page, "Sam’s garden plan").waitFor();
        await page.waitForTimeout(1000);
        await shot("Sam signed in: my run and its device offer dismissed");
        await openRow(capture, "Sam’s garden plan");
        await page.waitForTimeout(1500);
        await shot("Sam's workflow: no device offer of mine");
      },
    },
    ...(["notes", "calendar"] as const).map((kind): Flow => ({
      id: `device-${kind}`,
      title: `Confirm the ${kind === "notes" ? "notes" : "calendar range"} a workflow reads on this phone`,
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        offersDevice(world);
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot } = capture;
        await reads(capture, kind);
        await deviceOffer(capture, `exactly which ${kind} it reads`);
        await page.getByRole("button", { name: "Approve device action" }).click();
        await page.getByRole("button", { name: "Approve device action" }).waitFor({ state: "detached" });
        await page.getByText("Waiting for your phone…").waitFor({ state: "detached", timeout: 12_000 }).catch(() => undefined);
        await shot("approved: what the phone answered");
      },
    })),
    {
      id: "device-changed",
      title: "A device offer that changes, expires, or whose outcome is not confirmed",
      stories: ['spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"'],
      world(world) {
        world.workflows.stage = "Device";
        offersDevice(world);
      },
      phone: alphaPhone,
      async run(capture) {
        const { page, shot, world } = capture;
        const offered = page.getByRole("region", { name: "Review device action" });
        const reoffer = (body: string, lasts: number, digest: string) => {
          const review1 = world.telephony.textReview;
          if (review1 === undefined) return;
          review1.proposal.payload.operation = { type: "create_note", title: "Statement saved by Workflows", body };
          review1.proposal.digest = digest.repeat(64);
          review1.proposal.expiresAt = new Date(Date.now() + lasts).toISOString();
          review1.proposal.state = "pending";
        };
        await deviceOffer(capture, "the note it saves");
        reoffer("The note's words changed on the agent.", 300_000, "c");
        await offered.locator("summary").waitFor();
        await page.waitForTimeout(6000);
        if (!(await page.getByText("The note's words changed on the agent.").isVisible())) await offered.locator("summary").click();
        await page.getByText("The note's words changed on the agent.").waitFor({ timeout: 20_000 });
        await shot("the offer changed: the new one shown in its place");
        reoffer("This one lasts a few seconds.", 12_000, "d");
        await page.getByText("This one lasts a few seconds.").waitFor({ timeout: 10_000, state: "attached" }).catch(() => undefined);
        await shot("an offer about to expire");
        await offered.waitFor({ state: "detached", timeout: 60_000 });
        await shot("the offer expired: no longer shown, nothing said");
        const held = gate();
        await page.route((url) => /\/client-devices\/proposals\/[^/]+\/decision$/.test(url.pathname), async (route) => {
          await held.held;
          return route.abort("connectionreset");
        });
        reoffer("The last offer.", 300_000, "e");
        await page.getByRole("button", { name: "Approve device action" }).waitFor({ timeout: 30_000 });
        await page.getByRole("button", { name: "Approve device action" }).click();
        await page.getByText("Waiting for your phone…").waitFor();
        await shot("approved: Waiting for your phone");
        held.open();
        await page.getByText("The outcome couldn’t be confirmed.", { exact: false }).waitFor({ timeout: 30_000 });
        await shot("the outcome could not be confirmed");
      },
    },
    {
      id: "clock-history",
      title: "Alarms on a phone whose last handoff cannot be read, and on one with no Clock",
      stories: ['spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"', 'spec/app/workflows/clock.md, "Story: Know what happened"'],
      async run(capture) {
        const { page, shot } = capture;
        const alarms = page.getByRole("dialog", { name: "Clock alarms" });
        await page.evaluate(() => { localStorage.setItem("alpha/workflows/clock", "{"); });
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByRole("button", { name: "Retry Clock history" }).waitFor();
        await shot("the last handoff could not be read: Retry, and no repeat days");
        await alarms.getByRole("button", { name: "Review Clock request" }).scrollIntoViewIfNeeded();
        await shot("nothing can be reviewed until it is read");
        await page.evaluate(() => { localStorage.removeItem("alpha/workflows/clock"); });
        await alarms.getByRole("button", { name: "Retry Clock history" }).click();
        await alarms.getByRole("button", { name: "Repeat on Mon" }).waitFor();
        await shot("read after Retry: repeat days offered");
        await alarms.getByLabel("Alarm label").fill("x".repeat(240));
        await page.waitForTimeout(300);
        await shot("a label held to two hundred characters");
        await alarms.getByRole("button", { name: "Snooze", exact: true }).click();
        await alarms.getByLabel("Snooze minutes").fill("61");
        await shot("a snooze of 61 minutes");
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await shot("reviewed: a snooze is held to 1 to 60 minutes");
      },
    },
    {
      id: "clock-browser",
      title: "A plain browser has no Clock to hand over to",
      stories: ['spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"'],
      device: "browser",
      async run(capture) {
        const { page, shot } = capture;
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.waitForTimeout(800);
        await shot("no Alarm is offered where there is no Clock");
      },
    },
    {
      id: "clock-browser-signed-out",
      title: "A plain browser, where there is no Clock, whose agent stopped answering: it is taken as starting and waited for (agent.vibe:197,213), never as signed out",
      stories: ['spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"'],
      device: "browser",
      async run(capture) {
        const { page, shot, world } = capture;
        await capture.open("Workflows");
        await row(page, "Desk check").waitFor({ timeout: 60_000 });
        await page.getByRole("button", { name: "Filter workflows" }).click();
        const refresh = page.getByRole("button", { name: "Refresh list" });
        await page.waitForFunction(() => document.querySelector("button[aria-label='Refresh list']:not([disabled])") !== null, undefined, { timeout: 120_000 });
        world.signedIn = false;
        world.residentAvailable = false;
        await refresh.click();
        await page.waitForTimeout(20_000);
        await shot("Refresh list pressed twenty seconds ago: the rows read before, not signed out");
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.waitForTimeout(1500);
        await shot("Add to Workflows there: no Alarm row");
      },
    },
    {
      id: "clock-browser-no-agent",
      title: "A plain browser, signed out and with no agent: the Alarm row listed but off, as there is no Clock",
      stories: ['spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"'],
      device: "browser",
      world(world) {
        world.signedIn = false;
        world.residentAvailable = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await page.waitForTimeout(45_000);
        await capture.open("Workflows");
        await page.getByText("Connect your remote agent").first().waitFor({ timeout: 120_000 });
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByLabel("Clock alarms").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(800);
        await shot("signed out where there is no Clock: the Alarm row listed but off");
      },
    },
    {
      id: "clock-ask",
      title: "Ask Alpha tapped while a handoff to Clock is in flight",
      stories: ['spec/app/workflows/clock.md, "Story: Review, then hand over to Clock"'],
      phone(world) {
        world.settings.clockAnswer = "opened";
      },
      async run(capture) {
        const { page, shot } = capture;
        const alarms = page.getByRole("dialog", { name: "Clock alarms" });
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByLabel("Alarm label").fill("Early train");
        await capture.onPhone(() => {
          const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
          const ask = native.nativePromise.bind(native);
          native.nativePromise = (plugin, method, options) => plugin === "ElizaSystem" && method === "openClock" ? new Promise(() => undefined) : ask(plugin, method, options);
        });
        await alarms.getByRole("button", { name: "Review Clock request" }).click();
        await alarms.getByRole("button", { name: "Confirm Clock request" }).click();
        await alarms.getByLabel("Opening Clock").waitFor();
        await shot("the handoff in flight");
        await page.getByRole("button", { name: "Open conversation" }).click();
        await page.waitForTimeout(1500);
        await shot("Ask Alpha tapped: the Clock page stays under it");
        await capture.press("back");
        await page.waitForTimeout(800);
        await shot("Back: Ask Alpha's sheet stays, for the page under it cannot close yet");
      },
    },
    {
      id: "clock-hidden",
      title: "Alpha hidden during a review, a handoff withdrawn, not kept, and in flight",
      stories: ['spec/app/workflows/clock.md, "Story: Review, then hand over to Clock"', 'spec/app/workflows/clock.md, "Story: Know what happened"'],
      phone(world) {
        world.settings.clockAnswer = "opened";
      },
      async run(capture) {
        const { page, shot } = capture;
        const alarms = page.getByRole("dialog", { name: "Clock alarms" });
        const reviewIt = () => alarms.getByRole("button", { name: "Review Clock request" }).click();
        const confirm = () => alarms.getByRole("button", { name: "Confirm Clock request" }).click();
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByLabel("Alarm label").fill("Early train");
        await reviewIt();
        await shot("an alarm under review");
        await behind(page, true);
        await page.waitForTimeout(800);
        await behind(page, false);
        await page.waitForTimeout(800);
        await shot("Alpha was hidden: the review ended");
        await reviewIt();
        await page.evaluate(() => {
          const write = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
          let hiding = true;
          Storage.prototype.setItem = function kept(this: Storage, key: string, value: string) {
            if (hiding && key === "alpha/workflows/clock") {
              hiding = false;
              Object.defineProperty(document, "visibilityState", { configurable: true, get: () => "hidden" });
              document.dispatchEvent(new Event("visibilitychange"));
            }
            write.call(this, key, value);
          };
        });
        await confirm();
        await page.waitForTimeout(1500);
        await behind(page, false);
        await page.waitForTimeout(500);
        await shot("Alpha hidden as the handoff was being kept: what the receipt says");
        const freed = await storageFull(page, "alpha/workflows/clock");
        await reviewIt();
        await confirm();
        await alarms.getByText("The request wasn’t kept. Clock wasn’t opened.").waitFor();
        await shot("a handoff that could not be kept is not sent");
        await freed();
        await capture.onPhone(() => {
          const native = (globalThis as unknown as { Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
          const ask = native.nativePromise.bind(native);
          native.nativePromise = (plugin, method, options) => plugin === "ElizaSystem" && method === "openClock"
            ? new Promise((resolve) => { (globalThis as { alphaClockAnswer?: () => void }).alphaClockAnswer = () => { resolve({ action: "set", status: "unknown", message: "" }); }; })
            : ask(plugin, method, options);
        });
        await reviewIt();
        await confirm();
        await alarms.getByLabel("Opening Clock").waitFor();
        await shot("the handoff in flight: nothing can change, Close waits");
        await capture.onPhone(() => { (globalThis as { alphaClockAnswer?: () => void }).alphaClockAnswer?.(); });
        await alarms.getByText("Clock didn’t confirm that it opened.", { exact: false }).waitFor();
        await shot("Clock did not confirm: the outcome unknown");
        await alarms.getByRole("button", { name: "Close Clock" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await reviewIt();
        await page.getByRole("button", { name: "Open conversation" }).click();
        await page.waitForTimeout(1500);
        await shot("Ask Alpha tapped: the Clock page closed");
        await capture.press("back");
        await page.waitForTimeout(800);
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByLabel("Alarm label").fill("Forgotten when I leave");
        await capture.press("home");
        await page.waitForTimeout(800);
        await workflowsList(capture);
        await page.getByRole("button", { name: "Add to Workflows" }).click();
        await page.getByRole("button", { name: "Clock alarms" }).click();
        await alarms.getByLabel("Alarm label").waitFor();
        await shot("after leaving Workflows: what was described is forgotten");
      },
    },
  ],
  unreachable: [
    {
      story: 'spec/app/workflows/sheet.md, "Story: Open a finished workflow from its notification"',
      why: "The only notice of a finished run is posted from the agent's list of notices (apps/app/src/workflows/native-approval.vibe:331), which the phone asks for as /api/notifications?nativeTransport=true (eliza's plugin-workflow-client notices.vibe:54) and its route gate refuses: apps/agent/host/routes.jsonl:33 admits that path only with category=workflow and limit=50 (RouteGate.java:192). No such notice is ever posted to tap.",
    },
  ],
};

/** A draft the earlier Alpha was writing. */
const earlierSpec = { version: 1, name: "Morning note", description: "", trigger: { kind: "manual" }, steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "Good morning" }] };

/** Leaves the earlier Alpha's draft, and the save it had sent, in that Alpha's encrypted slot on the phone. */
async function earlierDraft({ onPhone, world }: Capture, pending: Json = null) {
  const identity = createHash("sha256").update(JSON.stringify(["https://device.alpha.invalid", world.notes.ownerIdentity, world.notes.owner])).digest("hex");
  await onPhone((phone, slot) => {
    const [name = "", value = ""] = slot as readonly string[];
    phone.platform.earlier.set(name, value);
  }, [`workflow-draft:v1:${identity}`, JSON.stringify({ format: 1, identity, spec: earlierSpec, pending })]);
}

/** Opens the approval Monthly statement's run waits for, so that Alpha posts its notice in Android, and goes back to the list. */
async function waitingPosted(capture: Capture) {
  const { page, press } = capture;
  await workflowsList(capture);
  await openRow(capture, "Monthly statement");
  await page.getByRole("button", { name: "Waiting for approval execution" }).click();
  await page.getByRole("region", { name: "Workflow approval" }).waitFor();
  await posted(page, "posted");
  await press("back");
  await press("back");
  await page.getByRole("button", { name: "Filter workflows" }).waitFor();
}

/** The owner's tap on the approval notice Alpha posted, under a token of its own. */
const tapApproval = ({ onPhone }: Capture, token: string) => onPhone((phone, fresh) => {
  const notices = phone.workflows.nativeNotices;
  const first = notices?.posted[0];
  if (notices === undefined || first === undefined) return;
  notices.tap(first);
  if (notices.pending !== undefined) notices.pending = { ...notices.pending, token: fresh as string };
}, token);

/** Keeps a tap on the posted approval notice through the next start of Alpha, as Android's notice routes do (eliza's `NoticeRoutes.java:140`). */
async function keepsTap(page: Page, token: string) {
  const kept = await page.evaluate((fresh) => {
    const first = (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.workflows.nativeNotices?.posted[0];
    return first && { posted: first, pending: { ...first.route, operationId: first.id, bindingHash: first.bindingHash, token: fresh, retained: true } };
  }, token);
  await page.addInitScript((android) => {
    const start = globalThis as unknown as { alphaCapturePrepare?: (phone: PhoneWorld) => void };
    const before = start.alphaCapturePrepare;
    start.alphaCapturePrepare = (phone) => {
      before?.(phone);
      const notices = phone.workflows.nativeNotices;
      if (notices === undefined || android === undefined) return;
      notices.posted.push(android.posted);
      notices.pending = android.pending;
    };
  }, kept);
}

/** The resident's enrolment of this phone for the workflow's own device steps, as the agent offers it. */
function offersDevice(world: Capture["world"]) {
  void workflowNoteOffer(world.workflows, world.notes.owner).then((offer) => {
    world.telephony.textReview = offer;
  });
}

/** Picks `operation` on the Step menu where it is not the one shown. */
async function choose(page: Page, operation: string) {
  const menu = page.getByRole("combobox", { name: "Step" });
  if (((await menu.textContent()) ?? "").trim() === operation) return;
  await menu.click();
  await page.getByRole("option", { name: operation, exact: true }).click();
}

/** The phone's calendar plugin listing the calendars named, in the shape eliza's `CalendarPlugin.java:68` (`workflowCalendars`) answers and the journeys' fake of it does not. It runs in the page. */
function calendarsListed(_phone: PhoneWorld, names: Json) {
  const native = (globalThis as unknown as { Capacitor: { PluginHeaders: { name: string; methods: { name: string; rtype?: string }[] }[]; nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> } }).Capacitor;
  native.PluginHeaders.find((header) => header.name === "ElizaCalendar")?.methods.push({ name: "workflowCalendars", rtype: "promise" });
  const ask = native.nativePromise.bind(native);
  const calendars = (names as readonly string[]).map((name, at) => ({ id: String(at + 1), name, account: "", sourceRevision: String(at + 1).repeat(64).slice(0, 64) }));
  native.nativePromise = (plugin, method, options) => plugin === "ElizaCalendar" && method === "workflowCalendars" ? Promise.resolve({ status: "ready", calendars }) : ask(plugin, method, options);
}

/** Turns the agent's device offer into a read of `kind`, with the saved specification it belongs to. */
async function reads({ page, world }: Capture, kind: "notes" | "calendar") {
  const today = new Date().toISOString().slice(0, 10);
  const after = new Date(Date.now() + 2 * 86_400_000).toISOString().slice(0, 10);
  const enclave = world.notes.notes.find((one) => one.title === "Enclave launch");
  const notes = [{ id: enclave?.id ?? "", revision: await Effect.runPromise(workflowSha([enclave?.title ?? "", enclave?.body ?? ""])) }];
  const range = { calendarIds: ["1"], start: `${today}T00:00:00.000Z`, end: `${after}T00:00:00.000Z`, timeZone: "UTC", maximumEvents: 100 };
  const [operation, read] = kind === "notes" ? [{ type: "read_selected_notes", notes }, { id: "preview", kind: "Read", operation: "selected_notes", notes }]
    : [{ type: "read_calendar_range", ...range }, { id: "preview", kind: "Read", operation: "calendar_range", range }];
  await page.route((url) => url.pathname === "/agent/api/client-devices/proposals" || url.pathname.endsWith("/phone-review"), async (route) => {
    const review1 = world.workflows.phoneReview;
    if (review1 === undefined || route.request().method() !== "GET") return route.fallback();
    const spec = { ...review1.spec, steps: [read, { id: "saved", kind: "Write", operation: "save_note", source: "preview", title: "What was read" }] };
    const specDigest = await Effect.runPromise(workflowSha(spec));
    if (route.request().url().endsWith("/phone-review")) return route.fulfill({ json: { ...review1, spec, specDigest } });
    const response = await route.fetch();
    const { proposals = [] } = (await response.json()) as { proposals?: { payload: Record<string, unknown> }[] };
    return route.fulfill({ response, json: { proposals: proposals.map((one) => ({ ...one, payload: { ...one.payload, operation, workflow: { ...(one.payload.workflow as object), specDigest } } })) } });
  });
}

/** Starts Monthly statement where the agent offers the phone's own step, and opens that step's review. */
async function deviceOffer(capture: Capture, label: string) {
  const { page, shot } = capture;
  await workflowsList(capture);
  await openRow(capture, "Monthly statement");
  await page.getByRole("button", { name: "Run now" }).click();
  await page.getByRole("button", { name: "Confirm run" }).click();
  await page.getByRole("region", { name: "Run history" }).getByRole("button").first().click();
  await page.getByRole("region", { name: "Review device action" }).waitFor({ timeout: 60_000 });
  await page.getByRole("region", { name: "Review device action" }).locator("summary").click();
  await shot(label);
}
