import fs from "node:fs";
import net from "node:net";
import os from "node:os";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { AlphaLocalLlmController, MAX_LOCAL_TOOLS_CHARS } from "../src/plugins/local-llm.ts";

async function withUdsHost(
  prefix: string,
  handler: (frame: Record<string, unknown>, socket: net.Socket) => void,
  run: (ctx: { readonly dir: string; readonly sock: string }) => Promise<void>,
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
  try {
    await run({ dir, sock });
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
  it('bounds a 100 KB PROPOSE_DEVICE_ACTION anyOf union and oversized first tools inside MAX_LOCAL_TOOLS_CHARS (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', async () => {
    const requests: Record<string, unknown>[] = [];
    await withUdsHost(
      "alpha-local-budget-",
      (frame, socket) => {
        requests.push(frame);
        socket.write(`${JSON.stringify({ id: frame.id, ok: true, text: "31", finishReason: "stop" })}\n`);
      },
      async ({ dir, sock }) => {
        const controller = new AlphaLocalLlmController({
          stateDirectory: dir,
          launchBackend: "none",
          environment: { ALPHA_AI_MODE: "local", ALPHA_LOCAL_LLM_SOCKET: sock },
        });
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

  it('sends UDS cancel on AbortSignal abort without waiting for prefill completion (spec/agent/index.md, "In local mode a text turn is answered on the phone or not at all")', async () => {
    const frames: Record<string, unknown>[] = [];
    let generateStarted!: () => void;
    const startedPromise = new Promise<void>((resolve) => { generateStarted = resolve; });
    let cancelReceived!: (frame: Record<string, unknown>) => void;
    const cancelPromise = new Promise<Record<string, unknown>>((resolve) => { cancelReceived = resolve; });

    await withUdsHost(
      "alpha-local-cancel-",
      (frame, socket) => {
        frames.push(frame);
        if (frame.op === "generate_stream" || frame.op === "generate") {
          generateStarted();
          return;
        }
        if (frame.op === "cancel") {
          cancelReceived(frame);
          socket.write(`${JSON.stringify({ id: frame.id, ok: true })}\n`);
        }
      },
      async ({ dir, sock }) => {
        const controller = new AlphaLocalLlmController({
          stateDirectory: dir,
          launchBackend: "none",
          environment: { ALPHA_AI_MODE: "local", ALPHA_LOCAL_LLM_SOCKET: sock },
        });
        const abort = new AbortController();
        const pending = controller.generate({
          messages: [{ role: "user", content: "Long prefill turn" }],
          stream: true,
          signal: abort.signal,
        });
        await startedPromise;
        abort.abort();
        await expect(pending).rejects.toThrow("The local model call was aborted");
        const cancelFrame = await cancelPromise;
        const generateFrame = frames.find((entry) => entry.op === "generate_stream");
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
      async ({ dir, sock }) => {
        const controller = new AlphaLocalLlmController({
          stateDirectory: dir,
          launchBackend: "none",
          environment: { ALPHA_AI_MODE: "local", ALPHA_LOCAL_LLM_SOCKET: sock },
        });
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
});
