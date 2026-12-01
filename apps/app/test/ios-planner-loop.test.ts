// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { describe, expect, it } from "vitest";
import {
  IosClockStore,
  IosConversationStore,
  IosElizaAgentHost,
  IosNotesStore,
  IosRemindersStore,
  hydrateFromNativeStore,
  parsePlannerToolCallsFromText,
  type AppleFoundationModelPlugin,
  type ElizaLocalLlmPlugin,
  type ElizaNativeCalendarPlugin,
  type ElizaNativeNotificationsPlugin,
  type ElizaNativeStorePlugin,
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
    expect(captured[0]?.systemPrompt).toContain("Qwen 3.5 4B (Local Metal GGUF)");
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
    expect(captured[0]?.systemPrompt).toContain("Gemma 4 E2B (Local Metal GGUF)");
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
    expect(toolCallsCaptured[0]?.systemPrompt).toContain("Apple FoundationModels (On-Device)");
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
});
