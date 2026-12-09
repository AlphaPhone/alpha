import http from "node:http";
import type { AddressInfo } from "node:net";
import { assert, describe, it } from "vitest";
import { acceptWebSocket } from "vibestack/emulate";
import {
  ALPHA_VOICE_STREAM_PATH,
  ALPHA_VOICE_TURN_PATH,
  VOICE_BINARY_AUDIO_TAG,
  startAlphaVoiceGateway,
} from "../src/alpha-voice-gateway.ts";
import { DEFAULT_CARTESIA_VOICE_ID, startCartesiaVoiceProvider } from "../src/providers/cartesia-voice.ts";

interface NodeWs {
  binaryType: string;
  send(data: string | Uint8Array): void;
  close(code?: number, reason?: string): void;
  addEventListener(type: "open" | "close" | "error", listener: () => void): void;
  addEventListener(type: "message", listener: (event: { readonly data: unknown }) => void): void;
}

async function startMockUpstream() {
  const server = http.createServer((req, res) => {
    if (req.url === "/api/health") {
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: true }));
      return;
    }
    res.writeHead(404).end();
  });
  server.on("upgrade", (req, socket, head) => {
    if (req.url === "/api/v1/voice/speech/ws") {
      const ws = acceptWebSocket(req, socket, {
        head,
        onText: (text) => ws.sendText(`echo:${text}`),
      });
      return;
    }
    socket.destroy();
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", () => resolve()));
  const port = (server.address() as AddressInfo).port;
  return {
    url: new URL(`http://127.0.0.1:${port}`),
    stop: () => new Promise<void>((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections();
    }),
  };
}

async function startMockCerebras(chunks: readonly string[]) {
  const server = http.createServer((req, res) => {
    if (req.method !== "POST" || req.url !== "/v1/chat/completions") {
      res.writeHead(404).end();
      return;
    }
    req.resume();
    req.on("end", () => {
      res.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-store" });
      for (const delta of chunks) {
        res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: delta } }] })}\n\n`);
      }
      res.write("data: [DONE]\n\n");
      res.end();
    });
  });
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", () => resolve()));
  const port = (server.address() as AddressInfo).port;
  return {
    baseUrl: `http://127.0.0.1:${port}/v1`,
    stop: () => new Promise<void>((resolve) => {
      server.close(() => resolve());
      server.closeAllConnections();
    }),
  };
}

function openWs(url: string, headers: Record<string, string> = {}): Promise<NodeWs> {
  const WsCtor = globalThis.WebSocket as unknown as new (u: string, opts?: { headers?: Record<string, string> }) => NodeWs;
  return new Promise<NodeWs>((resolve, reject) => {
    const ws = new WsCtor(url, { headers });
    ws.binaryType = "arraybuffer";
    ws.addEventListener("open", () => resolve(ws));
    ws.addEventListener("error", () => reject(new Error("ws_connect_failed")));
  });
}

describe("startAlphaVoiceGateway", () => {
  it("intercepts /api/v1/alpha/voice/turn and /api/v1/alpha/voice/stream while forwarding other HTTP and WS traffic upstream", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["Good morning. ", "Your calendar is clear today."]);
    const cartesia = await startCartesiaVoiceProvider();
    await fetch(`${cartesia.origin}/__control/transcript`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ transcript: "What is on my calendar?" }),
    });
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);
    const gateway = await startAlphaVoiceGateway({
      upstream: upstream.url,
      inferenceBaseUrl: cerebras.baseUrl,
      inferenceApiKey: "csk-local",
      model: "qwen-3.8-27b",
      speech: {
        baseUrl: cartesia.origin,
        realtimeUrl: cartesia.wsOrigin,
        apiKey: cartesia.apiKey,
        defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID,
        voiceIds: [DEFAULT_CARTESIA_VOICE_ID],
        ttsModelId: "sonic-3.5",
        sttLanguage: "en",
      },
      owners,
    });

    try {
      const health = await fetch(`${gateway.origin}/api/health`);
      assert.strictEqual(health.status, 200);
      assert.deepStrictEqual(await health.json(), { ok: true });

      const foreignHttp = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: {
          Authorization: "Bearer dev-owner-token",
          Origin: "https://evil.example",
          "Content-Type": "application/json",
        },
        body: JSON.stringify({ text: "blocked", tts: false }),
      });
      assert.strictEqual(foreignHttp.status, 403);

      let foreignWsRejected = false;
      try {
        await openWs(`${gateway.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
          Authorization: "Bearer dev-owner-token",
          Origin: "https://evil.example",
        });
      } catch {
        foreignWsRejected = true;
      }
      assert.isTrue(foreignWsRejected);

      const legacyWs = await openWs(`${gateway.origin.replace(/^http/, "ws")}/api/v1/voice/speech/ws`);
      const echoed = await new Promise<string>((resolve) => {
        legacyWs.addEventListener("message", (event) => resolve(String(event.data)));
        legacyWs.send("ping");
      });
      assert.strictEqual(echoed, "echo:ping");
      legacyWs.close(1000, "done");

      const pcm = Buffer.alloc(1600, 1);
      const turnRes = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { Authorization: "Bearer dev-owner-token", "Content-Type": "application/json" },
        body: JSON.stringify({ turnId: "gw-turn-1", audio: { pcm16Base64: pcm.toString("base64"), sampleRate: 16000 } }),
      });
      assert.strictEqual(turnRes.status, 200);
      assert.strictEqual(turnRes.headers.get("content-type"), "application/x-ndjson");
      const events = (await turnRes.text()).trim().split("\n").map((line) => JSON.parse(line) as Record<string, unknown>);
      assert.strictEqual(events[0].t, "transcript");
      assert.strictEqual(events[0].text, "What is on my calendar?");
      assert.isTrue(events.some((event) => event.t === "llm_delta"));
      assert.isTrue(events.some((event) => event.t === "audio_chunk"));
      assert.strictEqual(events[events.length - 1].t, "done");

      const localTurnRes = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { Authorization: "Bearer dev-owner-token", "Content-Type": "application/json" },
        body: JSON.stringify({ turnId: "gw-local-1", text: "Local voice turn", tts: false }),
      });
      assert.strictEqual(localTurnRes.status, 200);
      const localEvents = (await localTurnRes.text()).trim().split("\n").map((line) => JSON.parse(line) as Record<string, unknown>);
      assert.strictEqual(localEvents.some((event) => event.t === "audio_chunk"), false);
      assert.strictEqual(localEvents[localEvents.length - 1].t, "done");

      const ws = await openWs(`${gateway.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
        Authorization: "Bearer dev-owner-token",
        Origin: "http://localhost:5173",
      });
      const jsonFrames: Array<Record<string, unknown>> = [];
      const binaryFrames: Uint8Array[] = [];
      let resolveReady: (() => void) | undefined;
      const readyPromise = new Promise<void>((resolve) => {
        resolveReady = resolve;
      });
      let resolveDone: (() => void) | undefined;
      const donePromise = new Promise<void>((resolve) => {
        resolveDone = resolve;
      });
      ws.addEventListener("message", (event) => {
        if (typeof event.data === "string") {
          const parsed = JSON.parse(event.data) as Record<string, unknown>;
          jsonFrames.push(parsed);
          if (parsed.t === "ready") resolveReady?.();
          if (parsed.t === "turn_done" && parsed.turnId === "gw-ws-1") resolveDone?.();
          return;
        }
        if (event.data instanceof ArrayBuffer) binaryFrames.push(new Uint8Array(event.data));
        else if (event.data instanceof Blob) {
          void event.data.arrayBuffer().then((buf) => binaryFrames.push(new Uint8Array(buf)));
        }
      });
      ws.send(JSON.stringify({ t: "hello", sampleRate: 24000, inputSampleRate: 16000 }));
      await readyPromise;
      const readyFrames = jsonFrames.filter((frame) => frame.t === "ready");
      assert.strictEqual(readyFrames.length, 1);
      assert.strictEqual(readyFrames[0].sampleRate, 24000);
      ws.send(JSON.stringify({ t: "commit", turnId: "gw-ws-1", text: "Stream this reply." }));
      await donePromise;
      assert.isTrue(jsonFrames.some((frame) => frame.t === "llm_delta" && frame.turnId === "gw-ws-1"));
      assert.isTrue(binaryFrames.length > 0);
      assert.strictEqual(binaryFrames[0][0], VOICE_BINARY_AUDIO_TAG);
      ws.close(1000, "done");
    } finally {
      await gateway.stop();
      await cartesia.stop();
      await cerebras.stop();
      await upstream.stop();
    }
  });
});
