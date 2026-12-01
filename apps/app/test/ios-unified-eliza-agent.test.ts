// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { ConversationRecord, TurnController, statusRead, type TurnTransport } from "@elizaos/agent";
import { createNotesClient } from "@elizaos/plugin-notes-client";
import { Schema } from "effect";
import { describe, expect, it } from "vitest";
import {
  BrowserAsyncContextStorage,
  IosClockStore,
  IosConversationStore,
  IosElizaAgentHost,
  IosNotesStore,
  IosRemindersStore,
  ensureIosCoreHostPrimitives,
  loadIosAgentHostConfig,
  localStreamFrames,
  saveIosAgentHostConfig,
  type AppleFoundationModelPlugin,
} from "../src/platform/index.vibe";

function createFakeFoundationModel(capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }>): AppleFoundationModelPlugin {
  const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
  return {
    isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
    generate: (options) => {
      capturedPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
      return Promise.resolve({
        text: "Grounded reply from Apple FoundationModels via @elizaos/core.",
        engine: "Apple FoundationModels (On-Device)",
        available: true,
        finishReason: "stop",
      });
    },
    generateStream: (options) => {
      capturedPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
      const emit = (event: string, payload: Record<string, unknown>) => {
        for (const fn of listeners.get(event) ?? []) fn(payload);
      };
      emit("streamDelta", { id: options.id, delta: "You spent ", text: "You spent " });
      emit("streamDelta", { id: options.id, delta: "$42 at Blue Bottle.", text: "You spent $42 at Blue Bottle." });
      emit("streamDone", { id: options.id, text: "You spent $42 at Blue Bottle.", available: true, finishReason: "stop" });
      return Promise.resolve({ id: options.id, started: true });
    },
    abort: () => Promise.resolve({ aborted: true }),
    embed: () => Promise.resolve({ vector: [0.25, 0.5, 0.75] }),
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

function makeFreshHost() {
  const capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }> = [];
  const host = new IosElizaAgentHost({
    foundationModel: createFakeFoundationModel(capturedPrompts),
    photoGraph: {
      searchMemory: () => Promise.resolve({
        records: [
          {
            id: "rec-coffee",
            kind: "receipt",
            title: "Blue Bottle Coffee",
            amountText: "$42.00",
            placeName: "Palo Alto",
            summary: "Espresso beans and pour-over receipt",
          },
        ],
      }),
      getInsights: () => Promise.resolve({ insights: { totalCount: 7469, totalSpendFormatted: "$1,240" } }),
      askMemory: () => Promise.resolve({ answer: "You spent $42.00 at Blue Bottle Coffee." }),
    },
    safari: {
      getStatus: () => Promise.resolve({ activeTabTitle: "Airbnb Listing", activeTabUrl: "https://airbnb.com/rooms/123" }),
      getCapturedPages: () => Promise.resolve({ pages: [{ title: "Airbnb Listing", url: "https://airbnb.com/rooms/123" }] }),
    },
    notes: new IosNotesStore(),
    clock: new IosClockStore(),
    reminders: new IosRemindersStore(),
    conversations: new IosConversationStore(),
  });
  return { host, capturedPrompts };
}

describe("Unified iOS @elizaos/core AgentRuntime with Apple FoundationModels provider", () => {
  it("boots real @elizaos/core AgentRuntime with Apple FoundationModels registered as TEXT_SMALL/TEXT_LARGE/TEXT_EMBEDDING", async () => {
    const { host } = makeFreshHost();
    const diag = await host.diagnostics();
    expect(diag.runtimeKind).toBe("elizaos-core-in-process");
    expect(diag.modelProvider).toBe("apple-foundation-models");
    expect(diag.modelAvailable).toBe(true);
    expect(diag.plugins).toEqual(
      expect.arrayContaining([
        "alpha-views",
        "alpha-notes",
        "alpha-clock",
        "alpha-reminders",
        "alpha-photo-memory",
        "alpha-safari-copilot",
      ]),
    );
    expect(diag.actions).toEqual(expect.arrayContaining(["VIEWS", "CREATE_NOTE", "SET_TIMER", "SET_ALARM", "CREATE_REMINDER"]));

    const rt = await host.ensureRuntime();
    const embedding = await rt.useModel("TEXT_EMBEDDING", { text: "espresso" });
    expect(embedding).toEqual([0.25, 0.5, 0.75]);
  });

  it("streams tokens from Apple FoundationModels via @elizaos/core useModel with intent-gated Photo Graph and Safari context", async () => {
    const { host, capturedPrompts } = makeFreshHost();
    const chunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-1/messages/stream",
        body: { text: "How much did I spend on coffee?" },
      },
      (chunk) => chunks.push(chunk),
    );

    expect(capturedPrompts.length).toBeGreaterThan(0);
    expect(capturedPrompts[0]?.prompt).toContain("Blue Bottle Coffee");
    expect(capturedPrompts[0]?.prompt).toContain("7469 indexed items");
    expect(capturedPrompts[0]?.prompt).not.toContain("Airbnb Listing");

    const events = chunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    expect(events.some((e) => e.type === "token" && e.text === "You spent ")).toBe(true);
    const done = events.find((e) => e.type === "done");
    expect(done?.fullText).toBe("You spent $42 at Blue Bottle.");
    expect(done?.agentName).toBe("Alpha");

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-safari/messages",
      body: { text: "Check my active Safari tab for hidden fees" },
    });
    expect(capturedPrompts[1]?.prompt).toContain("Airbnb Listing");
    expect(capturedPrompts[1]?.prompt).not.toContain("Blue Bottle Coffee");
  });

  it("executes real Eliza VIEWS, Notes, Reminders, and Clock actions and persists canonical snapshots", async () => {
    const { host } = makeFreshHost();

    const navReply = await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: {
        text: "hey alpha can you open notes?",
        metadata: {
          viewClientId: "renderer-1",
          voiceUi: { uiClientId: "renderer-1", uiViews: ["home", "notes", "photos"] },
        },
      },
    });
    const navData = navReply.data as { text: string; actionResults: Array<{ action: string; data: { values: { navigationBinding: { viewId: string; clientId: string } } } }> };
    expect(navData.text).toBe("Opening Notes.");
    expect(navData.actionResults[0]?.action).toBe("VIEWS");
    expect(navData.actionResults[0]?.data.values.navigationBinding.viewId).toBe("notes");
    expect(navData.actionResults[0]?.data.values.navigationBinding.clientId).toBe("renderer-1");

    const homeReply = await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: {
        text: "take me home",
        metadata: {
          voiceUi: { uiClientId: "renderer-2", uiViews: ["home", "notes", "photos"] },
        },
      },
    });
    const homeData = homeReply.data as { text: string; actionResults: Array<{ action: string; data: { values: { navigationBinding: { viewId: string; clientId: string } } } }> };
    expect(homeData.text).toBe("Going Home.");
    expect(homeData.actionResults[0]?.data.values.navigationBinding.viewId).toBe("home");
    expect(homeData.actionResults[0]?.data.values.navigationBinding.clientId).toBe("renderer-2");

    const noteReply = await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: { text: "take a note about espresso: Buy Ethiopian beans" },
    });
    expect((noteReply.data as { text: string }).text).toContain("espresso");

    const notesClient = createNotesClient({
      async fetch<T>(path: string, init: { method: "GET" | "POST"; body?: string }): Promise<T> {
        const res = await host.request({
          method: init.method,
          path,
          ...(init.body ? { body: JSON.parse(init.body) as Record<string, unknown> } : {}),
        });
        return res.data as T;
      },
    });
    const notesSnapshot = await notesClient.readState();
    expect(notesSnapshot.notes.some((n) => n.title === "espresso" && n.body === "Buy Ethiopian beans")).toBe(true);
    const createdViaClient = await notesClient.interact("create-note", { content: "Packing list\nPassport", color: "green" });
    expect(createdViaClient.note?.title).toBe("Packing list");

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: { text: "remind me to call mom" },
    });
    const remindersRes = await host.request({ method: "GET", path: "/api/alpha/reminders" });
    const remindersData = remindersRes.data as { items: Array<{ title: string }> };
    expect(remindersData.items.some((i) => i.title === "call mom")).toBe(true);

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: { text: "set a timer for 5 minutes" },
    });
    await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: { text: "set an alarm for 7:30 am" },
    });
    const clockRes = await host.request({ method: "GET", path: "/api/alpha/clock" });
    const clockData = clockRes.data as { timers: Array<{ durationMs: number }>; alarms: Array<{ hour: number; minute: number }> };
    expect(clockData.timers.some((t) => t.durationMs === 300_000)).toBe(true);
    expect(clockData.alarms.some((a) => a.hour === 7 && a.minute === 30)).toBe(true);
  });

  it("satisfies Ask Alpha launchOwnerAt, statusRead, ConversationRecord, and real TurnController send/stream contracts", async () => {
    const { host } = makeFreshHost();

    const status = await host.request({ method: "GET", path: "/api/status" });
    expect(statusRead(status.data).tag).toBe("Read");

    const authMe = await host.request({ method: "GET", path: "/api/auth/me" });
    const caps = await host.request({ method: "GET", path: "/api/client-devices/capabilities" });
    const meData = authMe.data as { identity: { kind: string; id: string }; access: { role: string; mode: string } };
    const capData = caps.data as { protocol: number; agentId: string; identityId: string };
    expect(meData.identity.kind).toBe("owner");
    expect(meData.access).toEqual({ role: "OWNER", mode: "local" });
    expect(capData.protocol).toBe(1);
    expect(capData.agentId).toBe(meData.identity.id);

    const created = await host.request({ method: "POST", path: "/api/conversations", body: { title: "Ask Alpha" } });
    const conv = (created.data as { conversation: unknown }).conversation;
    const decoded = Schema.decodeUnknownSync(ConversationRecord)(conv);
    expect(decoded.id).toBeTruthy();
    expect(decoded.roomId).toBeTruthy();

    const transport: TurnTransport = {
      request: async (path, body) => (await host.request({ method: body === undefined ? "GET" : "POST", path, ...(body ? { body: body as Record<string, unknown> } : {}) })).data,
      stream: async (path, body, signal) => {
        const chunks: Uint8Array[] = [];
        const enc = new TextEncoder();
        await host.stream({ method: "POST", path, body: body as Record<string, unknown> }, (chunk) => chunks.push(enc.encode(chunk)), signal);
        return {
          status: 200,
          headers: { "content-type": "text/event-stream" },
          body: {
            async *[Symbol.asyncIterator]() {
              await Promise.resolve();
              for (const c of chunks) yield c;
            },
          },
        };
      },
    };
    const controller = new TurnController(transport);
    await controller.bind(decoded);
    const previews: string[] = [];
    const streamedResult = await controller.send(
      { text: "How much did I spend on coffee?" },
      { stream: { onPreview: (text) => { previews.push(text); } } },
    );
    expect(streamedResult.kind).toBe("Replied");
    if (streamedResult.kind === "Replied") {
      expect(streamedResult.reply.text).toBe("You spent $42 at Blue Bottle.");
      expect(streamedResult.reply.agentName).toBe("Alpha");
    }
    expect(previews.length).toBeGreaterThan(0);

    const bufferedResult = await controller.send({ text: "Summarize my notes." });
    expect(bufferedResult.kind).toBe("Replied");
    if (bufferedResult.kind === "Replied") {
      expect(bufferedResult.reply.text).toBe("Grounded reply from Apple FoundationModels via @elizaos/core.");
    }
  });

  it("provides browser/WKWebView AsyncContextStorage and Buffer.byteLength primitives when Node globals are absent", async () => {
    const storage = new BrowserAsyncContextStorage<string>();
    expect(storage.getStore()).toBeUndefined();
    const syncOut = storage.run("outer", () => {
      const inner = storage.run("inner", () => storage.getStore());
      return `${inner}:${storage.getStore()}`;
    });
    expect(syncOut).toBe("inner:outer");
    expect(storage.getStore()).toBeUndefined();

    const asyncOut = await storage.run("async-turn", async () => {
      await Promise.resolve();
      return storage.getStore();
    });
    expect(asyncOut).toBe("async-turn");
    expect(storage.getStore()).toBeUndefined();
    expect(() => ensureIosCoreHostPrimitives()).not.toThrow();
  });

  it("persists remote apps/agent host pairing configuration cleanly", () => {
    const saved = saveIosAgentHostConfig({ mode: "remote", remoteUrl: "http://macbook.local:3000/", hasToken: true });
    expect(saved).toEqual({ mode: "remote", remoteUrl: "http://macbook.local:3000", hasToken: true });
    expect(loadIosAgentHostConfig()).toEqual(saved);

    const reset = saveIosAgentHostConfig({ mode: "on-device", remoteUrl: "", hasToken: false });
    expect(reset).toEqual({ mode: "on-device", remoteUrl: "", hasToken: false });
  });

  it("reads flat native Photo Memory Graph getInsights payloads and askMemory engine field", async () => {
    const capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }> = [];
    const host = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(capturedPrompts),
      photoGraph: {
        searchMemory: () => Promise.resolve({
          records: [
            {
              id: "rec-zara",
              kind: "receipt",
              title: "Zara Order Receipt",
              amountText: "$189.00",
              summary: "Return by Dec 2",
            },
          ],
        }),
        getInsights: () => Promise.resolve({
          totalCount: 7469,
          totalSpendFormatted: "$1,240",
        }),
        askMemory: () => Promise.resolve({
          answer: "Zara Order Receipt was $189.00.",
          engine: "Apple FoundationModels (On-Device)",
        }),
      },
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-flat-insights/messages",
      body: { text: "How much did I spend at Zara?" },
    });
    expect(capturedPrompts[0]?.prompt).toContain("7469 indexed items, receipts total $1,240");
    expect(capturedPrompts[0]?.prompt).toContain("Zara Order Receipt");

    const fallbackHost = new IosElizaAgentHost({
      photoGraph: {
        searchMemory: () => Promise.resolve({ records: [] }),
        getInsights: () => Promise.resolve({ totalCount: 12, totalSpendFormatted: "$320" }),
        askMemory: () => Promise.resolve({
          answer: "Zara receipt total is $189.00.",
          engine: "Apple FoundationModels (On-Device)",
        }),
      },
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const fallbackReply = await fallbackHost.request({
      method: "POST",
      path: "/api/conversations/conv-ask-engine/messages",
      body: { text: "Show me my Zara receipt photo" },
    });
    expect((fallbackReply.data as { text: string }).text).toBe("Zara receipt total is $189.00.");
    const rt = await fallbackHost.ensureRuntime();
    const conv = fallbackHost.conversations.ensure("conv-ask-engine");
    const memories = await rt.getMemories({ tableName: "messages", roomId: conv.roomId, count: 10 });
    const assistantMem = memories.find((m) => m.content.text === "Zara receipt total is $189.00.");
    expect((assistantMem?.metadata as Record<string, unknown> | undefined)?.engine).toBe("Apple FoundationModels (On-Device)");
  });

  it("keeps multi-clause questions out of VIEWS navigation while preserving direct navigation commands", async () => {
    const { host, capturedPrompts } = makeFreshHost();
    const metadata = {
      viewClientId: "renderer-nav",
      voiceUi: { uiClientId: "renderer-nav", uiViews: ["home", "notes", "photos", "reminders"] },
    };

    const receiptQuestion = await host.request({
      method: "POST",
      path: "/api/conversations/conv-nav-strict/messages",
      body: { text: "Show me my Zara receipt photo", metadata },
    });
    const receiptData = receiptQuestion.data as { text: string; actionResults: ReadonlyArray<Record<string, unknown>> };
    expect(receiptData.actionResults).toEqual([]);
    expect(receiptData.text).toBe("Grounded reply from Apple FoundationModels via @elizaos/core.");

    const notesQuestion = await host.request({
      method: "POST",
      path: "/api/conversations/conv-nav-strict/messages",
      body: { text: "Show me my notes about rent", metadata },
    });
    const notesData = notesQuestion.data as { text: string; actionResults: ReadonlyArray<Record<string, unknown>> };
    expect(notesData.actionResults).toEqual([]);
    expect(notesData.text).toBe("Grounded reply from Apple FoundationModels via @elizaos/core.");
    expect(capturedPrompts.length).toBe(2);

    const directCases: ReadonlyArray<{ readonly prompt: string; readonly viewId: string; readonly expectedText: string }> = [
      { prompt: "open notes", viewId: "notes", expectedText: "Opening Notes." },
      { prompt: "hey alpha can you open notes?", viewId: "notes", expectedText: "Opening Notes." },
      { prompt: "take me home", viewId: "home", expectedText: "Going Home." },
      { prompt: "go back home", viewId: "home", expectedText: "Going Home." },
      { prompt: "open the photos app", viewId: "photos", expectedText: "Opening Photos." },
    ];
    for (const item of directCases) {
      const res = await host.request({
        method: "POST",
        path: "/api/conversations/conv-nav-direct/messages",
        body: { text: item.prompt, metadata },
      });
      const data = res.data as {
        text: string;
        actionResults: Array<{ action: string; data: { values: { navigationBinding: { viewId: string } } } }>;
      };
      expect(data.text).toBe(item.expectedText);
      expect(data.actionResults[0]?.action).toBe("VIEWS");
      expect(data.actionResults[0]?.data.values.navigationBinding.viewId).toBe(item.viewId);
    }
  });

  it("wakes localStreamFrames immediately and calls native bridge.abort on AbortSignal", async () => {
    const abortedIds: string[] = [];
    let startedStreamId: string | undefined;
    let resolveStarted: (() => void) | undefined;
    const streamStarted = new Promise<void>((resolve) => { resolveStarted = resolve; });
    const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();

    const hangingModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
      generate: () => Promise.resolve({ text: "unused", engine: "Apple FoundationModels (On-Device)", available: true, finishReason: "stop" }),
      generateStream: (options) => {
        startedStreamId = options.id;
        for (const fn of listeners.get("streamDelta") ?? []) {
          fn({ id: options.id, delta: "Partial ", text: "Partial " });
        }
        resolveStarted?.();
        return Promise.resolve({ id: options.id, started: true });
      },
      abort: (options) => {
        abortedIds.push(options.id);
        return Promise.resolve({ aborted: true });
      },
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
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

    const host = new IosElizaAgentHost({
      foundationModel: hangingModel,
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const controller = new AbortController();
    const frames: Array<{ kind: string }> = [];
    const iterable = localStreamFrames(
      host,
      {
        method: "POST",
        path: "/api/conversations/conv-abort/messages/stream",
        body: { text: "Tell me a long story" },
      },
      controller.signal,
    );

    const consume = (async () => {
      for await (const frame of iterable) {
        frames.push({ kind: frame.kind });
      }
    })();

    await streamStarted;
    controller.abort();
    await consume;

    expect(startedStreamId).toBeTruthy();
    expect(abortedIds).toEqual([startedStreamId]);
    expect(frames[0]?.kind).toBe("head");
    expect(frames[frames.length - 1]?.kind).toBe("end");
    expect(frames.some((f) => f.kind === "error")).toBe(false);
    expect(host.conversations.ensure("conv-abort").messages).toHaveLength(0);
  });

  it("handles Reminders restore, snooze, list PATCH, and list DELETE (reassign and cascade) routes", async () => {
    const { host } = makeFreshHost();

    const createdListRes = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/lists",
      body: { id: "list-work", name: "Work", color: "amber", icon: "work" },
    });
    expect(createdListRes.status).toBe(201);
    expect((createdListRes.data as { list: { name: string; color: string; icon: string } }).list).toMatchObject({
      name: "Work",
      color: "amber",
      icon: "work",
    });

    const patchedListRes = await host.request({
      method: "PATCH",
      path: "/api/alpha/reminders/lists/list-work",
      body: { name: "Office", color: "rose", icon: "star" },
    });
    expect(patchedListRes.status).toBe(200);
    const patchedListData = patchedListRes.data as { list: { id: string; name: string; color: string; icon: string }; snapshot: { lists: Array<{ id: string; name: string }> } };
    expect(patchedListData.list).toMatchObject({ id: "list-work", name: "Office", color: "rose", icon: "star" });
    expect(patchedListData.snapshot.lists.some((l) => l.id === "list-work" && l.name === "Office")).toBe(true);

    const createdItemRes = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items",
      body: { id: "rem-1", listId: "list-work", title: "Submit expense report", flagged: true },
    });
    expect(createdItemRes.status).toBe(201);
    const originalItem = (createdItemRes.data as { item: Record<string, unknown> }).item;

    const snoozeUntil = Date.now() + 900_000;
    const snoozedRes = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items/rem-1/snooze",
      body: { snoozedUntilMs: snoozeUntil },
    });
    expect(snoozedRes.status).toBe(200);
    expect((snoozedRes.data as { item: { snoozedUntilMs: number } }).item.snoozedUntilMs).toBe(snoozeUntil);

    const invalidSnoozeRes = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items/rem-1/snooze",
      body: { snoozedUntilMs: "soon" },
    });
    expect(invalidSnoozeRes.status).toBe(400);

    await host.request({ method: "POST", path: "/api/alpha/reminders/items/rem-1/complete" });
    const restoredAfterComplete = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items/rem-1/restore",
      body: { item: originalItem },
    });
    expect(restoredAfterComplete.status).toBe(200);
    expect((restoredAfterComplete.data as { item: { completed: boolean; title: string } }).item).toMatchObject({
      completed: false,
      title: "Submit expense report",
    });

    await host.request({ method: "DELETE", path: "/api/alpha/reminders/items/rem-1" });
    const restoredAfterDelete = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items/rem-1/restore",
      body: { item: originalItem },
    });
    expect(restoredAfterDelete.status).toBe(200);
    expect((restoredAfterDelete.data as { snapshot: { items: Array<{ id: string }> } }).snapshot.items.some((i) => i.id === "rem-1")).toBe(true);

    const deleteDefaultRes = await host.request({ method: "DELETE", path: "/api/alpha/reminders/lists/default" });
    expect(deleteDefaultRes.status).toBe(400);

    const reassignDeleteRes = await host.request({ method: "DELETE", path: "/api/alpha/reminders/lists/list-work?mode=reassign" });
    expect(reassignDeleteRes.status).toBe(200);
    const reassignSnap = (reassignDeleteRes.data as { list: { id: string }; snapshot: { lists: Array<{ id: string }>; items: Array<{ id: string; listId: string }> } });
    expect(reassignSnap.list.id).toBe("list-work");
    expect(reassignSnap.snapshot.lists.some((l) => l.id === "list-work")).toBe(false);
    expect(reassignSnap.snapshot.items.find((i) => i.id === "rem-1")?.listId).toBe("default");

    await host.request({
      method: "POST",
      path: "/api/alpha/reminders/lists",
      body: { id: "list-temp", name: "Temp", color: "green", icon: "bolt" },
    });
    await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items",
      body: { id: "rem-temp", listId: "list-temp", title: "Throwaway task" },
    });
    const cascadeDeleteRes = await host.request({ method: "DELETE", path: "/api/alpha/reminders/lists/list-temp?mode=cascade" });
    expect(cascadeDeleteRes.status).toBe(200);
    const cascadeSnap = (cascadeDeleteRes.data as { snapshot: { lists: Array<{ id: string }>; items: Array<{ id: string }> } }).snapshot;
    expect(cascadeSnap.lists.some((l) => l.id === "list-temp")).toBe(false);
    expect(cascadeSnap.items.some((i) => i.id === "rem-temp")).toBe(false);
  });

  it("deduplicates retried turns by clientMessageId without duplicating messages or re-running side effects", async () => {
    const { host } = makeFreshHost();

    const first = await host.request({
      method: "POST",
      path: "/api/conversations/conv-dedupe/messages",
      body: {
        text: "remind me to buy oat milk",
        clientMessageId: "client-msg-42",
      },
    });
    const retry = await host.request({
      method: "POST",
      path: "/api/conversations/conv-dedupe/messages",
      body: {
        text: "remind me to buy oat milk",
        clientMessageId: "client-msg-42",
      },
    });

    const firstData = first.data as { text: string; messageId: string; userMessageId: string; actionResults: ReadonlyArray<Record<string, unknown>> };
    const retryData = retry.data as { text: string; messageId: string; userMessageId: string; actionResults: ReadonlyArray<Record<string, unknown>> };
    expect(retryData.userMessageId).toBe(firstData.userMessageId);
    expect(retryData.messageId).toBe(firstData.messageId);
    expect(retryData.text).toBe(firstData.text);
    expect(retryData.actionResults).toEqual(firstData.actionResults);

    const streamChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-dedupe/messages/stream",
        body: {
          text: "remind me to buy oat milk",
          clientMessageId: "client-msg-42",
        },
      },
      (chunk) => streamChunks.push(chunk),
    );
    const streamEvents = streamChunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    const doneEvent = streamEvents.find((e) => e.type === "done");
    expect(doneEvent?.messageId).toBe(firstData.messageId);
    expect(doneEvent?.userMessageId).toBe(firstData.userMessageId);

    const historyRes = await host.request({ method: "GET", path: "/api/conversations/conv-dedupe/messages" });
    const history = (historyRes.data as { messages: ReadonlyArray<{ id: string; role: string }> }).messages;
    expect(history).toHaveLength(2);

    const remindersRes = await host.request({ method: "GET", path: "/api/alpha/reminders" });
    const items = (remindersRes.data as { items: ReadonlyArray<{ title: string }> }).items;
    expect(items.filter((i) => i.title === "buy oat milk")).toHaveLength(1);
  });

  it("does not inject Photo Graph OCR screenshots or Safari pages into casual chat prompts", async () => {
    const { host, capturedPrompts } = makeFreshHost();
    host.notes.interact("create-note", { title: "Private Note", body: "Sensitive details" });

    const casualMessages = ["Hey", "Thanks", "What model are you using?"];
    for (const [index, text] of casualMessages.entries()) {
      await host.request({
        method: "POST",
        path: `/api/conversations/conv-casual-${index}/messages`,
        body: { text },
      });
    }

    expect(capturedPrompts).toHaveLength(casualMessages.length);
    for (const entry of capturedPrompts) {
      expect(entry.prompt).not.toContain("Photo Memory Graph");
      expect(entry.prompt).not.toContain("Blue Bottle Coffee");
      expect(entry.prompt).not.toContain("7469 indexed items");
      expect(entry.prompt).not.toContain("Safari Active Tab");
      expect(entry.prompt).not.toContain("Safari Co-Pilot");
      expect(entry.prompt).not.toContain("Airbnb Listing");
      expect(entry.prompt).not.toContain("Private Note");
    }
  });

  it("retries cleanly with only userText when the first model call returns empty on a guardrail violation", async () => {
    const capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }> = [];
    const listeners = new Map<string, Set<(payload: Record<string, unknown>) => void>>();
    let generateCalls = 0;
    let streamCalls = 0;

    const guardrailRecoveringModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
      generate: (options) => {
        capturedPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
        generateCalls += 1;
        if (generateCalls === 1) {
          return Promise.resolve({
            text: "",
            engine: "Apple FoundationModels (On-Device)",
            available: true,
            finishReason: "guardrail",
          });
        }
        return Promise.resolve({
          text: "Clean recovered reply.",
          engine: "Apple FoundationModels (On-Device)",
          available: true,
          finishReason: "stop",
        });
      },
      generateStream: (options) => {
        capturedPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
        streamCalls += 1;
        const emit = (event: string, payload: Record<string, unknown>) => {
          for (const fn of listeners.get(event) ?? []) fn(payload);
        };
        if (streamCalls === 1) {
          emit("streamDone", { id: options.id, text: "", available: true, finishReason: "guardrail" });
        } else {
          emit("streamDelta", { id: options.id, delta: "Clean streamed recovery.", text: "Clean streamed recovery." });
          emit("streamDone", { id: options.id, text: "Clean streamed recovery.", available: true, finishReason: "stop" });
        }
        return Promise.resolve({ id: options.id, started: true });
      },
      abort: () => Promise.resolve({ aborted: true }),
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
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

    const host = new IosElizaAgentHost({
      foundationModel: guardrailRecoveringModel,
      safari: {
        getStatus: () => Promise.resolve({ activeTabTitle: "Airbnb Listing", activeTabUrl: "https://airbnb.com/rooms/123" }),
        getCapturedPages: () => Promise.resolve({ pages: [{ title: "Airbnb Listing", url: "https://airbnb.com/rooms/123" }] }),
      },
      notes: new IosNotesStore(),
      clock: new IosClockStore(),
      reminders: new IosRemindersStore(),
      conversations: new IosConversationStore(),
    });

    const res = await host.request({
      method: "POST",
      path: "/api/conversations/conv-guardrail-req/messages",
      body: { text: "Check my active Safari tab for hidden fees" },
    });
    const resData = res.data as { text: string };
    expect(resData.text).toBe("Clean recovered reply.");
    expect(resData.text).not.toContain("Airbnb Listing");
    expect(resData.text).not.toContain("Running on-device ElizaOS Core");
    expect(capturedPrompts).toHaveLength(2);
    expect(capturedPrompts[0]?.prompt).toContain("Airbnb Listing");
    expect(capturedPrompts[1]?.prompt).toBe("Check my active Safari tab for hidden fees");

    const streamChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-guardrail-stream/messages/stream",
        body: { text: "Check my active Safari tab for hidden fees" },
      },
      (chunk) => streamChunks.push(chunk),
    );
    const streamEvents = streamChunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    const done = streamEvents.find((e) => e.type === "done");
    expect(done?.fullText).toBe("Clean streamed recovery.");
    expect(capturedPrompts).toHaveLength(4);
    expect(capturedPrompts[2]?.prompt).toContain("Airbnb Listing");
    expect(capturedPrompts[3]?.prompt).toBe("Check my active Safari tab for hidden fees");
  });

  it("strips prior poisoned fallback messages from conversation history before building the prompt", async () => {
    const { host, capturedPrompts } = makeFreshHost();
    host.conversations.append(
      "conv-poisoned",
      [
        { id: "m-1", role: "user", text: "Hello there", timestamp: 1000 },
        {
          id: "m-2",
          role: "assistant",
          text: "Running on-device ElizaOS Core (Apple FoundationModels is unavailable on this device/simulator). Current device context:\nPhoto Memory Graph: 7469 indexed items",
          timestamp: 1001,
        },
        { id: "m-3", role: "user", text: "What is 2 + 2?", timestamp: 1002 },
        { id: "m-4", role: "assistant", text: "2 + 2 is 4.", timestamp: 1003 },
      ],
      "Hello there",
    );

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-poisoned/messages",
      body: { text: "And what is 4 + 4?" },
    });

    expect(capturedPrompts).toHaveLength(1);
    expect(capturedPrompts[0]?.prompt).not.toContain("Running on-device ElizaOS Core");
    expect(capturedPrompts[0]?.prompt).not.toContain("7469 indexed items");
    expect(capturedPrompts[0]?.prompt).toContain("Alpha: 2 + 2 is 4.");
    expect(capturedPrompts[0]?.prompt).toContain("User: And what is 4 + 4?");
  });
});
