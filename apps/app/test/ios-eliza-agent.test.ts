// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { ConversationRecord, statusRead } from "@elizaos/agent";
import { createNotesClient } from "@elizaos/plugin-notes-client";
import { Schema } from "effect";
import { describe, expect, it } from "vitest";
import {
  loadIosAgentHostConfig,
  saveIosAgentHostConfig,
  type AppleFoundationModelPlugin,
} from "../src/platform/index.vibe";
import { BrowserAsyncContextStorage, IosElizaAgentHost, ensureIosCoreHostPrimitives } from "../src/platform/iosAgentRuntime.ts";
import { civilDateAt, formatCivilDate } from "../src/reminders/recurrence.ts";
import { foundationText, framesAbortedOnceStarted, freshIosStores, iosTurnController, nativeListeners, nativeStreamStart, sseEvents } from "./fakes/ios.ts";

function createFakeFoundationModel(
  capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }>,
  options?: {
    readonly onGenerate?: (prompt: string, systemPrompt?: string) => string | undefined;
    readonly onStream?: (prompt: string, systemPrompt?: string) => readonly string[] | undefined;
  },
): AppleFoundationModelPlugin {
  const { emit, addListener } = nativeListeners();
  return {
    isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
    generate: (req) => {
      capturedPrompts.push({ systemPrompt: req.systemPrompt, prompt: req.prompt });
      const custom = options?.onGenerate?.(req.prompt, req.systemPrompt);
      return foundationText(custom ?? "Grounded reply from Alpha.");
    },
    generateStream: (req) => {
      capturedPrompts.push({ systemPrompt: req.systemPrompt, prompt: req.prompt });
      const customChunks = options?.onStream?.(req.prompt, req.systemPrompt);
      const chunks = customChunks ?? ["You spent ", "$42 at Blue Bottle."];
      let full = "";
      for (const delta of chunks) {
        full += delta;
        emit("streamDelta", { id: req.id, delta, text: full });
      }
      emit("streamDone", { id: req.id, text: full, available: true, finishReason: "stop" });
      return Promise.resolve({ id: req.id, started: true });
    },
    abort: () => Promise.resolve({ aborted: true }),
    embed: () => Promise.resolve({ vector: [0.25, 0.5, 0.75] }),
    addListener,
  };
}

const airbnbSafari = {
  getStatus: () => Promise.resolve({ activeTabTitle: "Airbnb Listing", activeTabUrl: "https://airbnb.com/rooms/123" }),
  getCapturedPages: () => Promise.resolve({ pages: [{ title: "Airbnb Listing", url: "https://airbnb.com/rooms/123" }] }),
};

function makeFreshHost(modelOptions?: {
  readonly onGenerate?: (prompt: string, systemPrompt?: string) => string | undefined;
  readonly onStream?: (prompt: string, systemPrompt?: string) => readonly string[] | undefined;
}) {
  const capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }> = [];
  const host = new IosElizaAgentHost({
    foundationModel: createFakeFoundationModel(capturedPrompts, modelOptions),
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
    safari: airbnbSafari,
    ...freshIosStores(),
  });
  return { host, capturedPrompts };
}

describe("iOS @elizaos/core AgentRuntime with Apple FoundationModels provider", () => {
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
        "alpha-calendar",
      ]),
    );
    expect(diag.actions).toEqual(
      expect.arrayContaining([
        "VIEWS",
        "NOTES_LIST",
        "NOTES_GET",
        "NOTES_CREATE",
        "NOTES_UPDATE",
        "NOTES_DELETE",
        "CLOCK_STATE",
        "CLOCK_TIMER",
        "CLOCK_ALARM",
        "REMINDERS_LIST",
        "REMINDERS_CREATE",
        "REMINDERS_COMPLETE",
        "REMINDERS_DELETE",
        "MEMORY_GRAPH_SEARCH",
        "MEMORY_GRAPH_INSIGHTS",
        "MEMORY_GRAPH_ASK",
        "SAFARI_COPILOT_STATUS",
        "SAFARI_COPILOT_PAGES",
        "CALENDAR_LIST",
        "CALENDAR_CREATE",
      ]),
    );

    const rt = await host.ensureRuntime();
    const embedding = await rt.useModel("TEXT_EMBEDDING", { text: "espresso" });
    expect(embedding).toEqual([0.25, 0.5, 0.75]);
  });

  it("streams tokens from Apple FoundationModels via @elizaos/core useModel and calls Photo Graph and Safari tools on demand", async () => {
    const { host, capturedPrompts } = makeFreshHost({
      onStream: (prompt) => {
        if (!prompt.includes("Tool Result (MEMORY_GRAPH_SEARCH)")) {
          return [JSON.stringify({ tool_calls: [{ name: "MEMORY_GRAPH_SEARCH", arguments: { query: "coffee" } }] })];
        }
        return ["You spent ", "$42 at Blue Bottle."];
      },
      onGenerate: (prompt) => {
        if (!prompt.includes("Tool Result (SAFARI_COPILOT_STATUS)")) {
          return JSON.stringify({ tool_calls: [{ name: "SAFARI_COPILOT_STATUS", arguments: {} }] });
        }
        return "Your active Safari tab is Airbnb Listing.";
      },
    });
    const chunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-1/messages/stream",
        body: { text: "How much did I spend on coffee?" },
      },
      (chunk) => chunks.push(chunk),
    );

    expect(capturedPrompts.length).toBe(2);
    expect(capturedPrompts[0]?.prompt).not.toContain("Blue Bottle Coffee");
    expect(capturedPrompts[1]?.prompt).toContain("Blue Bottle Coffee");
    expect(capturedPrompts[1]?.prompt).not.toContain("Airbnb Listing");

    const events = sseEvents(chunks);
    expect(events.some((e) => e.type === "token" && String(e.text).includes("tool_calls"))).toBe(false);
    expect(events.some((e) => e.type === "token" && e.text === "You spent ")).toBe(true);
    const done = events.find((e) => e.type === "done");
    expect(done?.fullText).toBe("You spent $42 at Blue Bottle.");
    expect(done?.agentName).toBe("Alpha");

    const safariRes = await host.request({
      method: "POST",
      path: "/api/conversations/conv-safari/messages",
      body: { text: "Check my active Safari tab for hidden fees" },
    });
    expect((safariRes.data as { text: string }).text).toBe("Your active Safari tab is Airbnb Listing.");
    expect(capturedPrompts[3]?.prompt).toContain("Airbnb Listing");
    expect(capturedPrompts[3]?.prompt).not.toContain("Blue Bottle Coffee");
  });

  it("executes real Eliza VIEWS, Notes, Reminders, and Clock actions via LLM tool calls and persists snapshots", async () => {
    const { host } = makeFreshHost({
      onGenerate: (prompt) => {
        if (prompt.includes("Tool Result (VIEWS)")) {
          return prompt.includes("Going Home.") ? "Going Home." : "Opening Notes.";
        }
        if (prompt.includes("Tool Result (NOTES_CREATE)")) {
          return "Created note espresso.";
        }
        if (prompt.includes("Tool Result (REMINDERS_CREATE)")) {
          return "Added reminder to call mom.";
        }
        if (prompt.includes("Tool Result (CLOCK_TIMER)")) {
          return "Started a 5 minute timer.";
        }
        if (prompt.includes("Tool Result (CLOCK_ALARM)")) {
          return "Set an alarm for 7:30 AM.";
        }
        const lastUser = prompt.split("\n").filter((l) => l.startsWith("User:")).pop() ?? "";
        if (lastUser.includes("open notes")) {
          return JSON.stringify({ tool_calls: [{ name: "VIEWS", arguments: { viewId: "notes" } }] });
        }
        if (lastUser.includes("take me home")) {
          return JSON.stringify({ tool_calls: [{ name: "VIEWS", arguments: { viewId: "home" } }] });
        }
        if (lastUser.includes("espresso")) {
          return JSON.stringify({ tool_calls: [{ name: "NOTES_CREATE", arguments: { title: "espresso", body: "Buy Ethiopian beans" } }] });
        }
        if (lastUser.includes("test note")) {
          return JSON.stringify({ tool_calls: [{ name: "NOTES_CREATE", arguments: { title: "test note" } }] });
        }
        if (lastUser.includes("ingredients for tacos")) {
          return JSON.stringify({ tool_calls: [{ name: "NOTES_CREATE", arguments: { title: "Ingredients for tacos", body: "Tortillas, ground beef or beans, salsa, lettuce, and cheese." } }] });
        }
        if (lastUser.includes("call mom")) {
          return JSON.stringify({ tool_calls: [{ name: "REMINDERS_CREATE", arguments: { title: "call mom" } }] });
        }
        if (lastUser.includes("5 minutes")) {
          return JSON.stringify({ tool_calls: [{ name: "CLOCK_TIMER", arguments: { action: "create", durationSeconds: 300 } }] });
        }
        if (lastUser.includes("7:30 am")) {
          return JSON.stringify({ tool_calls: [{ name: "CLOCK_ALARM", arguments: { action: "create", hour: 7, minute: 30 } }] });
        }
        return "Done.";
      },
    });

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

    const priorNotes = new Set(host.notes.snapshot().notes.map(({ id }) => id));
    const noteReply = await host.request({
      method: "POST",
      path: "/api/conversations/conv-actions/messages",
      body: { text: "take a note about espresso: Buy Ethiopian beans" },
    });
    expect((noteReply.data as { text: string }).text).toContain("espresso");

    for (const text of ["Create a new note titled “test note”", "Create a new note to get ingredients for tacos, and add the basic ingredients for tacos"]) {
      await host.request({ method: "POST", path: "/api/conversations/conv-actions/messages", body: { text } });
    }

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
    expect(notesSnapshot.notes.filter(({ id }) => !priorNotes.has(id)).map(({ title, body }) => ({ title, body }))).toEqual([
      { title: "Ingredients for tacos", body: "Tortillas, ground beef or beans, salsa, lettuce, and cheese." },
      { title: "test note", body: "" },
      { title: "espresso", body: "Buy Ethiopian beans" },
    ]);
    const createdViaClient = await notesClient.interact("create-note", { content: "Packing list\nPassport", color: "green" });
    expect(createdViaClient.note?.title).toBe("Packing list");

    // spec/app/notes/trash.md, "Story: Erase for good"; spec/app/notes/editor.md, "Story: Write a note": a change prepared from older Notes is refused, and an erased recording waits until its audio is gone
    const voice = await notesClient.interact("create-note", { content: "Memo", format: { kind: "voice", data: { audioId: "browser-audio-1" } } });
    const base = voice.state.revision;
    const change = (path: string, body: Record<string, unknown>) => host.request({ method: "POST", path, body });
    const update = (content: string, expectedRevision: number) =>
      change("/api/notes/interact", { capability: "update-note", params: { id: voice.note?.id, content, expectedRevision } });
    expect((await update("From Alpha", base)).status).toBe(200);
    expect((await update("From an old draft", base)).status).toBe(409);
    expect((await notesClient.readState()).notes[0]?.title).toBe("From Alpha");
    const trashed = (await notesClient.interact("delete-note", { id: voice.note?.id, expectedRevision: base + 1 })).state;
    expect((await change("/api/notes/trash/erase", { scope: "all", expectedRevision: base })).status).toBe(409);
    expect((await notesClient.readState()).trash).toEqual(trashed.trash);
    const { recordingCleanup } = await notesClient.eraseTrash({ scope: "all", expectedRevision: trashed.revision });
    expect(recordingCleanup).toMatchObject([{ noteId: voice.note?.id, audioId: "browser-audio-1" }]);
    expect(await notesClient.readTrashRecordingCleanup()).toEqual(recordingCleanup);
    expect((await change("/api/alpha/notes/browser-cleanup", { ...recordingCleanup[0] })).data).toEqual({ status: "confirmed" });
    expect(await notesClient.readTrashRecordingCleanup()).toEqual([]);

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

    const controller = await iosTurnController(host);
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
      expect(bufferedResult.reply.text).toBe("Grounded reply from Alpha.");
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

  it("reads flat native Photo Memory Graph getInsights payloads via tools and offline askMemory engine field", async () => {
    const capturedPrompts: Array<{ readonly systemPrompt?: string; readonly prompt: string }> = [];
    const host = new IosElizaAgentHost({
      foundationModel: createFakeFoundationModel(capturedPrompts, {
        onGenerate: (prompt) => {
          if (!prompt.includes("Tool Result (MEMORY_GRAPH_INSIGHTS)")) {
            return JSON.stringify({
              tool_calls: [
                { name: "MEMORY_GRAPH_INSIGHTS", arguments: {} },
                { name: "MEMORY_GRAPH_SEARCH", arguments: { query: "Zara" } },
              ],
            });
          }
          return "You spent $189.00 at Zara across 7,469 indexed items.";
        },
      }),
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
      ...freshIosStores(),
    });

    await host.request({
      method: "POST",
      path: "/api/conversations/conv-flat-insights/messages",
      body: { text: "How much did I spend at Zara?" },
    });
    expect(capturedPrompts[1]?.prompt).toContain("7469 indexed items, receipts total $1,240");
    expect(capturedPrompts[1]?.prompt).toContain("Zara Order Receipt");

    const fallbackHost = new IosElizaAgentHost({
      photoGraph: {
        searchMemory: () => Promise.resolve({ records: [] }),
        getInsights: () => Promise.resolve({ totalCount: 12, totalSpendFormatted: "$320" }),
        askMemory: () => Promise.resolve({
          answer: "Zara receipt total is $189.00.",
          engine: "Apple FoundationModels (On-Device)",
        }),
      },
      ...freshIosStores(),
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

  it("never regex-bypasses an available LLM and preserves deterministic offline navigation only when no LLM is available", async () => {
    const { host, capturedPrompts } = makeFreshHost();
    const metadata = {
      viewClientId: "renderer-nav",
      voiceUi: {
        uiClientId: "renderer-nav",
        uiViews: ["home", "notes", "photos", "photo-library", "albums", "reminders", "files", "downloads", "all-files", "documents", "files-trash"],
      },
    };

    const openNotesWithLlm = await host.request({
      method: "POST",
      path: "/api/conversations/conv-nav-strict/messages",
      body: { text: "open notes", metadata },
    });
    const openNotesData = openNotesWithLlm.data as { text: string; actionResults: ReadonlyArray<Record<string, unknown>> };
    expect(openNotesData.actionResults).toEqual([]);
    expect(openNotesData.text).toBe("Grounded reply from Alpha.");
    expect(capturedPrompts).toHaveLength(1);

    const offlineHost = new IosElizaAgentHost({
      ...freshIosStores(),
    });

    const notesQuestionOffline = await offlineHost.request({
      method: "POST",
      path: "/api/conversations/conv-nav-offline-q/messages",
      body: { text: "Show me my notes about rent", metadata },
    });
    expect((notesQuestionOffline.data as { actionResults: ReadonlyArray<Record<string, unknown>> }).actionResults).toEqual([]);

    const directCases: ReadonlyArray<{ readonly prompt: string; readonly viewId: string; readonly expectedText?: string }> = [
      { prompt: "open notes", viewId: "notes", expectedText: "Opening Notes." },
      { prompt: "hey alpha can you open notes?", viewId: "notes", expectedText: "Opening Notes." },
      { prompt: "take me home", viewId: "home", expectedText: "Going Home." },
      { prompt: "go back home", viewId: "home", expectedText: "Going Home." },
      { prompt: "open the photos app", viewId: "photos", expectedText: "Opening Photos." },
      { prompt: "Open files", viewId: "files", expectedText: "Opening Files." },
      { prompt: "Show me downloads", viewId: "downloads", expectedText: "Opening Downloads." },
      { prompt: "Show me all files", viewId: "all-files", expectedText: "Opening All files." },
      { prompt: "Show me documents", viewId: "documents", expectedText: "Opening Documents." },
      { prompt: "Show me trash", viewId: "files-trash", expectedText: "Opening Files Trash." },
      { prompt: "show photo albums", viewId: "albums" },
      { prompt: "show photo library", viewId: "photo-library" },
    ];
    for (const item of directCases) {
      const res = await offlineHost.request({
        method: "POST",
        path: "/api/conversations/conv-nav-direct/messages",
        body: { text: item.prompt, metadata },
      });
      const data = res.data as {
        text: string;
        actionResults: Array<{ action: string; data: { values: { navigationBinding: { viewId: string } } } }>;
      };
      if (item.expectedText !== undefined) expect(data.text).toBe(item.expectedText);
      expect(data.actionResults[0]?.action).toBe("VIEWS");
      expect(data.actionResults[0]?.data.values.navigationBinding.viewId).toBe(item.viewId);
    }

    const priorNotes = new Set(offlineHost.notes.snapshot().notes.map(({ id }) => id));
    const notesAtReceipt: number[] = [];
    await offlineHost.stream({
      method: "POST",
      path: "/api/conversations/conv-nav-direct/messages/stream",
      body: { text: "Create a new note titled “test note”" },
    }, (chunk) => {
      if (sseEvents([chunk])[0]?.type === "acknowledgment") notesAtReceipt.push(offlineHost.notes.snapshot().notes.length);
    });
    expect(notesAtReceipt).toEqual([priorNotes.size]);
    expect(offlineHost.notes.snapshot().notes.filter(({ id }) => !priorNotes.has(id))).toMatchObject([{ title: "test note", body: "" }]);
  });

  it("wakes localStreamFrames immediately and calls native bridge.abort on AbortSignal", async () => {
    const abortedIds: string[] = [];
    const start = nativeStreamStart();
    const { emit, addListener } = nativeListeners();

    const hangingModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
      generate: () => foundationText("unused"),
      generateStream: (options) => {
        emit("streamDelta", { id: options.id, delta: "Partial ", text: "Partial " });
        start.onStart(options.id);
        return Promise.resolve({ id: options.id, started: true });
      },
      abort: (options) => {
        abortedIds.push(options.id);
        return Promise.resolve({ aborted: true });
      },
      embed: () => Promise.resolve({ vector: [0.1, 0.2] }),
      addListener,
    };

    const host = new IosElizaAgentHost({
      foundationModel: hangingModel,
      ...freshIosStores(),
    });

    const frames = await framesAbortedOnceStarted(host, "/api/conversations/conv-abort/messages/stream", "Tell me a long story", start.started);

    expect(start.streamId()).toBeTruthy();
    expect(abortedIds).toEqual([start.streamId()]);
    expect(frames[0]?.kind).toBe("head");
    expect(frames[frames.length - 1]?.kind).toBe("end");
    expect(frames.some((f) => f.kind === "error")).toBe(false);
    expect(host.conversations.ensure("conv-abort").messages).toHaveLength(0);

    const kept = host.conversations.list();
    const listening = new AbortController();
    const heard: string[] = [];
    const feed = host.stream({ method: "GET", path: "/api/events?topic=module" }, (chunk) => { heard.push(chunk); }, listening.signal);
    await expect(host.stream({ method: "GET", path: "/api/unknown" }, (chunk) => { heard.push(chunk); })).rejects.toThrow();
    listening.abort();
    await feed;
    expect(heard).toEqual([]);
    expect(host.conversations.list()).toEqual(kept);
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

    host.reminders.updateItem("rem-1", { notifiedAtMs: Date.now() });
    const snoozedFromAlert = await host.request({
      method: "POST",
      path: "/api/alpha/reminders/items/rem-1/snooze",
      body: { untilMs: snoozeUntil + 60_000, idempotencyKey: "snooze-1" },
    });
    expect(snoozedFromAlert).toMatchObject({ status: 200, data: { item: { snoozedUntilMs: snoozeUntil + 60_000, notifiedAtMs: null } } });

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

    // spec/app/reminders/recurrence.md, "Story: Repeat reminders cleanly across months and leap years"
    const yesterday = formatCivilDate(civilDateAt(Date.now() - 86_400_000));
    const beforeDaily = host.reminders.createItem({ id: "rem-daily", title: "Water plants", dueDate: yesterday, recurrence: "daily", subtasks: [{ id: "s1", title: "Fern", done: true }] });
    const daily = { completed: false, completedAtMs: null, subtasks: [{ done: false }], history: [{ revision: 1 }] };
    const landedRes = await host.request({ method: "POST", path: "/api/alpha/reminders/items/rem-daily/complete" });
    expect(landedRes).toMatchObject({ status: 200, data: { item: daily, nextItem: daily } });
    expect((landedRes.data as { item: { dueDate: string } }).item.dueDate > yesterday).toBe(true);
    // spec/app/reminders/index.md, "Completing a reminder holds a five-second Undo snapshot and advances a repeating reminder to its next due day"
    const undoneRes = await host.request({ method: "POST", path: "/api/alpha/reminders/items/rem-daily/restore", body: { item: beforeDaily } });
    expect((undoneRes.data as { item: unknown }).item).toStrictEqual({ ...beforeDaily, revision: 3, updatedAtMs: expect.any(Number) as number });
    const landedOnce = { status: 200, data: { item: { completed: true, revision: 2 }, nextItem: null } };
    host.reminders.createItem({ id: "rem-once", title: "Post letter" });
    expect(await host.request({ method: "POST", path: "/api/alpha/reminders/items/rem-once/complete" })).toMatchObject(landedOnce);
    expect(await host.request({ method: "POST", path: "/api/alpha/reminders/items/rem-once/complete" })).toMatchObject(landedOnce);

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
    const { host } = makeFreshHost({
      onGenerate: (prompt) => {
        if (!prompt.includes("Tool Result (REMINDERS_CREATE)")) {
          return JSON.stringify({ tool_calls: [{ name: "REMINDERS_CREATE", arguments: { title: "buy oat milk" } }] });
        }
        return "Added reminder: buy oat milk.";
      },
    });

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
    const streamEvents = sseEvents(streamChunks);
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
    expect(capturedPrompts[0]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(capturedPrompts[1]?.systemPrompt).not.toContain("Apple FoundationModels");
    expect(capturedPrompts[2]?.systemPrompt).toContain("Apple FoundationModels (On-Device)");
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
    const { emit, addListener } = nativeListeners();
    let generateCalls = 0;
    let streamCalls = 0;

    const guardrailRecoveringModel: AppleFoundationModelPlugin = {
      isAvailable: () => Promise.resolve({ available: true, engine: "Apple FoundationModels (On-Device)", modelId: "apple-foundation-models" }),
      generate: (options) => {
        capturedPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
        generateCalls += 1;
        if (generateCalls === 1) {
          return foundationText("", "guardrail");
        }
        return foundationText("Clean recovered reply.");
      },
      generateStream: (options) => {
        capturedPrompts.push({ systemPrompt: options.systemPrompt, prompt: options.prompt });
        streamCalls += 1;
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
      addListener,
    };

    const host = new IosElizaAgentHost({
      foundationModel: guardrailRecoveringModel,
      safari: airbnbSafari,
      ...freshIosStores(),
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
    expect(capturedPrompts[0]?.systemPrompt).toContain("Available tools:");
    expect(capturedPrompts[1]?.prompt).toBe("Check my active Safari tab for hidden fees");
    expect(capturedPrompts[1]?.systemPrompt).not.toContain("Available tools:");

    const streamChunks: string[] = [];
    await host.stream(
      {
        method: "POST",
        path: "/api/conversations/conv-guardrail-stream/messages/stream",
        body: { text: "Check my active Safari tab for hidden fees" },
      },
      (chunk) => streamChunks.push(chunk),
    );
    const streamEvents = sseEvents(streamChunks);
    const done = streamEvents.find((e) => e.type === "done");
    expect(done?.fullText).toBe("Clean streamed recovery.");
    expect(capturedPrompts).toHaveLength(4);
    expect(capturedPrompts[2]?.systemPrompt).toContain("Available tools:");
    expect(capturedPrompts[3]?.prompt).toBe("Check my active Safari tab for hidden fees");
    expect(capturedPrompts[3]?.systemPrompt).not.toContain("Available tools:");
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
