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

  it("streams tokens from Apple FoundationModels via @elizaos/core useModel with live Photo Graph, Safari, Notes, Clock, and Reminders context", async () => {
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
    expect(capturedPrompts[0]?.prompt).toContain("Airbnb Listing");

    const events = chunks
      .map((line) => line.replace(/^data:\s*/, "").trim())
      .filter(Boolean)
      .map((json) => JSON.parse(json) as Record<string, unknown>);
    expect(events.some((e) => e.type === "token" && e.text === "You spent ")).toBe(true);
    const done = events.find((e) => e.type === "done");
    expect(done?.fullText).toBe("You spent $42 at Blue Bottle.");
    expect(done?.agentName).toBe("Alpha");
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
});
