// @vitest-environment happy-dom
import { ConversationRecord, readReplyStream } from "@elizaos/agent";
import { Schema } from "effect";
import net from "node:net";
import path from "node:path";
import { Readable } from "node:stream";
import { expect, it, vi } from "vitest";
import { attachCoreScreen } from "../src/assistant/core-screen.vibe";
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
