// @vitest-environment happy-dom
import { ConversationRecord, readReplyStream } from "@elizaos/agent";
import { Schema } from "effect";
import net from "node:net";
import path from "node:path";
import { Readable } from "node:stream";
import { expect, it, vi } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
import { fresh } from "../src/platform/preferenceDocuments.vibe";
import { enrolledPhone } from "./eliza/conversation.ts";
import {
  agentCall, makeScratch, packedAgentRequest, startOfflineLocalAgent, waitForReady, writeOfflineLaunchDocument,
} from "./eliza/packed-agent.ts";
import { plugIn } from "./fakes/phone.ts";
import { plugins } from "./fakes/plugins.ts";

const conversationFrom = Schema.decodeUnknownSync(Schema.Struct({ conversation: ConversationRecord }));
const enrollmentFrom = Schema.decodeUnknownSync(Schema.Struct({ enrollmentId: Schema.String, installationId: Schema.String }));
const proposalList = Schema.decodeUnknownSync(Schema.Struct({
  proposals: Schema.Array(Schema.Struct({
    id: Schema.String, state: Schema.String,
    payload: Schema.Struct({
      requestMessageId: Schema.optional(Schema.String), enrollmentId: Schema.String, installationId: Schema.String,
      operation: Schema.Struct({ type: Schema.String, label: Schema.String }),
    }),
  })),
}));
const reviewTerminal = Schema.decodeUnknownOption(Schema.Struct({
  proposalId: Schema.String, state: Schema.Literal("pending"), executed: Schema.Literal(false),
  approvalRequired: Schema.Literal(true), awaitingUserInput: Schema.Literal(true),
}));
const modelRequest = Schema.decodeUnknownSync(Schema.Struct({
  id: Schema.String,
  op: Schema.String,
  messages: Schema.optional(Schema.Array(Schema.Struct({ role: Schema.String, content: Schema.optional(Schema.Unknown) }))),
}));

it('Shows a packed Notes screen review after another turn (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const stateDir = makeScratch("alpha-core-room-");
  const modelSocket = path.join(stateDir, "model.sock");
  const label = "Turn into checklist";
  const prompt = `Press ${label}`;
  const question = "What can you see on this screen?";
  const model = net.createServer((connection) => {
    let pending = "";
    connection.setEncoding("utf8").on("data", (chunk: string) => {
      pending += chunk;
      const lines = pending.split("\n");
      pending = lines.pop() ?? "";
      for (const line of lines) {
        const { id, op } = JSON.parse(line) as { id: string; op: string };
        const generating = op === "generate" || op === "generate_stream";
        const reply = generating ? {
          ...(op === "generate_stream" ? { event: "done" } : {}),
          text: "[answer] The inference fixture cannot operate controls.", toolCalls: [], finishReason: "stop",
        } : { loadedModelId: "gemma-4-e2b-it-q4" };
        connection.write(`${JSON.stringify({ id, ok: true, ...reply })}\n`);
      }
    });
  });
  await new Promise<void>((resolve) => model.listen(modelSocket, resolve));
  const launch = writeOfflineLaunchDocument(stateDir, {
    ALPHA_AI_MODE: "local", ALPHA_LOCAL_MODEL: "gemma-4-e2b-it-q4", ALPHA_LOCAL_LLM_SOCKET: modelSocket,
  });
  const resident = startOfflineLocalAgent(stateDir, launch);
  const { world } = enrolledPhone();
  const traffic: { path: string; status: number; wire: string }[] = [];
  const agent = async (request: Request) => {
    const response = await packedAgentRequest(resident, request);
    const heard = { path: new URL(request.url).pathname, status: response.status, wire: "" };
    traffic.push(heard);
    if (response.body === null) return response;
    const decoder = new TextDecoder();
    return new Response(response.body.pipeThrough(new TransformStream({
      transform(bytes, next) {
        heard.wire += decoder.decode(bytes, { stream: true });
        next.enqueue(bytes);
      },
      flush() { heard.wire += decoder.decode(); },
    })), { status: response.status, headers: response.headers });
  };
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let lease = "";
  let revision = 0;
  let offerReview: ((value: { approved: boolean }) => void) | undefined;
  const prepared: { id: string; lease: string; label: string }[] = [];
  const cards: { id: string; title: string; detail: string }[] = [];
  const effects: unknown[] = [];
  const endings: { id: string; kind: string; text?: string }[] = [];
  const stopped: string[] = [];
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: () => Promise.resolve(new Response(null, { status: 503 })) }),
    AlphaPreferences: () => ({ get: () => ({ found: false }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: () => undefined,
        stopped: ({ id }: { id: string }) => { stopped.push(id); },
        current: (asked: { lease: string }) => ({ current: asked.lease === lease }),
        prepare: (asked: (typeof prepared)[number]) => {
          prepared.push(asked);
          return asked.lease === lease && asked.label === label
            ? { nonce: crypto.randomUUID(), title: label, detail: "Local synthetic conversion preview" } : {};
        },
        review: (review: (typeof cards)[number]) => new Promise((resolve) => {
          cards.push(review);
          offerReview = resolve;
        }),
        commit: (asked: unknown) => { effects.push(asked); return { applied: true }; },
        reply: (asked: (typeof endings)[number]) => { if (asked.kind !== "preview") endings.push(asked); },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: () => ({ screen: {
        view: "notes", layer: "notes-editor", text: "Note", revision, lease, actionable: [], reviewable: [0],
        controls: [{ role: "button", label, consequence: "outward" }],
      } }),
      performNativeScreenAction: (asked: unknown) => { effects.push(asked); return { applied: false }; },
    }),
  });
  try {
    await waitForReady(resident);
    expect((await agentCall(resident, "GET", "/api/alpha/local-llm/status")).body).toMatchObject({ mode: "local" });
    await attachCoreScreen();
    const open = async () => conversationFrom((await agentCall(resident, "POST", "/api/conversations", {})).body).conversation;
    const send = (id: string, text: string, conversation: ReturnType<typeof conversationFrom>["conversation"]) => {
      revision += 1;
      lease = crypto.randomUUID();
      sendEvent?.("turn", { id, text, conversation });
      return lease;
    };
    const held = await open();
    send("screen-read", question, held);
    await vi.waitFor(() => {
      const read = endings.find(({ id }) => id === "screen-read");
      expect(read?.kind).toBe("finished");
      expect(read?.text).toContain(label);
    }, { timeout: 60_000 });
    const fresh = await open();
    const diagnostics = [];
    for (const [id, conversation] of [["same-room", held], ["fresh-room", fresh]] as const) {
      const start = traffic.length;
      const currentLease = send(id, prompt, conversation);
      const ownerCard = () => cards.find((card) => card.id === id);
      const ending = () => endings.find((reply) => reply.id === id);
      await vi.waitFor(() => expect(ownerCard() ?? ending()).toBeDefined(), { timeout: 60_000 }).catch(() => undefined);
      const read = traffic.slice(start);
      const stream = read.find(({ path }) => path.endsWith("/messages/stream"));
      const list = read.find(({ path }) => path === "/api/client-devices/proposals");
      const context = read.findLast(({ path, status }) => path === "/api/client-devices/context" && status === 200);
      const announced = new Set<string>();
      const reply = await readReplyStream(Readable.from([Buffer.from(stream?.wire ?? "")]), { onReady: (_words, actions) => {
        for (const { action, data } of actions) {
          const recognized = reviewTerminal(data);
          if (action === "PROPOSE_DEVICE_ACTION" && recognized._tag === "Some") announced.add(recognized.value.proposalId);
        }
      } });
      const action = reply.kind === "Done"
        ? reply.actionResults?.find(({ action }) => action === "PROPOSE_DEVICE_ACTION") : undefined;
      const review = reviewTerminal(action?.data);
      const enrollment = context === undefined ? undefined : enrollmentFrom(JSON.parse(context.wire));
      const matches = reply.kind === "Done" && review._tag === "Some" && list?.status === 200 && enrollment !== undefined
        ? proposalList(JSON.parse(list.wire)).proposals.filter((candidate) => candidate.id === review.value.proposalId
          && candidate.state === "pending" && (candidate.payload.requestMessageId === undefined || candidate.payload.requestMessageId === reply.userMessageId)
          && candidate.payload.enrollmentId === enrollment.enrollmentId && candidate.payload.installationId === enrollment.installationId
          && candidate.payload.operation.type === "screen_press" && candidate.payload.operation.label === label) : [];
      diagnostics.push({
        room: id, stream: stream?.status, ready: announced.size, terminal: reply.kind, review: review._tag,
        sameReview: review._tag === "Some" && announced.has(review.value.proposalId),
        listed: list?.status, links: matches.length,
        prepared: prepared.some((step) => step.id === id && step.lease === currentLease && step.label === label),
        card: ownerCard()?.title === label && ownerCard()?.detail === "Local synthetic conversion preview",
        finishedBeforeCard: ending() !== undefined,
      });
      expect(effects).toEqual([]);
      if (ownerCard() !== undefined) {
        offerReview?.({ approved: false });
        await vi.waitFor(() => expect(ending()).toMatchObject({ kind: "finished", text: "Declined." }), { timeout: 30_000 });
      } else if (ending() === undefined) {
        sendEvent?.("stop", { id });
        await vi.waitFor(() => expect(stopped).toContain(id), { timeout: 15_000 });
      }
    }
    expect(diagnostics).toEqual(["same-room", "fresh-room"].map((room) => ({
      room, stream: 200, ready: 1, terminal: "Done", review: "Some", sameReview: true,
      listed: 200, links: 1,
      prepared: true, card: true, finishedBeforeCard: false,
    })));
    expect(effects).toEqual([]);
  } finally {
    offerReview?.({ approved: false });
    unplug();
    await resident.stop();
    await new Promise<void>((resolve) => model.close(() => resolve()));
  }
}, 240_000);

it('Fills the same Wallet draft after an earlier screen press (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  const stateDir = makeScratch("alpha-core-wallet-room-");
  const modelSocket = path.join(stateDir, "model.sock");
  const openPass = "Press Add pass";
  const title = "Alpha Prototype Pass";
  const fill = `Fill Pass title with ${title}`;
  const factPrompts: string[] = [];
  const releaseFacts = Promise.withResolvers<void>();
  const modelErrors: NodeJS.ErrnoException[] = [];
  const model = net.createServer((connection) => {
    let pending = "";
    connection.on("error", (error) => { modelErrors.push(error); });
    connection.setEncoding("utf8").on("data", (chunk: string) => {
      pending += chunk;
      const lines = pending.split("\n");
      pending = lines.pop() ?? "";
      for (const line of lines) {
        const { id, op, messages } = modelRequest(JSON.parse(line));
        const generating = op === "generate" || op === "generate_stream";
        const subject = messages?.findLast(({ role }) => role === "user")?.content;
        const facts = typeof subject === "string" && subject.includes("The owner's message:")
          && subject.includes("PERSONAL_ASSISTANT_OWNER_");
        const write = (text: string) => {
          if (connection.destroyed) return;
          const reply = generating ? { ...(op === "generate_stream" ? { event: "done" } : {}),
            text, toolCalls: [], finishReason: "stop" } : { loadedModelId: "gemma-4-e2b-it-q4" };
          connection.write(`${JSON.stringify({ id, ok: true, ...reply })}\n`);
        };
        if (generating && facts && typeof subject === "string" && subject.includes(JSON.stringify(openPass))) {
          factPrompts.push(openPass);
          void releaseFacts.promise.then(() => write('{"PERSONAL_ASSISTANT_OWNER_TRAVEL":{"signal":"none","until":""},"PERSONAL_ASSISTANT_OWNER_TIMEZONE":{"zone":""}}'));
        } else {
          write("[answer] The inference fixture cannot operate controls.");
        }
      }
    });
  });
  await new Promise<void>((resolve) => model.listen(modelSocket, resolve));
  const launch = writeOfflineLaunchDocument(stateDir, {
    ALPHA_AI_MODE: "local", ALPHA_LOCAL_MODEL: "gemma-4-e2b-it-q4", ALPHA_LOCAL_LLM_SOCKET: modelSocket,
  });
  const resident = startOfflineLocalAgent(stateDir, launch);
  const { world } = enrolledPhone();
  const traffic = new Map<string, string>();
  const agent = async (request: Request) => {
    const response = await packedAgentRequest(resident, request);
    const route = new URL(request.url).pathname;
    if (!route.endsWith("/messages/stream") || response.body === null) return response;
    const decoder = new TextDecoder();
    return new Response(response.body.pipeThrough(new TransformStream({
      transform(bytes, next) {
        traffic.set(route, (traffic.get(route) ?? "") + decoder.decode(bytes, { stream: true }));
        next.enqueue(bytes);
      },
    })), { status: response.status, headers: response.headers });
  };
  let sendEvent: ((name: string, value: unknown) => void) | undefined;
  let lease = "";
  let revision = 0;
  let draft: string | undefined;
  const actions: { role: string; label: string; value?: string }[] = [];
  const replies = new Map<string, { kind: string; text?: string }>();
  const unplug = plugIn({
    ...plugins(world, { agent, cloud: () => Promise.resolve(new Response(null, { status: 503 })) }),
    AlphaPreferences: () => ({ get: () => ({ found: true, value: JSON.stringify({ ...fresh, askFirst: false }) }) }),
    AlphaCoreScreen: (emit) => {
      sendEvent = emit;
      return {
        ready: () => undefined,
        current: (asked: { lease: string }) => ({ current: asked.lease === lease }),
        reply: ({ id, kind, text }: { id: string; kind: string; text?: string }) => {
          if (kind !== "preview") replies.set(id, { kind, text });
        },
      };
    },
    AlphaOverlayHost: () => ({
      getNativeScreen: () => ({ screen: {
        view: "wallet", layer: draft === undefined ? "wallet-sections" : "wallet-add-pass",
        text: draft === undefined ? "Wallet sections" : "Add to Passes", revision, lease, actionable: [0],
        controls: draft === undefined ? [{ role: "button", label: "Add pass" }] : [{ role: "field", label: "Pass title" }],
      } }),
      performNativeScreenAction: (action: { lease: string; role: string; label: string; value?: string }) => {
        if (action.lease !== lease) return { applied: false };
        const { role, label, value } = action;
        actions.push({ role, label, ...(value === undefined ? {} : { value }) });
        if (role === "button" && label === "Add pass" && draft === undefined) draft = "";
        else if (role === "field" && label === "Pass title" && draft === "" && value === title) draft = value;
        else return { applied: false };
        return { applied: true };
      },
    }),
  });
  try {
    await waitForReady(resident);
    await attachCoreScreen();
    const open = async () => conversationFrom((await agentCall(resident, "POST", "/api/conversations", {})).body).conversation;
    const send = (id: string, text: string, conversation: ReturnType<typeof conversationFrom>["conversation"]) => {
      revision += 1;
      lease = crypto.randomUUID();
      sendEvent?.("turn", { id, text, conversation });
    };
    const streamOf = ({ id }: ReturnType<typeof conversationFrom>["conversation"]) => `/api/conversations/${id}/messages/stream`;
    const done = (id: string) => vi.waitFor(() => expect(replies.get(id)).toMatchObject({ kind: "finished", text: "Done." }), { timeout: 15_000 });
    const original = await open();
    const freshRoom = await open();
    send("open", openPass, original);
    await done("open");
    expect(draft).toBe("");
    send("read-new-room", "What can you see on this screen?", freshRoom);
    await vi.waitFor(() => expect(replies.get("read-new-room")).toMatchObject({ kind: "finished", text: expect.stringContaining("Pass title") }), { timeout: 15_000 });
    expect(traffic.get(streamOf(freshRoom))).toContain('"type":"done"');
    traffic.delete(streamOf(original));
    send("fill-same-room", fill, original);
    await vi.waitFor(() => expect(traffic.get(streamOf(original))).toContain('"type":"reply_ready"'), { timeout: 15_000 });
    await done("fill-same-room").catch(() => undefined);
    const withFactsHeld = {
      previousRoomFactModelCalls: factPrompts.length,
      terminal: traffic.get(streamOf(original))?.includes('"type":"done"'),
      reply: replies.get("fill-same-room"),
      draft,
      actions: [...actions],
    };
    const applied = [{ role: "button", label: "Add pass" }, { role: "field", label: "Pass title", value: title }];
    releaseFacts.resolve();
    if (!withFactsHeld.terminal) {
      await done("fill-same-room");
      expect({ draft, actions }).toEqual({ draft: title, actions: applied });
    }
    expect(modelErrors).toEqual([]);
    expect(withFactsHeld).toEqual({
      previousRoomFactModelCalls: 0,
      terminal: true,
      reply: { kind: "finished", text: "Done." },
      draft: title,
      actions: applied,
    });
  } finally {
    releaseFacts.resolve();
    unplug();
    await resident.stop();
    await new Promise<void>((resolve) => model.close(() => resolve()));
  }
}, 120_000);
