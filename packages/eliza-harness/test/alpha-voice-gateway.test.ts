// spec/cloud/rollout.md, "Story: Serve one reviewed profile from the API Worker"; spec/app/voice/index.md, "Story: Hold a spoken conversation"
import { execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import https from "node:https";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import type { Duplex } from "node:stream";
import tls from "node:tls";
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

function trackConnections(server: http.Server): Set<Duplex> {
  const conns = new Set<Duplex>();
  server.on("connection", (sock) => {
    conns.add(sock);
    sock.once("close", () => conns.delete(sock));
  });
  return conns;
}

function shutdownServer(server: http.Server, conns?: Set<Duplex>): Promise<void> {
  if (conns) {
    for (const sock of [...conns]) {
      if (!sock.destroyed) sock.destroy();
    }
    conns.clear();
  }
  return new Promise<void>((done) => {
    server.close(() => done());
    server.closeAllConnections();
  });
}

async function startMockUpstream() {
  let failUserWith503 = false;
  const server = http.createServer((req, res) => {
    if (req.url === "/api/health") {
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ ok: true }));
      return;
    }
    if (req.url === "/api/v1/user" && failUserWith503) {
      res.writeHead(503, { "Content-Type": "application/json" }).end(JSON.stringify({ error: "unavailable" }));
      return;
    }
    res.writeHead(401).end(JSON.stringify({ error: "unauthorized" }));
  });
  const conns = trackConnections(server);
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
  return {
    url: new URL(`http://127.0.0.1:${addr.port}`),
    setFailUserWith503(next: boolean) {
      failUserWith503 = next;
    },
    stop: () => shutdownServer(server, conns),
  };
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

function withTimeout<T>(label: string, promise: Promise<T>, ms = 2_000): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const signal = AbortSignal.timeout(ms);
    const onTimeout = () => reject(new Error(`timed out after ${ms}ms waiting for ${label}`));
    signal.addEventListener("abort", onTimeout, { once: true });
    promise.then(
      (value) => {
        signal.removeEventListener("abort", onTimeout);
        resolve(value);
      },
      (err) => {
        signal.removeEventListener("abort", onTimeout);
        reject(err instanceof Error ? err : new Error(String(err)));
      },
    );
  });
}

function sendTlsEchoFrame(port: number, caPem: Buffer, wsPath: string, message: string): Promise<string> {
  return new Promise<string>((resolve, reject) => {
    const conn = tls.connect({ host: "127.0.0.1", port, ca: caPem, servername: "localhost" }, () => {
      const wsKey = randomBytes(16).toString("base64");
      conn.write([
        `GET ${wsPath} HTTP/1.1`,
        `Host: localhost:${port}`,
        "Upgrade: websocket",
        "Connection: Upgrade",
        `Sec-WebSocket-Key: ${wsKey}`,
        "Sec-WebSocket-Version: 13",
        "",
        "",
      ].join("\r\n"));
    });
    let settled = false;
    const finish = (err: Error | undefined, value?: string) => {
      if (settled) return;
      settled = true;
      conn.destroy();
      if (err) reject(err);
      else resolve(value ?? "");
    };
    let upgraded = false;
    let buf = Buffer.alloc(0);
    conn.on("data", (chunk: Buffer) => {
      buf = Buffer.concat([buf, chunk]);
      if (!upgraded) {
        const headerEnd = buf.indexOf("\r\n\r\n");
        if (headerEnd < 0) return;
        const statusLine = buf.subarray(0, headerEnd).toString("utf8").split("\r\n")[0] ?? "";
        if (!statusLine.includes("101")) {
          finish(new Error(`unexpected upgrade status: ${statusLine}`));
          return;
        }
        upgraded = true;
        buf = buf.subarray(headerEnd + 4);
        const payload = Buffer.from(message, "utf8");
        const mask = randomBytes(4);
        const frame = Buffer.alloc(6 + payload.byteLength);
        frame[0] = 0x81;
        frame[1] = 0x80 | payload.byteLength;
        mask.copy(frame, 2);
        for (let i = 0; i < payload.byteLength; i += 1) frame[6 + i] = payload[i] ^ mask[i & 3];
        conn.write(frame);
      }
      if (upgraded && buf.byteLength >= 2) {
        const len = buf[1] & 0x7f;
        if (buf.byteLength >= 2 + len) {
          const text = buf.subarray(2, 2 + len).toString("utf8");
          finish(undefined, text);
        }
      }
    });
    conn.on("error", (err) => finish(err instanceof Error ? err : new Error(String(err))));
    conn.on("close", () => finish(new Error("tls_closed_before_echo")));
  });
}

async function startFakeSpeechServer(onSttQuery?: (url: URL) => void) {
  let sttServerWs: ReturnType<typeof acceptWebSocket> | undefined;
  let sttConnectedResolve: (() => void) | undefined;
  const sttConnected = new Promise<void>((resolve) => {
    sttConnectedResolve = resolve;
  });
  const ttsSpoken: string[] = [];
  const server = http.createServer((_req, res) => res.writeHead(404).end());
  server.on("upgrade", (req, sock, head) => {
    const url = new URL(req.url ?? "/", "http://127.0.0.1");
    if (url.pathname === "/stt/turns/websocket") {
      onSttQuery?.(url);
      sttServerWs = acceptWebSocket(req, sock, { head });
      sttServerWs.sendText(JSON.stringify({ type: "connected" }));
      sttConnectedResolve?.();
      return;
    }
    const ttsWs = acceptWebSocket(req, sock, {
      head,
      onText: (raw) => {
        const msg = JSON.parse(raw) as { context_id?: string; transcript?: string; continue?: boolean };
        if (typeof msg.transcript === "string" && msg.transcript.trim() !== "") ttsSpoken.push(msg.transcript.trim());
        ttsWs.sendText(JSON.stringify({ type: "chunk", context_id: msg.context_id, data: Buffer.alloc(160, 2).toString("base64") }));
        if (msg.continue === false) ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
      },
    });
  });
  await new Promise<void>((ready) => server.listen(0, "127.0.0.1", ready));
  const port = (server.address() as AddressInfo).port;
  return {
    speech: {
      baseUrl: `http://127.0.0.1:${port}`,
      realtimeUrl: `ws://127.0.0.1:${port}`,
      apiKey: "test-key",
      defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID,
      voiceIds: [DEFAULT_CARTESIA_VOICE_ID],
      ttsModelId: "sonic-3.6",
      sttLanguage: "en",
    },
    sttConnected,
    ttsSpoken,
    get sttServerWs() {
      return sttServerWs;
    },
    stop: () => shutdownServer(server),
  };
}

function attachWsFrameCollector(ws: WebSocket) {
  const frames: Array<Record<string, unknown>> = [];
  const binaries: Uint8Array[] = [];
  const waiters: Array<{ check: () => boolean; done: () => void }> = [];
  const waitFrame = (check: () => boolean) =>
    check() ? Promise.resolve() : new Promise<void>((done) => waiters.push({ check, done }));
  ws.addEventListener("message", (ev) => {
    if (typeof ev.data === "string") {
      frames.push(JSON.parse(ev.data) as Record<string, unknown>);
      for (let i = waiters.length - 1; i >= 0; i -= 1) {
        if (waiters[i].check()) waiters.splice(i, 1)[0].done();
      }
      return;
    }
    if (ev.data instanceof ArrayBuffer) binaries.push(new Uint8Array(ev.data));
  });
  return { frames, binaries, waitFrame };
}

async function openFakeSpeechSession(
  upstreamUrl: URL,
  inferenceBaseUrl: string,
  owners: ReadonlyMap<string, { token: string; accountId: string; organizationId: string }>,
  onSttQuery?: (url: URL) => void,
) {
  const fakeSpeech = await startFakeSpeechServer(onSttQuery);
  const gw = await startAlphaVoiceGateway({
    upstream: upstreamUrl,
    inferenceBaseUrl,
    inferenceApiKey: "csk-local",
    model: "qwen-3.8-27b",
    speech: fakeSpeech.speech,
    owners,
  });
  const ws = await openWs(`${gw.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
    Authorization: "Bearer dev-owner-token",
  });
  const collector = attachWsFrameCollector(ws);
  return {
    fakeSpeech,
    ws,
    ...collector,
    close: async () => {
      ws.close(1000, "done");
      await gw.stop();
      await fakeSpeech.stop();
    },
  };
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
        ttsModelId: "sonic-3.6",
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

      upstream.setFailUserWith503(true);
      const transientAuthHttp = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { Authorization: "Bearer transiently-unavailable", "Content-Type": "application/json" },
        body: JSON.stringify({ text: "retry", tts: false }),
      });
      assert.strictEqual(transientAuthHttp.status, 503);
      upstream.setFailUserWith503(false);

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

      await fetch(`${cartesia.origin}/__control/transcript`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ transcript: "Multipart binary turn." }),
      });
      const mpForm = new FormData();
      mpForm.append("meta", JSON.stringify({ turnId: "gw-mp-1" }));
      mpForm.append("audio", new Blob([new Uint8Array(pcm)], { type: "application/octet-stream" }), "audio.pcm");
      mpForm.append("sampleRate", "16000");
      const mpRes = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { Authorization: "Bearer dev-owner-token" },
        body: mpForm,
      });
      assert.strictEqual(mpRes.status, 200);
      const mpEvents = (await mpRes.text()).trim().split("\n").map((line) => JSON.parse(line) as Record<string, unknown>);
      assert.strictEqual(mpEvents[0].t, "transcript");
      assert.strictEqual(mpEvents[0].text, "Multipart binary turn.");
      assert.strictEqual(mpEvents[mpEvents.length - 1].t, "done");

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
      await withTimeout("readyPromise", readyPromise);
      const readyFrames = jsonFrames.filter((frame) => frame.t === "ready");
      assert.strictEqual(readyFrames.length, 1);
      assert.strictEqual(readyFrames[0].pcm16Input, true);
      assert.strictEqual(readyFrames[0].sampleRate, 24000);
      ws.send(JSON.stringify({ t: "commit", turnId: "gw-ws-1", text: "Stream this reply." }));
      await withTimeout("donePromise", donePromise);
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
      await withTimeout("audioDonePromise", audioDonePromise);
      assert.isTrue(jsonFrames.some((frame) => frame.t === "stt_final" && frame.text === "Audio over websocket."));

      const cartesiaReqsRes = await fetch(`${cartesia.origin}/__control/requests`);
      const cartesiaReqs = (await cartesiaReqsRes.json()) as {
        requests: ReadonlyArray<{ path: string; query: Record<string, string>; headers: Record<string, string> }>;
      };
      const sttReq = cartesiaReqs.requests.find((req) => req.path === "/stt/turns/websocket");
      assert.isDefined(sttReq);
      assert.strictEqual(sttReq?.query.model, "ink-2");
      assert.strictEqual(sttReq?.query.language, undefined);
      assert.strictEqual(sttReq?.query.cartesia_version, "2026-08-14");
      assert.strictEqual(sttReq?.headers["cartesia-version"], "2026-08-14");
      const ttsReq = cartesiaReqs.requests.find((req) => req.path === "/tts/websocket");
      assert.isDefined(ttsReq);
      assert.strictEqual(ttsReq?.headers["cartesia-version"], "2026-03-01");

      cerebras.setChunks(["Opening barge-in sentence right away. ", "Second sentence cancelled."]);
      const held = cerebras.holdFirstChunk();
      let resolveStaleCancelled: (() => void) | undefined;
      const staleCancelledPromise = new Promise<void>((resolve) => {
        resolveStaleCancelled = resolve;
      });
      const onStaleMessage = (event: MessageEvent) => {
        if (typeof event.data !== "string") return;
        const parsed = JSON.parse(event.data) as Record<string, unknown>;
        if (parsed.t === "cancelled" && parsed.turnId === "gw-ws-stale-other") resolveStaleCancelled?.();
      };
      ws.addEventListener("message", onStaleMessage);
      ws.send(JSON.stringify({ t: "commit", turnId: "gw-ws-barge", text: "Start speaking then cancel." }));
      await withTimeout("held.firstChunk", held.firstChunk);
      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-ws-stale-other" }));
      await withTimeout("staleCancelled", staleCancelledPromise);
      ws.removeEventListener("message", onStaleMessage);
      assert.isFalse(cerebras.requests[cerebras.requests.length - 1].aborted);
      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-ws-barge" }));
      await withTimeout("bargeInCancel", Promise.all([cancelledPromise, held.requestAborted]));
      cerebras.release();
      assert.isTrue(cerebras.requests[cerebras.requests.length - 1].aborted);
      const assistantEnded = await fetch(`${gateway.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { Authorization: "Bearer dev-owner-token", "Content-Type": "application/json" },
        body: JSON.stringify({
          turnId: "gw-assistant-ended",
          messages: [
            { role: "system", content: "You are Alpha." },
            { role: "user", content: "Earlier" },
            { role: "assistant", content: "Earlier reply" },
          ],
          tts: false,
        }),
      });
      assert.strictEqual(assistantEnded.status, 400);
      ws.close(1000, "done");

      const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-gw-tls-"));
      try {
        const [cnf, keyPath, certPath] = ["c.cnf", "k.key", "c.pem"].map((f) => path.join(tmpDir, f)) as [string, string, string];
        fs.writeFileSync(cnf, "[req]\nprompt=no\ndistinguished_name=s\nx509_extensions=e\n[s]\nCN=localhost\n[e]\nbasicConstraints=critical,CA:TRUE\nkeyUsage=critical,digitalSignature,keyCertSign\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:localhost,IP:127.0.0.1\n");
        execFileSync("openssl", ["req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "1", "-config", cnf, "-keyout", keyPath, "-out", certPath], { stdio: "ignore" });
        const tlsFront = https.createServer({ key: fs.readFileSync(keyPath), cert: fs.readFileSync(certPath) });
        const tlsConns = trackConnections(tlsFront);
        tlsFront.on("upgrade", (req, sock, head) => tunnelUpgradeToUpstream(req, sock, head, new URL(gateway.origin)));
        await new Promise<void>((ready) => tlsFront.listen(0, "127.0.0.1", ready));
        const tlsPort = (tlsFront.address() as AddressInfo).port;
        try {
          const tlsEcho = await withTimeout("sendTlsEchoFrame", sendTlsEchoFrame(tlsPort, fs.readFileSync(certPath), "/api/v1/voice/speech/ws", "tls-ok"));
          assert.strictEqual(tlsEcho, "echo:tls-ok");
        } finally {
          await shutdownServer(tlsFront, tlsConns);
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

  it("rejects WS speech when unconfigured and handles speculative eager_end, turn.resume abort, and auto-commit dedup", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["Harness speculative answer ready."]);
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);

    const noSpeechGw = await startAlphaVoiceGateway({
      upstream: upstream.url,
      inferenceBaseUrl: cerebras.baseUrl,
      inferenceApiKey: "csk-local",
      model: "qwen-3.8-27b",
      owners,
    });
    try {
      const ws = await openWs(`${noSpeechGw.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
        Authorization: "Bearer dev-owner-token",
      });
      const errFrame = await new Promise<Record<string, unknown>>((resolve) => {
        ws.addEventListener("message", (ev) => {
          if (typeof ev.data === "string") resolve(JSON.parse(ev.data) as Record<string, unknown>);
        });
        ws.send(JSON.stringify({ t: "hello", tts: true }));
      });
      assert.strictEqual(errFrame.t, "error");
      assert.strictEqual(errFrame.code, "speech_unconfigured");
    } finally {
      await noSpeechGw.stop();
    }

    const session = await openFakeSpeechSession(upstream.url, cerebras.baseUrl, owners);
    const { fakeSpeech, ws, frames, waitFrame } = session;
    try {
      ws.send(JSON.stringify({ t: "hello", sampleRate: 16000, inputSampleRate: 16000 }));
      await waitFrame(() => frames.some((f) => f.t === "ready"));

      const hold1 = cerebras.holdFirstChunk();
      ws.send(JSON.stringify({ t: "context", turnId: "gw-spec-1", messages: [{ role: "system", content: "Brief." }] }));
      await fakeSpeech.sttConnected;
      fakeSpeech.sttServerWs?.sendText(JSON.stringify({ type: "turn.eager_end", transcript: "Set an alarm" }));
      await hold1.firstChunk;
      assert.strictEqual(cerebras.requests.length, 1);

      fakeSpeech.sttServerWs?.sendText(JSON.stringify({ type: "turn.resume" }));
      await Promise.all([hold1.requestAborted, waitFrame(() => frames.some((f) => f.t === "stt_resume"))]);
      cerebras.release();

      const hold2 = cerebras.holdFirstChunk();
      fakeSpeech.sttServerWs?.sendText(JSON.stringify({ type: "turn.eager_end", transcript: "Set an alarm for seven" }));
      await hold2.firstChunk;
      assert.strictEqual(cerebras.requests.length, 2);

      fakeSpeech.sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Set an alarm for seven." }));
      await waitFrame(() => frames.some((f) => f.t === "stt_final" && f.autoCommitted === true && f.turnId === "gw-spec-1"));
      ws.send(JSON.stringify({ t: "commit", turnId: "gw-spec-1" }));
      cerebras.release();
      await waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-spec-1"));
      assert.strictEqual(cerebras.requests.length, 2);
    } finally {
      await session.close();
      await cerebras.stop();
      await upstream.stop();
    }
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("short-circuits empty STT audio and system-only HTTP turns in the dev gateway without calling Cerebras", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["Never spoken."]);
    const emptyStt = http.createServer((_req, res) => {
      res.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify({ text: "" }));
    });
    await new Promise<void>((ready) => emptyStt.listen(0, "127.0.0.1", ready));
    const sttPort = (emptyStt.address() as AddressInfo).port;
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);
    const gw = await startAlphaVoiceGateway({
      upstream: upstream.url,
      inferenceBaseUrl: cerebras.baseUrl,
      inferenceApiKey: "csk-local",
      model: "qwen-3.8-27b",
      speech: {
        baseUrl: `http://127.0.0.1:${sttPort}`,
        realtimeUrl: `ws://127.0.0.1:${sttPort}`,
        apiKey: "cartesia-key",
        defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID,
        voiceIds: [DEFAULT_CARTESIA_VOICE_ID],
        ttsModelId: "sonic-3.6",
        sttLanguage: "en",
      },
      owners,
    });
    try {
      const pcm = randomBytes(1600);
      const emptyAudio = await fetch(`${gw.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: "Bearer dev-owner-token" },
        body: JSON.stringify({
          turnId: "gw-empty-audio-1",
          audio: { pcm16Base64: pcm.toString("base64"), sampleRate: 16000 },
          messages: [{ role: "system", content: "You are Alpha." }],
          tts: true,
        }),
      });
      assert.strictEqual(emptyAudio.status, 200);
      const lines = (await emptyAudio.text()).trim().split("\n").filter(Boolean).map((line) => JSON.parse(line) as Record<string, unknown>);
      const done = lines[lines.length - 1];
      assert.strictEqual(done?.t, "done");
      assert.strictEqual(done?.transcript, "");
      assert.strictEqual(done?.text, "");
      assert.strictEqual(done?.audioChunks, 0);
      assert.strictEqual(cerebras.requests.length, 0);

      const systemOnly = await fetch(`${gw.origin}${ALPHA_VOICE_TURN_PATH}`, {
        method: "POST",
        headers: { "Content-Type": "application/json", Authorization: "Bearer dev-owner-token" },
        body: JSON.stringify({
          turnId: "gw-system-only-1",
          messages: [{ role: "system", content: "You are Alpha." }],
          tts: false,
        }),
      });
      assert.strictEqual(systemOnly.status, 400);
      assert.strictEqual(cerebras.requests.length, 0);
    } finally {
      await gw.stop();
      await shutdownServer(emptyStt);
      await cerebras.stop();
      await upstream.stop();
    }
  });

  // spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/assistant/reply.md, "The agent's turn tag is never drawn, copied, quoted, emailed or spoken, and a reply still being written holds back what may become one"
  it("strips bare </think> tags, speaks direct Opening Home cues on warm TTS, and prevents duplicate synthesis on short auto-commit", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["\n</thi", "nk>\n\nYou're welcome."]);
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);
    const session = await openFakeSpeechSession(upstream.url, cerebras.baseUrl, owners, (url) => {
      assert.strictEqual(url.searchParams.get("language"), null);
    });
    const { fakeSpeech, ws, frames, binaries, waitFrame } = session;
    try {
      ws.send(JSON.stringify({ t: "hello", sampleRate: 16000, inputSampleRate: 16000 }));
      await withTimeout("ready", waitFrame(() => frames.some((f) => f.t === "ready")));
      assert.strictEqual(frames.find((f) => f.t === "ready")?.speak, true);

      ws.send(JSON.stringify({ t: "speak", turnId: "gw-cue-home", text: "Opening Home." }));
      await withTimeout("cueDone", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-cue-home")));
      assert.deepStrictEqual(fakeSpeech.ttsSpoken, ["Opening Home."]);
      assert.isTrue(binaries.length >= 1);

      ws.send(JSON.stringify({ t: "context", turnId: "gw-short-1", messages: [{ role: "system", content: "Brief." }] }));
      await withTimeout("sttReady", fakeSpeech.sttConnected);
      fakeSpeech.sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Thanks." }));
      await withTimeout("shortDone", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-short-1")));
      assert.strictEqual(frames.find((f) => f.t === "turn_done" && f.turnId === "gw-short-1")?.text, "You're welcome.");
      assert.deepStrictEqual(fakeSpeech.ttsSpoken, ["Opening Home.", "You're welcome."]);

      ws.send(JSON.stringify({ t: "commit" }));
      ws.send(JSON.stringify({ t: "speak", turnId: "gw-cue-notes", text: "Opening Notes." }));
      await withTimeout("cueNotesDone", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-cue-notes")));
      assert.strictEqual(cerebras.requests.length, 1);
      assert.deepStrictEqual(fakeSpeech.ttsSpoken, ["Opening Home.", "You're welcome.", "Opening Notes."]);
    } finally {
      await session.close();
      await cerebras.stop();
      await upstream.stop();
    }
  });

  it("streams continuous non-flushed Cartesia TTS without mid-sentence chops and forwards full-duplex STT during active turns", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras([
      "The weather in San Francisco tomorrow morning\nis bright and sunny. ",
      "Enjoy your afternoon outside.",
    ]);
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);

    let sttServerWs: ReturnType<typeof acceptWebSocket> | undefined;
    let sttOpenCount = 0;
    const sttBinary: Buffer[] = [];
    const ttsPayloads: Array<Record<string, unknown>> = [];
    let sttConnectedResolve: (() => void) | undefined;
    const sttConnected = new Promise<void>((resolve) => {
      sttConnectedResolve = resolve;
    });
    const sttAudioWaiters: Array<{ target: number; resolve: () => void }> = [];
    const waitForSttBinary = (target: number) =>
      sttBinary.length >= target
        ? Promise.resolve()
        : new Promise<void>((resolve) => sttAudioWaiters.push({ target, resolve }));
    const fakeSpeech = http.createServer((_req, res) => res.writeHead(404).end());
    const speechConns = trackConnections(fakeSpeech);
    fakeSpeech.on("upgrade", (req, sock, head) => {
      const url = new URL(req.url ?? "/", "http://127.0.0.1");
      if (url.pathname === "/stt/turns/websocket") {
        sttOpenCount += 1;
        sttServerWs = acceptWebSocket(req, sock, {
          head,
          onBinary: (data) => {
            sttBinary.push(data);
            for (let i = sttAudioWaiters.length - 1; i >= 0; i -= 1) {
              if (sttBinary.length >= sttAudioWaiters[i].target) {
                sttAudioWaiters.splice(i, 1)[0].resolve();
              }
            }
          },
        });
        sttServerWs.sendText(JSON.stringify({ type: "connected" }));
        sttConnectedResolve?.();
        return;
      }
      const ttsWs = acceptWebSocket(req, sock, {
        head,
        onText: (raw) => {
          const msg = JSON.parse(raw) as Record<string, unknown>;
          ttsPayloads.push(msg);
          if (msg.cancel === true) {
            ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
            return;
          }
          if (typeof msg.transcript === "string" && msg.transcript.trim().length > 0) {
            ttsWs.sendText(JSON.stringify({
              type: "chunk",
              context_id: msg.context_id,
              data: Buffer.alloc(160, 2).toString("base64"),
            }));
          }
          if (msg.continue === false) {
            ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
          }
        },
      });
    });
    await new Promise<void>((ready) => fakeSpeech.listen(0, "127.0.0.1", ready));
    const speechPort = (fakeSpeech.address() as AddressInfo).port;
    const gw = await startAlphaVoiceGateway({
      upstream: upstream.url,
      inferenceBaseUrl: cerebras.baseUrl,
      inferenceApiKey: "csk-local",
      model: "qwen-3.8-27b",
      speech: {
        baseUrl: `http://127.0.0.1:${speechPort}`,
        realtimeUrl: `ws://127.0.0.1:${speechPort}`,
        apiKey: "test-key",
        defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID,
        voiceIds: [DEFAULT_CARTESIA_VOICE_ID],
        ttsModelId: "sonic-3.6",
        sttLanguage: "en",
      },
      owners,
    });
    try {
      const ws = await openWs(`${gw.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
        Authorization: "Bearer dev-owner-token",
      });
      const frames: Array<Record<string, unknown>> = [];
      const binaryFrames: Uint8Array[] = [];
      const waiters: Array<{ check: () => boolean; done: () => void }> = [];
      const notify = () => {
        for (let i = waiters.length - 1; i >= 0; i -= 1) {
          if (waiters[i].check()) waiters.splice(i, 1)[0].done();
        }
      };
      const waitFrame = (check: () => boolean) =>
        check() ? Promise.resolve() : new Promise<void>((done) => waiters.push({ check, done }));
      ws.addEventListener("message", (ev) => {
        if (typeof ev.data === "string") {
          frames.push(JSON.parse(ev.data) as Record<string, unknown>);
          notify();
          return;
        }
        if (ev.data instanceof ArrayBuffer) {
          binaryFrames.push(new Uint8Array(ev.data));
          notify();
        }
      });

      ws.send(JSON.stringify({ t: "hello", sampleRate: 16000, inputSampleRate: 16000 }));
      await withTimeout("ready", waitFrame(() => frames.some((f) => f.t === "ready")));

      ws.send(JSON.stringify({ t: "context", turnId: "gw-duplex-1", messages: [{ role: "system", content: "Brief." }] }));
      await withTimeout("sttConnected", sttConnected);

      const held = cerebras.holdFirstChunk();
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Tell me the weather." }));
      await withTimeout("held.firstChunk", held.firstChunk);
      await withTimeout("firstAudio", waitFrame(() => binaryFrames.length > 0));

      const beforeBinary = sttBinary.length;
      ws.send(new Uint8Array(640));
      await withTimeout("uplinkForwarded", waitForSttBinary(beforeBinary + 1));
      assert.strictEqual(sttBinary.length, beforeBinary + 1);

      ws.send(JSON.stringify({ t: "context", turnId: "gw-prearmed", messages: [{ role: "system", content: "Brief." }] }));
      ws.send(new Uint8Array(640));
      await withTimeout("prearmSynced", waitForSttBinary(beforeBinary + 2));
      sttServerWs?.sendText(JSON.stringify({ type: "turn.update", transcript: "bright and sunny" }));
      await withTimeout("sttInterim", waitFrame(() => frames.some((f) => f.t === "stt_interim" && f.text === "bright and sunny")));
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "bright and sunny" }));
      await withTimeout("sttFinal", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.text === "bright and sunny" && f.autoCommitted === undefined)));
      assert.strictEqual(cerebras.requests.length, 1);

      cerebras.release();
      await withTimeout("turnDone", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-duplex-1")));

      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "afternoon outside" }));
      await withTimeout("drainEcho", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.text === "afternoon outside")));

      cerebras.setChunks(["Barge-in test reply. ", "Second sentence cancelled."]);
      const cancelHold = cerebras.holdFirstChunk();
      ws.send(JSON.stringify({ t: "context", turnId: "gw-duplex-2", messages: [{ role: "system", content: "Brief." }] }));
      ws.send(new Uint8Array(640));
      await withTimeout("contextSynced", waitForSttBinary(beforeBinary + 3));
      assert.strictEqual(cerebras.requests.length, 1);
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Fresh next question." }));
      await withTimeout("cancelHold.firstChunk", cancelHold.firstChunk);
      await withTimeout("turn2Auto", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.turnId === "gw-duplex-2" && f.autoCommitted === true && f.text === "Fresh next question.")));
      assert.strictEqual(cerebras.requests.length, 2);

      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-duplex-2", discardAudio: false }));
      await withTimeout("cancelled", Promise.all([
        cancelHold.requestAborted,
        waitFrame(() => frames.some((f) => f.t === "cancelled" && f.turnId === "gw-duplex-2")),
      ]));
      cerebras.release();
      assert.strictEqual(sttOpenCount, 1);
      assert.isTrue(sttServerWs?.isOpen === true);

      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Wait what time is it?" }));
      await withTimeout("preservedUtterance", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.text === "Wait what time is it?")));

      const turn1Tts = ttsPayloads.filter((payload) => payload.cancel !== true).slice(0, 2);
      assert.strictEqual(turn1Tts.length, 2);
      assert.isTrue(ttsPayloads.every((payload) => payload.flush !== true && payload.max_buffer_delay_ms === undefined));
      assert.strictEqual(turn1Tts[0].transcript, "The weather in San Francisco tomorrow morning is bright and sunny. ");
      assert.strictEqual(turn1Tts[0].continue, true);
      assert.strictEqual(turn1Tts[0].max_buffer_delay_ms, undefined);
      assert.strictEqual(turn1Tts[1].transcript, "Enjoy your afternoon outside.");
      assert.strictEqual(turn1Tts[1].continue, false);
      const firstTranscript = typeof turn1Tts[0].transcript === "string" ? turn1Tts[0].transcript : "";
      assert.isFalse(firstTranscript.includes("\n"));
      assert.isTrue(ttsPayloads.some((payload) => payload.cancel === true && typeof payload.context_id === "string"));

      ws.close(1000, "done");
    } finally {
      await gw.stop();
      await shutdownServer(fakeSpeech, speechConns);
      await cerebras.stop();
      await upstream.stop();
    }
  });

  it("isolates stale cancel frames from later turns and avoids double-commit on short-word interrupts when context precedes cancel", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["First reply completed cleanly."]);
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);
    let sttServerWs: ReturnType<typeof acceptWebSocket> | undefined;
    let sttOpenCount = 0;
    let sttConnectedResolve: (() => void) | undefined;
    const sttConnected = new Promise<void>((resolve) => {
      sttConnectedResolve = resolve;
    });
    const sttBinary: Buffer[] = [];
    const sttAudioWaiters: Array<{ readonly target: number; readonly resolve: () => void }> = [];
    const waitForSttBinary = (target: number): Promise<void> =>
      sttBinary.length >= target
        ? Promise.resolve()
        : new Promise<void>((resolve) => {
          sttAudioWaiters.push({ target, resolve });
        });
    const fakeSpeech = http.createServer((_req, res) => {
      res.writeHead(404).end();
    });
    const speechConns = trackConnections(fakeSpeech);
    fakeSpeech.on("upgrade", (req, sock, head) => {
      const url = req.url ?? "";
      if (url.startsWith("/stt/turns/websocket")) {
        sttOpenCount += 1;
        sttServerWs = acceptWebSocket(req, sock, {
          head,
          onBinary: (data) => {
            sttBinary.push(data);
            for (let i = sttAudioWaiters.length - 1; i >= 0; i -= 1) {
              if (sttBinary.length >= sttAudioWaiters[i].target) {
                sttAudioWaiters.splice(i, 1)[0].resolve();
              }
            }
          },
        });
        sttServerWs.sendText(JSON.stringify({ type: "connected" }));
        sttConnectedResolve?.();
        return;
      }
      const ttsWs = acceptWebSocket(req, sock, {
        head,
        onText: (raw) => {
          const msg = JSON.parse(raw) as Record<string, unknown>;
          if (msg.cancel === true) {
            ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
            return;
          }
          if (typeof msg.transcript === "string" && msg.transcript.trim().length > 0) {
            ttsWs.sendText(JSON.stringify({
              type: "chunk",
              context_id: msg.context_id,
              data: Buffer.alloc(160, 2).toString("base64"),
            }));
          }
          if (msg.continue === false) {
            ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
          }
        },
      });
    });
    await new Promise<void>((ready) => fakeSpeech.listen(0, "127.0.0.1", ready));
    const speechPort = (fakeSpeech.address() as AddressInfo).port;
    const gw = await startAlphaVoiceGateway({
      upstream: upstream.url,
      inferenceBaseUrl: cerebras.baseUrl,
      inferenceApiKey: "csk-local",
      model: "qwen-3.8-27b",
      speech: {
        baseUrl: `http://127.0.0.1:${speechPort}`,
        realtimeUrl: `ws://127.0.0.1:${speechPort}`,
        apiKey: "test-key",
        defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID,
        voiceIds: [DEFAULT_CARTESIA_VOICE_ID],
        ttsModelId: "sonic-3.6",
        sttLanguage: "en",
      },
      owners,
    });
    try {
      const ws = await openWs(`${gw.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
        Authorization: "Bearer dev-owner-token",
      });
      const frames: Array<Record<string, unknown>> = [];
      const waiters: Array<{ check: () => boolean; done: () => void }> = [];
      const notify = () => {
        for (let i = waiters.length - 1; i >= 0; i -= 1) {
          if (waiters[i].check()) waiters.splice(i, 1)[0].done();
        }
      };
      const waitFrame = (check: () => boolean) =>
        check() ? Promise.resolve() : new Promise<void>((done) => waiters.push({ check, done }));
      ws.addEventListener("message", (ev) => {
        if (typeof ev.data === "string") {
          frames.push(JSON.parse(ev.data) as Record<string, unknown>);
          notify();
        }
      });

      ws.send(JSON.stringify({ t: "hello", sampleRate: 16000, inputSampleRate: 16000 }));
      await withTimeout("ready", waitFrame(() => frames.some((f) => f.t === "ready")));

      ws.send(JSON.stringify({ t: "context", turnId: "gw-race-1", messages: [{ role: "system", content: "Brief." }] }));
      await withTimeout("sttConnected", sttConnected);

      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Start turn one." }));
      await withTimeout("turn1Done", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-race-1")));
      assert.strictEqual(cerebras.requests.length, 1);

      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Wait" }));
      await withTimeout("shortInterrupt", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.text === "Wait" && f.autoCommitted === undefined)));

      cerebras.setChunks(["Short interrupt handled."]);
      ws.send(JSON.stringify({ t: "context", turnId: "gw-race-2-armed", messages: [{ role: "system", content: "Brief." }] }));
      ws.send(new Uint8Array(640));
      await withTimeout("context2Synced", waitForSttBinary(1));
      assert.strictEqual(cerebras.requests.length, 1);

      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-race-1", discardAudio: false }));
      await withTimeout("cancel1", waitFrame(() => frames.some((f) => f.t === "cancelled" && f.turnId === "gw-race-1")));
      assert.strictEqual(cerebras.requests.length, 1);
      assert.strictEqual(frames.filter((f) => f.t === "stt_final" && f.text === "Wait").length, 1);
      assert.strictEqual(sttOpenCount, 1);

      ws.send(JSON.stringify({ t: "commit", turnId: "gw-race-2", text: "Wait", messages: [{ role: "system", content: "Brief." }] }));
      await withTimeout("turn2Done", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-race-2")));
      assert.strictEqual(cerebras.requests.length, 2);
      assert.strictEqual(frames.filter((f) => f.t === "stt_final" && f.text === "Wait").length, 1);
      assert.strictEqual(sttOpenCount, 1);

      ws.send(JSON.stringify({ t: "context", turnId: "gw-race-3", messages: [{ role: "system", content: "Brief." }] }));
      ws.send(new Uint8Array(640));
      await withTimeout("turn3Audio", waitForSttBinary(2));

      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-race-2", discardAudio: true }));
      await withTimeout("staleCancel2", waitFrame(() => frames.some((f) => f.t === "cancelled" && f.turnId === "gw-race-2")));
      assert.strictEqual(sttOpenCount, 1);
      assert.isTrue(sttServerWs?.isOpen === true);

      cerebras.setChunks(["Turn three first half. ", "Turn three second half."]);
      const turn3Hold = cerebras.holdFirstChunk();
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Still armed for turn three." }));
      await withTimeout("turn3FirstChunk", turn3Hold.firstChunk);
      await withTimeout("turn3Auto", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.turnId === "gw-race-3" && f.autoCommitted === true)));
      assert.strictEqual(cerebras.requests.length, 3);

      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-race-2", discardAudio: true }));
      await withTimeout("staleCancel2WhileActive", waitFrame(() => frames.filter((f) => f.t === "cancelled" && f.turnId === "gw-race-2").length === 2));
      cerebras.release();
      await withTimeout("turn3Done", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-race-3")));
      assert.isFalse(frames.some((f) => f.t === "cancelled" && f.turnId === "gw-race-3"));

      cerebras.setChunks(["Turn four first half. ", "Turn four second half."]);
      const turn4Hold = cerebras.holdFirstChunk();
      ws.send(JSON.stringify({ t: "context", turnId: "gw-race-4", messages: [{ role: "system", content: "Brief." }] }));
      ws.send(new Uint8Array(640));
      await withTimeout("turn4Audio", waitForSttBinary(3));
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Start turn four." }));
      await withTimeout("turn4FirstChunk", turn4Hold.firstChunk);

      sttServerWs?.sendText(JSON.stringify({ type: "turn.update", transcript: "Wait what" }));
      await withTimeout("turn4Interim", waitFrame(() => frames.some((f) => f.t === "stt_interim" && f.text === "Wait what")));
      ws.send(JSON.stringify({ t: "context", turnId: "gw-race-5", messages: [{ role: "system", content: "Brief." }] }));
      ws.send(JSON.stringify({ t: "cancel", turnId: "gw-race-4", discardAudio: false }));
      await withTimeout("turn4Aborted", Promise.all([
        turn4Hold.requestAborted,
        waitFrame(() => frames.some((f) => f.t === "cancelled" && f.turnId === "gw-race-4")),
      ]));
      cerebras.release();

      cerebras.setChunks(["Multi-word barge-in answered."]);
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Wait what time is it?" }));
      await withTimeout("turn5Auto", waitFrame(() => frames.some((f) => f.t === "stt_final" && f.turnId === "gw-race-5" && f.autoCommitted === true && f.text === "Wait what time is it?")));
      await withTimeout("turn5Done", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-race-5")));
      assert.strictEqual(cerebras.requests.length, 5);
      assert.strictEqual(sttOpenCount, 1);

      ws.close(1000, "done");
    } finally {
      await gw.stop();
      await shutdownServer(fakeSpeech, speechConns);
      await cerebras.stop();
      await upstream.stop();
    }
  });

  it("keeps continuous full-duplex uplink below per-turn STT cap across active turns and drain while enforcing maxSessionSttBytes", async () => {
    const upstream = await startMockUpstream();
    const cerebras = await startMockCerebras(["Long spoken reply part one. ", "Long spoken reply part two."]);
    const owners = new Map([["owner@alpha.test", { token: "dev-owner-token", accountId: "acc-1", organizationId: "org-1" }]]);
    let sttServerWs: ReturnType<typeof acceptWebSocket> | undefined;
    let sttConnectedResolve: (() => void) | undefined;
    const sttConnected = new Promise<void>((resolve) => {
      sttConnectedResolve = resolve;
    });
    let sttBinaryBytes = 0;
    const sttBytesWaiters: Array<{ readonly target: number; readonly resolve: () => void }> = [];
    const waitForSttBytes = (target: number): Promise<void> =>
      sttBinaryBytes >= target
        ? Promise.resolve()
        : new Promise<void>((resolve) => {
          sttBytesWaiters.push({ target, resolve });
        });
    const fakeSpeech = http.createServer((_req, res) => {
      res.writeHead(404).end();
    });
    const speechConns = trackConnections(fakeSpeech);
    fakeSpeech.on("upgrade", (req, sock, head) => {
      const url = req.url ?? "";
      if (url.startsWith("/stt/turns/websocket")) {
        sttServerWs = acceptWebSocket(req, sock, {
          head,
          onBinary: (data) => {
            sttBinaryBytes += data.byteLength;
            for (let i = sttBytesWaiters.length - 1; i >= 0; i -= 1) {
              if (sttBinaryBytes >= sttBytesWaiters[i].target) {
                sttBytesWaiters.splice(i, 1)[0].resolve();
              }
            }
          },
        });
        sttServerWs.sendText(JSON.stringify({ type: "connected" }));
        sttConnectedResolve?.();
        return;
      }
      const ttsWs = acceptWebSocket(req, sock, {
        head,
        onText: (raw) => {
          const msg = JSON.parse(raw) as Record<string, unknown>;
          if (msg.cancel === true) {
            ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
            return;
          }
          if (typeof msg.transcript === "string" && msg.transcript.trim().length > 0) {
            ttsWs.sendText(JSON.stringify({
              type: "chunk",
              context_id: msg.context_id,
              data: Buffer.alloc(160, 2).toString("base64"),
            }));
          }
          if (msg.continue === false) {
            ttsWs.sendText(JSON.stringify({ type: "done", context_id: msg.context_id }));
          }
        },
      });
    });
    await new Promise<void>((ready) => fakeSpeech.listen(0, "127.0.0.1", ready));
    const speechPort = (fakeSpeech.address() as AddressInfo).port;
    const gw = await startAlphaVoiceGateway({
      upstream: upstream.url,
      inferenceBaseUrl: cerebras.baseUrl,
      inferenceApiKey: "csk-local",
      model: "qwen-3.8-27b",
      speech: {
        baseUrl: `http://127.0.0.1:${speechPort}`,
        realtimeUrl: `ws://127.0.0.1:${speechPort}`,
        apiKey: "test-key",
        defaultVoiceId: DEFAULT_CARTESIA_VOICE_ID,
        voiceIds: [DEFAULT_CARTESIA_VOICE_ID],
        ttsModelId: "sonic-3.6",
        sttLanguage: "en",
      },
      owners,
    });
    try {
      const ws = await openWs(`${gw.origin.replace(/^http/, "ws")}${ALPHA_VOICE_STREAM_PATH}`, {
        Authorization: "Bearer dev-owner-token",
      });
      const frames: Array<Record<string, unknown>> = [];
      const waiters: Array<{ check: () => boolean; done: () => void }> = [];
      const notify = () => {
        for (let i = waiters.length - 1; i >= 0; i -= 1) {
          if (waiters[i].check()) waiters.splice(i, 1)[0].done();
        }
      };
      const waitFrame = (check: () => boolean) =>
        check() ? Promise.resolve() : new Promise<void>((done) => waiters.push({ check, done }));
      let closeCode: number | undefined;
      const closed = new Promise<void>((resolve) => {
        ws.addEventListener("close", (ev) => {
          closeCode = ev.code;
          resolve();
        });
      });
      ws.addEventListener("message", (ev) => {
        if (typeof ev.data === "string") {
          frames.push(JSON.parse(ev.data) as Record<string, unknown>);
          notify();
        }
      });

      ws.send(JSON.stringify({ t: "hello", sampleRate: 16000, inputSampleRate: 16000 }));
      await withTimeout("ready", waitFrame(() => frames.some((f) => f.t === "ready")));

      ws.send(JSON.stringify({ t: "context", turnId: "gw-cap-1", messages: [{ role: "system", content: "Brief." }] }));
      await withTimeout("sttConnected", sttConnected);

      const chunk = new Uint8Array(65_536);
      const held = cerebras.holdFirstChunk();
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Tell me a long story." }));
      await withTimeout("held.firstChunk", held.firstChunk);

      for (let i = 0; i < 24; i += 1) ws.send(chunk);
      await withTimeout("activeUplink", waitForSttBytes(24 * 65_536));

      cerebras.release();
      await withTimeout("turn1Done", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-cap-1")));

      for (let i = 0; i < 16; i += 1) ws.send(chunk);
      await withTimeout("drainUplink", waitForSttBytes(40 * 65_536));
      assert.isFalse(frames.some((f) => f.t === "error" && f.code === "audio_too_large"));
      assert.strictEqual(ws.readyState, WebSocket.OPEN);

      cerebras.setChunks(["Second reply succeeded after full-duplex drain."]);
      ws.send(JSON.stringify({ t: "context", turnId: "gw-cap-2", messages: [{ role: "system", content: "Brief." }] }));
      for (let i = 0; i < 16; i += 1) ws.send(chunk);
      await withTimeout("turn2Uplink", waitForSttBytes(56 * 65_536));
      sttServerWs?.sendText(JSON.stringify({ type: "turn.end", transcript: "Next question after long reply." }));
      await withTimeout("turn2Done", waitFrame(() => frames.some((f) => f.t === "turn_done" && f.turnId === "gw-cap-2")));
      assert.isFalse(frames.some((f) => f.t === "error" && f.code === "audio_too_large"));

      for (let i = 0; i < 201 && ws.readyState === WebSocket.OPEN; i += 1) ws.send(chunk);
      await withTimeout("sessionCapError", waitFrame(() => frames.some((f) => f.t === "error" && f.code === "audio_too_large")));
      await withTimeout("sessionCapClose", closed);
      assert.strictEqual(closeCode, 1009);
    } finally {
      await gw.stop();
      await shutdownServer(fakeSpeech, speechConns);
      await cerebras.stop();
      await upstream.stop();
    }
  });
});
