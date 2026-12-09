import { execFileSync } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
import https from "node:https";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { assert, describe, it } from "vitest";
import { acceptWebSocket } from "vibestack/emulate";
import {
  ALPHA_VOICE_STREAM_PATH,
  ALPHA_VOICE_TURN_PATH,
  VOICE_BINARY_AUDIO_TAG,
  startAlphaVoiceGateway,
  tunnelUpgradeToUpstream,
} from "../src/alpha-voice-gateway.ts";
import { DEFAULT_CARTESIA_VOICE_ID, startCartesiaVoiceProvider } from "../src/providers/cartesia-voice.ts";

function shutdownServer(server: http.Server): Promise<void> {
  return new Promise<void>((done) => {
    server.close(() => done());
    server.closeAllConnections();
  });
}

async function startMockUpstream() {
  const server = http.createServer((req, res) => {
    if (req.url === "/api/health") {
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: true }));
      return;
    }
    res.writeHead(401).end(JSON.stringify({ error: "unauthorized" }));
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
  await new Promise<void>((ready) => server.listen(0, "127.0.0.1", ready));
  const addr = server.address() as AddressInfo;
  return { url: new URL(`http://127.0.0.1:${addr.port}`), stop: () => shutdownServer(server) };
}

async function startMockCerebras(initialChunks: readonly string[]) {
  let chunks: readonly string[] = initialChunks;
  let holdAfterFirst = false;
  let releaseHold: (() => void) | undefined;
  let firstChunkResolve: (() => void) | undefined;
  let abortedResolve: (() => void) | undefined;
  const requests: Array<{ readonly body: Record<string, unknown>; aborted: boolean }> = [];
  const server = http.createServer((req, res) => {
    if (req.method !== "POST" || req.url !== "/v1/chat/completions") {
      res.writeHead(404).end();
      return;
    }
    const bodyParts: Buffer[] = [];
    req.on("data", (part: Buffer) => bodyParts.push(part));
    req.on("end", () => {
      const parsed = JSON.parse(Buffer.concat(bodyParts).toString("utf8")) as Record<string, unknown>;
      const record = { body: parsed, aborted: false };
      requests.push(record);
      res.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-store" });
      let finished = false;
      const notifyAborted = abortedResolve;
      res.on("close", () => {
        if (!finished && !res.writableEnded) {
          record.aborted = true;
          notifyAborted?.();
          releaseHold?.();
        }
      });
      const activeChunks = [...chunks];
      const shouldHold = holdAfterFirst;
      void (async () => {
        for (let idx = 0; idx < activeChunks.length; idx += 1) {
          if (record.aborted || res.destroyed) return;
          res.write(`data: ${JSON.stringify({ choices: [{ delta: { content: activeChunks[idx] } }] })}\n\n`);
          if (idx === 0 && shouldHold) {
            firstChunkResolve?.();
            await new Promise<void>((resolve) => {
              releaseHold = resolve;
            });
          }
        }
        if (record.aborted || res.destroyed) return;
        finished = true;
        res.write("data: [DONE]\n\n");
        res.end();
      })();
    });
  });
  await new Promise<void>((ready) => server.listen(0, "127.0.0.1", ready));
  const addr = server.address() as AddressInfo;
  return {
    baseUrl: `http://127.0.0.1:${addr.port}/v1`,
    requests,
    setChunks(next: readonly string[]) {
      chunks = next;
    },
    holdFirstChunk() {
      holdAfterFirst = true;
      const firstChunk = new Promise<void>((resolve) => {
        firstChunkResolve = resolve;
      });
      const requestAborted = new Promise<void>((resolve) => {
        abortedResolve = resolve;
      });
      return { firstChunk, requestAborted };
    },
    release() {
      holdAfterFirst = false;
      releaseHold?.();
      releaseHold = undefined;
    },
    stop: () => {
      releaseHold?.();
      return shutdownServer(server);
    },
  };
}

function openWs(url: string, headers: Record<string, string> = {}): Promise<WebSocket> {
  const WsCtor = globalThis.WebSocket as unknown as new (u: string, opts?: { headers?: Record<string, string> }) => WebSocket;
  return new Promise<WebSocket>((resolve, reject) => {
    const ws = new WsCtor(url, { headers });
    ws.binaryType = "arraybuffer";
    ws.addEventListener("open", () => resolve(ws));
    ws.addEventListener("error", () => reject(new Error("ws_connect_failed")));
  });
}

describe("startAlphaVoiceGateway", () => {
  it("intercepts /api/v1/alpha/voice/turn and /api/v1/alpha/voice/stream while forwarding other HTTP and WS traffic upstream", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["<thi", "nk>hidden</thi", "nk>\nGood morning. ", "Your calendar is clear today."]);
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

      const badAuthHttp = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { Authorization: "Bearer invalid-token", "Content-Type": "application/json" },
        body: JSON.stringify({ text: "nope", tts: false }),
      });
      assert.strictEqual(badAuthHttp.status, 401);

      let badAuthWsRejected = false;
      try {
        await openWs(`${gateway.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
          Authorization: "Bearer invalid-token",
        });
      } catch {
        badAuthWsRejected = true;
      }
      assert.isTrue(badAuthWsRejected);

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
      assert.strictEqual(events[events.length - 1].text, "Good morning. Your calendar is clear today.");
      assert.strictEqual(cerebras.requests[0].body.reasoning_effort, "none");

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
      let resolveCancelled: (() => void) | undefined;
      const cancelledPromise = new Promise<void>((resolve) => {
        resolveCancelled = resolve;
      });
      let resolveAudioDone: (() => void) | undefined;
      const audioDonePromise = new Promise<void>((resolve) => {
        resolveAudioDone = resolve;
      });
      ws.addEventListener("message", (event) => {
        if (typeof event.data === "string") {
          const parsed = JSON.parse(event.data) as Record<string, unknown>;
          jsonFrames.push(parsed);
          if (parsed.t === "ready") resolveReady?.();
          if (parsed.t === "turn_done" && parsed.turnId === "gw-ws-1") resolveDone?.();
          if (parsed.t === "turn_done" && parsed.turnId === "gw-ws-audio") resolveAudioDone?.();
          if (parsed.t === "cancelled" && parsed.turnId === "gw-ws-barge") resolveCancelled?.();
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

      await fetch(`${cartesia.origin}/__control/transcript`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ transcript: "Audio over websocket." }),
      });
      ws.send(new Uint8Array(640));
      ws.send(JSON.stringify({ t: "commit", turnId: "gw-ws-audio" }));
      await audioDonePromise;
      assert.isTrue(jsonFrames.some((frame) => frame.t === "stt_final" && frame.text === "Audio over websocket."));

      const cartesiaReqsRes = await fetch(`${cartesia.origin}/__control/requests`);
      const cartesiaReqs = (await cartesiaReqsRes.json()) as {
        requests: ReadonlyArray<{ path: string; query: Record<string, string>; headers: Record<string, string> }>;
      };
      const sttReq = cartesiaReqs.requests.find((req) => req.path === "/stt/turns/websocket");
      assert.isDefined(sttReq);
      assert.strictEqual(sttReq?.query.model, "ink-2");
      assert.strictEqual(sttReq?.query.cartesia_version, "2026-08-14");
      assert.strictEqual(sttReq?.headers["cartesia-version"], "2026-08-14");
      const ttsReq = cartesiaReqs.requests.find((req) => req.path === "/tts/websocket");
      assert.isDefined(ttsReq);
      assert.strictEqual(ttsReq?.headers["cartesia-version"], "2026-03-01");

      cerebras.setChunks(["Opening barge-in sentence right away. ", "Second sentence cancelled."]);
      const held = cerebras.holdFirstChunk();
      ws.send(JSON.stringify({ t: "commit", turnId: "gw-ws-barge", text: "Start speaking then cancel." }));
      await held.firstChunk;
      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-ws-barge" }));
      await Promise.all([cancelledPromise, held.requestAborted]);
      cerebras.release();
      assert.isTrue(cerebras.requests[cerebras.requests.length - 1].aborted);
      ws.close(1000, "done");

      const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-gw-tls-"));
      try {
        const [cnf, keyPath, certPath] = ["c.cnf", "k.key", "c.pem"].map((f) => path.join(tmpDir, f)) as [string, string, string];
        fs.writeFileSync(cnf, "[req]\nprompt=no\ndistinguished_name=s\nx509_extensions=e\n[s]\nCN=localhost\n[e]\nsubjectAltName=DNS:localhost,IP:127.0.0.1\n");
        execFileSync("openssl", ["req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "1", "-config", cnf, "-keyout", keyPath, "-out", certPath], { stdio: "ignore" });
        const tlsFront = https.createServer({ key: fs.readFileSync(keyPath), cert: fs.readFileSync(certPath) });
        tlsFront.on("upgrade", (req, sock, head) => tunnelUpgradeToUpstream(req, sock, head, new URL(gateway.origin)));
        await new Promise<void>((ready) => tlsFront.listen(0, "127.0.0.1", ready));
        const tlsPort = (tlsFront.address() as AddressInfo).port;
        const prevTls = process.env.NODE_TLS_REJECT_UNAUTHORIZED;
        process.env.NODE_TLS_REJECT_UNAUTHORIZED = "0";
        try {
          const tlsWs = await openWs(`wss://127.0.0.1:${tlsPort}/api/v1/voice/speech/ws`);
          const tlsEcho = await new Promise<string>((resolve) => {
            tlsWs.addEventListener("message", (event) => resolve(String(event.data)));
            tlsWs.send("tls-ok");
          });
          assert.strictEqual(tlsEcho, "echo:tls-ok");
          tlsWs.close(1000, "done");
        } finally {
          if (prevTls === undefined) delete process.env.NODE_TLS_REJECT_UNAUTHORIZED;
          else process.env.NODE_TLS_REJECT_UNAUTHORIZED = prevTls;
          await shutdownServer(tlsFront);
        }
      } finally {
        fs.rmSync(tmpDir, { recursive: true, force: true });
      }
    } finally {
      await gateway.stop();
      await cartesia.stop();
      await cerebras.stop();
      await upstream.stop();
    }
  });
});
