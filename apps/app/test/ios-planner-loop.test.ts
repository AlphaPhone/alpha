// spec/app/platform/index.md, "Story: Talk to the resident agent"
import type { ShownStep } from "@elizaos/agent";
import type { ClockSnapshot } from "@repo/launcher-records";
import { Effect, Stream } from "effect";
import { describe, expect, it, vi } from "vitest";
import { delivery, preparedIn } from "../src/assistant/views.vibe";
import {
  Agent,
  IosClockStore,
  IosConversationStore,
  IosNotesStore,
  IosRemindersStore,
  hydrateFromNativeStore,
  isDomainRefreshEvent,
  type ElizaDirectLlmConfig,
  type ElizaLocalLlmPlugin,
  type ElizaNativeCalendarPlugin,
  type ElizaNativeNotificationsPlugin,
  type IosAgentLiveEvent,
} from "../src/platform/index.vibe";
import { iosAgentFor } from "../src/platform/iosAgent.vibe";
import { IosElizaAgentHost, isModelIdentityQuestion, parsePlannerToolCallsFromText } from "../src/platform/iosAgentRuntime.ts";
import { directKeyBridge, type DirectStreamRequest, doneEvent, fakeNativeStore, foundationAnswer, foundationText, type FoundationToolRequest, freshIosStores, iosTurnController, nativeListeners, sseEvents, type StreamDone, streamedTokens, toolCallingFoundation } from "./fakes/ios.ts";

interface ScriptedLocalStep {
  readonly deltas?: readonly string[];
  readonly text: string;
  readonly toolCalls?: ReadonlyArray<{ readonly id?: string; readonly name: string; readonly argumentsJSON: string }>;
}

interface CapturedLocalRequest {
  readonly systemPrompt?: string;
  readonly messages?: ReadonlyArray<{ readonly role: string; readonly content: string; readonly name?: string }>;
  readonly tools?: ReadonlyArray<Record<string, unknown>>;
  readonly temperature?: number;
}

function createScriptedLocalLlm(options: {
  readonly modelId: string;
  readonly steps: readonly ScriptedLocalStep[];
  readonly captured: CapturedLocalRequest[];
  readonly embedVector?: readonly number[];
}): ElizaLocalLlmPlugin {
  const { emit, addListener } = nativeListeners();
  let index = 0;
  return {
    getCatalog: () => Promise.resolve({
      models: [],
      deviceRamBytes: 8 * 1024 * 1024 * 1024,
      freeDiskBytes: 32 * 1024 * 1024 * 1024,
      engineAvailable: true,
      activeModelId: options.modelId,
    }),
    getStatus: () => Promise.resolve({
      engineAvailable: true,
      activeModelId: options.modelId,
      state: "ready",
      loadingProgress: 1,
      error: null,
    }),
    downloadModel: () => Promise.resolve({ ok: true }),
    cancelDownload: () => Promise.resolve({ ok: true }),
    activateModel: ({ modelId }) => Promise.resolve({ ok: true, modelId }),
    unloadModel: () => Promise.resolve({ ok: true }),
    deleteModel: () => Promise.resolve({ ok: true }),
    generateStream: (req) => {
      options.captured.push({
        systemPrompt: req.systemPrompt,
        messages: req.messages,
        tools: req.tools,
        temperature: req.temperature,
      });
      const step = options.steps[Math.min(index, options.steps.length - 1)] ?? { text: "Done." };
      index += 1;
      let acc = "";
      for (const delta of step.deltas ?? (step.text ? [step.text] : [])) {
        acc += delta;
        emit("streamDelta", { streamId: req.streamId, delta, text: acc });
      }
      emit("streamDone", {
        streamId: req.streamId,
        modelId: options.modelId,
        text: step.text,
        toolCalls: step.toolCalls ?? [],
        finishReason: step.toolCalls && step.toolCalls.length > 0 ? "tool_calls" : "stop",
        aborted: false,
      });
      return Promise.resolve({ streamId: req.streamId, started: true });
    },
    abort: () => Promise.resolve({ aborted: true }),
    embed: () => Promise.resolve({ vector: options.embedVector ?? [0.2, 0.4, 0.6, 0.8] }),
    addListener,
  };
}

describe("iOS ElizaOS multi-step tool-calling planner loop and native bridges", () => {
  it('acknowledges an app open before the planner runs and keeps that cue outside its reply (spec/app/platform/index.md, "Story: Talk to the resident agent")', async () => {
    const captured: CapturedLocalRequest[] = [];
    const localLlm = createScriptedLocalLlm({
      modelId: "qwen3.5-4b-q4",
      captured,
      steps: [
        {
          deltas: ["<tool_call>\n", '{"name":"VIEWS","arguments":{"viewId":"notes"}}\n', "</tool_call>"],
          text: '<tool_call>\n{"name":"VIEWS","arguments":{"viewId":"notes"}}\n</tool_call>',
          toolCalls: [],
        },
        {
          deltas: ["I've opened ", "Notes for you."],
          text: "I've opened Notes for you.",
          toolCalls: [],
        },
      ],
    });

    const host = new IosElizaAgentHost({
      localLlm,
      ...freshIosStores(),
    });

    const chunks: string[] = [];
    const modelsAtReceipt: number[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-plan-nav/messages/stream",
        body: {
          text: "open notes",
          metadata: {
            viewClientId: "renderer-planner",
            voiceUi: { uiClientId: "renderer-planner", uiViews: ["home", "notes", "reminders"] },
          },
        },
      },
      (chunk) => {
        chunks.push(chunk);
        if (sseEvents([chunk])[0]?.type === "acknowledgment") modelsAtReceipt.push(captured.length);
      },
    );

    expect(modelsAtReceipt).toEqual([0]);
    expect(captured).toHaveLength(2);
    expect(captured[0]?.temperature).toBe(0);
    expect(captured[1]?.temperature).toBe(0.25);
    expect(captured[0]?.systemPrompt).not.toContain("Qwen 3.5 4B");
    expect(captured[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(captured[0]?.tools?.some((t) => t.name === "VIEWS")).toBe(true);
    expect(captured[1]?.messages?.some((m) => m.role === "tool" && m.name === "VIEWS" && m.content.includes("Opening Notes."))).toBe(true);

    const events = sseEvents(chunks);
    const tokens = streamedTokens(events);
    expect(tokens.join("")).toBe("I've opened Notes for you.");
    expect(tokens.some((text) => text.includes("<tool_call>"))).toBe(false);

    const done = doneEvent<StreamDone<{ readonly values: { readonly navigationBinding: { readonly viewId: string; readonly clientId: string } } }>>(events);
    expect(done.fullText).toBe("I've opened Notes for you.");
    expect(done.actionResults).toHaveLength(1);
    expect(done.actionResults[0]?.action).toBe("VIEWS");
    expect(done.actionResults[0]?.data.values.navigationBinding.viewId).toBe("notes");
    expect(done.actionResults[0]?.data.values.navigationBinding.clientId).toBe("renderer-planner");
  });

  it("chains multi-step tool calls in a single turn (Photo Graph search -> Reminder create + Views -> grounded reply)", async () => {
    const captured: CapturedLocalRequest[] = [];
    const executionOrder: string[] = [];
    const localLlm = createScriptedLocalLlm({
      modelId: "gemma-4-e2b-it-q4",
      captured,
      steps: [
        {
          text: "",
          toolCalls: [
            { id: "c1", name: "MEMORY_GRAPH_SEARCH", argumentsJSON: JSON.stringify({ query: "Zara", limit: 3 }) },
            { id: "c2", name: "MEMORY_GRAPH_INSIGHTS", argumentsJSON: "{}" },
          ],
        },
        {
          text: "",
          toolCalls: [
            {
              id: "c3",
              name: "REMINDERS_CREATE",
              argumentsJSON: JSON.stringify({ title: "Return Zara jacket", dueDate: "2026-12-02", priority: "high", notes: "$189.00 receipt" }),
            },
            {
              id: "c4",
              name: "VIEWS",
              argumentsJSON: JSON.stringify({ viewId: "reminders" }),
            },
          ],
        },
        {
          deltas: ["Found your $189 Zara receipt, added a high-priority return reminder for Dec 2, and opened Reminders."],
          text: "Found your $189 Zara receipt, added a high-priority return reminder for Dec 2, and opened Reminders.",
          toolCalls: [],
        },
      ],
    });

    const host = new IosElizaAgentHost({
      localLlm,
      photoGraph: {
        searchMemory: ({ query }) => {
          executionOrder.push(`search:${query}`);
          return Promise.resolve({
            records: [{ id: "rec-zara", kind: "receipt", title: "Zara Jacket", amountText: "$189.00", summary: "Return by Dec 2" }],
          });
        },
        getInsights: () => {
          executionOrder.push("insights");
          return Promise.resolve({ totalCount: 420, totalSpendFormatted: "$980" });
        },
        askMemory: () => Promise.resolve({ answer: "Zara $189" }),
      },
      ...freshIosStores(),
    });

    const turn = {
      text: "Check my Zara receipt and remind me to return the jacket, then open reminders",
      metadata: { viewClientId: "renderer-chain" },
    };
    const { id, roomId } = host.conversations.ensure("conv-multistep");
    const controller = await iosTurnController(host);
    await controller.bind({ id, roomId });
    const cues: string[] = [];
    let finalSteps: readonly ShownStep[] = [];
    const result = await controller.send(turn, {
      stream: {
        onAcknowledgment: (text) => cues.push(text),
        onNarration: (text) => cues.push(text),
        onSteps: (steps) => { finalSteps = steps; },
      },
    });
    expect(result.kind).toBe("Replied");
    if (result.kind !== "Replied") throw new Error(result.kind);
    expect(cues).toEqual([
      expect.stringContaining("search your photo library"),
      expect.stringContaining("add the reminder"),
      expect.stringContaining("open Reminders"),
    ]);
    const path = `/api/conversations/${id}/messages`;
    const repeated = { ...turn, clientMessageId: result.clientMessageId };
    const replay: string[] = [];
    await host.stream({ method: "POST", path: path + "/stream", body: repeated }, (chunk) => replay.push(chunk));
    expect(sseEvents(replay).map((event) => event.type)).toEqual(["token", "done"]);
    expect(finalSteps).toEqual([
      { name: "MEMORY_GRAPH_SEARCH", label: "Using Photos", status: "done" },
      { name: "MEMORY_GRAPH_INSIGHTS", label: "Using Photos", status: "done" },
      { name: "REMINDERS_CREATE", label: "Using Reminders", status: "done" },
      { name: "VIEWS", label: "Using Reminders", status: "proposed" },
    ]);
    const res = await host.request({ method: "POST", path, body: repeated });

    const data = res.data as {
      readonly text: string;
      readonly actionResults: ReadonlyArray<{
        readonly action: string;
        readonly data: { readonly values?: { readonly navigationBinding?: { readonly viewId: string; readonly clientId: string } } };
      }>;
    };

    expect(captured).toHaveLength(3);
    expect(captured[0]?.temperature).toBe(0);
    expect(captured[2]?.temperature).toBe(0.25);
    expect(captured[0]?.systemPrompt).not.toContain("Gemma 4 E2B");
    expect(captured[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(executionOrder).toEqual(["search:Zara", "insights"]);
    expect(data.text).toBe("Found your $189 Zara receipt, added a high-priority return reminder for Dec 2, and opened Reminders.");
    expect(data.actionResults.map((r) => r.action)).toEqual([
      "MEMORY_GRAPH_SEARCH",
      "MEMORY_GRAPH_INSIGHTS",
      "REMINDERS_CREATE",
      "VIEWS",
    ]);
    expect(data.actionResults[3]?.data.values?.navigationBinding).toMatchObject({
      viewId: "reminders",
      clientId: "renderer-chain",
    });

    const reminders = host.reminders.snapshot().items;
    expect(reminders.some((item) => item.title === "Return Zara jacket" && item.priority === "high" && item.dueDate === "2026-12-02")).toBe(true);
  });

  it("deduplicates identical calls in one step and caps loops at 6 steps with a final tool-free summary turn", async () => {
    const captured: CapturedLocalRequest[] = [];
    const localLlm = createScriptedLocalLlm({
      modelId: "qwen3.5-4b-q4",
      captured,
      steps: [
        {
          text: "",
          toolCalls: [
            { id: "dup1", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Coffee", body: "Oat latte" }) },
            { id: "dup2", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ body: "Oat latte", title: "Coffee" }) },
          ],
        },
        { text: "", toolCalls: [{ id: "s2", name: "NOTES_LIST", argumentsJSON: JSON.stringify({ limit: 2 }) }] },
        { text: "", toolCalls: [{ id: "s3", name: "NOTES_LIST", argumentsJSON: JSON.stringify({ limit: 3 }) }] },
        { text: "", toolCalls: [{ id: "s4", name: "NOTES_LIST", argumentsJSON: JSON.stringify({ limit: 4 }) }] },
        { text: "", toolCalls: [{ id: "s5", name: "NOTES_LIST", argumentsJSON: JSON.stringify({ limit: 5 }) }] },
        { text: "", toolCalls: [{ id: "s6", name: "NOTES_LIST", argumentsJSON: JSON.stringify({ limit: 6 }) }] },
        { text: "Summary after max tool steps: created Coffee note.", toolCalls: [] },
      ],
    });

    const host = new IosElizaAgentHost({
      localLlm,
      ...freshIosStores(),
    });

    const res = await host.request({
      method: "POST",
      path: "/api/conversations/conv-cap/messages",
      body: { text: "Create a coffee note and check notes repeatedly" },
    });
    const data = res.data as { readonly text: string; readonly actionResults: ReadonlyArray<{ readonly action: string }> };

    expect(host.notes.snapshot().notes.filter((n) => n.title === "Coffee")).toHaveLength(1);
    expect(captured).toHaveLength(7);
    expect(captured[6]?.tools).toBeUndefined();
    expect(data.text).toBe("Summary after max tool steps: created Coffee note.");
    expect(data.actionResults).toHaveLength(6);
  });

  it("executes Apple FoundationModels generateWithTools end-to-end with dynamic system prompt and tool round-trip", async () => {
    const toolCallsCaptured: FoundationToolRequest[] = [];

    const foundationWithTools = toolCallingFoundation({
      generateWithTools: (options) => {
        toolCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          messages: options.messages,
          tools: options.tools,
        });
        const hasToolMsg = options.messages.some((m) => m.role === "tool" && m.name === "NOTES_CREATE");
        if (!hasToolMsg) {
          return foundationAnswer("", "tool_calls", [{ id: "afm-call-1", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Groceries", body: "Matcha and lemons", color: "green" }) }]);
        }
        return foundationAnswer("I saved your Groceries note.", "stop");
      },
      embed: () => Promise.resolve({ vector: [0.3, 0.6, 0.9] }),
    });

    const host = new IosElizaAgentHost({
      foundationModel: foundationWithTools,
      ...freshIosStores(),
    });

    const sseChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-afm-tools/messages/stream",
        body: { text: "Add a green Groceries note with Matcha and lemons" },
      },
      (chunk) => sseChunks.push(chunk),
    );

    expect(toolCallsCaptured).toHaveLength(2);
    expect(toolCallsCaptured[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(toolCallsCaptured[0]?.tools.map((t) => t.name)).toContain("NOTES_CREATE");
    expect(toolCallsCaptured[1]?.messages.some((m) => m.role === "tool" && m.name === "NOTES_CREATE")).toBe(true);
    expect(host.notes.snapshot().notes.some((n) => n.title === "Groceries" && n.body === "Matcha and lemons" && n.color === "green")).toBe(true);
    expect(sseChunks.some((c) => c.includes("I saved your Groceries note."))).toBe(true);
  });

  it("parses Gemma 4, Qwen 3.5 XML/JSON, and fenced JSON tool calls cleanly without leaking thoughts", () => {
    const allowed = new Set(["VIEWS", "NOTES_LIST", "CLOCK_STATE", "REMINDERS_CREATE", "CALENDAR_LIST"]);

    const gemma = parsePlannerToolCallsFromText(
      '<|thought|>need photos<|thought|><|tool_call>call:VIEWS{viewId:<|"|>photos<|"|>}<tool_call|>',
      allowed,
    );
    expect(gemma.visibleText).toBe("");
    expect(gemma.toolCalls).toHaveLength(1);
    expect(gemma.toolCalls[0]?.name).toBe("VIEWS");
    expect(gemma.toolCalls[0]?.arguments).toEqual({ viewId: "photos" });

    const qwenXml = parsePlannerToolCallsFromText(
      "<think>adding reminder</think><tool_call><function=REMINDERS_CREATE><parameter=title>Buy coffee</parameter></function></tool_call>",
      allowed,
    );
    expect(qwenXml.visibleText).toBe("");
    expect(qwenXml.toolCalls[0]?.name).toBe("REMINDERS_CREATE");
    expect(qwenXml.toolCalls[0]?.arguments).toEqual({ title: "Buy coffee" });

    const fenced = parsePlannerToolCallsFromText(
      '```json\n{"tool_calls":[{"name":"CALENDAR_LIST","arguments":{"limit":5}}]}\n```',
      allowed,
    );
    expect(fenced.visibleText).toBe("");
    expect(fenced.toolCalls[0]?.name).toBe("CALENDAR_LIST");
    expect(fenced.toolCalls[0]?.arguments).toEqual({ limit: 5 });
  });

  it("hydrates and migrates ElizaNativeStore SQLite state and mirrors subsequent writes", async () => {
    const initialNotesPayload = JSON.stringify({
      notes: [
        {
          id: "sqlite-note-1",
          title: "Persisted in SQLite",
          body: "Survived reload beyond 5MB localStorage",
          color: "yellow",
          createdAt: "2026-12-01T00:00:00.000Z",
          updatedAt: "2026-12-01T00:00:00.000Z",
        },
      ],
      trash: [],
      revision: 3,
    });
    const fakeSql = fakeNativeStore({
      "alpha.ios.eliza.v1.notes": initialNotesPayload,
    });

    const host = new IosElizaAgentHost({
      nativeStore: fakeSql.bridge,
    });
    const hydration = await host.hydrateFromNativeStore();
    expect(hydration.available).toBe(true);
    expect(hydration.hydratedKeys).toContain("notes");
    expect(host.notes.snapshot().notes.some((n) => n.id === "sqlite-note-1" && n.title === "Persisted in SQLite")).toBe(true);

    host.notes.interact("create-note", { title: "Mirrored Note", body: "Written through" });
    host.reminders.createItem({ title: "Mirrored Reminder" });
    host.clock.createTimer({ durationMs: 60_000, label: "Tea" });
    host.conversations.append("conv-sql", [{ id: "m1", role: "user", text: "Hi SQLite", timestamp: 1000 }], "Hi SQLite");

    await Promise.resolve();
    expect(fakeSql.data.get("alpha.ios.eliza.v1.notes")).toContain("Mirrored Note");
    expect(fakeSql.data.get("alpha.ios.eliza.v1.reminders")).toContain("Mirrored Reminder");
    expect(fakeSql.data.get("alpha.ios.eliza.v1.clock")).toContain("Tea");
    expect(fakeSql.data.get("alpha.ios.eliza.v1.conversations")).toContain("Hi SQLite");

    const emptySql = fakeNativeStore();
    const prePopulatedNotes = new IosNotesStore();
    prePopulatedNotes.interact("create-note", { title: "Local Before Migration", body: "Migrate me" });
    const migration = await hydrateFromNativeStore({ notes: prePopulatedNotes }, emptySql.bridge);
    expect(migration.available).toBe(true);
    expect(migration.migratedKeys).toContain("notes");
    expect(emptySql.data.get("alpha.ios.eliza.v1.notes")).toContain("Local Before Migration");
  });

  it("schedules and cancels ElizaNativeNotifications for CLOCK_TIMER and CLOCK_ALARM and wires ElizaNativeCalendar", async () => {
    const scheduledNotifications: Array<{ readonly id: string; readonly title: string; readonly body: string; readonly fireAtMs: number }> = [];
    const cancelledNotifications: string[] = [];
    let permissionCalls = 0;

    const notifications: ElizaNativeNotificationsPlugin = {
      requestPermission: () => {
        permissionCalls += 1;
        return Promise.resolve({ granted: true });
      },
      scheduleNotification: (opts) => {
        scheduledNotifications.push(opts);
        return Promise.resolve({ ok: true });
      },
      cancelNotification: ({ id }) => {
        cancelledNotifications.push(id);
        return Promise.resolve({ ok: true });
      },
    };

    const createdEvents: Array<{ readonly title: string; readonly startMs: number; readonly endMs: number; readonly location?: string }> = [];
    const calendar: ElizaNativeCalendarPlugin = {
      listEvents: () => Promise.resolve({
        available: true,
        events: [
          {
            id: "evt-1",
            title: "Design Sync",
            startMs: Date.parse("2026-12-01T17:00:00.000Z"),
            endMs: Date.parse("2026-12-01T17:30:00.000Z"),
            location: "Room B",
          },
        ],
      }),
      createEvent: (opts) => {
        createdEvents.push(opts);
        return Promise.resolve({ ok: true, id: "evt-created-1" });
      },
    };

    const captured: CapturedLocalRequest[] = [];
    const localLlm = createScriptedLocalLlm({
      modelId: "qwen3.5-4b-q4",
      captured,
      steps: [
        {
          text: "",
          toolCalls: [
            { id: "t1", name: "CLOCK_TIMER", argumentsJSON: JSON.stringify({ action: "create", durationSeconds: 180, label: "Pasta" }) },
            { id: "t2", name: "CLOCK_ALARM", argumentsJSON: JSON.stringify({ action: "create", hour: 6, minute: 45, label: "Gym" }) },
            { id: "t3", name: "CALENDAR_LIST", argumentsJSON: "{}" },
            {
              id: "t4",
              name: "CALENDAR_CREATE",
              argumentsJSON: JSON.stringify({
                title: "Coffee Chat",
                startIso: "2026-12-02T15:00:00.000Z",
                endIso: "2026-12-02T15:30:00.000Z",
                location: "Blue Bottle",
              }),
            },
          ],
        },
        {
          text: "Scheduled your Pasta timer, 6:45 AM Gym alarm, checked Design Sync, and booked Coffee Chat.",
          toolCalls: [],
        },
      ],
    });

    const host = new IosElizaAgentHost({
      localLlm,
      notifications,
      calendar,
      ...freshIosStores(),
    });

    const turnRes = await host.request({
      method: "POST",
      path: "/api/conversations/conv-native-bridges/messages",
      body: { text: "Set a 3 minute pasta timer, 6:45 am gym alarm, check calendar, and book Coffee Chat" },
    });
    expect((turnRes.data as { readonly text: string }).text).toContain("Coffee Chat");

    expect(permissionCalls).toBe(1);
    expect(scheduledNotifications).toHaveLength(2);
    expect(scheduledNotifications[0]?.id).toMatch(/^timer-/);
    expect(scheduledNotifications[0]?.title).toBe("Timer: Pasta");
    expect(scheduledNotifications[0]?.fireAtMs).toBeGreaterThan(Date.now());
    expect(scheduledNotifications[1]?.id).toMatch(/^alarm-/);
    expect(scheduledNotifications[1]?.title).toBe("Gym");

    const timerId = host.clock.snapshot().timers[0]?.id ?? "";
    const alarmId = host.clock.snapshot().alarms[0]?.id ?? "";

    // spec/kit/merge.md, "Story: Keep one copy of what both sides change": Clock saves what it knows, then moves, stops and deletes what the agent made
    const sync = async (body: Record<string, unknown>) => {
      const { alarms, timers } = (await host.request({ method: "PUT", path: "/api/alpha/clock", body })).data as ClockSnapshot;
      return { alarms: alarms.map(({ id }) => id), timers: timers.map(({ id }) => id) };
    };
    const [alarm] = host.clock.snapshot().alarms;
    const movedTo = Date.now() + 3_600_000;
    expect(await sync({ alarms: [], timers: [], deletedAlarmIds: [], deletedTimerIds: [] })).toEqual({ alarms: [alarmId], timers: [timerId] });
    expect(await sync({ alarms: [{ ...alarm, fireAtMs: movedTo, revision: 2 }] })).toEqual({ alarms: [alarmId], timers: [timerId] });
    await vi.waitFor(() => expect(scheduledNotifications.slice(2).map(({ id, fireAtMs }) => [id, fireAtMs])).toEqual([[`alarm-${alarmId}`, movedTo]]));
    expect(cancelledNotifications).toEqual([]);

    await host.request({ method: "DELETE", path: `/api/alpha/clock/timers/${timerId}` });
    await host.request({ method: "DELETE", path: `/api/alpha/clock/alarms/${alarmId}` });
    expect(cancelledNotifications).toEqual([`timer-${timerId}`, `alarm-${alarmId}`]);

    const later = host.clock.createAlarm({ hour: 7, minute: 30 });
    const tea = host.clock.createTimer({ durationMs: 60_000 });
    expect(await sync({ timers: [{ ...tea, status: "paused", endAtMs: null, revision: 2 }], deletedAlarmIds: [later.id] })).toEqual({ alarms: [], timers: [tea.id] });
    await vi.waitFor(() => expect(cancelledNotifications.slice(2)).toEqual([`alarm-${later.id}`, `timer-${tea.id}`]));
    expect(await sync({ deletedTimerIds: [tea.id] })).toEqual({ alarms: [], timers: [] });

    expect(createdEvents).toHaveLength(1);
    expect(createdEvents[0]?.title).toBe("Coffee Chat");
    expect(createdEvents[0]?.location).toBe("Blue Bottle");

    const calHttp = await host.request({ method: "GET", path: "/api/calendar/events" });
    const calData = calHttp.data as { readonly available: boolean; readonly events: ReadonlyArray<{ readonly id: string; readonly title: string }> };
    expect(calData.available).toBe(true);
    expect(calData.events[0]).toMatchObject({ id: "evt-1", title: "Design Sync" });
  });

  it('keeps a JSON example in its answer and reads plain dates as the owner\'s own days (spec/app/platform/index.md, "Story: Talk to the resident agent")', async () => {
    vi.stubEnv("TZ", "America/Los_Angeles");
    vi.useFakeTimers({ toFake: ["Date"], now: new Date("2026-12-23T01:30:00.000Z") });
    try {
      const answer = 'A JSON array looks like this:\n\n```json\n[{"name":"Alice","age":30},{"name":"Bob","age":25}]\n```\n\nEach entry is an object.';
      const captured: CapturedLocalRequest[] = [];
      const ranges: Array<{ readonly startMs: number; readonly endMs: number }> = [];
      const host = new IosElizaAgentHost({
        localLlm: createScriptedLocalLlm({
          modelId: "qwen3.5-4b-q4",
          captured,
          steps: [
            { text: answer },
            { text: "", toolCalls: [{ id: "day", name: "CALENDAR_LIST", argumentsJSON: JSON.stringify({ startIso: "2026-12-25", endIso: "2026-12-26" }) }] },
            { text: "Nothing on Christmas." },
          ],
        }),
        calendar: {
          listEvents: ({ startMs, endMs }) => {
            ranges.push({ startMs, endMs });
            return Promise.resolve({ available: true, events: [] });
          },
          createEvent: () => Promise.resolve({ ok: false }),
        },
        ...freshIosStores(),
      });
      const ask = async (text: string) => (await host.request({
        method: "POST",
        path: "/api/conversations/conv-plain-text/messages",
        body: { text },
      })).data as { readonly text: string; readonly actionResults?: readonly unknown[] };

      const explained = await ask("Explain what a JSON array of people looks like");
      expect(captured.map((request) => request.tools)).toEqual([undefined]);
      expect(captured[0]?.systemPrompt).toContain("Date: 2026-12-22.");
      expect({ text: explained.text, actions: explained.actionResults ?? [] }).toEqual({ text: answer, actions: [] });

      await ask("What's on my calendar on Christmas?");
      expect(ranges).toEqual([{ startMs: Date.parse("2026-12-25T08:00:00.000Z"), endMs: Date.parse("2026-12-26T08:00:00.000Z") }]);
    } finally {
      vi.useRealTimers();
      vi.unstubAllEnvs();
    }
  });

  it("supports Notes, Reminders, Clock delete, and unavailable Calendar tools cleanly via planner steps", async () => {
    const notesStore = new IosNotesStore();
    const createdNote = notesStore.interact("create-note", { title: "Draft", body: "Initial" }).note;
    const remindersStore = new IosRemindersStore();
    const createdRem = remindersStore.createItem({ title: "Pay rent" });
    const clockStore = new IosClockStore();
    const createdTimer = clockStore.createTimer({ durationMs: 120_000, label: "Eggs" });
    const cancelled: string[] = [];

    const captured: CapturedLocalRequest[] = [];
    const localLlm = createScriptedLocalLlm({
      modelId: "qwen3.5-4b-q4",
      captured,
      steps: [
        {
          text: "",
          toolCalls: [
            { id: "n1", name: "NOTES_GET", argumentsJSON: JSON.stringify({ id: createdNote?.id ?? "" }) },
            { id: "n2", name: "NOTES_UPDATE", argumentsJSON: JSON.stringify({ id: createdNote?.id ?? "", title: "Final Draft", body: "Updated" }) },
            { id: "r1", name: "REMINDERS_COMPLETE", argumentsJSON: JSON.stringify({ id: createdRem.id }) },
            { id: "c1", name: "CLOCK_TIMER", argumentsJSON: JSON.stringify({ action: "delete", id: createdTimer.id }) },
            { id: "cal1", name: "CALENDAR_LIST", argumentsJSON: "{}" },
          ],
        },
        {
          text: "",
          toolCalls: [
            { id: "n3", name: "NOTES_DELETE", argumentsJSON: JSON.stringify({ id: createdNote?.id ?? "" }) },
            { id: "r2", name: "REMINDERS_DELETE", argumentsJSON: JSON.stringify({ id: createdRem.id }) },
          ],
        },
        {
          text: "Updated and cleaned up your Draft note, completed and removed Pay rent, cancelled your Eggs timer, and noted calendar is unavailable.",
          toolCalls: [],
        },
      ],
    });

    const host = new IosElizaAgentHost({
      localLlm,
      notifications: {
        requestPermission: () => Promise.resolve({ granted: true }),
        scheduleNotification: () => Promise.resolve({ ok: true }),
        cancelNotification: ({ id }) => {
          cancelled.push(id);
          return Promise.resolve({ ok: true });
        },
      },
      notes: notesStore,
      clock: clockStore,
      reminders: remindersStore,
      conversations: new IosConversationStore(),
    });

    const controller = await iosTurnController(host);
    const { id, roomId } = host.conversations.ensure("conv-crud");
    await controller.bind({ id, roomId });
    const cues: string[] = [];
    let finalSteps: readonly ShownStep[] = [];
    const result = await controller.send(
      { text: "Clean up my draft note, rent reminder, eggs timer, and check calendar without a cue" },
      { stream: {
        onAcknowledgment: (text) => cues.push(text),
        onNarration: (text) => cues.push(text),
        onSteps: (steps) => { finalSteps = steps; },
      } },
    );
    expect(result.kind).toBe("Replied");
    if (result.kind !== "Replied") throw new Error(result.kind);
    expect(cues).toEqual([]);
    expect(finalSteps).toContainEqual({ name: "CALENDAR_LIST", label: "Using Calendar", status: "not_done" });
    expect(result.reply.text).toContain("Eggs timer");
    expect(notesStore.snapshot().notes.some((n) => n.id === createdNote?.id)).toBe(false);
    expect((notesStore.snapshot().trash ?? []).some((t) => t.note.title === "Final Draft")).toBe(true);
    expect(remindersStore.snapshot().items.some((i) => i.id === createdRem.id)).toBe(false);
    expect(clockStore.snapshot().timers).toHaveLength(0);
    expect(cancelled).toEqual([`timer-${createdTimer.id}`]);
    const calendar = result.reply.actionResults.find(({ action }) => action === "CALENDAR_LIST");
    expect(calendar?.data).toMatchObject({ success: false, available: false });

    const calHttp = await host.request({ method: "GET", path: "/api/calendar/events" });
    expect(calHttp.data).toEqual({ available: false, events: [] });
  });

  it("retries context_limit on Step 0 WITH tools intact and trimmed history, and satisfies assistant.vibe VIEWS navigationBinding", async () => {
    const toolStepRequests: FoundationToolRequest[] = [];
    let generateFallbackCalls = 0;

    const contextLimitRecoveringModel = toolCallingFoundation({
      generate: () => {
        generateFallbackCalls += 1;
        return foundationText("Should not strip tools on context_limit.");
      },
      generateWithTools: (options) => {
        toolStepRequests.push({
          systemPrompt: options.systemPrompt,
          messages: options.messages,
          tools: options.tools,
        });
        if (toolStepRequests.length === 1) {
          return foundationAnswer("", "context_limit");
        }
        return foundationAnswer("", "tool_calls", [{ id: "afm-nav-home", name: "VIEWS", argumentsJSON: JSON.stringify({ viewId: "home" }) }]);
      },
    });

    const conversations = new IosConversationStore();
    const longFiller = "x".repeat(360);
    conversations.append(
      "conv-ctx-limit",
      [
        { id: "h1", role: "user", text: "Old turn 1", timestamp: 1000 },
        { id: "h2", role: "assistant", text: "Old reply 1", timestamp: 1001 },
        { id: "h3", role: "user", text: `Long turn ${longFiller}`, timestamp: 1002 },
        { id: "h4", role: "assistant", text: "I couldn't answer that directly on-device — try rephrasing.", timestamp: 1003 },
        { id: "h5", role: "user", text: "Turn 3", timestamp: 1004 },
        { id: "h6", role: "assistant", text: "Reply 3", timestamp: 1005 },
        { id: "h7", role: "user", text: "Turn 4", timestamp: 1006 },
        { id: "h8", role: "assistant", text: "Reply 4", timestamp: 1007 },
      ],
      "Old turn 1",
    );

    const host = new IosElizaAgentHost({
      foundationModel: contextLimitRecoveringModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations,
    });

    const viewsMetadata = delivery("renderer-assistant-vibe", ["home", "notes", "reminders"]);
    const sseChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-ctx-limit/messages/stream",
        body: { text: "Go home", metadata: viewsMetadata },
      },
      (chunk) => sseChunks.push(chunk),
    );

    expect(generateFallbackCalls).toBe(0);
    expect(toolStepRequests).toHaveLength(2);
    expect((toolStepRequests[0]?.systemPrompt ?? "").length).toBeLessThanOrEqual(650);
    expect(toolStepRequests[0]?.messages).toHaveLength(5);
    expect(toolStepRequests[0]?.messages.slice(0, 4).every((m) => m.content.length <= 240)).toBe(true);
    expect(toolStepRequests[0]?.messages.some((m) => m.content.includes("I couldn't answer that"))).toBe(false);
    expect(toolStepRequests[0]?.tools.some((t) => t.name === "VIEWS")).toBe(true);

    expect(toolStepRequests[1]?.messages).toEqual([{ role: "user", content: "Go home" }]);
    expect(toolStepRequests[1]?.tools.length).toBe(toolStepRequests[0]?.tools.length);
    expect(toolStepRequests[1]?.tools.some((t) => t.name === "VIEWS")).toBe(true);

    const events = sseEvents(sseChunks);
    const done = doneEvent<StreamDone>(events);
    expect(done.fullText).toBe("Going Home.");

    const handoff = preparedIn(done.actionResults, "renderer-assistant-vibe");
    expect(handoff).toBeDefined();
    expect(handoff?.navigationBinding).toMatchObject({
      clientId: "renderer-assistant-vibe",
      viewId: "home",
      viewType: "gui",
      installationId: "alpha-ios-1",
    });
    expect(handoff?.navigationBinding.requestId).toMatch(/^ios-nav-/);
    expect(preparedIn(done.actionResults, "other-renderer")).toBeUndefined();
  });

  it("performs clean guardrail retry without tools only when Step 0 finishes with guardrail", async () => {
    const toolCalls: number[] = [];
    const plainPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }> = [];

    const guardrailModel = toolCallingFoundation({
      generate: (options) => {
        plainPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
        return foundationText("Clean guardrail recovery reply.");
      },
      generateWithTools: (options) => {
        toolCalls.push(options.tools.length);
        return foundationAnswer("", "guardrail");
      },
    });

    const host = new IosElizaAgentHost({
      foundationModel: guardrailModel,
      ...freshIosStores(),
    });

    const res = await host.request({
      method: "POST",
      path: "/api/conversations/conv-guardrail-tool-retry/messages",
      body: { text: "Tell me a fun fact" },
    });
    const data = res.data as { readonly text: string };
    expect(data.text).toBe("Clean guardrail recovery reply.");
    expect(toolCalls).toHaveLength(1);
    expect(toolCalls[0]).toBeGreaterThan(0);
    expect(plainPrompts).toHaveLength(1);
    expect(plainPrompts[0]?.prompt).toBe("Tell me a fun fact");
    expect(plainPrompts[0]?.systemPrompt).not.toContain("Available tools:");
  });

  it("falls back to executed action summaries when Step 1 returns greeting-only or empty after mutations, while preserving read-tool synthesis", async () => {
    const step1Replies: ReadonlyArray<{ readonly text: string; readonly finishReason: string }> = [
      { text: "Hi! How can I help you?", finishReason: "stop" },
      { text: "", finishReason: "error" },
    ];
    let mutationTurn = 0;

    const foundationMutationModel = toolCallingFoundation({
      generate: () => foundationText("", "error"),
      generateWithTools: (options) => {
        const hasToolMsg = options.messages.some((m) => m.role === "tool");
        if (!hasToolMsg) {
          const userMsg = options.messages[options.messages.length - 1]?.content ?? "";
          if (userMsg.includes("Milk")) {
            return foundationAnswer("", "tool_calls", [{ id: "m-note", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Milk", body: "Oat milk" }) }]);
          }
          if (userMsg.includes("package")) {
            return foundationAnswer("", "tool_calls", [{ id: "m-rem", name: "REMINDERS_CREATE", argumentsJSON: JSON.stringify({ title: "Pick up package" }) }]);
          }
          return foundationAnswer("", "tool_calls", [{ id: "m-search", name: "MEMORY_GRAPH_SEARCH", argumentsJSON: JSON.stringify({ query: "Zara" }) }]);
        }
        if (options.messages.some((m) => m.role === "tool" && m.name === "MEMORY_GRAPH_SEARCH")) {
          if (!options.messages.some((m) => m.role === "tool" && m.name === "REMINDERS_CREATE")) {
            return Promise.resolve({
              text: "",
              toolCalls: [
                { id: "m-chain-rem", name: "REMINDERS_CREATE", argumentsJSON: JSON.stringify({ title: "Return Zara receipt" }) },
                { id: "m-chain-view", name: "VIEWS", argumentsJSON: JSON.stringify({ viewId: "reminders" }) },
              ],
              engine: "Apple FoundationModels (On-Device)",
              available: true,
              finishReason: "tool_calls",
            });
          }
          return foundationAnswer("Found your Zara receipt, created the return reminder, and opened Reminders.", "stop");
        }
        const reply = step1Replies[mutationTurn] ?? { text: "", finishReason: "error" };
        mutationTurn += 1;
        return Promise.resolve({
          text: reply.text,
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: reply.finishReason,
        });
      },
    });

    const host = new IosElizaAgentHost({
      foundationModel: foundationMutationModel,
      photoGraph: {
        searchMemory: () => Promise.resolve({ records: [{ id: "r1", title: "Zara Receipt", amountText: "$89" }] }),
        getInsights: () => Promise.resolve({ totalCount: 1 }),
        askMemory: () => Promise.resolve({ answer: "$89" }),
      },
      ...freshIosStores(),
    });

    const greetingStreamChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-greeting-guard/messages/stream",
        body: { text: "Create a note called Milk with Oat milk" },
      },
      (chunk) => greetingStreamChunks.push(chunk),
    );
    const greetingEvents = sseEvents(greetingStreamChunks);
    expect(greetingEvents.some((e) => typeof e.text === "string" && e.text.includes("How can I help"))).toBe(false);
    const greetingDone = greetingEvents.find((e) => e.type === "done") as { readonly fullText: string };
    expect(greetingDone.fullText).toContain("Milk");

    const emptyStep1Res = await host.request({
      method: "POST",
      path: "/api/conversations/conv-empty-step1/messages",
      body: { text: "Remind me to pick up package" },
    });
    const emptyStep1Text = (emptyStep1Res.data as { readonly text: string }).text;
    expect(emptyStep1Text).toBe('Added reminder: "Pick up package".');
    expect(emptyStep1Text).not.toContain("couldn't answer");

    const chainRes = await host.request({
      method: "POST",
      path: "/api/conversations/conv-chain-afm/messages",
      body: {
        text: "Find my Zara receipt, add a reminder, and open reminders",
        metadata: delivery("renderer-chain-afm", ["home", "reminders", "photos"]),
      },
    });
    const chainData = chainRes.data as {
      readonly text: string;
      readonly actionResults: ReadonlyArray<{ readonly action: string; readonly data: unknown }>;
    };
    expect(chainData.text).toBe("Found your Zara receipt, created the return reminder, and opened Reminders.");
    expect(chainData.actionResults.map((r) => r.action)).toEqual([
      "MEMORY_GRAPH_SEARCH",
      "REMINDERS_CREATE",
      "VIEWS",
    ]);
    expect(preparedIn(chainData.actionResults, "renderer-chain-afm")?.navigationBinding.viewId).toBe("reminders");
  });

  it("chains Direct-Key multi-step tool calls (MEMORY_GRAPH_SEARCH -> NOTES_CREATE + VIEWS) preserving assistant toolCalls, toolCallId, and 8-turn/400-char history", async () => {
    const captured: DirectStreamRequest[] = [];
    const { emit, addListener } = nativeListeners();
    const config: ElizaDirectLlmConfig = {
      enabled: true,
      configured: true,
      provider: "cerebras",
      baseUrl: "https://api.cerebras.ai/v1",
      model: "qwen-3.8-27b",
      maskedKey: "csk-...7777",
    };

    let step = 0;
    const directLlm = directKeyBridge(config, 38, {
      generateStream: (req) => {
        captured.push({
          systemPrompt: req.systemPrompt,
          messages: req.messages,
          tools: req.tools,
        });
        step += 1;
        if (step === 1) {
          emit("streamDone", {
            streamId: req.streamId,
            text: "",
            toolCalls: [
              { id: "call_mem_1", name: "MEMORY_GRAPH_SEARCH", argumentsJSON: JSON.stringify({ query: "Tokyo flight", limit: 3 }) },
            ],
            finishReason: "tool_calls",
          });
          return Promise.resolve({ streamId: req.streamId, started: true });
        }
        if (step === 2) {
          emit("streamDone", {
            streamId: req.streamId,
            text: '<tool_call>{"name":"VIEWS","arguments":{"viewId":"notes"}}</tool_call>',
            toolCalls: [
              {
                id: "call_note_2",
                name: "NOTES_CREATE",
                argumentsJSON: JSON.stringify({ title: "Tokyo Flight", body: "JL001 departs 11:45 AM from SFO", color: "green" }),
              },
            ],
            finishReason: "tool_calls",
          });
          return Promise.resolve({ streamId: req.streamId, started: true });
        }
        emit("streamDelta", { streamId: req.streamId, delta: "Saved your Tokyo Flight note ", text: "Saved your Tokyo Flight note " });
        emit("streamDelta", { streamId: req.streamId, delta: "and opened Notes.", text: "Saved your Tokyo Flight note and opened Notes." });
        emit("streamDone", {
          streamId: req.streamId,
          text: "Saved your Tokyo Flight note and opened Notes.",
          toolCalls: [],
          finishReason: "stop",
        });
        return Promise.resolve({ streamId: req.streamId, started: true });
      },
      addListener,
    });

    const conversations = new IosConversationStore();
    const longMsg = "a".repeat(320);
    conversations.append(
      "conv-direct-chain",
      [
        { id: "d1", role: "user", text: `History 1 ${longMsg}`, timestamp: 1001 },
        { id: "d2", role: "assistant", text: "Reply 1", timestamp: 1002 },
        { id: "d3", role: "user", text: "History 2", timestamp: 1003 },
        { id: "d4", role: "assistant", text: "Reply 2", timestamp: 1004 },
        { id: "d5", role: "user", text: "History 3", timestamp: 1005 },
        { id: "d6", role: "assistant", text: "Reply 3", timestamp: 1006 },
        { id: "d7", role: "user", text: "History 4", timestamp: 1007 },
        { id: "d8", role: "assistant", text: "Reply 4", timestamp: 1008 },
      ],
      "History 1",
    );

    const host = new IosElizaAgentHost({
      directLlm,
      photoGraph: {
        searchMemory: () => Promise.resolve({
          records: [{ id: "rec-jl001", kind: "ticket", title: "JL001 SFO to HND", summary: "Departs 11:45 AM from SFO" }],
        }),
        getInsights: () => Promise.resolve({ totalCount: 12 }),
        askMemory: () => Promise.resolve({ answer: "JL001 departs 11:45 AM" }),
      },
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations,
    });

    const sseChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-direct-chain/messages/stream",
        body: {
          text: "Find my Tokyo flight, save a note with the details, and open Notes",
          metadata: delivery("renderer-direct", ["home", "notes", "photos"]),
        },
      },
      (chunk) => sseChunks.push(chunk),
    );

    expect(captured).toHaveLength(3);
    expect(captured[0]?.systemPrompt).not.toContain("Cerebras");
    expect(captured[0]?.systemPrompt).not.toContain("qwen-3.8-27b");
    expect(captured[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(captured[0]?.tools?.length).toBeGreaterThanOrEqual(19);
    expect(captured[0]?.messages).toHaveLength(9);
    expect(captured[0]?.messages[0]?.content.length).toBeGreaterThan(240);
    expect(captured[0]?.messages[0]?.content.length).toBeLessThanOrEqual(400);

    const step2Assistant = captured[1]?.messages.find((m) => m.role === "assistant" && Array.isArray(m.toolCalls));
    expect(step2Assistant?.toolCalls).toEqual([
      { id: "call_mem_1", name: "MEMORY_GRAPH_SEARCH", argumentsJSON: JSON.stringify({ query: "Tokyo flight", limit: 3 }) },
    ]);
    const step2Tool = captured[1]?.messages.find((m) => m.role === "tool" && m.toolCallId === "call_mem_1");
    expect(step2Tool?.name).toBe("MEMORY_GRAPH_SEARCH");
    expect(step2Tool?.content).toContain("JL001");

    const step3ToolCalls = captured[2]?.messages
      .filter((m) => m.role === "assistant" && Array.isArray(m.toolCalls))
      .flatMap((m) => m.toolCalls ?? []);
    expect(step3ToolCalls.map((tc) => tc.name)).toEqual(["MEMORY_GRAPH_SEARCH", "NOTES_CREATE", "VIEWS"]);

    const events = sseEvents(sseChunks);
    const tokens = streamedTokens(events);
    expect(tokens.join("")).toBe("Saved your Tokyo Flight note and opened Notes.");
    expect(tokens.some((text) => text.includes("<tool_call>"))).toBe(false);

    const done = doneEvent<StreamDone>(events);
    expect(done.fullText).toBe("Saved your Tokyo Flight note and opened Notes.");
    expect(done.actionResults.map((r) => r.action)).toEqual([
      "MEMORY_GRAPH_SEARCH",
      "NOTES_CREATE",
      "VIEWS",
    ]);
    expect(preparedIn(done.actionResults, "renderer-direct")?.navigationBinding.viewId).toBe("notes");
    expect(host.notes.snapshot().notes.some((n) => n.title === "Tokyo Flight" && n.color === "green")).toBe(true);
  });

  it("persists toolTrace on assistant turns and replays structured tool calls for Direct-Key and compact annotations for Apple FoundationModels", async () => {
    const capturedDirect: DirectStreamRequest[] = [];
    const { emit: emitDirect, addListener: addDirectListener } = nativeListeners();
    const directConfig: ElizaDirectLlmConfig = {
      enabled: true,
      configured: true,
      provider: "cerebras",
      baseUrl: "https://api.cerebras.ai/v1",
      model: "qwen-3.8-27b",
      maskedKey: "csk-...4242",
    };

    const scriptedDirectSteps: ReadonlyArray<{
      readonly text: string;
      readonly toolCalls: ReadonlyArray<{ readonly id: string; readonly name: string; readonly argumentsJSON: string }>;
    }> = [
      { text: "", toolCalls: [{ id: "call_t1_rem", name: "REMINDERS_LIST", argumentsJSON: JSON.stringify({}) }] },
      { text: "You have no open reminders.", toolCalls: [] },
      { text: "", toolCalls: [{ id: "call_t2_note", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Launch Checklist", body: "milk, eggs, and coffee" }) }] },
      { text: 'Created "Launch Checklist" with milk, eggs, and coffee.', toolCalls: [] },
      {
        text: "",
        toolCalls: [
          { id: "call_t3_timer", name: "CLOCK_TIMER", argumentsJSON: JSON.stringify({ action: "create", durationSeconds: 300, label: "Pasta" }) },
          { id: "call_t3_views", name: "VIEWS", argumentsJSON: JSON.stringify({ viewId: "clock" }) },
        ],
      },
      { text: "5-minute pasta timer is running and Clock is open.", toolCalls: [] },
    ];
    let directStepIdx = 0;

    const directLlm = directKeyBridge(directConfig, 25, {
      generateStream: (req) => {
        capturedDirect.push({ systemPrompt: req.systemPrompt, messages: req.messages });
        const step = scriptedDirectSteps[Math.min(directStepIdx, scriptedDirectSteps.length - 1)] ?? { text: "Done.", toolCalls: [] };
        directStepIdx += 1;
        emitDirect("streamDone", {
          streamId: req.streamId,
          text: step.text,
          toolCalls: step.toolCalls,
          finishReason: step.toolCalls.length > 0 ? "tool_calls" : "stop",
        });
        return Promise.resolve({ streamId: req.streamId, started: true });
      },
      addListener: addDirectListener,
    });

    const fakeSql = fakeNativeStore();
    const conversations = new IosConversationStore(fakeSql.bridge);
    const host = new IosElizaAgentHost({
      directLlm,
      nativeStore: fakeSql.bridge,
      notes: new IosNotesStore(fakeSql.bridge),
      clock: new IosClockStore(fakeSql.bridge),
      reminders: new IosRemindersStore(fakeSql.bridge),
      conversations,
    });

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-multiturn-trace/messages",
      body: { text: "Check my reminders" },
    });
    await host.request({
      method: "POST",
      path: "/api/conversations/conv-multiturn-trace/messages",
      body: { text: "Create a note called Launch Checklist saying milk, eggs, and coffee" },
    });
    await host.request({
      method: "POST",
      path: "/api/conversations/conv-multiturn-trace/messages",
      body: { text: "Set a 5 minute timer for pasta and open clock", metadata: delivery("renderer-mt", ["home", "notes", "clock"]) },
    });

    const stored = conversations.ensure("conv-multiturn-trace").messages;
    expect(stored).toHaveLength(6);
    expect(stored[1]?.toolTrace).toEqual([
      {
        id: "call_t1_rem",
        name: "REMINDERS_LIST",
        argumentsJSON: "{}",
        resultText: "Found 0 reminders.",
        ok: true,
      },
    ]);
    expect(stored[3]?.toolTrace?.[0]).toMatchObject({
      id: "call_t2_note",
      name: "NOTES_CREATE",
      ok: true,
    });
    expect(fakeSql.data.get("alpha.ios.eliza.v1.conversations")).toContain("call_t1_rem");

    const turn3Step0 = capturedDirect[4];
    expect(turn3Step0?.systemPrompt).toContain(
      "Only confirm actions whose tools ran this turn; never fabricate data.",
    );
    expect(turn3Step0?.messages.map((m) => m.role)).toEqual([
      "user",
      "assistant",
      "tool",
      "assistant",
      "user",
      "assistant",
      "tool",
      "assistant",
      "user",
    ]);
    expect(turn3Step0?.messages[1]).toEqual({
      role: "assistant",
      content: "",
      toolCalls: [{ id: "call_t1_rem", name: "REMINDERS_LIST", argumentsJSON: "{}" }],
    });
    expect(turn3Step0?.messages[2]).toMatchObject({
      role: "tool",
      name: "REMINDERS_LIST",
      toolCallId: "call_t1_rem",
      content: JSON.stringify({ ok: true, text: "Found 0 reminders." }),
    });
    expect(turn3Step0?.messages[3]).toEqual({ role: "assistant", content: "You have no open reminders." });
    expect(turn3Step0?.messages[5]?.toolCalls?.[0]?.name).toBe("NOTES_CREATE");
    expect(turn3Step0?.messages[6]).toMatchObject({ role: "tool", name: "NOTES_CREATE", toolCallId: "call_t2_note" });
    expect(host.clock.snapshot().timers.some((t) => t.label === "Pasta" && t.durationMs === 300_000)).toBe(true);

    const afmCaptured: Array<ReadonlyArray<{ readonly role: string; readonly content: string }>> = [];
    const afmModel = toolCallingFoundation({
      generateWithTools: (options) => {
        afmCaptured.push(options.messages);
        const lastUser = options.messages[options.messages.length - 1]?.content ?? "";
        if (lastUser === "Check my clock") {
          return foundationAnswer("", "tool_calls", [{ id: "afm_clk_1", name: "CLOCK_STATE", argumentsJSON: "{}" }]);
        }
        return foundationAnswer("0 active timers.", "stop");
      },
    });

    const afmHost = new IosElizaAgentHost({
      foundationModel: afmModel,
      ...freshIosStores(),
    });
    await afmHost.request({
      method: "POST",
      path: "/api/conversations/conv-afm-trace/messages",
      body: { text: "Check my clock" },
    });
    await afmHost.request({
      method: "POST",
      path: "/api/conversations/conv-afm-trace/messages",
      body: { text: "Now go home" },
    });
    const afmTurn2HistoryAssistant = afmCaptured[2]?.[1];
    expect(afmTurn2HistoryAssistant?.role).toBe("assistant");
    expect(afmTurn2HistoryAssistant?.content).toBe("[Called CLOCK_STATE({}) -> ok] 0 active timers.");
    expect((afmTurn2HistoryAssistant?.content ?? "").length).toBeLessThanOrEqual(240);
  });

  it("emits live domain refresh events through IosElizaAgentHost and iosAgentFor().feed('view') on Notes, Clock, and Reminders mutations", async () => {
    const captured: CapturedLocalRequest[] = [];
    const localLlm = createScriptedLocalLlm({
      modelId: "qwen3.5-4b-q4",
      captured,
      steps: [
        {
          text: "",
          toolCalls: [
            { id: "ev_note", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Live Note", body: "Instant UI refresh" }) },
            { id: "ev_timer", name: "CLOCK_TIMER", argumentsJSON: JSON.stringify({ action: "create", durationSeconds: 120, label: "Tea" }) },
            { id: "ev_rem", name: "REMINDERS_CREATE", argumentsJSON: JSON.stringify({ title: "Ship fix" }) },
          ],
        },
        { text: "Created your note, timer, and reminder.", toolCalls: [] },
      ],
    });

    const host = new IosElizaAgentHost({
      localLlm,
      ...freshIosStores(),
    });

    const directEvents: IosAgentLiveEvent[] = [];
    const unsubscribe = host.subscribeLiveEvents((event) => {
      directEvents.push(event);
    });

    const feedPromise = Effect.runPromise(
      Effect.provide(
        Effect.flatMap(Agent, (agent) => Stream.runCollect(Stream.take(agent.feed("view"), 3))),
        iosAgentFor(host),
      ),
    );
    const voiceEmpty = await Effect.runPromise(
      Effect.provide(
        Effect.flatMap(Agent, (agent) => Stream.runCollect(agent.feed("voice"))),
        iosAgentFor(host),
      ),
    );
    expect([...voiceEmpty]).toEqual([]);

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-live-events/messages",
      body: { text: "Create a note, set a 2 minute timer, and add a reminder" },
    });

    const streamedEvents = [...(await feedPromise)];
    expect(directEvents.map((e) => [e.domain, e.action])).toEqual([
      ["notes", "NOTES_CREATE"],
      ["clock", "CLOCK_TIMER"],
      ["reminders", "REMINDERS_CREATE"],
    ]);
    expect(streamedEvents).toHaveLength(3);
    expect(isDomainRefreshEvent(streamedEvents[0], "notes")).toBe(true);
    expect(isDomainRefreshEvent(streamedEvents[1], "clock")).toBe(true);
    expect(isDomainRefreshEvent(streamedEvents[2], "reminders")).toBe(true);
    expect(isDomainRefreshEvent(streamedEvents[0], "clock")).toBe(false);

    directEvents.length = 0;
    await host.request({ method: "PUT", path: "/api/alpha/clock", body: { timers: [], alarms: [] } });
    expect(directEvents).toHaveLength(0);

    await host.request({
      method: "POST",
      path: "/api/notes/interact",
      body: { capability: "create-note", params: { title: "REST Note", body: "via route" } },
    });
    expect(directEvents.map((e) => [e.domain, e.action])).toEqual([["notes", "create-note"]]);

    unsubscribe();
    directEvents.length = 0;
    await host.request({
      method: "POST",
      path: "/api/notes/interact",
      body: { capability: "create-note", params: { title: "After Unsub", body: "" } },
    });
    expect(directEvents).toHaveLength(0);
  });

  it("grounds iOS default system prompt in Alpha identity with zero model names across backends, injecting activeModelLabel only on model identity queries", async () => {
    expect(isModelIdentityQuestion("What model are you using?")).toBe(true);
    expect(isModelIdentityQuestion("Which AI model powers you?")).toBe(true);
    expect(isModelIdentityQuestion("What LLM are you running?")).toBe(true);
    expect(isModelIdentityQuestion("What are you powered by?")).toBe(true);
    expect(isModelIdentityQuestion("Which backend provider are you on?")).toBe(true);
    expect(isModelIdentityQuestion("What are you running on?")).toBe(true);
    expect(isModelIdentityQuestion("Hey")).toBe(false);
    expect(isModelIdentityQuestion("Who are you?")).toBe(false);
    expect(isModelIdentityQuestion("What are you?")).toBe(false);
    expect(isModelIdentityQuestion("Open notes")).toBe(false);
    expect(isModelIdentityQuestion("What can you do?")).toBe(false);

    const afmPrompts: string[] = [];
    const foundationModel = toolCallingFoundation({
      generate: (options) => {
        if (options.systemPrompt) afmPrompts.push(options.systemPrompt);
        return foundationText("Hey! How can I help?");
      },
      generateWithTools: (options) => {
        if (options.systemPrompt) afmPrompts.push(options.systemPrompt);
        return foundationAnswer("Hey! How can I help?", "stop");
      },
    });

    const host = new IosElizaAgentHost({
      foundationModel,
      ...freshIosStores(),
    });

    for (const normalTurn of ["Hey", "Who are you?", "Open notes"]) {
      await host.request({
        method: "POST",
        path: `/api/conversations/conv-persona-${normalTurn.replace(/\W+/g, "-")}/messages`,
        body: { text: normalTurn },
      });
    }

    expect(afmPrompts).toHaveLength(3);
    for (const sys of afmPrompts) {
      const firstLine = sys.split("\n")[0] ?? "";
      expect(firstLine).toContain("You are Alpha, the personal assistant on Alpha Phone by Alpha Compute.");
      expect(sys).not.toContain("Apple FoundationModels");
      expect(sys).not.toContain("FoundationModels");
      expect(sys).not.toContain("Cerebras");
      expect(sys).not.toContain("ElizaOS");
      expect(sys).not.toContain("@elizaos/core");
      expect(sys).not.toContain("If asked what AI model powers you");
      expect(sys.length).toBeLessThanOrEqual(540);
    }

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-persona-model-query/messages",
      body: { text: "What model are you using?" },
    });
    const modelQuerySys = afmPrompts[3] ?? "";
    expect(modelQuerySys).toContain("If asked what AI model powers you, answer that you are using Apple FoundationModels (On-Device).");
    expect(modelQuerySys.length).toBeLessThanOrEqual(650);

    const directPrompts: string[] = [];
    const { emit: emitDirect, addListener: addDirectListener } = nativeListeners();
    const directConfig: ElizaDirectLlmConfig = {
      enabled: true,
      configured: true,
      provider: "cerebras",
      baseUrl: "https://api.cerebras.ai/v1",
      model: "qwen-3.8-27b",
      maskedKey: "csk-...9999",
    };
    const directLlm = directKeyBridge(directConfig, 20, {
      generateStream: (req) => {
        if (req.systemPrompt) directPrompts.push(req.systemPrompt);
        emitDirect("streamDone", { streamId: req.streamId, text: "I'm Alpha, ready to help.", toolCalls: [], finishReason: "stop" });
        return Promise.resolve({ streamId: req.streamId, started: true });
      },
      addListener: addDirectListener,
    });
    const directHost = new IosElizaAgentHost({
      directLlm,
      ...freshIosStores(),
    });
    await directHost.request({
      method: "POST",
      path: "/api/conversations/conv-cerebras-normal/messages",
      body: { text: "Who are you?" },
    });
    await directHost.request({
      method: "POST",
      path: "/api/conversations/conv-cerebras-model/messages",
      body: { text: "What model are you using?" },
    });
    expect(directPrompts[0]).not.toContain("Cerebras");
    expect(directPrompts[0]).not.toContain("qwen-3.8-27b");
    expect(directPrompts[0]).not.toContain("Apple FoundationModels");
    expect(directPrompts[1]).toContain("If asked what AI model powers you, answer that you are using Cerebras (qwen-3.8-27b · Direct Key).");

    const offlineHost = new IosElizaAgentHost({
      ...freshIosStores(),
    });
    const offlineRes = await offlineHost.request({
      method: "POST",
      path: "/api/conversations/conv-offline-persona/messages",
      body: { text: "Hey" },
    });
    const offlineText = (offlineRes.data as { readonly text: string }).text;
    expect(offlineText).not.toContain("Apple FoundationModels");
    expect(offlineText).not.toContain("ElizaOS");
  });

  it("scrubs prior leaked Apple FoundationModels assistant turns from persisted history while preserving clean turns and explicit model-query replies", async () => {
    const capturedMessages: Array<ReadonlyArray<{ readonly role: string; readonly content: string }>> = [];
    const foundationModel = toolCallingFoundation({
      generate: () => foundationText("Hey! I'm Alpha. How can I help?"),
      generateWithTools: (options) => {
        capturedMessages.push(options.messages);
        return foundationAnswer("Hey! I'm Alpha. How can I help?", "stop");
      },
    });

    const conversations = new IosConversationStore();
    conversations.append(
      "conv-scrub-leaks",
      [
        { id: "p0-u", role: "user", text: "My dog is named Biscuit", timestamp: 1000 },
        { id: "p0-a", role: "assistant", text: "Nice to meet Biscuit!", timestamp: 1001 },
        { id: "p1-u", role: "user", text: "Hey", timestamp: 1002 },
        { id: "p1-a", role: "assistant", text: "Hi! I'm Apple FoundationModels, how can I help?", timestamp: 1003 },
        { id: "p2-u", role: "user", text: "Who are you?", timestamp: 1004 },
        { id: "p2-a", role: "assistant", text: "I'm FoundationModels running on your device.", timestamp: 1005 },
        { id: "p3-u", role: "user", text: "Good morning", timestamp: 1006 },
        { id: "p3-a", role: "assistant", text: "Hello! As an on-device foundation model, I am ready.", timestamp: 1007 },
        { id: "p4-u", role: "user", text: "What model are you using", timestamp: 1008 },
        { id: "p4-a", role: "assistant", text: "I'm running on the GPT-5 model.", timestamp: 1009 },
        { id: "p5-u", role: "user", text: "Open home", timestamp: 1010 },
        { id: "p5-a", role: "assistant", text: "Going Home.", timestamp: 1011 },
        { id: "p6-u", role: "user", text: "Open notes", timestamp: 1012 },
        {
          id: "p6-a",
          role: "assistant",
          text: "Opening Notes.",
          timestamp: 1013,
          toolTrace: [{ id: "nav-1", name: "VIEWS", argumentsJSON: '{"viewId":"notes"}', resultText: "Opening Notes.", ok: true }],
        },
        { id: "p7-u", role: "user", text: "O", timestamp: 1014 },
        { id: "p7-a", role: "assistant", text: "Going Home.", timestamp: 1015 },
      ],
      "My dog is named Biscuit",
    );

    const host = new IosElizaAgentHost({
      foundationModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations,
    });

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-scrub-leaks/messages",
      body: { text: "Hey again" },
    });

    const sent = capturedMessages[0] ?? [];
    expect(sent).toEqual([
      { role: "user", content: "My dog is named Biscuit" },
      { role: "assistant", content: "Nice to meet Biscuit!" },
      { role: "user", content: "Hey again" },
    ]);
    expect(sent.some((m) => /foundation\s*model/i.test(m.content))).toBe(false);

    conversations.append(
      "conv-keep-explicit-model-answer",
      [
        { id: "mq-u", role: "user", text: "What model are you using?", timestamp: 2000 },
        { id: "mq-a", role: "assistant", text: "I am using Apple FoundationModels (On-Device).", timestamp: 2001 },
      ],
      "What model are you using?",
    );
    await host.request({
      method: "POST",
      path: "/api/conversations/conv-keep-explicit-model-answer/messages",
      body: { text: "Thanks!" },
    });
    const sentExplicit = capturedMessages[1] ?? [];
    expect(sentExplicit).toEqual([
      { role: "user", content: "What model are you using?" },
      { role: "assistant", content: "I am using Apple FoundationModels (On-Device)." },
      { role: "user", content: "Thanks!" },
    ]);
  });

  it("triggers a clean 1x retry with empty history and temperature 0.25 when a stub leaks Apple FoundationModels on a normal turn, without leaking SSE tokens or retrying explicit model queries", async () => {
    const toolCallsCaptured: Array<{
      readonly systemPrompt?: string;
      readonly messages: ReadonlyArray<{ readonly role: string; readonly content: string }>;
      readonly temperature?: number;
    }> = [];
    const retryCallsCaptured: Array<{
      readonly systemPrompt?: string;
      readonly prompt: string;
      readonly temperature?: number;
    }> = [];
    const streamListeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();

    const leakyFoundationModel = toolCallingFoundation({
      generate: (options) => {
        retryCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          prompt: options.prompt,
          temperature: options.temperature,
        });
        return foundationText("Hey! I'm Alpha, ready to help.");
      },
      generateWithTools: (options) => {
        toolCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          messages: options.messages,
          temperature: options.temperature,
        });
        return foundationAnswer("Hi! I'm Apple FoundationModels, how can I assist you?", "stop");
      },
      generateStream: (options) => {
        retryCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          prompt: options.prompt,
          temperature: options.temperature,
        });
        for (const fn of streamListeners.get("streamDelta") ?? []) {
          fn({ id: options.id, delta: "Hey! I'm Alpha, ready to help.", text: "Hey! I'm Alpha, ready to help." });
        }
        for (const fn of streamListeners.get("streamDone") ?? []) {
          fn({ id: options.id, text: "Hey! I'm Alpha, ready to help.", finishReason: "stop" });
        }
        return Promise.resolve({ id: options.id, started: true });
      },
      addListener: (eventName, listener) => {
        const set = streamListeners.get(eventName) ?? new Set();
        set.add(listener);
        streamListeners.set(eventName, set);
        return Promise.resolve({
          remove: () => {
            set.delete(listener);
            return Promise.resolve();
          },
        });
      },
    });

    const conversations = new IosConversationStore();
    conversations.append(
      "conv-output-leak-guard",
      [
        { id: "clean-u", role: "user", text: "Good evening", timestamp: 1000 },
        { id: "clean-a", role: "assistant", text: "Good evening!", timestamp: 1001 },
      ],
      "Good evening",
    );

    const host = new IosElizaAgentHost({
      foundationModel: leakyFoundationModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations,
    });

    const sseChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-output-leak-guard/messages/stream",
        body: { text: "Hey" },
      },
      (chunk) => sseChunks.push(chunk),
    );

    expect(toolCallsCaptured).toHaveLength(1);
    expect(toolCallsCaptured[0]?.temperature).toBe(0);
    expect(toolCallsCaptured[0]?.messages).toHaveLength(3);
    expect(retryCallsCaptured).toHaveLength(1);
    expect(retryCallsCaptured[0]?.prompt).toBe("Hey");
    expect(retryCallsCaptured[0]?.temperature).toBe(0.25);
    expect(retryCallsCaptured[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(retryCallsCaptured[0]?.systemPrompt).not.toContain("Available tools:");

    const events = sseEvents(sseChunks);
    const tokenText = events.filter((e) => e.type === "token").map((e) => String(e.text)).join("");
    expect(tokenText).toBe("Hey! I'm Alpha, ready to help.");
    expect(tokenText).not.toContain("Apple FoundationModels");
    const done = events.find((e) => e.type === "done") as { readonly fullText: string };
    expect(done.fullText).toBe("Hey! I'm Alpha, ready to help.");

    const modelQuestionRes = await host.request({
      method: "POST",
      path: "/api/conversations/conv-explicit-model-no-retry/messages",
      body: { text: "What model are you using?" },
    });
    expect(toolCallsCaptured).toHaveLength(2);
    expect(retryCallsCaptured).toHaveLength(1);
    expect((modelQuestionRes.data as { readonly text: string }).text).toBe(
      "Hi! I'm Apple FoundationModels, how can I assist you?",
    );
  });
});
