import fs from "node:fs";
import http from "node:http";
import os from "node:os";
import path from "node:path";
import type { LocalRoute } from "@elizaos/agent-host";
import { signalAccountModule, signalAccountModuleWith } from "@elizaos/plugin-signal";
import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { accountSettings, entrySource } from "../src/main.vibe";
import { createAlphaAndroidSignalApi, withAlphaSignalAndroidBridge } from "../src/plugins/signal-bridge.ts";

interface RecordedBridgeCall {
  readonly method: string;
  readonly path: string;
  readonly authorization: string | undefined;
  readonly origin: string | undefined;
  readonly host: string | undefined;
  readonly body: Record<string, unknown> | undefined;
}

interface MockBridgeServer {
  readonly url: string;
  readonly token: string;
  readonly calls: RecordedBridgeCall[];
  setState(next: Partial<MockBridgeState>): void;
  close(): Promise<void>;
}

interface MockBridgeState {
  state: string;
  connected: boolean;
  linking: boolean;
  aci: string | null;
  pni: string | null;
  number: string | null;
  deviceId: number | null;
  deviceName: string | null;
  provisioningUri: string | null;
}

function str(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

async function startMockAlphaSignalBridge(initial?: Partial<MockBridgeState>): Promise<MockBridgeServer> {
  const token = "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4";
  const calls: RecordedBridgeCall[] = [];
  const peerUuid = "550e8400-e29b-41d4-a716-446655440000";
  const groupId = "group:AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-";
  const state: MockBridgeState = {
    state: "disconnected",
    connected: false,
    linking: false,
    aci: null,
    pni: null,
    number: null,
    deviceId: null,
    deviceName: null,
    provisioningUri: null,
    ...initial,
  };
  let nextSentIndex = 1;

  const server = http.createServer((req, res) => {
    const chunks: Buffer[] = [];
    req.on("data", (chunk: Buffer) => chunks.push(chunk));
    req.on("end", () => {
      const rawBody = Buffer.concat(chunks).toString("utf8").trim();
      const parsedBody = rawBody === "" ? undefined : JSON.parse(rawBody) as Record<string, unknown>;
      const reqUrl = new URL(req.url ?? "/", "http://127.0.0.1");
      calls.push({
        method: req.method ?? "GET",
        path: `${reqUrl.pathname}${reqUrl.search}`,
        authorization: req.headers.authorization,
        origin: typeof req.headers.origin === "string" ? req.headers.origin : undefined,
        host: req.headers.host,
        body: parsedBody,
      });

      if (req.headers.origin !== undefined) {
        res.writeHead(403, { "content-type": "application/json" });
        res.end(JSON.stringify({ ok: false, code: "FORBIDDEN_ORIGIN", error: "Origin header rejected" }));
        return;
      }
      if (req.headers.authorization !== `Bearer ${token}`) {
        res.writeHead(401, { "content-type": "application/json" });
        res.end(JSON.stringify({ ok: false, code: "UNAUTHORIZED", error: "Missing or invalid bearer token" }));
        return;
      }

      const sendJson = (status: number, payload: Record<string, unknown>) => {
        res.writeHead(status, { "content-type": "application/json" });
        res.end(JSON.stringify(payload));
      };

      if (req.method === "GET" && reqUrl.pathname === "/status") {
        sendJson(200, {
          ok: true,
          state: state.state,
          connected: state.connected,
          linking: state.linking,
          aci: state.aci,
          pni: state.pni,
          number: state.number,
          deviceId: state.deviceId,
          deviceName: state.deviceName,
          provisioningUri: state.provisioningUri,
          chatCount: 2,
          unreadCount: 3,
          websocketConnected: state.connected,
          lastSyncAt: 1_760_000_000_000,
          error: null,
        });
        return;
      }

      if (req.method === "POST" && reqUrl.pathname === "/link/start") {
        const deviceName = typeof parsedBody?.deviceName === "string" ? parsedBody.deviceName : "Alpha Phone";
        state.state = "linking";
        state.connected = false;
        state.linking = true;
        state.deviceName = deviceName;
        state.provisioningUri = "sgnl://linkdevice?uuid=bridge-uuid-1&pub_key=bridgePubKey123";
        sendJson(200, {
          ok: true,
          state: "linking",
          provisioningUuid: "bridge-uuid-1",
          provisioningUri: state.provisioningUri,
          deviceName,
          expiresAt: Date.now() + 300_000,
        });
        return;
      }

      if (req.method === "GET" && reqUrl.pathname === "/chats") {
        sendJson(200, {
          ok: true,
          chats: [
            {
              id: peerUuid,
              type: "direct",
              title: "Jordan",
              number: "+14155550199",
              aci: peerUuid,
              lastMessage: "See you at 7",
              lastMessageAt: 1_760_000_010_000,
              unreadCount: 2,
            },
            {
              id: groupId,
              type: "group",
              title: "Launch Crew",
              number: null,
              aci: null,
              lastMessage: "Ready to ship",
              lastMessageAt: 1_760_000_005_000,
              unreadCount: 1,
            },
          ],
        });
        return;
      }

      if (req.method === "GET" && reqUrl.pathname === `/chats/${encodeURIComponent(peerUuid)}/messages`) {
        sendJson(200, {
          ok: true,
          chatId: peerUuid,
          messages: [
            {
              id: "msg-in-1",
              chatId: peerUuid,
              senderId: peerUuid,
              senderName: "Jordan",
              direction: "inbound",
              text: "See you at 7",
              timestamp: 1_760_000_010_000,
              read: false,
              attachments: [
                {
                  id: "att_photo_1",
                  contentType: "image/jpeg",
                  fileName: "sunset.jpg",
                  size: 1234,
                  width: 800,
                  height: 600,
                  cdnNumber: 3,
                  cached: true,
                },
              ],
            },
            {
              id: "msg-out-2",
              chatId: peerUuid,
              senderId: state.aci ?? "self-aci",
              senderName: "You",
              direction: "outbound",
              text: "On my way",
              timestamp: 1_760_000_012_000,
              read: true,
            },
          ],
        });
        return;
      }

      if (req.method === "GET" && reqUrl.pathname === "/search") {
        const q = reqUrl.searchParams.get("q") ?? "";
        sendJson(200, {
          ok: true,
          query: q,
          results: [
            {
              chatId: peerUuid,
              chatTitle: "Jordan",
              messageId: "msg-in-1",
              senderId: peerUuid,
              senderName: "Jordan",
              text: "See you at 7",
              timestamp: 1_760_000_010_000,
            },
          ],
        });
        return;
      }

      if (req.method === "POST" && reqUrl.pathname === "/send") {
        const chatId = str(parsedBody?.chatId);
        const text = str(parsedBody?.text);
        const id = `msg-sent-${nextSentIndex++}`;
        sendJson(200, {
          ok: true,
          sent: true,
          message: {
            id,
            chatId,
            senderId: state.aci ?? "self-aci",
            senderName: "You",
            direction: "outbound",
            text,
            timestamp: 1_760_000_020_000 + nextSentIndex,
            read: true,
          },
        });
        return;
      }

      if (req.method === "POST" && reqUrl.pathname === "/send-media") {
        const chatId = str(parsedBody?.chatId);
        const text = str(parsedBody?.text);
        const rawAtts = Array.isArray(parsedBody?.attachments) ? parsedBody.attachments : [];
        const id = `msg-media-${nextSentIndex++}`;
        sendJson(200, {
          ok: true,
          sent: true,
          message: {
            id,
            chatId,
            senderId: state.aci ?? "self-aci",
            senderName: "You",
            direction: "outbound",
            text,
            timestamp: 1_760_000_030_000 + nextSentIndex,
            read: true,
            attachments: rawAtts.map((entry, idx) => {
              const rec = entry as Record<string, unknown>;
              const data = Buffer.from(str(rec.dataBase64), "base64");
              return {
                id: `att_sent_${idx + 1}`,
                contentType: str(rec.contentType, "application/octet-stream"),
                fileName: rec.fileName ?? null,
                size: data.length,
                width: 0,
                height: 0,
                cdnNumber: 3,
                cached: true,
              };
            }),
          },
        });
        return;
      }

      if (req.method === "GET" && reqUrl.pathname === "/attachments/att_photo_1") {
        sendJson(200, {
          ok: true,
          attachment: {
            id: "att_photo_1",
            contentType: "image/jpeg",
            fileName: "sunset.jpg",
            size: 4,
            width: 800,
            height: 600,
            cdnNumber: 3,
            cached: true,
          },
          dataBase64: Buffer.from([1, 2, 3, 4]).toString("base64"),
        });
        return;
      }

      if (req.method === "POST" && reqUrl.pathname === "/disconnect") {
        state.state = "disconnected";
        state.connected = false;
        state.linking = false;
        state.aci = null;
        state.number = null;
        state.deviceId = null;
        state.provisioningUri = null;
        sendJson(200, { ok: true, state: "disconnected", wiped: true });
        return;
      }

      sendJson(404, { ok: false, code: "NOT_FOUND", error: `Unknown path ${reqUrl.pathname}` });
    });
  });

  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", () => resolve()));
  const address = server.address();
  if (address === null || typeof address === "string") {
    throw new Error("Expected TCP address");
  }
  return {
    url: `http://127.0.0.1:${address.port}`,
    token,
    calls,
    setState(next) {
      Object.assign(state, next);
    },
    close: () => new Promise<void>((resolve, reject) => server.close((err) => (err ? reject(err) : resolve()))),
  };
}

async function mountWrappedSignal(env: Record<string, string>) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-signal-bridge-test-"));
  const settings = new Map<string, string>(Object.entries(env));
  const fakeRuntime = {
    agentId: "agent-signal-bridge",
    getSetting: (key: string) => settings.get(key),
    setSetting: (key: string, value: string) => {
      settings.set(key, value);
    },
    getSecret: () => undefined,
    getService: () => undefined,
    contexts: { tryRegister: () => undefined },
  };
  const factory = withAlphaSignalAndroidBridge(signalAccountModule, signalAccountModuleWith);
  const built = await Effect.runPromise(
    factory({
      runtime: fakeRuntime as never,
      stateDirectory: dir,
      timeZone: "UTC",
      launch: { environment: env } as never,
    } as never),
  );
  const routes: readonly LocalRoute[] = built.plugin.routes ?? [];
  const routeIndex = new Map<string, LocalRoute>(routes.map((entry) => [`${entry.method} ${entry.path}`, entry]));

  async function call(
    method: string,
    routePath: string,
    options?: {
      readonly params?: Record<string, string>;
      readonly query?: Record<string, string>;
      readonly body?: unknown;
    },
  ): Promise<{ readonly status: number; readonly body: Record<string, unknown> }> {
    const route = routeIndex.get(`${method} ${routePath}`);
    if (route === undefined) throw new Error(`Missing route ${method} ${routePath}`);
    return (await route.handler({
      body: options?.body,
      signal: new AbortController().signal,
      headers: new Map(),
      parameters: new Map(Object.entries(options?.params ?? {})),
      query: new Map(Object.entries(options?.query ?? {})),
    })) as { readonly status: number; readonly body: Record<string, unknown> };
  }

  return {
    built,
    routes,
    call,
    cleanup: () => fs.rmSync(dir, { recursive: true, force: true }),
  };
}

describe("Android AlphaSignalBridge loopback adapter", () => {
  const cleanups: Array<() => Promise<void> | void> = [];

  async function startAndMountBridge(initial?: Partial<MockBridgeState>) {
    const bridge = await startMockAlphaSignalBridge(initial);
    cleanups.push(() => bridge.close());
    const mounted = await mountWrappedSignal({
      ALPHA_SIGNAL_BRIDGE_URL: bridge.url,
      ALPHA_SIGNAL_BRIDGE_TOKEN: bridge.token,
    });
    cleanups.push(() => mounted.cleanup());
    return { bridge, mounted };
  }

  afterEach(async () => {
    while (cleanups.length > 0) {
      const fn = cleanups.pop();
      if (fn !== undefined) await fn();
    }
  });

  it("rejects non-loopback URLs, embedded credentials, missing ports, and short tokens", () => {
    expect(() => createAlphaAndroidSignalApi("https://127.0.0.1:9999", "0123456789abcdef")).toThrow();
    expect(() => createAlphaAndroidSignalApi("http://localhost:9999", "0123456789abcdef")).toThrow();
    expect(() => createAlphaAndroidSignalApi("http://user:pass@127.0.0.1:9999", "0123456789abcdef")).toThrow();
    expect(() => createAlphaAndroidSignalApi("http://127.0.0.1", "0123456789abcdef")).toThrow();
    expect(() => createAlphaAndroidSignalApi("http://127.0.0.1:9999", "too-short")).toThrow();
  });

  it("wires withAlphaSignalAndroidBridge and signalAccountModuleWith into the generated agent entry", () => {
    const held = accountSettings("https://api.alphaphone.dev");
    const hosted = [{ name: "@elizaos/plugin-signal", module: "signalAccountModule" }];
    const entry = entrySource([], hosted, { name: "alpha-apps", module: "alphaAppsModuleWith" }, held);
    expect(entry).toContain("withAlphaSignalAndroidBridge");
    expect(entry).toContain("signalAccountModuleWith");
    expect(entry).toContain("ALPHA_SIGNAL_BRIDGE_URL");
    expect(entry).toContain("ALPHA_SIGNAL_BRIDGE_TOKEN");
  });

  it("completes QR link, auto-confirms on status poll, and bridges chats, history, search, send, captionless media, attachment download, and sign-out with Bearer auth", async () => {
    const { bridge, mounted } = await startAndMountBridge();

    const qr = await mounted.call("POST", "/api/signal/account/sign-in/qr", {
      body: { deviceName: "Alpha Pixel" },
    });
    expect(qr.status).toBe(200);
    expect(qr.body.qrUri).toBe("sgnl://linkdevice?uuid=bridge-uuid-1&pub_key=bridgePubKey123");
    expect((qr.body.auth as { stage: string }).stage).toBe("LinkSecondaryNaming");

    const stillLinking = await mounted.call("GET", "/api/signal/account/status");
    expect(stillLinking.status).toBe(200);
    expect((stillLinking.body.auth as { stage: string }).stage).toBe("LinkSecondaryNaming");

    bridge.setState({
      state: "connected",
      connected: true,
      linking: false,
      aci: "11111111-2222-3333-4444-555555555555",
      pni: "99999999-8888-7777-6666-555555555555",
      number: "+14155550101",
      deviceId: 2,
      deviceName: "Alpha Pixel",
      provisioningUri: null,
    });

    const linked = await mounted.call("GET", "/api/signal/account/status");
    expect(linked.status).toBe(200);
    expect(linked.body.auth).toMatchObject({ stage: "Authenticated", mode: "LinkedDevice", deviceId: 2 });
    expect(linked.body.profile).toMatchObject({
      aci: "11111111-2222-3333-4444-555555555555",
      phone: "+14155550101",
      deviceName: "Alpha Pixel",
    });

    const chatsRes = await mounted.call("GET", "/api/signal/account/chats", {
      query: { filter: "all", limit: "50" },
    });
    expect(chatsRes.status).toBe(200);
    const chats = chatsRes.body.chats as Array<Record<string, unknown>>;
    expect(chats).toHaveLength(2);
    expect(chats[0]).toMatchObject({
      chat: "aci:550e8400-e29b-41d4-a716-446655440000",
      title: "Jordan",
      kind: "DirectChat",
      phone: "+14155550199",
      unread: 2,
    });
    expect(chats[1]).toMatchObject({
      kind: "GroupV2",
      title: "Launch Crew",
      unread: 1,
    });
    expect(chatsRes.body.unread).toBe(3);

    const peerWireChat = str(chats[0]?.chat);
    const historyRes = await mounted.call("GET", "/api/signal/account/history", {
      query: { chat: peerWireChat, limit: "50" },
    });
    expect(historyRes.status).toBe(200);
    const historyMsgs = historyRes.body.messages as Array<Record<string, unknown>>;
    expect(historyMsgs).toHaveLength(2);
    expect(typeof historyMsgs[0]?.id).toBe("number");
    expect(historyMsgs[0]?.out).toBe(false);
    expect(historyMsgs[0]?.text).toBe("See you at 7");
    expect((historyMsgs[0]?.attachments as Array<Record<string, unknown>>)[0]).toMatchObject({
      id: "att_photo_1",
      mime: "image/jpeg",
      fileName: "sunset.jpg",
    });
    expect(historyMsgs[1]?.out).toBe(true);

    const searchRes = await mounted.call("GET", "/api/signal/account/search", {
      query: { query: "See you", limit: "25" },
    });
    expect(searchRes.status).toBe(200);
    expect((searchRes.body.messages as unknown[]).length).toBe(1);
    expect((searchRes.body.chats as unknown[]).length).toBe(1);

    const sentText = await mounted.call("POST", "/api/signal/account/send", {
      body: { chat: peerWireChat, text: "Almost there" },
    });
    expect(sentText.status).toBe(200);
    expect((sentText.body.message as Record<string, unknown>).text).toBe("Almost there");
    const lastSendCall = bridge.calls.find((entry) => entry.method === "POST" && entry.path === "/send");
    expect(lastSendCall?.body).toEqual({
      chatId: "550e8400-e29b-41d4-a716-446655440000",
      text: "Almost there",
    });

    const uploadBin = await mounted.call("POST", "/api/signal/account/attachments", {
      body: {
        mime: "application/octet-stream",
        base64: Buffer.from("binary-archive-bytes").toString("base64"),
        fileName: "logs.bin",
      },
    });
    expect(uploadBin.status).toBe(200);
    const stagedId = String(uploadBin.body.id);
    expect(stagedId).toMatch(/^staged_/);

    const sentMedia = await mounted.call("POST", "/api/signal/account/send", {
      body: { chat: peerWireChat, text: "", attachmentIds: [stagedId] },
    });
    expect(sentMedia.status).toBe(200);
    const mediaCall = bridge.calls.find((entry) => entry.method === "POST" && entry.path === "/send-media");
    expect(mediaCall?.body).toMatchObject({
      chatId: "550e8400-e29b-41d4-a716-446655440000",
      text: "",
      attachments: [
        {
          contentType: "application/octet-stream",
          fileName: "logs.bin",
          dataBase64: Buffer.from("binary-archive-bytes").toString("base64"),
        },
      ],
    });

    const downloaded = await mounted.call("GET", "/api/signal/account/attachments/{id}", {
      params: { id: "att_photo_1" },
    });
    expect(downloaded.status).toBe(200);
    expect(downloaded.body).toMatchObject({
      id: "att_photo_1",
      mime: "image/jpeg",
      fileName: "sunset.jpg",
      base64: Buffer.from([1, 2, 3, 4]).toString("base64"),
    });

    const signedOut = await mounted.call("POST", "/api/signal/account/sign-out", { body: {} });
    expect(signedOut.status).toBe(200);
    expect((signedOut.body.auth as { stage: string }).stage).toBe("SignedOut");
    expect(bridge.calls.some((entry) => entry.method === "POST" && entry.path === "/disconnect")).toBe(true);

    expect(bridge.calls.every((entry) => entry.authorization === `Bearer ${bridge.token}`)).toBe(true);
    expect(bridge.calls.every((entry) => entry.origin === undefined)).toBe(true);
  });

  it("adopts an already-linked Android bridge session on cold start without triggering /link/start", async () => {
    const { bridge, mounted } = await startAndMountBridge({
      state: "connected",
      connected: true,
      linking: false,
      aci: "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
      number: "+14155550177",
      deviceId: 3,
      deviceName: "Alpha Existing",
    });

    const status = await mounted.call("GET", "/api/signal/account/status");
    expect(status.status).toBe(200);
    expect(status.body.auth).toMatchObject({ stage: "Authenticated", mode: "LinkedDevice", deviceId: 3 });
    expect(status.body.profile).toMatchObject({
      aci: "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
      phone: "+14155550177",
      deviceName: "Alpha Existing",
    });
    expect(bridge.calls.some((entry) => entry.path === "/link/start")).toBe(false);
  });

  it("falls back cleanly to default signalAccountModule when bridge env vars are absent", async () => {
    const mounted = await mountWrappedSignal({});
    cleanups.push(() => mounted.cleanup());

    const status = await mounted.call("GET", "/api/signal/account/status");
    expect(status.status).toBe(200);
    expect(status.body.configured).toBe(true);
    expect((status.body.auth as { stage: string }).stage).toBe("SignedOut");
  });
});
