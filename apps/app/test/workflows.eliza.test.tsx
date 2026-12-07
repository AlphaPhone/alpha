// @vitest-environment happy-dom
import type { TurnContext } from "@elizaos/agent";
import * as HttpClientRequest from "effect/http/HttpClientRequest";
import { Effect, Schema } from "effect";
import { afterEach, beforeAll, expect, it, vi } from "vitest";
import { owned } from "@repo/eliza-harness";
import { Machine as Listing } from "../gen/app__workflows__list.effect.vibe";
import { Machine as Automations } from "../gen/app__workflows__automations.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import home from "../src/home/index.tsx";
import { Agent } from "../src/platform/index.vibe";
import workflows from "../src/workflows/index.tsx";
import { button, closeAll, drawn, only, openOver, press, underAct, until } from "./alpha.tsx";
import { elizaWorld } from "./eliza/world.vibe";

let elizaHandle: Awaited<ReturnType<typeof owned>>;

underAct();
beforeAll(async () => {
  // spec/app/workflows/automations.md, "Story: Act on an automation": run Morning check-in against the real resident agent and cloud.
  elizaHandle = await owned("workflows");
}, 600_000);
afterEach(closeAll);

const workflowButtons = () => [...document.querySelectorAll<HTMLButtonElement>("ul[aria-label=Workflows] li > button")];
const openWorkflow = (title: string) => drawn(() => {
  const target = workflowButtons().find((item) => item.textContent?.startsWith(title));
  if (target === undefined) throw new Error(`Missing workflow row: ${title}`);
  target.click();
});

const NoticePage = Schema.Struct({
  serviceStatus: Schema.Literal("ready"),
  notifications: Schema.Array(Schema.Struct({ title: Schema.String, body: Schema.String, deepLink: Schema.optionalKey(Schema.String) })),
});

const ResidentConversation = Schema.Struct({ conversation: Schema.Struct({ id: Schema.String }) });
const ResidentAnswer = Schema.Struct({
  actionResults: Schema.Array(Schema.Struct({ action: Schema.String, data: Schema.Unknown })),
});
const readWorkflowList = Schema.decodeUnknownSync(Schema.Struct({
  automations: Schema.Array(Schema.Struct({ id: Schema.String, name: Schema.String, on: Schema.Boolean })),
  scheduled: Schema.Struct({
    date: Schema.String,
    items: Schema.Array(Schema.Struct({ name: Schema.String, times: Schema.Array(Schema.String), kind: Schema.String })),
  }),
}));
const ResidentTasks = Schema.Struct({
  tasks: Schema.Array(Schema.Struct({
    taskId: Schema.String, promptInstructions: Schema.String, trigger: Schema.Unknown,
    state: Schema.Struct({ status: Schema.String, firedAt: Schema.optionalKey(Schema.String), lastDecisionLog: Schema.optionalKey(Schema.String) }),
  })),
});
const ResidentPrompts = Schema.Struct({
  triggers: Schema.Array(Schema.Struct({
    id: Schema.String, displayName: Schema.String, instructions: Schema.String,
    cronExpression: Schema.optionalKey(Schema.String), timezone: Schema.String, enabled: Schema.Boolean,
    program: Schema.optionalKey(Schema.Literal("communications-recap-v1")),
  })),
});
const ResidentMessages = Schema.Struct({
  messages: Schema.Array(Schema.Struct({ role: Schema.String, text: Schema.String })),
});

// spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/automations.md, "Story: Act on an automation"; spec/agent/index.md, "The page names the query values each gated route can receive"; spec/app/platform/index.md, "The phone shows only the agent's notices that an app here opens from a tap: Slack's, Telegram's and Ask Alpha's"
it("Runs Morning check-in end-to-end against the real resident agent and delivers its notification", async () => {
  const { alpha } = await openOver(elizaWorld(elizaHandle), only("home", "view:Workflows", "notice"));
  await until(alpha, home.runtime(alpha), Home, (state) => state.tiles.load.status === "Loaded");
  await press("Workflows");
  const area = workflows.runtime(alpha);
  await until(alpha, area, Listing, (state) => state.list.status === "Loaded" && state.complete);

  expect(document.querySelectorAll('[role="alert"]')).toHaveLength(0);
  expect(workflowButtons().some((item) => item.textContent?.startsWith("Morning check-in"))).toBe(true);

  await openWorkflow("Morning check-in");
  await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded" && state.status === "Scheduled");
  expect(button("Run now")).toBeDefined();

  await press("Run now");
  await press("Confirm Run now");
  const dispatched = (state: { list: { status: string }; fired: string; change: { attempt: { outcome: string } } }) =>
    state.list.status === "Loaded" && state.fired === "Dispatched" && state.change.attempt.outcome === "Confirmed";
  await until(alpha, area, Automations, dispatched);

  const rawNotices = await alpha.runtime.runPromise(Effect.flatMap(Agent, (agent) =>
    agent.call(HttpClientRequest.get("/api/notifications?nativeTransport=true"))));
  const page = Schema.decodeUnknownSync(NoticePage)(rawNotices);
  expect(page.notifications.some((notice) => notice.title === "Morning check-in" && notice.body.trim() !== "" && notice.deepLink === "/chat")).toBe(true);
}, 300_000);

// spec/app/assistant/index.md, "Story: Ask Alpha something"; spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/automations.md, "Story: Act on an automation"
it("Lists, runs, and schedules workflows from an owner conversation with the resident agent", async () => {
  const { conversation } = Schema.decodeUnknownSync(ResidentConversation)(await elizaHandle.agentSays<unknown>("/api/conversations", { title: "Workflow actions" }));
  const messages = `/api/conversations/${encodeURIComponent(conversation.id)}/messages`;
  const timeZone = "America/New_York";
  const metadata = { observation: { view: "home", revision: 1, sensitive: false, timeZone } } satisfies TurnContext;
  const workflow = async (text: string, input: Record<string, string>, modelAnswer?: string) => {
    await elizaHandle.script({ kind: "tool", name: "WORKFLOW", input }, text);
    if (modelAnswer !== undefined) await elizaHandle.script({ kind: "text", parts: [`[answer] ${modelAnswer}`] }, text);
    const reply = Schema.decodeUnknownSync(ResidentAnswer)(await elizaHandle.agentSays<unknown>(messages, { text, metadata }));
    const ran = reply.actionResults.find(({ action }) => action === "WORKFLOW");
    if (ran === undefined) throw new Error(`The resident agent did not run WORKFLOW for ${text}`);
    return ran.data;
  };
  const morning = async () => {
    const { tasks } = Schema.decodeUnknownSync(ResidentTasks)(await elizaHandle.agentSays<unknown>("/api/scheduled-tasks?ownerVisibleOnly=1"));
    const task = tasks.find(({ promptInstructions }) => promptInstructions === "Morning check-in");
    if (task === undefined) throw new Error("The owner has no Morning check-in task");
    return task;
  };

  const before = await morning();
  await elizaHandle.agentSays<unknown>(`/api/scheduled-tasks/${encodeURIComponent(before.taskId)}/snooze`, { untilIso: new Date(Date.now() + 2_000).toISOString() });
  await vi.waitFor(async () => expect((await morning()).state).toMatchObject({ status: "fired", lastDecisionLog: "fired" }), { timeout: 90_000, interval: 1_000 });
  const listResult = await workflow("Which workflows do I have?", { action: "list" });
  expect(listResult).toMatchObject({ mutationApplied: false });
  const listed = readWorkflowList(listResult);
  expect(listed.automations).toContainEqual({ id: before.taskId, name: "Morning check-in", on: true });
  const today = new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date());
  const morningSchedule = { name: "Morning check-in", kind: "scheduled task", times: [new Intl.DateTimeFormat("en-US", { timeZone, hour: "numeric", minute: "2-digit" }).format(new Date(`${today}T08:00:00Z`)).replace(/\s+/gu, " ")] };
  const scheduledToday = async () => readWorkflowList(await workflow("Which workflows are scheduled today?", { action: "list" })).scheduled;
  const schedule = await scheduledToday();
  expect(schedule.date).toBe(today);
  expect(schedule.items).toContainEqual(morningSchedule);

  const requestedAt = Date.now();
  const run = await workflow("Run the morning check in workflow", { action: "run", workflowName: "the morning check in workflow" });
  expect(run).toMatchObject({ mutationApplied: true, automation: { id: before.taskId, name: "Morning check-in" } });
  const after = await morning();
  expect(after).toMatchObject({ taskId: before.taskId, trigger: before.trigger, state: { status: "scheduled", lastDecisionLog: "fired" } });
  expect(Date.parse(after.state.firedAt ?? "")).toBeGreaterThanOrEqual(requestedAt);
  const ranAgainAt = Date.now();
  const again = await workflow("Run the morning check-in again", { action: "run", workflowName: "the morning check-in" });
  expect(again).toMatchObject({ automation: { id: before.taskId, name: "Morning check-in" } });
  const afterAgain = await morning();
  expect(afterAgain).toMatchObject({ taskId: before.taskId, trigger: before.trigger, state: { status: "fired" } });
  expect(Date.parse(afterAgain.state.firedAt ?? "")).toBeGreaterThanOrEqual(ranAgainAt);

  const name = "Daily phone messages digest";
  const instruction = "Summarize the day's phone text messages. Say if they could not be read. Use read-only tools and post only in this conversation.";
  const cron = "0 22 * * *";
  const prompt = "Create a workflow every day at 10pm to summarize my phone text messages for the day";
  const created = await workflow(prompt, { action: "create", name, instruction, cron });
  const { triggers } = Schema.decodeUnknownSync(ResidentPrompts)(await elizaHandle.agentSays<unknown>("/api/triggers"));
  const matching = triggers.filter(({ displayName }) => displayName === name);
  const [digest] = matching;
  if (digest === undefined) throw new Error("The resident agent did not save the digest");
  expect(matching).toEqual([{ id: digest.id, displayName: name, instructions: instruction, cronExpression: cron, timezone: timeZone, enabled: true }]);
  expect(created).toMatchObject({ automation: { id: digest.id, name, on: true, cron, timeZone, instructions: instruction } });

  const refreshed = await scheduledToday();
  expect(refreshed.date).toBe(today);
  expect(refreshed.items).toEqual(expect.arrayContaining([morningSchedule, { name, times: ["10:00 PM"], kind: "scheduled prompt" }]));

  const { conversation: later } = Schema.decodeUnknownSync(ResidentConversation)(await elizaHandle.agentSays<unknown>("/api/conversations", { title: "A different conversation" }));
  const fired = `Scheduled trigger "${name}" fired. Do this now: ${instruction}`;
  const summary = "Phone text messages require the phone to be in the foreground.";
  await elizaHandle.script({ kind: "tool", name: "PROPOSE_DEVICE_ACTION", input: { operation: { type: "messages_read_recent", window: "today" } } }, fired);
  await elizaHandle.script({ kind: "text", parts: [`[answer] ${summary}\n[reported 1: "${summary}"]`] }, fired);
  const execution = await elizaHandle.agentSays<unknown>(`/api/triggers/${encodeURIComponent(digest.id)}/execute`, {});
  expect(execution).toEqual({ ok: true, result: { status: "success" } });
  const deviceReply = (await elizaHandle.asked()).flat().findLast(({ role, content }) => role === "tool" && typeof content === "string" && content.includes("PROPOSE_DEVICE_ACTION"));
  const deviceResult = Schema.decodeUnknownSync(Schema.fromJsonString(Schema.Struct({
    success: Schema.Boolean,
    effects: Schema.Array(Schema.Unknown),
    data: Schema.Struct({ actionName: Schema.String }),
  })))(deviceReply?.content);
  expect(deviceResult).toEqual({ success: false, effects: [], data: { actionName: "PROPOSE_DEVICE_ACTION" } });
  const history = Schema.decodeUnknownSync(ResidentMessages)(await elizaHandle.agentSays<unknown>(messages));
  expect(history.messages).toContainEqual({ role: "assistant", text: summary });
  const otherHistory = Schema.decodeUnknownSync(ResidentMessages)(await elizaHandle.agentSays<unknown>(`/api/conversations/${encodeURIComponent(later.id)}/messages`));
  expect(otherHistory.messages).toEqual([]);

  const program = "communications-recap-v1";
  const scopedName = "Scheduled communications recap";
  const recap = await workflow("Create a new workflow for every day a 10pm to summarize everything that happened in Slack, Telegram, email and messages for the day", {
    action: "create", name: scopedName,
    instruction: "Summarize the day's Slack, Telegram, email and phone messages. Report unavailable sources and post in this conversation.", cron,
  }, "I saved your daily recap.");
  expect(recap).toMatchObject({ mutationApplied: true, automation: { name: scopedName, cron } });
  const setup = Schema.decodeUnknownSync(ResidentMessages)(await elizaHandle.agentSays<unknown>(messages));
  const setupReply = setup.messages.at(-1);
  expect(setupReply?.role).toBe("assistant");
  expect(setupReply?.text).toContain("approve Phone Messages in Workflows");
  const stored = Schema.decodeUnknownSync(ResidentPrompts)(await elizaHandle.agentSays<unknown>("/api/triggers"));
  const scoped = stored.triggers.find(({ displayName }) => displayName === scopedName);
  if (scoped === undefined) throw new Error("The resident agent did not save the communications recap program");
  expect(scoped).toMatchObject({ cronExpression: cron, timezone: timeZone, enabled: true, program });
  expect(await elizaHandle.agentSays<unknown>(`/api/triggers/${encodeURIComponent(scoped.id)}/execute`, {}))
    .toEqual({ ok: true, result: { status: "success" } });
  const afterRecap = Schema.decodeUnknownSync(ResidentMessages)(await elizaHandle.agentSays<unknown>(messages));
  const report = afterRecap.messages.at(-1);
  expect(report?.role).toBe("assistant");
  for (const source of ["Slack", "Telegram", "Gmail", "Phone Messages"]) expect(report?.text).toContain(`${source}: unavailable`);
  const stillOther = Schema.decodeUnknownSync(ResidentMessages)(await elizaHandle.agentSays<unknown>(`/api/conversations/${encodeURIComponent(later.id)}/messages`));
  expect(stillOther.messages).toEqual([]);
}, 300_000);
