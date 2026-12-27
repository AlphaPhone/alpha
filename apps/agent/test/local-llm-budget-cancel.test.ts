import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { deviceOwner, deviceTurnPort } from "@elizaos/agent-host";
import { type AgentRuntime, type IAgentRuntime, runWithTrajectoryContext, SecretSwapSession, stringToUuid } from "@elizaos/core";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import { compactLocalUdsTools, HOST_CONTACT_GUIDANCE } from "../src/plugins/local-compactor.ts";
import {
  AlphaLocalLlmController,
  compactLocalPromptText,
  compactLocalUdsMessages,
  isLocalSystemPromptLeak,
  localLlmRoutes,
  LOCAL_LLM_DEFAULT_MODEL_ID,
  MAX_LOCAL_PROMPT_CHARS,
  MAX_LOCAL_TOOLS_CHARS,
  parseLocalModelOutput,
} from "../src/plugins/local-llm.ts";

async function withUdsHost(
  prefix: string,
  handler: (frame: Record<string, unknown>, socket: net.Socket) => void,
  run: (controller: AlphaLocalLlmController) => Promise<void>,
): Promise<void> {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  const sock = path.join(dir, "local-llm.sock");
  const sockets = new Set<net.Socket>();
  const server = net.createServer((socket) => {
    sockets.add(socket);
    socket.on("close", () => { sockets.delete(socket); });
    socket.setEncoding("utf8");
    let buf = "";
    socket.on("data", (chunk: string) => {
      buf += chunk;
      for (let idx = buf.indexOf("\n"); idx >= 0; idx = buf.indexOf("\n")) {
        const line = buf.slice(0, idx).trim();
        buf = buf.slice(idx + 1);
        if (line === "") continue;
        handler(JSON.parse(line) as Record<string, unknown>, socket);
      }
    });
  });
  await new Promise<void>((resolve) => { server.listen(sock, resolve); });
  const controller = new AlphaLocalLlmController({
    stateDirectory: dir,
    launchBackend: "none",
    environment: { ALPHA_AI_MODE: "local", ALPHA_LOCAL_LLM_SOCKET: sock },
  });
  try {
    await run(controller);
  } finally {
    for (const socket of sockets) socket.destroy();
    await new Promise<void>((resolve) => { server.close(() => { resolve(); }); });
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

function buildOversizedProposalTool(includeScreenBranches: boolean): {
  readonly name: string;
  readonly description: string;
  readonly parameters: Record<string, unknown>;
} {
  const branches: Record<string, unknown>[] = [];
  if (includeScreenBranches) {
    branches.push(
      {
        type: "object",
        additionalProperties: false,
        required: ["type", "label"],
        properties: {
          type: { type: "string", enum: ["screen_press"] },
          label: { type: "string", description: "Exact control label ".repeat(80) },
        },
      },
      {
        type: "object",
        additionalProperties: false,
        required: ["type", "label", "value"],
        properties: {
          type: { type: "string", enum: ["screen_fill"] },
          label: { type: "string", description: "Exact field label ".repeat(80) },
          value: { type: "string", description: "Text to fill ".repeat(80) },
        },
      },
    );
  }
  for (let i = 0; i < 45; i += 1) {
    branches.push({
      type: "object",
      additionalProperties: false,
      required: ["type", "payload"],
      properties: {
        type: { type: "string", enum: [`device_op_${i}`] },
        payload: {
          type: "object",
          description: `Verbose device operation schema block ${i} `.repeat(60),
          properties: {
            target: { type: "string", description: "Target descriptor ".repeat(40) },
            body: { type: "string", description: "Operation body ".repeat(40) },
          },
        },
      },
    });
  }
  return {
    name: "PROPOSE_DEVICE_ACTION",
    description: "Propose a device operation on the phone. ".repeat(40),
    parameters: {
      type: "object",
      required: ["cue", "operation"],
      properties: {
        cue: { type: "string", description: "Short progress note ".repeat(40) },
        operation: { anyOf: branches },
      },
    },
  };
}

describe('Local UDS tool-schema budget, abort cancel, and warm-up (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', () => {
  it("recovers only the current device turn's exact screenshot when privacy filtering rewrites its data URL", async () => {
    const agentId = stringToUuid("vision-agent");
    const entityId = stringToUuid("vision-owner");
    const roomId = stringToUuid("vision-room");
    const text = "What is the title on this screenshot?";
    const data = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
    const url = `data:image/png;base64,${data}`;
    const secretSwapSession = new SecretSwapSession({ knownSecrets: { token: data }, stableKey: roomId });
    const protectedUrl = secretSwapSession.substituteText(url);
    const phone = secretSwapSession.substituteText("+12025550123");
    expect(protectedUrl).not.toBe(url);
    const frames: Record<string, unknown>[] = [];
    await withUdsHost("alpha-local-image-", (frame, socket) => {
      frames.push(frame);
      socket.end(`${JSON.stringify({ id: frame.id, ok: true, text: "Clock" })}\n`);
    }, async (controller) => {
      const ask = async (image: string, session = secretSwapSession, expired = false, guidance = false) => {
        const id = stringToUuid(`image-${image}-${expired}`);
        const saved = { id, roomId, agentId, entityId, content: { source: "device", text } };
        const runtime = {
          agentId, character: { name: "Alpha" }, adapter: {},
          getMemoryById: (key: string) => Promise.resolve(key === id ? saved : null),
        } as unknown as AgentRuntime;
        const port = deviceTurnPort(runtime, () => Effect.succeed(deviceOwner(agentId, entityId)), { viewsAllowed: true, completesReads: false });
        const live = await port.begin({
          headers: new Map(), conversationId: roomId, requestId: id, signal: new AbortController().signal,
          message: { ...saved, ...(expired ? { createdAt: 1 } : {}), content: {
            ...saved.content, attachments: [{ id: "one", mimeType: "image/png", url }],
          } },
        });
        if (!live) throw new Error("Missing device turn");
        try {
          return await live.run(async () => runWithTrajectoryContext({ roomId, messageId: id, secretSwapSession: session }, () =>
            controller.generate({ messages: [{ role: "user", content: [
              { type: "text", text: `${text}\n\nNote from the agent host, not the person:\nScreen context.` },
              { type: "image", mediaType: "image/png", image },
              ...(guidance ? [{ type: "text", text: `${HOST_CONTACT_GUIDANCE.trimStart()}${phone}: phone.` }] : []),
            ] }] }, runtime)));
        } finally {
          await live.end();
        }
      };
      await ask(protectedUrl, new SecretSwapSession({ stableKey: roomId }));
      await ask(`${protectedUrl}AA`);
      await ask(url.replace("iVBOR", "iVBOT"));
      await expect(ask(protectedUrl, secretSwapSession, true)).rejects.toThrow("expired");
      expect(frames).toEqual([]);
      await expect(ask(protectedUrl)).resolves.toContain("Clock");
      await expect(ask(protectedUrl, secretSwapSession, false, true)).resolves.toContain("Clock");
      const expected = { op: "describe_image", imageBase64: data, prompt: text };
      expect(frames).toMatchObject([expected, expected]);
      for (const frame of frames) {
        expect(frame.timeoutMs).toBeGreaterThan(0);
        expect(frame.timeoutMs).toBeLessThanOrEqual(180_000);
      }
    });
  });

  // spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all"
  it("preserves the planner's short answer and tool cue boundary across local prompt compaction", async () => {
    const rule = "Begin all text with one tag the person never sees: [promise] when saying you heard a request or will act (only in the cue field of the first tool call), or [answer] for your complete reply";
    const system = `Alpha\n\n${"Planner context. ".repeat(120)}\n\n${rule}. ${"Tool guidance. ".repeat(85)}Use only [promise] and [answer], spelled exactly.`;
    const owner = "Reply with the word peach only";
    const host = "\n\nNote from the agent host, not the person:\n";
    const prompts: string[][] = [];
    const replies = ["[answer] peach", "[promise] I'll look.", "peach", "understood", "[answer] okay"];
    await withUdsHost(
      "alpha-local-cue-",
      (frame, socket) => {
        const text = replies[prompts.length];
        const messages = Array.isArray(frame.messages) ? frame.messages : [];
        prompts.push(messages.map((message: unknown) => typeof message === "object" && message !== null && "content" in message
          && typeof message.content === "string" ? message.content : ""));
        socket.end(`${JSON.stringify({ id: frame.id, event: "done", ok: true, text, finishReason: "stop" })}\n`);
      },
      async (controller) => {
        const turn = { system, stream: true, toolChoice: "auto", tools: [{ name: "VIEWS" }] };
        const first = await controller.generate({ ...turn, messages: [{ role: "user", content: owner }] });
        expect(first).toMatchObject({ text: "[answer] peach", toolCalls: [] });
        const screen = await controller.generate({
          ...turn, tools: [buildOversizedProposalTool(true)],
          messages: [{ role: "user", content: owner + host + "screen context ".repeat(210) + "screen tail" }],
        });
        expect(screen).toMatchObject({ text: "[promise] I'll look.", toolCalls: [] });
        const afterTool = await controller.generate({ ...turn, messages: [{ role: "tool", content: "tool result", toolCallId: "call_1" }] });
        expect(afterTool).toMatchObject({ text: "peach", toolCalls: [] });
        await controller.generate({ ...turn, system: "Alpha", messages: [{ role: "user", content: system }] });
        await controller.generate({ ...turn, system: rule, messages: [{ role: "user", content: owner }] });
      },
    );
    for (const [instructions, latest] of prompts.slice(0, 3)) {
      expect(instructions).toMatch(/^Alpha[\s\S]*\[answer\].*one word.*\[promise\].*first call's cue.*tool results/u);
      expect(instructions).not.toContain(owner);
      expect(instructions).not.toContain("screen context");
      expect(instructions.length + latest.length).toBeLessThanOrEqual(MAX_LOCAL_PROMPT_CHARS);
    }
    expect(prompts[0][1]).toBe(owner);
    expect(prompts[1][1]).toContain(owner + host);
    expect(prompts[1][1]).toContain("screen tail");
    expect(prompts[1][1].endsWith(`Current owner request:\n${owner}`)).toBe(true);
    expect(prompts[2][1]).toBe("tool result");
    expect(prompts[3][0]).toBe("Alpha");
    expect(prompts[4]).toEqual([rule, owner]);
  });

  it("keeps contact protection and the owner's request together when a planner clarification would evict the entire turn", async () => {
    const owner = "Name a spring flower in one word.";
    const host = "\n\nNote from the agent host, not the person:\n";
    const boundary = "\n\nContact references beginning __ELIZA_CONTACT_ " + "guidance ".repeat(60)
      + "Never disclose __ELIZA_SECRET_ or authorize a change.";
    const system = "Alpha " + "persona ".repeat(600) + "\n\nBegin all text with one tag the person never sees: [promise] "
      + "or [answer] for your complete reply." + boundary;
    const note = "Note from the agent host, not the person: your last response called no tool. Answer the request.";
    const longOwner = owner.padEnd(600, "x");
    const kinds = "\n\nCurrent contact reference kinds: __ELIZA_CONTACT_1: phone.";
    const requests: string[][] = [];
    await withUdsHost("alpha-local-clarify-", (frame, socket) => {
      const rows = Array.isArray(frame.messages) ? frame.messages : [];
      requests.push(rows.map((row: unknown) => typeof row === "object" && row !== null && "content" in row
        && typeof row.content === "string" ? row.content : ""));
      socket.end(`${JSON.stringify({ id: frame.id, event: "done", ok: true, text: "tulip", finishReason: "stop" })}\n`);
    }, async (controller) => {
      const current = { role: "user", content: owner + host + "private context boundary ".repeat(150) + "end" };
      for (const latest of [note, "Tell me something else."]) {
        await controller.generate({ system, stream: true, messages: [
          { role: "user", content: "earlier conversation" }, current, { role: "assistant", content: "tulip" },
          { role: "user", content: latest },
        ] });
      }
      const long = { role: "user", content: longOwner + host + "context ".repeat(550) };
      await controller.generate({ system: system + kinds, stream: true, tools: [buildOversizedProposalTool(true)], messages: [long] });
      await controller.generate({ system, stream: true, messages: [long,
        { role: "assistant", content: "tulip" }, { role: "user", content: note + kinds }] });
    });
    const [rules, current, draft, retry] = requests[0];
    expect(rules).toContain("[answer]");
    expect(rules).toContain(boundary);
    expect(rules).not.toContain(owner);
    expect(current.startsWith(owner + host)).toBe(true);
    expect(current.endsWith("end")).toBe(true);
    expect([draft, retry]).toEqual(["tulip", note]);
    expect(requests[0].join("").length).toBeLessThanOrEqual(MAX_LOCAL_PROMPT_CHARS);
    expect(requests[1].join("")).not.toContain(owner);
    for (const frame of requests.slice(2)) {
      expect(frame.join("").length).toBeLessThanOrEqual(MAX_LOCAL_PROMPT_CHARS);
      expect(frame[0]).toContain("[answer]");
      expect(frame[0]).toContain(boundary);
      expect(frame[1].startsWith(longOwner + host)).toBe(true);
    }
    expect(requests[2][0]).toContain(kinds);
    expect(requests[3].at(-1)).toBe(note + kinds);
  });

  it('bounds a 100 KB PROPOSE_DEVICE_ACTION anyOf union and oversized first tools inside MAX_LOCAL_TOOLS_CHARS (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', async () => {
    const requests: Record<string, unknown>[] = [];
    await withUdsHost(
      "alpha-local-budget-",
      (frame, socket) => {
        requests.push(frame);
        socket.write(`${JSON.stringify({ id: frame.id, ok: true, text: "31", finishReason: "stop" })}\n`);
      },
      async (controller) => {
        const giantWithScreen = buildOversizedProposalTool(true);
        expect(JSON.stringify(giantWithScreen).length).toBeGreaterThan(100_000);

        await controller.generate({
          messages: [{ role: "user", content: "What is 12 plus 19?" }],
          tools: [
            giantWithScreen,
            { name: "VIEWS", description: "Show a phone view.", parameters: { type: "object", properties: { view: { type: "string" } } } },
            { name: "REPLY", parameters: { type: "object" } },
          ],
        });
        const firstTools = requests[0]?.tools as readonly Record<string, unknown>[];
        expect(Array.isArray(firstTools)).toBe(true);
        expect(JSON.stringify(firstTools).length).toBeLessThanOrEqual(MAX_LOCAL_TOOLS_CHARS);
        expect(firstTools.map((t) => (t.function as Record<string, unknown>).name)).toEqual(["PROPOSE_DEVICE_ACTION", "VIEWS", "REPLY"]);
        const firstOp = ((firstTools[0]?.function as Record<string, unknown>).parameters as Record<string, unknown>).properties as Record<string, unknown>;
        const anyOf = (firstOp.operation as Record<string, unknown>).anyOf as readonly Record<string, unknown>[];
        expect(anyOf).toHaveLength(2);

        const giantWithoutScreen = buildOversizedProposalTool(false);
        expect(JSON.stringify(giantWithoutScreen).length).toBeGreaterThan(100_000);
        await controller.generate({
          messages: [{ role: "user", content: "What is 12 plus 19?" }],
          tools: [giantWithoutScreen, { name: "REPLY", parameters: { type: "object" } }],
        });
        const secondTools = requests[1]?.tools as readonly Record<string, unknown>[];
        expect(Array.isArray(secondTools)).toBe(true);
        expect(JSON.stringify(secondTools).length).toBeLessThanOrEqual(MAX_LOCAL_TOOLS_CHARS);
        expect(secondTools.map((t) => (t.function as Record<string, unknown>).name)).toContain("PROPOSE_DEVICE_ACTION");

        await controller.generate({
          messages: [{ role: "user", content: "What is 12 plus 19?" }],
          tools: [
            {
              name: "GIANT_CUSTOM_TOOL",
              description: "Oversized tool",
              parameters: { type: "object", description: "x".repeat(50_000) },
            },
          ],
        });
        expect(requests[2]).not.toHaveProperty("tools");
      },
    );
  });

  // spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all"
  it("confirms only the latest native selection even after an earlier client timed out", async () => {
    const controller = new AlphaLocalLlmController({
      launchBackend: "cloud", environment: { ALPHA_LOCAL_LLM_URL: "http://127.0.0.1:8080" },
    });
    const request = async (mode: string, modeRevision?: number | string) => {
      const route = localLlmRoutes(controller).find(({ path }) => path === "/api/alpha/local-llm/mode")!;
      return route.handler({
        parameters: new Map(), query: new Map(), headers: new Map(), signal: new AbortController().signal,
        body: { mode, modelId: LOCAL_LLM_DEFAULT_MODEL_ID, modeRevision },
      });
    };
    expect(await request("cloud")).toMatchObject({ status: 200 });
    expect(await request("local", 2)).toMatchObject({ status: 503 });
    const settings = new Map<string, unknown>();
    let apply = false;
    controller.bindRuntime({
      setSetting: (key: string, value: unknown) => { if (apply) settings.set(key, value); },
      getSetting: (key: string) => settings.get(key),
    });
    expect(await request("local", 2)).toMatchObject({ status: 503 });
    expect(await request("cloud", 1)).toMatchObject({ status: 409 });
    apply = true;
    expect(await request("local", 2)).toMatchObject({
      status: 200, body: { ok: true, modeRevision: 2, mode: "local", activeModelId: LOCAL_LLM_DEFAULT_MODEL_ID },
    });
    expect(await request("local", 2)).toMatchObject({ status: 200 });
    expect(await request("cloud", 1)).toMatchObject({ status: 409 });
    expect(await request("cloud", 2)).toMatchObject({ status: 409 });
    expect(await request("cloud")).toMatchObject({ status: 409 });
    for (const invalid of [0, -1, 2.5, "3", Number.MAX_SAFE_INTEGER + 1]) {
      expect(await request("cloud", invalid)).toMatchObject({ status: 400 });
    }
    expect(controller.mode()).toBe("local");
    expect(await controller.activate(LOCAL_LLM_DEFAULT_MODEL_ID)).toMatchObject({ ok: true });
    expect(await controller.activate("qwen3.5-4b-q4")).toMatchObject({ ok: false, activeModelId: LOCAL_LLM_DEFAULT_MODEL_ID });
    expect(await request("cloud", 3)).toMatchObject({ status: 200, body: { mode: "cloud", modeRevision: 3 } });
    expect(await controller.activate(LOCAL_LLM_DEFAULT_MODEL_ID)).toMatchObject({ ok: false });
    expect(controller.mode()).toBe("cloud");
  });

  it("reports unavailable and crossed local model replies without changing the selected provider", async () => {
    const request = async (controller: AlphaLocalLlmController, operation: string, signal = new AbortController().signal) => {
      const route = localLlmRoutes(controller).find(({ path }) => path === `/api/alpha/local-llm/${operation}`)!;
      return route.handler({
        parameters: new Map(), query: new Map(), headers: new Map(), body: { modelId: LOCAL_LLM_DEFAULT_MODEL_ID }, signal,
      });
    };
    const absent = new AlphaLocalLlmController({ launchBackend: "cloud" });
    expect(await request(absent, "activate")).toMatchObject({ status: 503, body: { ok: false } });
    expect(absent.mode()).toBe("cloud");
    expect(await request(absent, "delete")).toMatchObject({ status: 503, body: { ok: false } });

    const aborted = new AbortController();
    await withUdsHost("alpha-model-replies-", (frame, socket) => {
      if (frame.op === "load" && !aborted.signal.aborted) {
        aborted.abort();
        return;
      }
      const reply = frame.op === "status"
        ? { id: frame.id, ok: true, engineAvailable: false, loadedModelId: null }
        : frame.op === "unload" ? { id: frame.id, ok: false } : { id: "unrelated", ok: true, modelId: frame.modelId, text: "Late reply" };
      socket.end(`${JSON.stringify(reply)}\n`);
    }, async (controller) => {
      expect(await request(controller, "status")).toMatchObject({ status: 200, body: { engineReady: false, activeStatus: "failed" } });
      expect(await request(controller, "activate", aborted.signal)).toMatchObject({ status: 503, body: { ok: false } });
      expect(await request(controller, "activate")).toMatchObject({ status: 503, body: { ok: false } });
      expect(await request(controller, "delete")).toMatchObject({ status: 503, body: { ok: false } });
      await expect(controller.generate({ prompt: "Current turn" })).rejects.toThrow("reply");
    });
  });

  it("requires explicit matching native load receipts for activation and planner warm-up", async () => {
    let result: Record<string, unknown> = {};
    const target = "qwen3.5-4b-q4";
    const warm = { providerOptions: { eliza: { warmUp: true } } };
    await withUdsHost("alpha-native-load-", (frame, socket) => {
      expect(frame.op).toBe("load");
      socket.end(`${JSON.stringify({ id: frame.id, ok: true, modelId: frame.modelId, ...result })}\n`);
    }, async (controller) => {
      for (result of [{}, { loaded: false }, { loaded: "true" }, { loaded: true, ok: false },
        { loaded: true, modelId: undefined }, { loaded: true, modelId: "another-model" }]) {
        expect(await controller.activate(target)).toMatchObject({ ok: false, activeModelId: LOCAL_LLM_DEFAULT_MODEL_ID });
        await expect(controller.generate(warm)).rejects.toThrow();
      }
      result = { loaded: true };
      expect(await controller.activate(target)).toMatchObject({ ok: true, activeModelId: target, activeStatus: "ready" });
      await expect(controller.generate(warm)).resolves.toBe("");
    });
  });

  it("does not report a native model as loaded from a socket path or a partial status reply", async () => {
    let result: Record<string, unknown> = { loadedModelId: LOCAL_LLM_DEFAULT_MODEL_ID };
    await withUdsHost("alpha-native-status-", (frame, socket) => {
      socket.end(`${JSON.stringify({ id: frame.id, ok: true, ...result })}\n`);
    }, async (controller) => {
      expect(await controller.status()).toMatchObject({ engineReady: false, activeStatus: "failed" });
      result = { ...result, engineAvailable: true };
      expect(await controller.status()).toMatchObject({ engineReady: true, activeStatus: "idle" });
      result = { ...result, loaded: true };
      expect(await controller.status()).toMatchObject({ engineReady: true, activeStatus: "ready" });
      result = { ...result, loadedModelId: "qwen3.5-4b-q4" };
      expect(await controller.status()).toMatchObject({ engineReady: true, activeStatus: "idle" });
    });
  });

  it("rejects a delayed warm-up even when the same model is reselected", async () => {
    let loaded!: (complete: () => void) => void;
    const requested = new Promise<() => void>((resolve) => { loaded = resolve; });
    await withUdsHost("alpha-warm-race-", (frame, socket) => {
      loaded(() => { socket.end(`${JSON.stringify({ id: frame.id, modelId: frame.modelId, ok: true, loaded: true })}\n`); });
    }, async (controller) => {
      const pending = controller.generate({ providerOptions: { eliza: { warmUp: true } } });
      const respond = await requested;
      controller.setMode("cloud");
      controller.setMode("local");
      respond();
      await expect(pending).rejects.toThrow("warm-up failed");
    });
  });

  it("does not let a delayed activation override a newer switch to cloud", async () => {
    let loaded!: (complete: () => void) => void;
    const request = new Promise<() => void>((resolve) => { loaded = resolve; });
    await withUdsHost("alpha-model-race-", (frame, socket) => {
      loaded(() => { socket.end(`${JSON.stringify({ id: frame.id, modelId: frame.modelId, ok: true, loaded: true })}\n`); });
    }, async (controller) => {
      const active = controller.activate(LOCAL_LLM_DEFAULT_MODEL_ID);
      const respond = await request;
      controller.setMode("cloud");
      respond();
      expect(await active).toMatchObject({ ok: false });
      expect(controller.mode()).toBe("cloud");
    });
  });

  it("gives ordinary resident streams the native turn budget even without an enrolled screen", async () => {
    const frames: Record<string, unknown>[] = [];
    await withUdsHost("alpha-uds-budget-", (frame, socket) => {
      frames.push(frame);
      socket.end(`${JSON.stringify({ id: frame.id, event: "done", ok: true, text: "Ready", finishReason: "stop" })}\n`);
    }, async (controller) => {
      const messages = [{ role: "user", content: "A brief reply" }];
      const signal = new AbortController().signal;
      await controller.generate({ messages, stream: true, signal });
      await controller.generate({ messages, onStreamChunk: () => {}, signal });
      await controller.generate({ messages, stream: true });
      await controller.generate({ messages, signal });
    });
    expect(frames.map(({ op, timeoutMs }) => [op, timeoutMs])).toEqual([
      ["generate_stream", 180_000],
      ["generate_stream", 180_000],
      ["generate_stream", undefined],
      ["generate", undefined],
    ]);
  });

  it.each(["generate_stream", "describe_image"])('cancels %s without waiting for completion (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', async (operation) => {
    const frames: Record<string, unknown>[] = [];
    let generateStarted!: () => void;
    const startedPromise = new Promise<void>((resolve) => { generateStarted = resolve; });
    let cancelReceived!: (frame: Record<string, unknown>) => void;
    const cancelPromise = new Promise<Record<string, unknown>>((resolve) => { cancelReceived = resolve; });

    await withUdsHost(
      "alpha-local-cancel-",
      (frame, socket) => {
        frames.push(frame);
        if (frame.op === operation) {
          generateStarted();
          return;
        }
        if (frame.op === "cancel") {
          cancelReceived(frame);
          socket.write(`${JSON.stringify({ id: frame.id, ok: true })}\n`);
        }
      },
      async (controller) => {
        const abort = new AbortController();
        const pending = operation === "describe_image"
          ? controller.describeImage({ imageUrl: "data:image/png;base64,aW1hZ2U=", signal: abort.signal })
          : controller.generate({ messages: [{ role: "user", content: "Long prefill turn" }], stream: true, signal: abort.signal });
        await startedPromise;
        abort.abort();
        await expect(pending).rejects.toThrow("The local model call was aborted");
        const cancelFrame = await cancelPromise;
        const generateFrame = frames.find((entry) => entry.op === operation);
        expect(generateFrame?.timeoutMs).toBe(operation === "describe_image" ? 90_000 : 180_000);
        expect(cancelFrame.op).toBe("cancel");
        expect(cancelFrame.targetId).toBe(generateFrame?.id);
      },
    );
  });

  it('routes planner warm-up turns to UDS load instead of running a full generation turn (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', async () => {
    const frames: Record<string, unknown>[] = [];
    await withUdsHost(
      "alpha-local-warmup-",
      (frame, socket) => {
        frames.push(frame);
        socket.write(`${JSON.stringify({ id: frame.id, ok: true, modelId: frame.modelId, loaded: true })}\n`);
      },
      async (controller) => {
        const result = await controller.generate({
          system: "Planner system prompt",
          messages: [{ role: "user", content: "." }],
          tools: [buildOversizedProposalTool(true)],
          toolChoice: "auto",
          providerOptions: { eliza: { warmUp: true } },
        });
        expect(result).toEqual({ text: "", toolCalls: [], finishReason: "stop" });
        expect(frames).toHaveLength(1);
        expect(frames[0]?.op).toBe("load");
        expect(frames[0]?.modelId).toBe(controller.activeModelId());
      },
    );
  });

  it('answers exact-screen local reads with zero UDS frames while leaving evaluator schema calls unspoofed (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', async () => {
    const frames: Record<string, unknown>[] = [];
    await withUdsHost(
      "alpha-local-owner-facts-",
      (frame, socket) => {
        frames.push(frame);
        socket.write(`${JSON.stringify({ id: frame.id, ok: true, text: '{"PERSONAL_ASSISTANT_OWNER_TIMEZONE":{"zone":"America/New_York"},"PERSONAL_ASSISTANT_OWNER_TRAVEL":{"signal":"none","until":""}}', finishReason: "stop" })}\n`);
      },
      async (controller) => {
        const agentId = "11111111-1111-4111-8111-111111111111";
        const ownerId = "22222222-2222-4222-8222-222222222222";
        const roomId = "33333333-3333-4333-8333-333333333333";
        const messageId = "44444444-4444-4444-8444-444444444444";
        const screenQuestion = "What can you see on this screen?";
        const stubRuntime = {
          agentId,
          getMemoryById: (id: string) => Promise.resolve(id === messageId
            ? {
                id: messageId,
                agentId,
                entityId: ownerId,
                roomId,
                content: {
                  text: screenQuestion,
                  source: "device",
                  metadata: {
                    observation: {
                      view: "wallet",
                      revision: 1,
                      sensitive: false,
                    },
                    screen: {
                      view: "wallet",
                      layer: "wallet-sections",
                      revision: 1,
                      text: "Wallet sections",
                      truncated: false,
                      controls: [{ role: "button", label: "Add pass" }],
                    },
                  },
                },
              }
            : null),
        } as unknown as IAgentRuntime;

        const screenReply = await runWithTrajectoryContext(
          { messageId, roomId },
          () => controller.generate({
            messages: [{ role: "user", content: `${screenQuestion}\n\nNote from the agent host, not the person:\nScreen context.` }],
          }, stubRuntime),
        );
        expect(screenReply).toContain("Add pass");
        expect(frames).toHaveLength(0);

        const tzSchema = {
          type: "object",
          additionalProperties: false,
          properties: { zone: { type: "string" } },
          required: ["zone"],
        };
        const travelSchema = {
          type: "object",
          additionalProperties: false,
          properties: { signal: { type: "string", enum: ["away", "back", "none"] }, until: { type: "string" } },
          required: ["signal", "until"],
        };
        const mergedSchema = {
          type: "object",
          additionalProperties: false,
          properties: {
            PERSONAL_ASSISTANT_OWNER_TIMEZONE: tzSchema,
            PERSONAL_ASSISTANT_OWNER_TRAVEL: travelSchema,
          },
          required: ["PERSONAL_ASSISTANT_OWNER_TIMEZONE", "PERSONAL_ASSISTANT_OWNER_TRAVEL"],
        };

        await controller.generate({
          prompt: `## PERSONAL_ASSISTANT_OWNER_TIMEZONE\nCheck time zone.\n\n## PERSONAL_ASSISTANT_OWNER_TRAVEL\nCheck away status.\n\nThe owner's message: ${JSON.stringify(screenQuestion)}`,
          responseSchema: mergedSchema,
        });
        expect(frames).toHaveLength(1);

        await controller.generate({
          prompt: '## PERSONAL_ASSISTANT_OWNER_TIMEZONE\nCheck time zone.\n\nThe owner\'s message: "My timezone is America/New_York"',
          responseSchema: mergedSchema,
        });
        expect(frames).toHaveLength(2);
      },
    );
  });

  it("retains run_action and tool_search ahead of oversized device tools so local reminder turns execute REMINDERS_MANAGE", async () => {
    const requests: Record<string, unknown>[] = [];
    await withUdsHost(
      "alpha-local-reminder-tools-",
      (frame, socket) => {
        requests.push(frame);
        socket.end(`${JSON.stringify({
          id: frame.id,
          event: "done",
          ok: true,
          text: '<|tool_call>call:run_action{action:<|"|>REMINDERS_MANAGE<|"|>,args:{op:<|"|>create<|"|>,title:<|"|>Call plumber, note: 5pm<|"|>,dueDate:<|"|>today<|"|>,dueTime:<|"|>17:00<|"|>}}<tool_call|>',
          finishReason: "stop",
        })}\n`);
      },
      async (controller) => {
        const result = await controller.generate({
          system: "You are Alpha, made by Alpha Compute. You assist on Alpha Phone.\n\nFor matches in `[retrieved_tools]`, call `run_action` directly with exact args.",
          stream: true,
          toolChoice: "auto",
          messages: [{
            role: "user",
            content: `Remind me to call the plumber at 5 pm today.\n\nNote from the agent host, not the person:\n${"Ambient device metadata line.\n".repeat(80)}[retrieved_tools]\nThese tools are ALREADY discovered — call run_action directly.\n- REMINDERS_MANAGE(op?:create|list, title?, dueDate?, dueTime?): Manage reminders.`,
          }],
          tools: [
            buildOversizedProposalTool(false),
            {
              name: "DEVICE_CONTROL",
              description: "Control external foreground app.".repeat(10),
              parameters: { type: "object", properties: { op: { type: "object", description: "Verbose op ".repeat(80) } } },
            },
            {
              name: "VIEWS",
              description: "Show an Alpha view.",
              parameters: { type: "object", properties: { view: { type: "string", description: "View id" } } },
            },
            {
              name: "run_action",
              description: "Execute a discovered action with exact arguments.",
              parameters: {
                type: "object",
                required: ["action", "args"],
                properties: {
                  action: { type: "string", description: "Exact action name" },
                  args: { type: "object", description: "Action arguments object" },
                },
              },
            },
            {
              name: "tool_search",
              description: "Search deferred app tools.",
              parameters: {
                type: "object",
                required: ["query"],
                properties: {
                  query: { type: "string", description: "Search query" },
                },
              },
            },
          ],
        });

        const sentTools = requests[0]?.tools as readonly Record<string, unknown>[];
        const sentToolNames = sentTools.map((tool) => (tool.function as Record<string, unknown>).name);
        expect(sentToolNames.slice(0, 2)).toEqual(["run_action", "tool_search"]);
        expect(JSON.stringify(sentTools).length).toBeLessThanOrEqual(MAX_LOCAL_TOOLS_CHARS);

        const sentMessages = requests[0]?.messages as readonly { readonly role?: string; readonly content?: string }[];
        const sentUser = sentMessages.find((msg) => msg.role === "user")?.content ?? "";
        expect(sentUser).toContain("[retrieved_tools]");
        expect(sentUser).toContain("REMINDERS_MANAGE");

        expect(result).toMatchObject({
          text: "",
          finishReason: "tool_calls",
          toolCalls: [{
            name: "run_action",
            arguments: {
              action: "REMINDERS_MANAGE",
              args: {
                op: "create",
                title: "Call plumber, note: 5pm",
                dueDate: "today",
                dueTime: "17:00",
              },
            },
          }],
        });
      },
    );
  });

  it("never slices system instructions mid-word during local compaction and blocks leaked system-prompt fragments", async () => {
    const legacyCharacterSystem = [
      'You are Alpha, made by Alpha Compute. You assist on Alpha Phone. Say "you", never "the owner" or "the user".',
      "For matches in `[retrieved_tools]`, call `run_action` directly with exact args.",
      "Home edits are manual. ".repeat(120),
      "On Home long-press empty space, tap Add to Home to add, drag to move or tap Remove, then Done.",
    ].join("\n\n");
    const plannerMarker = "Begin all text with one tag the person never sees: [promise] when saying you heard a request, or [answer] for your complete reply.";
    const fullSystem = `${legacyCharacterSystem}\n\n${plannerMarker}`;

    const compacted = compactLocalUdsMessages([
      { role: "system", content: fullSystem },
      { role: "user", content: "Remind me to call the plumber at 5 pm today." },
    ]);
    const sentSystem = typeof compacted[0]?.content === "string" ? compacted[0].content : "";
    expect(sentSystem.startsWith("You are Alpha, made by Alpha Compute.")).toBe(true);
    expect(sentSystem).not.toContain("ove or tap Remove, then Done.");
    expect(sentSystem).toContain("run_action");
    expect(sentSystem).toContain("[answer]");

    const modernCueRule = "Prefix all text with [promise] (first tool call's cue field only) or [answer] (final reply); use only these exact tags.";
    const compactedModern = compactLocalUdsMessages([
      { role: "system", content: `${legacyCharacterSystem}\n\n${modernCueRule}` },
      { role: "user", content: "Reply with the word apple only." },
    ]);
    const sentModernSystem = typeof compactedModern[0]?.content === "string" ? compactedModern[0].content : "";
    expect(sentModernSystem.startsWith("You are Alpha, made by Alpha Compute.")).toBe(true);
    expect(sentModernSystem).toContain("[answer]");
    expect(sentModernSystem).toContain("run_action");
    expect(sentModernSystem).not.toContain("ove or tap Remove, then Done.");

    const hostCueRule = "Prefix final replies with [answer]. Claim saved, sent, opened, or changed only when a tool result in this turn proves it.";
    const compactedHostCue = compactLocalUdsMessages([
      { role: "system", content: `${legacyCharacterSystem}\n\n${hostCueRule}` },
      { role: "user", content: "Reply with the word apple only." },
    ]);
    const sentHostCueSystem = typeof compactedHostCue[0]?.content === "string" ? compactedHostCue[0].content : "";
    expect(sentHostCueSystem).toContain("[answer]");
    expect(sentHostCueSystem).not.toContain("ove or tap Remove, then Done.");

    const compactedWithControl = compactLocalUdsTools([
      {
        type: "function",
        function: {
          name: "PROPOSE_DEVICE_ACTION",
          description: "Propose a device action for owner approval.",
          parameters: {
            type: "object",
            required: ["cue", "operation"],
            properties: {
              cue: { type: "string", description: "Optional short cue before acting." },
              operation: {
                anyOf: [
                  { type: "object", properties: { type: { type: "string", const: "open_app" } } },
                  { type: "object", properties: { type: { type: "string", const: "toggle_wifi" } } },
                ],
              },
            },
          },
        },
      },
      {
        type: "function",
        function: {
          name: "VIEWS",
          description: "Open or inspect views on the phone.",
          parameters: { type: "object", properties: { view: { type: "string", description: "View name." } } },
        },
      },
      {
        type: "function",
        function: {
          name: "REPLY",
          description: "Send a direct reply to the user.",
          parameters: { type: "object", properties: { text: { type: "string", description: "Reply text." } } },
        },
      },
      {
        type: "function",
        function: {
          name: "get_live_context",
          description: "Read fresh live context from the device.",
          parameters: { type: "object", properties: { topic: { type: "string", description: "Context topic." } } },
        },
      },
      {
        type: "function",
        function: {
          name: "run_action",
          description: "Execute a retrieved action by name with exact JSON arguments.",
          parameters: {
            type: "object",
            required: ["action", "args"],
            properties: {
              action: { type: "string", description: "Action name." },
              args: { type: "object", description: "Action arguments." },
            },
          },
        },
      },
      {
        type: "function",
        function: {
          name: "tool_search",
          description: "Search unlisted tools and actions by query.",
          parameters: {
            type: "object",
            required: ["query"],
            properties: { query: { type: "string", description: "Search query." } },
          },
        },
      },
      {
        type: "function",
        function: {
          name: "DEVICE_CONTROL",
          description: "Control the foreground third-party app over Android accessibility.",
          parameters: {
            type: "object",
            required: ["op"],
            properties: {
              op: { type: "object", description: "Long device control operation schema. ".repeat(15) },
            },
          },
        },
      },
    ]);
    const keptNames = compactedWithControl.map((tool) => tool.function.name);
    expect(keptNames).toContain("run_action");
    expect(keptNames).toContain("tool_search");
    expect(keptNames).toContain("DEVICE_CONTROL");
    expect(JSON.stringify(compactedWithControl).length).toBeLessThanOrEqual(MAX_LOCAL_TOOLS_CHARS);

    const compactedPrompt = compactLocalPromptText(`Alpha header text ${"middle words ".repeat(200)}drag to move or tap Remove, then Done.`, 240);
    expect(compactedPrompt).not.toMatch(/(?:^|\n)ove or tap Remove, then Done\./u);

    expect(isLocalSystemPromptLeak("ove or tap Remove, then Done.", [fullSystem])).toBe(true);
    expect(isLocalSystemPromptLeak("[answer] ove or tap Remove, then Done.", [fullSystem])).toBe(true);
    expect(isLocalSystemPromptLeak("mode=voice: 1-3 short sentences, plain text.", [fullSystem])).toBe(true);
    expect(isLocalSystemPromptLeak("[answer] I set a reminder to call the plumber at 5:00 PM today.", [fullSystem])).toBe(false);
    expect(isLocalSystemPromptLeak("Phone cannot block a number yet.", [fullSystem])).toBe(false);

    const parsedGemma = parseLocalModelOutput(
      '<|tool_call>call:run_action{action:<|"|>REMINDERS_MANAGE<|"|>,args:{op:<|"|>create<|"|>,title:<|"|>Call plumber, urgent: today<|"|>}}<tool_call|>',
      new Set(["run_action"]),
    );
    expect(parsedGemma.toolCalls).toHaveLength(1);
    expect(parsedGemma.toolCalls[0]?.arguments).toEqual({
      action: "REMINDERS_MANAGE",
      args: { op: "create", title: "Call plumber, urgent: today" },
    });

    await withUdsHost(
      "alpha-local-leak-guard-",
      (frame, socket) => {
        socket.end(`${JSON.stringify({
          id: frame.id,
          event: "done",
          ok: true,
          text: "ove or tap Remove, then Done.",
          finishReason: "stop",
        })}\n`);
      },
      async (controller) => {
        const reply = await controller.generate({
          system: fullSystem,
          stream: true,
          messages: [{ role: "user", content: "Yes, set it." }],
        });
        expect(typeof reply === "string" ? reply : reply.text).toBe(
          "[answer] I couldn't complete that request locally. Please try rephrasing or try again.",
        );
      },
    );
  });
});
