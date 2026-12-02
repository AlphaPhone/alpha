// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { Effect, Stream } from "effect";
import { describe, expect, it } from "vitest";
import { delivery, preparedIn } from "../src/assistant/views.vibe";
import {
  Agent,
  IosClockStore,
  IosConversationStore,
  IosElizaAgentHost,
  IosNotesStore,
  IosRemindersStore,
  hydrateFromNativeStore,
  iosAgentFor,
  isDomainRefreshEvent,
  isModelIdentityQuestion,
  parsePlannerToolCallsFromText,
  type AppleFoundationModelPlugin,
  type ElizaDirectLlmConfig,
  type ElizaDirectLlmPlugin,
  type ElizaLocalLlmPlugin,
  type ElizaNativeCalendarPlugin,
  type ElizaNativeNotificationsPlugin,
  type ElizaNativeStorePlugin,
  type IosAgentLiveEvent,
} from "../src/platform/index.vibe";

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
  const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
  const emit = (event: string, payload: Record<string, unknown>) => {
    for (const fn of listeners.get(event) ?? []) fn(payload);
  };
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
    addListener: (eventName, listener) => {
      const set = listeners.get(eventName) ?? new Set();
      set.add(listener);
      listeners.set(eventName, set);
      return Promise.resolve({
        remove: () => {
          set.delete(listener);
          return Promise.resolve();
        },
      });
    },
  };
}

function createFakeNativeStore(initial: Record<string, string> = {}): {
  readonly bridge: ElizaNativeStorePlugin;
  readonly data: Map<string, string>;
  readonly sets: Array<{ readonly key: string; readonly value: string }>;
} {
  const data = new Map<string, string>(Object.entries(initial));
  const sets: Array<{ readonly key: string; readonly value: string }> = [];
  const bridge: ElizaNativeStorePlugin = {
    get: ({ key }) => Promise.resolve({ value: data.get(key) ?? null }),
    set: ({ key, value }) => {
      data.set(key, value);
      sets.push({ key, value });
      return Promise.resolve({ ok: true });
    },
    remove: ({ key }) => {
      data.delete(key);
      return Promise.resolve({ ok: true });
    },
  };
  return { bridge, data, sets };
}

describe("iOS ElizaOS multi-step tool-calling planner loop and native bridges", () => {
  it("plans single-tool VIEWS navigation through the LLM without regex bypass and streams zero raw tool markup", async () => {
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
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const chunks: string[] = [];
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
      (chunk) => chunks.push(chunk),
    );

    expect(captured).toHaveLength(2);
    expect(captured[0]?.temperature).toBe(0);
    expect(captured[1]?.temperature).toBe(0.25);
    expect(captured[0]?.systemPrompt).not.toContain("Qwen 3.5 4B");
    expect(captured[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(captured[0]?.tools?.some((t) => t.name === "VIEWS")).toBe(true);
    expect(captured[1]?.messages?.some((m) => m.role === "tool" && m.name === "VIEWS" && m.content.includes("Opening Notes."))).toBe(true);

    const events = chunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    const tokenEvents = events.filter((e) => e.type === "token");
    expect(tokenEvents.map((e) => e.text).join("")).toBe("I've opened Notes for you.");
    expect(tokenEvents.some((e) => String(e.text).includes("<tool_call>"))).toBe(false);

    const done = events.find((e) => e.type === "done") as {
      readonly fullText: string;
      readonly actionResults: ReadonlyArray<{
        readonly action: string;
        readonly data: { readonly values: { readonly navigationBinding: { readonly viewId: string; readonly clientId: string } } };
      }>;
    };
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
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const res = await host.request({
      method: "POST",
      path: "/api/conversations/conv-multistep/messages",
      body: {
        text: "Check my Zara receipt and remind me to return the jacket, then open reminders",
        metadata: { viewClientId: "renderer-chain" },
      },
    });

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
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
    const toolCallsCaptured: Array<{
      readonly systemPrompt?: string;
      readonly messages: ReadonlyArray<{ readonly role: string; readonly content: string; readonly name?: string }>;
      readonly tools: ReadonlyArray<{ readonly name: string }>;
    }> = [];

    const foundationWithTools: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: () => Promise.resolve({
        text: "unused",
        engine: "Apple FoundationModels (On-Device)",
        available: true,
        finishReason: "stop",
      }),
      generateWithTools: (options) => {
        toolCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          messages: options.messages,
          tools: options.tools,
        });
        const hasToolMsg = options.messages.some((m) => m.role === "tool" && m.name === "NOTES_CREATE");
        if (!hasToolMsg) {
          return Promise.resolve({
            text: "",
            toolCalls: [{ id: "afm-call-1", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Groceries", body: "Matcha and lemons", color: "green" }) }],
            engine: "Apple FoundationModels (On-Device)",
            available: true,
            finishReason: "tool_calls",
          });
        }
        return Promise.resolve({
          text: "I saved your Groceries note.",
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.3, 0.6, 0.9] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

    const host = new IosElizaAgentHost({
      foundationModel: foundationWithTools,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
    const fakeSql = createFakeNativeStore({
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

    const emptySql = createFakeNativeStore();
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
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
    await host.request({ method: "DELETE", path: `/api/alpha/clock/timers/${timerId}` });
    await host.request({ method: "DELETE", path: `/api/alpha/clock/alarms/${alarmId}` });
    expect(cancelledNotifications).toEqual([`timer-${timerId}`, `alarm-${alarmId}`]);

    expect(createdEvents).toHaveLength(1);
    expect(createdEvents[0]?.title).toBe("Coffee Chat");
    expect(createdEvents[0]?.location).toBe("Blue Bottle");

    const calHttp = await host.request({ method: "GET", path: "/api/calendar/events" });
    const calData = calHttp.data as { readonly available: boolean; readonly events: ReadonlyArray<{ readonly id: string; readonly title: string }> };
    expect(calData.available).toBe(true);
    expect(calData.events[0]).toMatchObject({ id: "evt-1", title: "Design Sync" });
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

    const res = await host.request({
      method: "POST",
      path: "/api/conversations/conv-crud/messages",
      body: { text: "Clean up my draft note, rent reminder, eggs timer, and check calendar" },
    });
    const data = res.data as {
      readonly text: string;
      readonly actionResults: ReadonlyArray<{ readonly action: string; readonly data: { readonly success?: boolean; readonly available?: boolean } }>;
    };

    expect(data.text).toContain("Eggs timer");
    expect(notesStore.snapshot().notes.some((n) => n.id === createdNote?.id)).toBe(false);
    expect((notesStore.snapshot().trash ?? []).some((t) => t.note.title === "Final Draft")).toBe(true);
    expect(remindersStore.snapshot().items.some((i) => i.id === createdRem.id)).toBe(false);
    expect(clockStore.snapshot().timers).toHaveLength(0);
    expect(cancelled).toEqual([`timer-${createdTimer.id}`]);
    const calResult = data.actionResults.find((r) => r.action === "CALENDAR_LIST");
    expect(calResult?.data.success).toBe(false);
    expect(calResult?.data.available).toBe(false);

    const calHttp = await host.request({ method: "GET", path: "/api/calendar/events" });
    expect(calHttp.data).toEqual({ available: false, events: [] });
  });

  it("retries context_limit on Step 0 WITH tools intact and trimmed history, and satisfies assistant.vibe VIEWS navigationBinding", async () => {
    const toolStepRequests: Array<{
      readonly systemPrompt?: string;
      readonly messages: ReadonlyArray<{ readonly role: string; readonly content: string; readonly name?: string }>;
      readonly tools: ReadonlyArray<{ readonly name: string }>;
    }> = [];
    let generateFallbackCalls = 0;

    const contextLimitRecoveringModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: () => {
        generateFallbackCalls += 1;
        return Promise.resolve({
          text: "Should not strip tools on context_limit.",
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateWithTools: (options) => {
        toolStepRequests.push({
          systemPrompt: options.systemPrompt,
          messages: options.messages,
          tools: options.tools,
        });
        if (toolStepRequests.length === 1) {
          return Promise.resolve({
            text: "",
            toolCalls: [],
            engine: "Apple FoundationModels (On-Device)",
            available: true,
            finishReason: "context_limit",
          });
        }
        return Promise.resolve({
          text: "",
          toolCalls: [{ id: "afm-nav-home", name: "VIEWS", argumentsJSON: JSON.stringify({ viewId: "home" }) }],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "tool_calls",
        });
      },
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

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

    const events = sseChunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    const done = events.find((e) => e.type === "done") as {
      readonly fullText: string;
      readonly actionResults: ReadonlyArray<{ readonly action: string; readonly data: unknown }>;
    };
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

    const guardrailModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: (options) => {
        plainPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
        return Promise.resolve({
          text: "Clean guardrail recovery reply.",
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateWithTools: (options) => {
        toolCalls.push(options.tools.length);
        return Promise.resolve({
          text: "",
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "guardrail",
        });
      },
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

    const host = new IosElizaAgentHost({
      foundationModel: guardrailModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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

    const foundationMutationModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: () => Promise.resolve({
        text: "",
        engine: "Apple FoundationModels (On-Device)",
        available: true,
        finishReason: "error",
      }),
      generateWithTools: (options) => {
        const hasToolMsg = options.messages.some((m) => m.role === "tool");
        if (!hasToolMsg) {
          const userMsg = options.messages[options.messages.length - 1]?.content ?? "";
          if (userMsg.includes("Milk")) {
            return Promise.resolve({
              text: "",
              toolCalls: [{ id: "m-note", name: "NOTES_CREATE", argumentsJSON: JSON.stringify({ title: "Milk", body: "Oat milk" }) }],
              engine: "Apple FoundationModels (On-Device)",
              available: true,
              finishReason: "tool_calls",
            });
          }
          if (userMsg.includes("package")) {
            return Promise.resolve({
              text: "",
              toolCalls: [{ id: "m-rem", name: "REMINDERS_CREATE", argumentsJSON: JSON.stringify({ title: "Pick up package" }) }],
              engine: "Apple FoundationModels (On-Device)",
              available: true,
              finishReason: "tool_calls",
            });
          }
          return Promise.resolve({
            text: "",
            toolCalls: [{ id: "m-search", name: "MEMORY_GRAPH_SEARCH", argumentsJSON: JSON.stringify({ query: "Zara" }) }],
            engine: "Apple FoundationModels (On-Device)",
            available: true,
            finishReason: "tool_calls",
          });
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
          return Promise.resolve({
            text: "Found your Zara receipt, created the return reminder, and opened Reminders.",
            toolCalls: [],
            engine: "Apple FoundationModels (On-Device)",
            available: true,
            finishReason: "stop",
          });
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
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

    const host = new IosElizaAgentHost({
      foundationModel: foundationMutationModel,
      photoGraph: {
        searchMemory: () => Promise.resolve({ records: [{ id: "r1", title: "Zara Receipt", amountText: "$89" }] }),
        getInsights: () => Promise.resolve({ totalCount: 1 }),
        askMemory: () => Promise.resolve({ answer: "$89" }),
      },
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
    const greetingEvents = greetingStreamChunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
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
    interface CapturedDirectRequest {
      readonly systemPrompt?: string;
      readonly messages: ReadonlyArray<{
        readonly role: string;
        readonly content: string;
        readonly name?: string;
        readonly toolCallId?: string;
        readonly toolCalls?: ReadonlyArray<{ readonly id: string; readonly name: string; readonly argumentsJSON: string }>;
      }>;
      readonly tools?: ReadonlyArray<Record<string, unknown>>;
    }

    const captured: CapturedDirectRequest[] = [];
    const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
    const emit = (event: string, payload: Record<string, unknown>) => {
      for (const fn of listeners.get(event) ?? []) fn(payload);
    };
    const config: ElizaDirectLlmConfig = {
      enabled: true,
      configured: true,
      provider: "cerebras",
      baseUrl: "https://api.cerebras.ai/v1",
      model: "qwen-3.8-27b",
      maskedKey: "csk-...7777",
    };

    let step = 0;
    const directLlm: ElizaDirectLlmPlugin = {
      getConfig: () => Promise.resolve(config),
      saveConfig: () => Promise.resolve({ ok: true, config }),
      clearConfig: () => Promise.resolve({ ok: true, config: { ...config, enabled: false, configured: false, maskedKey: "" } }),
      testConnection: () => Promise.resolve({ ok: true, latencyMs: 38, models: ["qwen-3.8-27b"] }),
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
      abort: () => Promise.resolve({ aborted: true }),
      addListener: (eventName, listener) => {
        const set = listeners.get(eventName) ?? new Set();
        set.add(listener);
        listeners.set(eventName, set);
        return Promise.resolve({
          remove: () => {
            set.delete(listener);
            return Promise.resolve();
          },
        });
      },
    };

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

    const events = sseChunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    const tokenEvents = events.filter((e) => e.type === "token");
    expect(tokenEvents.map((e) => e.text).join("")).toBe("Saved your Tokyo Flight note and opened Notes.");
    expect(tokenEvents.some((e) => String(e.text).includes("<tool_call>"))).toBe(false);

    const done = events.find((e) => e.type === "done") as {
      readonly fullText: string;
      readonly actionResults: ReadonlyArray<{ readonly action: string; readonly data: unknown }>;
    };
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
    interface CapturedDirectReq {
      readonly systemPrompt?: string;
      readonly messages: ReadonlyArray<{
        readonly role: string;
        readonly content: string;
        readonly name?: string;
        readonly toolCallId?: string;
        readonly toolCalls?: ReadonlyArray<{ readonly id: string; readonly name: string; readonly argumentsJSON: string }>;
      }>;
    }

    const capturedDirect: CapturedDirectReq[] = [];
    const directListeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
    const emitDirect = (event: string, payload: Record<string, unknown>) => {
      for (const fn of directListeners.get(event) ?? []) fn(payload);
    };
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

    const directLlm: ElizaDirectLlmPlugin = {
      getConfig: () => Promise.resolve(directConfig),
      saveConfig: () => Promise.resolve({ ok: true, config: directConfig }),
      clearConfig: () => Promise.resolve({ ok: true, config: { ...directConfig, enabled: false, configured: false, maskedKey: "" } }),
      testConnection: () => Promise.resolve({ ok: true, latencyMs: 25, models: ["qwen-3.8-27b"] }),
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
      abort: () => Promise.resolve({ aborted: true }),
      addListener: (eventName, listener) => {
        const set = directListeners.get(eventName) ?? new Set();
        set.add(listener);
        directListeners.set(eventName, set);
        return Promise.resolve({
          remove: () => {
            set.delete(listener);
            return Promise.resolve();
          },
        });
      },
    };

    const fakeSql = createFakeNativeStore();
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
    const afmModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
      generate: () => Promise.resolve({ text: "unused", engine: "Apple FoundationModels (On-Device)", available: true, finishReason: "stop" }),
      generateWithTools: (options) => {
        afmCaptured.push(options.messages);
        const lastUser = options.messages[options.messages.length - 1]?.content ?? "";
        if (lastUser === "Check my clock") {
          return Promise.resolve({
            text: "",
            toolCalls: [{ id: "afm_clk_1", name: "CLOCK_STATE", argumentsJSON: "{}" }],
            engine: "Apple FoundationModels (On-Device)",
            available: true,
            finishReason: "tool_calls",
          });
        }
        return Promise.resolve({
          text: "0 active timers.",
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

    const afmHost = new IosElizaAgentHost({
      foundationModel: afmModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
    const foundationModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: (options) => {
        if (options.systemPrompt) afmPrompts.push(options.systemPrompt);
        return Promise.resolve({
          text: "Hey! How can I help?",
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateWithTools: (options) => {
        if (options.systemPrompt) afmPrompts.push(options.systemPrompt);
        return Promise.resolve({
          text: "Hey! How can I help?",
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

    const host = new IosElizaAgentHost({
      foundationModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
      expect(sys.length).toBeLessThanOrEqual(520);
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
    const directListeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
    const directConfig: ElizaDirectLlmConfig = {
      enabled: true,
      configured: true,
      provider: "cerebras",
      baseUrl: "https://api.cerebras.ai/v1",
      model: "qwen-3.8-27b",
      maskedKey: "csk-...9999",
    };
    const directLlm: ElizaDirectLlmPlugin = {
      getConfig: () => Promise.resolve(directConfig),
      saveConfig: () => Promise.resolve({ ok: true, config: directConfig }),
      clearConfig: () => Promise.resolve({ ok: true, config: { ...directConfig, enabled: false, configured: false, maskedKey: "" } }),
      testConnection: () => Promise.resolve({ ok: true, latencyMs: 20, models: ["qwen-3.8-27b"] }),
      generateStream: (req) => {
        if (req.systemPrompt) directPrompts.push(req.systemPrompt);
        for (const fn of directListeners.get("streamDone") ?? []) {
          fn({ streamId: req.streamId, text: "I'm Alpha, ready to help.", toolCalls: [], finishReason: "stop" });
        }
        return Promise.resolve({ streamId: req.streamId, started: true });
      },
      abort: () => Promise.resolve({ aborted: true }),
      addListener: (eventName, listener) => {
        const set = directListeners.get(eventName) ?? new Set();
        set.add(listener);
        directListeners.set(eventName, set);
        return Promise.resolve({ remove: () => { set.delete(listener); return Promise.resolve(); } });
      },
    };
    const directHost = new IosElizaAgentHost({
      directLlm,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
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
    const foundationModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: () => Promise.resolve({
        text: "Hey! I'm Alpha. How can I help?",
        engine: "Apple FoundationModels (On-Device)",
        available: true,
        finishReason: "stop",
      }),
      generateWithTools: (options) => {
        capturedMessages.push(options.messages);
        return Promise.resolve({
          text: "Hey! I'm Alpha. How can I help?",
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateStream: () => Promise.resolve({ id: "unused", started: false }),
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener: () => Promise.resolve({ remove: () => Promise.resolve() }),
    };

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

    const leakyFoundationModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({
        available: true,
        engine: "Apple FoundationModels (On-Device)",
        modelId: "apple-foundation-models",
      }),
      generate: (options) => {
        retryCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          prompt: options.prompt,
          temperature: options.temperature,
        });
        return Promise.resolve({
          text: "Hey! I'm Alpha, ready to help.",
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateWithTools: (options) => {
        toolCallsCaptured.push({
          systemPrompt: options.systemPrompt,
          messages: options.messages,
          temperature: options.temperature,
        });
        return Promise.resolve({
          text: "Hi! I'm Apple FoundationModels, how can I assist you?",
          toolCalls: [],
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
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
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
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
    };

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

    const events = sseChunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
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
