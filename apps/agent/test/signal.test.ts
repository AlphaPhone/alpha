// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { createCipheriv, createHash, createHmac, randomBytes } from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import type { AddressInfo } from "node:net";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import {
  AndroidLoopbackSignalBackend,
  LibsignalNodeBackend,
  SIGNAL_ACCOUNT_ROUTE_ROOT,
  SIGNAL_DEFAULT_DEVICE_NAME,
  SIGNAL_LIST_CHATS_ACTION,
  SIGNAL_MAX_MESSAGE_CHARS,
  SIGNAL_MAX_READ_LIMIT,
  SIGNAL_PLUGIN_NAME,
  SIGNAL_PROVIDER_NAME,
  SIGNAL_READ_MESSAGES_ACTION,
  SIGNAL_SEARCH_MESSAGES_ACTION,
  SIGNAL_SEND_MESSAGE_ACTION,
  SignalCoordinator,
  SignalEncryptedStore,
  SignalError,
  createSignalPlugin,
  decodeProvisionEnvelope,
  decodeProvisionMessage,
  decodeSignalContent,
  decodeSignalEnvelope,
  encodeProvisionEnvelope,
  encodeProvisionMessage,
  encodeSignalEnvelope,
  encodeSignalTextContent,
  padSignalPlaintext,
  selectSignalBackend,
  signalActions,
  signalProvider,
  signalRoutes,
  unpadSignalPlaintext,
  type AndroidLoopbackSignalConfig,
  type DecodedProvisionEnvelope,
  type DecodedProvisionMessage,
  type DecodedSignalContent,
  type DecodedSignalEnvelope,
  type LibsignalModule,
  type LibsignalNodeBackendOptions,
  type SignalAttachment,
  type SignalAttachmentData,
  type SignalBackend,
  type SignalChat,
  type SignalCoordinatorOptions,
  type SignalDisconnectResult,
  type SignalLinkStartResult,
  type SignalMessage,
  type SignalOutboundAttachment,
  type SignalProposalDecision,
  type SignalSearchResult,
  type SignalSendProposal,
  type SignalSendResult,
  type SignalStatus,
} from "../src/plugins/signal/index.ts";
import type { AgentAction, AgentRoute, AgentRuntimeLike, NotificationServiceLike } from "../src/plugins/types.ts";

const tempDirs: string[] = [];

function makeTempDir(): string {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-signal-test-"));
  tempDirs.push(dir);
  return dir;
}

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir !== undefined) fs.rmSync(dir, { recursive: true, force: true });
  }
});

const emptyRuntime = {} as unknown as AgentRuntimeLike;
const emptyMessage = (text: string) => ({ content: { text } }) as unknown as Parameters<AgentAction["handler"]>[1];
const emptyState = {} as unknown as NonNullable<Parameters<AgentAction["handler"]>[2]>;

async function callRoute(
  routes: readonly AgentRoute[],
  method: string,
  routePath: string,
  options: { readonly query?: Record<string, string>; readonly body?: unknown } = {},
) {
  const route = routes.find((entry) => entry.method === method && entry.path === routePath);
  if (route === undefined) throw new Error(`Missing route ${method} ${routePath}`);
  const result = await route.handler({
    parameters: new Map(),
    query: new Map(Object.entries(options.query ?? {})),
    headers: new Map(),
    body: options.body,
    signal: new AbortController().signal,
  });
  return result as { readonly status: number; readonly body: Record<string, unknown> };
}

function makeFakeBridgeServer(expectedToken: string) {
  let linked = true;
  const recorded: Array<{ readonly method: string; readonly url: string; readonly host: string | undefined; readonly auth: string | undefined; readonly origin: string | undefined }> = [];
  const chats: SignalChat[] = [
    {
      id: "aci:alice-111",
      type: "direct",
      title: "Alice Rivera",
      number: "+14155550101",
      aci: "11111111-1111-4111-8111-111111111111",
      lastMessage: "Are we still on for lunch?",
      lastMessageAt: 1_765_000_200_000,
      unreadCount: 2,
    },
    {
      id: "group:alpha-core",
      type: "group",
      title: "Alpha Core",
      number: null,
      aci: null,
      lastMessage: "Build is green",
      lastMessageAt: 1_765_000_100_000,
      unreadCount: 1,
    },
  ];
  const attachmentsById: Record<string, { readonly attachment: SignalAttachment; readonly dataBase64: string }> = {};
  const messagesByChat: Record<string, SignalMessage[]> = {
    "aci:alice-111": [
      {
        id: "msg-1",
        chatId: "aci:alice-111",
        senderId: "11111111-1111-4111-8111-111111111111",
        senderName: "Alice Rivera",
        direction: "inbound",
        text: "Hey, free at noon?",
        timestamp: 1_765_000_150_000,
        read: false,
      },
      {
        id: "msg-2",
        chatId: "aci:alice-111",
        senderId: "11111111-1111-4111-8111-111111111111",
        senderName: "Alice Rivera",
        direction: "inbound",
        text: "Are we still on for lunch?",
        timestamp: 1_765_000_200_000,
        read: false,
      },
    ],
  };

  const server = http.createServer((req, res) => {
    const method = req.method ?? "GET";
    const reqUrl = req.url ?? "/";
    recorded.push({
      method,
      url: reqUrl,
      host: req.headers.host,
      auth: req.headers.authorization,
      origin: req.headers.origin,
    });
    const sendJson = (status: number, body: Record<string, unknown>) => {
      res.writeHead(status, { "Content-Type": "application/json" });
      res.end(JSON.stringify(body));
    };
    if (req.headers.origin !== undefined) {
      sendJson(403, { ok: false, code: "ORIGIN_FORBIDDEN", error: "Origin header is forbidden." });
      return;
    }
    if (req.headers.authorization !== `Bearer ${expectedToken}`) {
      sendJson(401, { ok: false, code: "UNAUTHORIZED", error: "Missing or invalid bearer token." });
      return;
    }
    const chunks: Buffer[] = [];
    req.on("data", (chunk: Buffer) => chunks.push(chunk));
    req.on("end", () => {
      const parsedBody = chunks.length === 0 ? {} : (JSON.parse(Buffer.concat(chunks).toString("utf8")) as Record<string, unknown>);
      const parsedUrl = new URL(reqUrl, "http://127.0.0.1");
      if (method === "GET" && parsedUrl.pathname === "/status") {
        sendJson(200, {
          ok: true,
          state: linked ? "connected" : "disconnected",
          connected: linked,
          linking: false,
          aci: linked ? "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa" : null,
          pni: linked ? "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb" : null,
          number: linked ? "+14155550199" : null,
          deviceId: linked ? 2 : null,
          deviceName: linked ? "Alpha Phone" : null,
          provisioningUri: null,
          chatCount: linked ? chats.length : 0,
          unreadCount: linked ? 3 : 0,
          websocketConnected: linked,
          lastSyncAt: linked ? 1_765_000_250_000 : null,
          error: null,
        });
        return;
      }
      if (method === "POST" && parsedUrl.pathname === "/link/start") {
        const deviceName = typeof parsedBody.deviceName === "string" ? parsedBody.deviceName : SIGNAL_DEFAULT_DEVICE_NAME;
        sendJson(200, {
          ok: true,
          state: "linking",
          provisioningUuid: "prov-uuid-123",
          provisioningUri: "sgnl://linkdevice?uuid=prov-uuid-123&pub_key=AQIDBA==",
          deviceName,
          expiresAt: 1_765_001_000_000,
        });
        return;
      }
      if (method === "POST" && parsedUrl.pathname === "/disconnect") {
        linked = false;
        sendJson(200, { ok: true, state: "disconnected", wiped: parsedBody.wipe !== false });
        return;
      }
      if (!linked) {
        sendJson(409, { ok: false, code: "NOT_LINKED", error: "Signal device is not linked." });
        return;
      }
      if (method === "GET" && parsedUrl.pathname === "/chats") {
        sendJson(200, { ok: true, chats });
        return;
      }
      if (method === "GET" && parsedUrl.pathname.startsWith("/chats/") && parsedUrl.pathname.endsWith("/messages")) {
        const encodedId = parsedUrl.pathname.slice("/chats/".length, -"/messages".length);
        const chatId = decodeURIComponent(encodedId);
        const beforeRaw = parsedUrl.searchParams.get("before");
        const before = beforeRaw === null ? undefined : Number(beforeRaw);
        const all = messagesByChat[chatId] ?? [];
        const filtered = before === undefined ? all : all.filter((entry) => entry.timestamp < before);
        sendJson(200, { ok: true, chatId, messages: filtered });
        return;
      }
      if (method === "GET" && parsedUrl.pathname === "/search") {
        const q = (parsedUrl.searchParams.get("q") ?? "").toLowerCase();
        if (q === "__drop_mid_response__") {
          res.writeHead(200, { "Content-Type": "application/json" });
          res.write('{"ok":true,"results":[');
          req.socket.destroy();
          return;
        }
        const results: SignalSearchResult[] = [];
        for (const [chatId, list] of Object.entries(messagesByChat)) {
          const title = chats.find((c) => c.id === chatId)?.title ?? chatId;
          for (const msg of list) {
            if (msg.text.toLowerCase().includes(q)) {
              results.push({
                chatId,
                chatTitle: title,
                messageId: msg.id,
                senderId: msg.senderId,
                senderName: msg.senderName,
                text: msg.text,
                timestamp: msg.timestamp,
              });
            }
          }
        }
        sendJson(200, { ok: true, query: q, results });
        return;
      }
      if (method === "POST" && parsedUrl.pathname === "/send") {
        const chatId = typeof parsedBody.chatId === "string" ? parsedBody.chatId : "";
        const text = typeof parsedBody.text === "string" ? parsedBody.text : "";
        const message: SignalMessage = {
          id: `sent-${Date.now()}`,
          chatId,
          senderId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
          senderName: "Alpha Phone",
          direction: "outbound",
          text,
          timestamp: 1_765_000_300_000,
          read: true,
        };
        messagesByChat[chatId] = [...(messagesByChat[chatId] ?? []), message];
        sendJson(200, { ok: true, sent: true, message });
        return;
      }
      if (method === "POST" && parsedUrl.pathname === "/send-media") {
        const chatId = typeof parsedBody.chatId === "string" ? parsedBody.chatId : "";
        const text = typeof parsedBody.text === "string" ? parsedBody.text : "";
        const rawList = Array.isArray(parsedBody.attachments) ? parsedBody.attachments : [];
        const savedAtts: SignalAttachment[] = [];
        for (let idx = 0; idx < rawList.length; idx += 1) {
          const entry = rawList[idx] as Record<string, unknown>;
          const id = `att_mock_${idx + 1}`;
          const dataBase64 = typeof entry.dataBase64 === "string" ? entry.dataBase64 : "";
          const rawBytes = Buffer.from(dataBase64, "base64");
          const att: SignalAttachment = {
            id,
            contentType: typeof entry.contentType === "string" ? entry.contentType : "application/octet-stream",
            fileName: typeof entry.fileName === "string" ? entry.fileName : null,
            size: rawBytes.length,
            width: typeof entry.width === "number" ? entry.width : 0,
            height: typeof entry.height === "number" ? entry.height : 0,
            caption: typeof entry.caption === "string" ? entry.caption : null,
            cdnNumber: 3,
            cached: true,
          };
          attachmentsById[id] = { attachment: att, dataBase64 };
          savedAtts.push(att);
        }
        const message: SignalMessage = {
          id: `sent-media-${Date.now()}`,
          chatId,
          senderId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
          senderName: "Alpha Phone",
          direction: "outbound",
          text,
          timestamp: 1_765_000_350_000,
          read: true,
          attachments: savedAtts,
        };
        messagesByChat[chatId] = [...(messagesByChat[chatId] ?? []), message];
        sendJson(200, { ok: true, sent: true, message });
        return;
      }
      if (method === "GET" && parsedUrl.pathname.startsWith("/attachments/")) {
        const attId = decodeURIComponent(parsedUrl.pathname.slice("/attachments/".length));
        const found = attachmentsById[attId];
        if (found === undefined) {
          sendJson(404, { ok: false, code: "ATTACHMENT_NOT_FOUND", error: "Attachment not found." });
          return;
        }
        sendJson(200, { ok: true, attachment: found.attachment, dataBase64: found.dataBase64 });
        return;
      }
      sendJson(404, { ok: false, code: "NOT_FOUND", error: "Unknown bridge endpoint." });
    });
  });

  return {
    server,
    recorded,
    start: () => new Promise<number>((resolve) => {
      server.listen(0, "127.0.0.1", () => {
        resolve((server.address() as AddressInfo).port);
      });
    }),
    stop: () => new Promise<void>((resolve) => server.close(() => resolve())),
  };
}

function encryptTestProvisionEnvelope(sharedKeyBytes: Uint8Array, provisionMessage: Uint8Array): Uint8Array {
  const derived = Buffer.concat([
    createHash("sha256").update(sharedKeyBytes).update("aes").digest(),
    createHash("sha256").update(sharedKeyBytes).update("mac").digest(),
  ]);
  const aesKey = derived.subarray(0, 32);
  const macKey = derived.subarray(32, 64);
  const iv = Buffer.alloc(16, 0x22);
  const cipher = createCipheriv("aes-256-cbc", aesKey, iv);
  const ciphertext = Buffer.concat([cipher.update(provisionMessage), cipher.final()]);
  const versionAndBody = Buffer.concat([Buffer.from([0x01]), iv, ciphertext]);
  const mac = createHmac("sha256", macKey).update(versionAndBody).digest();
  return encodeProvisionEnvelope({
    publicKey: Uint8Array.from([5, 9, 8, 7, 6, 5, 4, 3]),
    body: Buffer.concat([versionAndBody, mac]),
  });
}

function makeFakeLibsignalHarness() {
  let provisioningListener: {
    onReceivedAddress: (address: string, ack: { send(code: number): void }) => void;
    onReceivedEnvelope: (envelope: Uint8Array, ack: { send(code: number): void }) => void;
    onConnectionInterrupted: (cause: unknown) => void;
  } | undefined;
  let chatListener: {
    onIncomingMessage: (envelope: Uint8Array, timestamp: number, ack: { send(code: number): void }) => void;
    onQueueEmpty: () => void;
    onConnectionInterrupted: (cause: unknown) => void;
  } | undefined;
  const sentPayloads: Array<{ readonly destination: unknown; readonly timestamp: number; readonly count: number }> = [];
  const ackedStatuses: number[] = [];
  const linkBodies: Array<Record<string, unknown>> = [];
  const getPreKeysRequests: Array<{ readonly target: unknown; readonly device: unknown }> = [];
  const sharedSecret = Uint8Array.from([7, 7, 7, 7, 7, 7, 7, 7]);
  let preKeysFetched = 0;

  const makePriv = (buf: Uint8Array) => ({
    serialize: () => Uint8Array.from(buf),
    getPublicKey: () => ({ serialize: () => Uint8Array.from([5, ...buf.slice(0, 7)]) }),
    sign: (msg: Uint8Array) => Uint8Array.from([0xaa, ...msg.slice(0, 3)]),
    agree: () => sharedSecret,
  });

  const mod: LibsignalModule = {
    PublicKey: { deserialize: (buf) => ({ serialize: () => Uint8Array.from(buf) }) },
    PrivateKey: {
      generate: () => makePriv(Uint8Array.from([1, 2, 3, 4, 5, 6, 7, 8])),
      deserialize: (buf) => makePriv(buf),
    },
    KEMKeyPair: {
      generate: () => ({ getPublicKey: () => ({ serialize: () => Uint8Array.from([8, 1, 2, 3, 4]) }) }),
    },
    IdentityKeyPair: class {
      readonly publicKey: { serialize(): Uint8Array };
      readonly privateKey: { serialize(): Uint8Array; getPublicKey(): { serialize(): Uint8Array }; sign(msg: Uint8Array): Uint8Array; agree(other: { serialize(): Uint8Array }): Uint8Array };
      constructor(
        pub: { serialize(): Uint8Array },
        priv: { serialize(): Uint8Array; getPublicKey(): { serialize(): Uint8Array }; sign(msg: Uint8Array): Uint8Array; agree(other: { serialize(): Uint8Array }): Uint8Array },
      ) {
        this.publicKey = pub;
        this.privateKey = priv;
      }
      serialize() {
        return Uint8Array.from([...this.publicKey.serialize(), ...this.privateKey.serialize()]);
      }
      static deserialize(buf: Uint8Array) {
        const half = Math.floor(buf.length / 2);
        const pub = { serialize: () => buf.slice(0, half) };
        const priv = makePriv(buf.slice(half));
        return new this(pub, priv);
      }
    },
    ProtocolAddress: {
      new: (name, deviceId) => ({ name: () => name, deviceId: () => deviceId }),
    },
    Aci: { parseFromServiceIdString: (value) => ({ aci: value }) },
    SessionRecord: {
      deserialize: (buf) => ({ serialize: () => Uint8Array.from(buf), remoteRegistrationId: () => 4242, hasCurrentState: () => true }),
    },
    PreKeyRecord: { deserialize: (buf) => ({ serialize: () => Uint8Array.from(buf) }) },
    SignedPreKeyRecord: {
      new: (id) => ({ serialize: () => Uint8Array.from([0x51, id]) }),
      deserialize: (buf) => ({ serialize: () => Uint8Array.from(buf) }),
    },
    KyberPreKeyRecord: {
      new: (id) => ({ serialize: () => Uint8Array.from([0x52, id]) }),
      deserialize: (buf) => ({ serialize: () => Uint8Array.from(buf) }),
    },
    SignalMessage: { deserialize: (buf) => buf },
    PreKeySignalMessage: { deserialize: (buf) => buf },
    IdentityChange: { NewOrUnchanged: 0, ReplacedExisting: 1 },
    Net: {
      Environment: { Staging: 0, Production: 1 },
      Net: class {
        connectUnauthenticatedChat() {
          return Promise.resolve({
            fetch: (req: { readonly verb: string; readonly path: string; readonly body?: Uint8Array }) => {
              if (req.verb === "PUT" && req.path === "/v1/devices/link") {
                if (req.body !== undefined) {
                  linkBodies.push(JSON.parse(Buffer.from(req.body).toString("utf8")) as Record<string, unknown>);
                }
                return Promise.resolve({
                  status: 200,
                  body: Buffer.from(JSON.stringify({ deviceId: 3 }), "utf8"),
                });
              }
              return Promise.resolve({ status: 404, body: new Uint8Array() });
            },
            disconnect: () => Promise.resolve(),
          });
        }
        connectProvisioning(listener: NonNullable<typeof provisioningListener>) {
          provisioningListener = listener;
          void Promise.resolve().then(() => {
            listener.onReceivedAddress("prov-addr-777", { send: (code) => { ackedStatuses.push(code); } });
          });
          return Promise.resolve({ disconnect: () => Promise.resolve() });
        }
        connectAuthenticatedChat(_u: string, _p: string, _s: boolean, listener: NonNullable<typeof chatListener>) {
          chatListener = listener;
          void Promise.resolve().then(() => listener.onQueueEmpty());
          return Promise.resolve({
            disconnect: () => Promise.resolve(),
            getPreKeys: (request: { readonly target: unknown; readonly device: "all" | { readonly deviceId: number } }) => {
              preKeysFetched += 1;
              getPreKeysRequests.push(request);
              return Promise.resolve({
                identityKey: { serialize: () => Uint8Array.from([5, 9, 9, 9]) },
                preKeyBundles: [
                  { deviceId: () => 1, registrationId: () => 4242 },
                  { deviceId: () => 2, registrationId: () => 4243 },
                ],
              });
            },
            sendMessage: (req: { readonly destination: unknown; readonly timestamp: number; readonly contents: ReadonlyArray<unknown> }) => {
              sentPayloads.push({ destination: req.destination, timestamp: req.timestamp, count: req.contents.length });
              return Promise.resolve();
            },
          });
        }
      },
    },
    hkdf: (_len, keyMaterial) => Buffer.concat([
      createHash("sha256").update(keyMaterial).update("aes").digest(),
      createHash("sha256").update(keyMaterial).update("mac").digest(),
    ]),
    processPreKeyBundle: async (_bundle, address, _local, sessionStore, identityStore) => {
      const store = sessionStore as { saveSession: (addr: unknown, rec: { serialize(): Uint8Array }) => Promise<void> };
      const idStore = identityStore as { recordReceivedIdentity: (addr: unknown, key: unknown) => Promise<void> };
      await idStore.recordReceivedIdentity(address, { serialize: () => Uint8Array.from([5, 9, 9, 9]) });
      await store.saveSession(address, { serialize: () => Uint8Array.from([7, 8, 9]) });
    },
    signalEncrypt: (message) => Promise.resolve(message),
    signalDecrypt: (message) => Promise.resolve(message as Uint8Array),
    signalDecryptPreKey: (message) => Promise.resolve(message as Uint8Array),
    sealedSenderDecryptMessage: (message) => Promise.resolve({
      senderUuid: () => "22222222-2222-4222-8222-222222222222",
      message: () => message,
    }),
  };

  return {
    mod,
    sharedSecret,
    sentPayloads,
    ackedStatuses,
    linkBodies,
    getPreKeysRequests,
    getPreKeysFetched: () => preKeysFetched,
    deliverProvision: (envelope: Uint8Array) => {
      provisioningListener?.onReceivedEnvelope(envelope, { send: (code) => { ackedStatuses.push(code); } });
    },
    deliverIncoming: (envelope: Uint8Array, timestamp: number) => {
      chatListener?.onIncomingMessage(envelope, timestamp, { send: (code) => { ackedStatuses.push(code); } });
    },
  };
}

describe("Signal resident agent plugin", () => {
  it("talks to AlphaSignalBridge over authenticated 127.0.0.1 loopback without Origin and enforces loopback URL security", async () => {
    const token = "a".repeat(64);
    const bridge = makeFakeBridgeServer(token);
    const port = await bridge.start();
    try {
      const config: AndroidLoopbackSignalConfig = {
        baseUrl: `http://127.0.0.1:${port}`,
        token,
      };
      const backend = new AndroidLoopbackSignalBackend(config);
      expect(backend.kind).toBe("android-loopback");

      const status: SignalStatus = await backend.getStatus();
      expect(status).toMatchObject({
        state: "connected",
        connected: true,
        number: "+14155550199",
        deviceId: 2,
        chatCount: 2,
        unreadCount: 3,
        websocketConnected: true,
      });

      const link: SignalLinkStartResult = await backend.startLink({ deviceName: "Alpha Pixel" });
      expect(link.provisioningUri).toContain("sgnl://linkdevice?uuid=prov-uuid-123");
      expect(link.deviceName).toBe("Alpha Pixel");

      const chats = await backend.listChats({ limit: 10 });
      expect(chats).toHaveLength(2);
      expect(chats[0]?.id).toBe("aci:alice-111");

      const history = await backend.getMessages("aci:alice-111", { limit: 10, before: 1_765_000_190_000 });
      expect(history.map((m) => m.id)).toEqual(["msg-1"]);

      const plusHistory = await backend.getMessages("+14155550101", { limit: 5 });
      expect(plusHistory).toEqual([]);
      expect(bridge.recorded.at(-1)?.url).toContain("/chats/%2B14155550101/messages?");

      const hits = await backend.searchMessages("lunch", { limit: 5 });
      expect(hits).toHaveLength(1);
      expect(hits[0]?.messageId).toBe("msg-2");

      await expect(backend.searchMessages("__drop_mid_response__", { limit: 5 })).rejects.toMatchObject({
        status: 502,
        code: "BRIDGE_UNREACHABLE",
      });

      const sent: SignalSendResult = await backend.sendMessage("aci:alice-111", "See you at 12!");
      expect(sent.sent).toBe(true);
      expect(sent.message.direction).toBe("outbound");
      expect(sent.message.text).toBe("See you at 12!");

      const sampleAttachmentPayload = Buffer.from("encrypted-photo-sample-bytes", "utf8").toString("base64");
      const outboundAtt: SignalOutboundAttachment = {
        contentType: "image/png",
        fileName: "photo.png",
        dataBase64: sampleAttachmentPayload,
        width: 640,
        height: 480,
      };
      const sentMedia = await backend.sendMediaMessage("aci:alice-111", "Photo check", [outboundAtt]);
      expect(sentMedia.sent).toBe(true);
      expect(sentMedia.message.attachments).toHaveLength(1);
      const savedAttId = sentMedia.message.attachments?.[0]?.id ?? "";
      expect(savedAttId).toBe("att_mock_1");

      const fetchedMedia: SignalAttachmentData = await backend.getAttachment(savedAttId);
      expect(fetchedMedia.attachment.fileName).toBe("photo.png");
      expect(fetchedMedia.dataBase64).toBe(sampleAttachmentPayload);

      const mediaCoord = new SignalCoordinator({ backend });
      const mediaRoutes = signalRoutes(mediaCoord);
      const routeSent = await callRoute(mediaRoutes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/send-media`, {
        body: { chat: "aci:alice-111", text: "", attachments: [outboundAtt] },
      });
      expect(routeSent.status).toBe(200);
      const routeFetched = await callRoute(mediaRoutes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/media`, {
        query: { id: savedAttId },
      });
      expect(routeFetched.status).toBe(200);
      expect(routeFetched.body.dataBase64).toBe(sampleAttachmentPayload);
      const badIdFetch = await callRoute(mediaRoutes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/media`, {
        query: { id: "../bad" },
      });
      expect(badIdFetch.status).toBe(400);

      for (const req of bridge.recorded) {
        expect(req.host).toBe(`127.0.0.1:${port}`);
        expect(req.auth).toBe(`Bearer ${token}`);
        expect(req.origin).toBeUndefined();
      }

      const wrongTokenBackend = new AndroidLoopbackSignalBackend({ baseUrl: `http://127.0.0.1:${port}`, token: "b".repeat(64) });
      await expect(wrongTokenBackend.getStatus()).rejects.toMatchObject({ status: 401, code: "UNAUTHORIZED" });

      const disconnected: SignalDisconnectResult = await backend.disconnect({ wipe: true });
      expect(disconnected).toEqual({ state: "disconnected", wiped: true });
      await expect(backend.listChats()).rejects.toMatchObject({ status: 409, code: "NOT_LINKED" });
      await backend.dispose();
    } finally {
      await bridge.stop();
    }

    expect(() => new AndroidLoopbackSignalBackend({ baseUrl: "http://example.com:8080", token })).toThrow(SignalError);
    expect(() => new AndroidLoopbackSignalBackend({ baseUrl: "https://127.0.0.1:8080", token })).toThrow(SignalError);
    expect(() => new AndroidLoopbackSignalBackend({ baseUrl: "http://127.0.0.1:8080", token: "short" })).toThrow(SignalError);
  });

  it("round-trips Signal ProvisionMessage, Envelope, and padded Content protobufs cleanly", () => {
    const provisionInput: DecodedProvisionMessage = {
      aciIdentityKeyPublic: Uint8Array.from([5, 11, 22, 33]),
      aciIdentityKeyPrivate: Uint8Array.from([44, 55, 66, 77]),
      pniIdentityKeyPublic: Uint8Array.from([5, 88, 99]),
      pniIdentityKeyPrivate: Uint8Array.from([12, 34, 56]),
      number: "+14155550123",
      aci: "11111111-2222-4333-8444-555555555555",
      pni: "66666666-7777-4888-8999-aaaaaaaaaaaa",
      provisioningCode: "code-xyz",
      userAgent: "Signal-Android",
    };
    const envProto: DecodedProvisionEnvelope = {
      publicKey: Uint8Array.from([5, 1, 2, 3]),
      body: Uint8Array.from([1, 2, 3, 4]),
    };
    const decodedProvEnv = decodeProvisionEnvelope(encodeProvisionEnvelope(envProto));
    expect([...decodedProvEnv.publicKey]).toEqual([5, 1, 2, 3]);
    expect([...decodedProvEnv.body]).toEqual([1, 2, 3, 4]);

    const decodedProvision = decodeProvisionMessage(encodeProvisionMessage(provisionInput));
    expect(decodedProvision.aci).toBe(provisionInput.aci);
    expect(decodedProvision.pni).toBe(provisionInput.pni);
    expect(decodedProvision.number).toBe(provisionInput.number);
    expect(decodedProvision.provisioningCode).toBe("code-xyz");
    expect([...decodedProvision.aciIdentityKeyPublic]).toEqual([5, 11, 22, 33]);

    for (const boundaryLen of [0, 158, 159, 160, 319]) {
      const sample = new Uint8Array(boundaryLen).fill(0x41);
      const bucketed = padSignalPlaintext(sample);
      expect((bucketed.length + 1) % 160).toBe(0);
      expect(bucketed.length).toBeGreaterThan(boundaryLen);
      expect(unpadSignalPlaintext(bucketed).length).toBe(boundaryLen);
    }

    const rawBytes = new TextEncoder().encode("hello encrypted world");
    const padded = padSignalPlaintext(rawBytes);
    expect((padded.length + 1) % 160).toBe(0);
    expect(new TextDecoder().decode(unpadSignalPlaintext(padded))).toBe("hello encrypted world");

    const encodedContent = encodeSignalTextContent("Meet at 5pm", 1_765_000_500_000);
    const decodedContent: DecodedSignalContent = decodeSignalContent(encodedContent);
    expect(decodedContent.dataMessage).toEqual({ body: "Meet at 5pm", timestamp: 1_765_000_500_000 });

    const envelopeInput: DecodedSignalEnvelope = {
      type: 1,
      sourceServiceId: "11111111-1111-4111-8111-111111111111",
      sourceDevice: 1,
      timestamp: 1_765_000_500_000,
      content: encodedContent,
      serverGuid: "guid-99",
    };
    const decodedEnvelope = decodeSignalEnvelope(encodeSignalEnvelope(envelopeInput));
    expect(decodedEnvelope.type).toBe(1);
    expect(decodedEnvelope.sourceServiceId).toBe("11111111-1111-4111-8111-111111111111");
    expect(decodedEnvelope.serverGuid).toBe("guid-99");
  });

  it("runs desktop LibsignalNodeBackend lifecycle with encrypted AES-256-GCM store and blocks N-API loading on Android", async () => {
    const androidGuarded = new LibsignalNodeBackend({ platform: "android" });
    await expect(androidGuarded.startLink()).rejects.toMatchObject({ status: 503, code: "SIGNAL_ANDROID_USE_BRIDGE" });

    const dir = makeTempDir();
    const storageKey = randomBytes(32);
    const harness = makeFakeLibsignalHarness();
    let clock = 1_765_000_000_000;
    const options: LibsignalNodeBackendOptions = {
      stateDirectory: dir,
      storageKey,
      environment: "production",
      platform: "darwin",
      now: () => clock,
      loadLibsignal: () => Promise.resolve(harness.mod),
    };
    const backend = new LibsignalNodeBackend(options);
    expect((await backend.getStatus()).connected).toBe(false);

    const started = await backend.startLink({ deviceName: "Alpha Mac" });
    expect(started.state).toBe("linking");
    expect(started.provisioningUri).toContain("sgnl://linkdevice?uuid=prov-addr-777&pub_key=");

    const provisionBytes = encodeProvisionMessage({
      aciIdentityKeyPublic: Uint8Array.from([5, 1, 2, 3]),
      aciIdentityKeyPrivate: Uint8Array.from([9, 8, 7, 6]),
      pniIdentityKeyPublic: Uint8Array.from([5, 4, 3, 2]),
      pniIdentityKeyPrivate: Uint8Array.from([6, 7, 8, 9]),
      number: "+14155550188",
      aci: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      pni: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
      provisioningCode: "link-code-1",
    });
    harness.deliverProvision(encryptTestProvisionEnvelope(harness.sharedSecret, provisionBytes));
    for (let i = 0; i < 12; i += 1) await Promise.resolve();

    const linkedStatus = await backend.getStatus();
    expect(linkedStatus).toMatchObject({
      state: "connected",
      connected: true,
      aci: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      number: "+14155550188",
      deviceId: 3,
      deviceName: "Alpha Mac",
      websocketConnected: true,
    });
    expect(harness.linkBodies).toHaveLength(1);
    expect(harness.linkBodies[0]).toMatchObject({
      verificationCode: "link-code-1",
      aciSignedPreKey: { keyId: 1 },
      aciPqLastResortPreKey: { keyId: 1 },
      pniSignedPreKey: { keyId: 2 },
      pniPqLastResortPreKey: { keyId: 2 },
    });

    const storeFile = path.join(dir, "signal", "store.enc.json");
    expect(fs.existsSync(storeFile)).toBe(true);
    expect(fs.readFileSync(storeFile, "utf8")).not.toContain("+14155550188");

    clock += 5_000;
    const incomingContent = encodeSignalTextContent("Encrypted ping from Alice", clock);
    const incomingEnvelope = encodeSignalEnvelope({
      type: 3,
      sourceServiceId: "11111111-1111-4111-8111-111111111111",
      sourceDevice: 1,
      timestamp: clock,
      content: incomingContent,
      serverGuid: "in-1",
    });
    harness.deliverIncoming(incomingEnvelope, clock);
    for (let i = 0; i < 8; i += 1) await Promise.resolve();

    clock += 2_000;
    const sealedContent = encodeSignalTextContent("Sealed sender ping from Bob", clock);
    const sealedEnvelope = encodeSignalEnvelope({
      type: 6,
      sourceDevice: 1,
      timestamp: clock,
      content: sealedContent,
      serverGuid: "sealed-1",
    });
    harness.deliverIncoming(sealedEnvelope, clock);
    for (let i = 0; i < 8; i += 1) await Promise.resolve();

    const chats = await backend.listChats();
    expect(chats).toHaveLength(2);
    expect(chats[0]?.lastMessage).toBe("Sealed sender ping from Bob");
    expect(chats[1]?.unreadCount).toBe(1);
    expect(chats[1]?.lastMessage).toBe("Encrypted ping from Alice");

    clock += 5_000;
    const sent = await backend.sendMessage("11111111-1111-4111-8111-111111111111", "Encrypted reply back");
    expect(sent.sent).toBe(true);
    expect(harness.getPreKeysFetched()).toBe(1);
    expect(harness.getPreKeysRequests[0]).toEqual({
      target: { aci: "11111111-1111-4111-8111-111111111111" },
      device: "all",
    });
    expect(harness.sentPayloads).toHaveLength(1);
    expect(harness.sentPayloads[0]?.count).toBe(2);

    const searchHits = await backend.searchMessages("Encrypted");
    expect(searchHits).toHaveLength(2);

    const reloadedStore = new SignalEncryptedStore(dir, storageKey);
    expect(reloadedStore.current().account?.aci).toBe("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    expect(Object.keys(reloadedStore.current().signedPreKeys).sort()).toEqual(["1", "2"]);
    expect(Object.keys(reloadedStore.current().kyberPreKeys).sort()).toEqual(["1", "2"]);

    const parsedEnc = JSON.parse(fs.readFileSync(storeFile, "utf8")) as { iv: string; tag: string; ciphertext: string };
    fs.writeFileSync(storeFile, JSON.stringify({ ...parsedEnc, tag: Buffer.alloc(16, 0).toString("base64") }));
    expect(() => new SignalEncryptedStore(dir, storageKey)).toThrow(SignalError);

    const wiped = await backend.disconnect({ wipe: true });
    expect(wiped).toEqual({ state: "disconnected", wiped: true });
    expect(fs.existsSync(storeFile)).toBe(false);

    const autoKeyDir = makeTempDir();
    const autoStore = new SignalEncryptedStore(autoKeyDir);
    autoStore.save({ ...autoStore.current(), lastSyncAt: 1234 });
    autoStore.clear(true);
    autoStore.save({ ...autoStore.current(), lastSyncAt: 5678 });
    const reloadedAutoStore = new SignalEncryptedStore(autoKeyDir);
    expect(reloadedAutoStore.current().lastSyncAt).toBe(5678);
  });

  it("selects the right backend per host environment and enforces strict approval-gated SIGNAL_SEND_MESSAGE", async () => {
    const token = "c".repeat(64);
    expect(selectSignalBackend({ environment: { ALPHA_SIGNAL_BRIDGE_URL: "http://127.0.0.1:41234", ALPHA_SIGNAL_BRIDGE_TOKEN: token } }).kind)
      .toBe("android-loopback");
    expect(selectSignalBackend({ environment: {}, platform: "darwin" }).kind).toBe("libsignal-node");
    const androidNoBridge = selectSignalBackend({ environment: {}, platform: "android" });
    expect(androidNoBridge.kind).toBe("unavailable");
    await expect(androidNoBridge.listChats()).rejects.toMatchObject({ status: 503, code: "SIGNAL_BRIDGE_UNCONFIGURED" });

    let connected = true;
    const sentCalls: Array<{ readonly chatId: string; readonly text: string }> = [];
    const notifications: unknown[] = [];
    const fakeChats: SignalChat[] = [
      { id: "chat-alice", type: "direct", title: "Alice Rivera", number: "+14155550101", aci: "11111111-1111-4111-8111-111111111111", lastMessage: "Dinner at 7?", lastMessageAt: 1_765_000_200_000, unreadCount: 2 },
      { id: "chat-bob", type: "direct", title: "Bob Chen", number: "+14155550102", aci: "22222222-2222-4222-8222-222222222222", lastMessage: "See you tomorrow", lastMessageAt: 1_765_000_100_000, unreadCount: 0 },
      { id: "chat-alex", type: "direct", title: "Alex Rivera", number: "+14155550103", aci: "33333333-3333-4333-8333-333333333333", lastMessage: null, lastMessageAt: null, unreadCount: 0 },
    ];
    const fakeBackend: SignalBackend = {
      kind: "android-loopback",
      getStatus: () => Promise.resolve({
        state: connected ? "connected" : "disconnected",
        connected,
        linking: false,
        aci: connected ? "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa" : null,
        pni: null,
        number: connected ? "+14155550199" : null,
        deviceId: connected ? 2 : null,
        deviceName: connected ? "Alpha Phone" : null,
        provisioningUri: null,
        chatCount: connected ? fakeChats.length : 0,
        unreadCount: connected ? 2 : 0,
        websocketConnected: connected,
        lastSyncAt: connected ? 1_765_000_250_000 : null,
        error: null,
      }),
      startLink: () => Promise.resolve({
        state: "linking",
        provisioningUuid: "u-1",
        provisioningUri: "sgnl://linkdevice?uuid=u-1&pub_key=AA==",
        deviceName: "Alpha Phone",
        expiresAt: 1_765_001_000_000,
      }),
      listChats: () => Promise.resolve(fakeChats),
      getMessages: (chatId) => Promise.resolve([
        { id: "m-1", chatId, senderId: "11111111-1111-4111-8111-111111111111", senderName: "Alice Rivera", direction: "inbound", text: "Dinner at 7?", timestamp: 1_765_000_200_000, read: false },
      ]),
      searchMessages: (query) => Promise.resolve([
        { chatId: "chat-alice", chatTitle: "Alice Rivera", messageId: "m-1", senderId: "11111111-1111-4111-8111-111111111111", senderName: "Alice Rivera", text: `Matched ${query}`, timestamp: 1_765_000_200_000 },
      ]),
      sendMessage: (chatId, text) => {
        sentCalls.push({ chatId, text });
        return Promise.resolve({
          sent: true,
          message: { id: `sent-${sentCalls.length}`, chatId, senderId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", senderName: "Alpha Phone", direction: "outbound", text, timestamp: 1_765_000_300_000, read: true },
        });
      },
      disconnect: () => {
        connected = false;
        return Promise.resolve({ state: "disconnected", wiped: true });
      },
      dispose: () => Promise.resolve(),
    };

    const notifier: NotificationServiceLike = {
      notify: (input) => {
        notifications.push(input);
        return Promise.resolve();
      },
    };
    const pluginOptions: SignalCoordinatorOptions = { backend: fakeBackend, notifications: notifier, now: () => 1_765_000_260_000 };
    const { plugin, coordinator } = createSignalPlugin(pluginOptions);
    expect(plugin.name).toBe(SIGNAL_PLUGIN_NAME);
    expect(coordinator).toBeInstanceOf(SignalCoordinator);
    expect(SIGNAL_MAX_MESSAGE_CHARS).toBe(4096);
    expect(SIGNAL_MAX_READ_LIMIT).toBe(50);

    const registeredContexts: unknown[] = [];
    await plugin.init?.({}, { contexts: { tryRegister: (ctx: unknown) => registeredContexts.push(ctx) } } as unknown as Parameters<NonNullable<typeof plugin.init>>[1]);
    expect(registeredContexts).toHaveLength(1);

    const actions = signalActions(coordinator);
    const routes = signalRoutes(coordinator);
    const provider = signalProvider(coordinator);
    expect(provider.name).toBe(SIGNAL_PROVIDER_NAME);

    const actionByName = (name: string) => {
      const found = actions.find((entry) => entry.name === name);
      if (found === undefined) throw new Error(`Missing action ${name}`);
      return found;
    };

    const listed = await actionByName(SIGNAL_LIST_CHATS_ACTION).handler(emptyRuntime, emptyMessage("Check Signal"), emptyState, { parameters: { unreadOnly: true, limit: 10 } });
    expect(listed?.success).toBe(true);
    expect(listed?.text).toContain("Alice Rivera");
    expect(listed?.text).not.toContain("Bob Chen");

    const badBounds = await actionByName(SIGNAL_LIST_CHATS_ACTION).handler(emptyRuntime, emptyMessage("Check Signal"), emptyState, { parameters: { limit: 999 } });
    expect(badBounds?.success).toBe(false);

    const read = await actionByName(SIGNAL_READ_MESSAGES_ACTION).handler(emptyRuntime, emptyMessage("Read Alice on Signal"), emptyState, { parameters: { chat: "+1 (415) 555-0101", limit: 5 } });
    expect(read?.success).toBe(true);
    expect(read?.text).toContain("Dinner at 7?");

    const ambiguous = await actionByName(SIGNAL_READ_MESSAGES_ACTION).handler(emptyRuntime, emptyMessage("Read Rivera"), emptyState, { parameters: { chat: "Rivera" } });
    expect(ambiguous?.success).toBe(false);
    expect(ambiguous?.data).toMatchObject({ refusal: "several-chats" });

    const searched = await actionByName(SIGNAL_SEARCH_MESSAGES_ACTION).handler(emptyRuntime, emptyMessage("Search Signal"), emptyState, { parameters: { query: "Dinner", chat: "Alice Rivera" } });
    expect(searched?.success).toBe(true);
    expect(searched?.text).toContain("Matched Dinner");

    const proposed = await actionByName(SIGNAL_SEND_MESSAGE_ACTION).handler(emptyRuntime, emptyMessage("Text Alice on Signal"), emptyState, { parameters: { chat: "Alice Rivera", text: "On my way!" } });
    expect(proposed?.success).toBe(true);
    expect(sentCalls).toHaveLength(0);
    expect(notifications).toHaveLength(1);
    const firstProposal = (proposed?.data as { readonly proposal: SignalSendProposal }).proposal;
    expect(firstProposal).toMatchObject({ id: 1, revision: 1, chatId: "chat-alice", chatTitle: "Alice Rivera", text: "On my way!" });

    const providerResult = await provider.get(emptyRuntime, emptyMessage(""), emptyState);
    expect(providerResult.text).toContain("Pending Signal send proposal #1");
    expect(providerResult.values).toMatchObject({ signalConnected: true, signalUnread: 2, signalHasPendingProposal: true });

    const pendingRoute = await callRoute(routes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals`);
    expect(pendingRoute).toEqual({ status: 200, body: { pending: firstProposal } });

    const staleApprove = await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals/approve`, { body: { id: 1, revision: 99 } });
    expect(staleApprove.status).toBe(409);
    expect(sentCalls).toHaveLength(0);

    const approvedRoute = await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals/approve`, { body: { id: 1, revision: 1 } });
    const decision = approvedRoute.body as unknown as SignalProposalDecision;
    expect(approvedRoute.status).toBe(200);
    expect(decision.outcome).toBe("sent");
    expect(sentCalls).toEqual([{ chatId: "chat-alice", text: "On my way!" }]);

    const doubleApprove = await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals/approve`, { body: { id: 1, revision: 1 } });
    expect(doubleApprove.status).toBe(409);
    expect(sentCalls).toHaveLength(1);

    await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/front`, { body: { chat: "chat-bob" } });
    expect(coordinator.getFrontChat()).toBe("chat-bob");

    const secondProposed = await actionByName(SIGNAL_SEND_MESSAGE_ACTION).handler(emptyRuntime, emptyMessage("Message Bob"), emptyState, { parameters: { chat: "Bob Chen", text: "Running 5 min late" } });
    expect(secondProposed?.success).toBe(true);
    expect(notifications).toHaveLength(1);
    const secondProposal = (secondProposed?.data as { readonly proposal: SignalSendProposal }).proposal;

    const declined = await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals/decline`, { body: { id: secondProposal.id } });
    expect(declined).toEqual({ status: 200, body: { id: secondProposal.id, outcome: "declined" } });
    expect(sentCalls).toHaveLength(1);

    expect((await callRoute(routes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/status`)).status).toBe(200);
    expect((await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/sign-in/qr`, { body: { deviceName: "Alpha" } })).status).toBe(200);
    expect((await callRoute(routes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/chats`, { query: { unreadOnly: "true", limit: "10" } })).status).toBe(200);
    expect((await callRoute(routes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/history`, { query: { chat: "chat-alice", limit: "10" } })).status).toBe(200);
    expect((await callRoute(routes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/search`, { query: { query: "Dinner", limit: "10" } })).status).toBe(200);
    expect((await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/send`, { body: { chat: "chat-bob", text: "Direct UI send" } })).status).toBe(200);
    expect((await callRoute(routes, "GET", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/history`)).status).toBe(400);

    await actionByName(SIGNAL_SEND_MESSAGE_ACTION).handler(emptyRuntime, emptyMessage("Draft before sign-out"), emptyState, { parameters: { chat: "Alice Rivera", text: "Will drop on sign-out" } });
    expect(coordinator.getPendingProposal()).toBeDefined();
    const signedOut = await callRoute(routes, "POST", `${SIGNAL_ACCOUNT_ROUTE_ROOT}/sign-out`, { body: { wipe: true } });
    expect(signedOut).toEqual({ status: 200, body: { state: "disconnected", wiped: true } });
    expect(coordinator.getPendingProposal()).toBeUndefined();

    const blockedAfterSignOut = await actionByName(SIGNAL_LIST_CHATS_ACTION).handler(emptyRuntime, emptyMessage("Check Signal"), emptyState, { parameters: {} });
    expect(blockedAfterSignOut?.success).toBe(false);
    expect(blockedAfterSignOut?.data).toMatchObject({ refusal: "NOT_LINKED" });

    const disconnectedProvider = await provider.get(emptyRuntime, emptyMessage(""), emptyState);
    expect(disconnectedProvider.values).toMatchObject({ signalConnected: false });
    await coordinator.dispose();
  });

  it("auto-selects a sole word-token chat match over incidental substrings and keeps genuine multi-match options crisp", async () => {
    const chats: SignalChat[] = [
      { id: "chat-shaw", title: "Shaw Walters", type: "direct", number: "+14155550199", aci: "44444444-4444-4444-8444-444444444444", unreadCount: 0, lastMessage: null, lastMessageAt: null },
      { id: "chat-bradshaw", title: "Bradshaw", type: "direct", number: "+14155550188", aci: "55555555-5555-4555-8555-555555555555", unreadCount: 0, lastMessage: null, lastMessageAt: null },
    ];
    const backend: SignalBackend = {
      kind: "android-loopback",
      getStatus: () => Promise.resolve({
        state: "connected",
        connected: true,
        linking: false,
        aci: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        pni: null,
        number: "+14155550100",
        deviceId: 2,
        deviceName: "Alpha Phone",
        provisioningUri: null,
        chatCount: chats.length,
        unreadCount: 0,
        websocketConnected: true,
        lastSyncAt: 1_765_000_250_000,
        error: null,
      }),
      startLink: () => Promise.reject(new Error("unused")),
      listChats: () => Promise.resolve(chats),
      getMessages: () => Promise.resolve([]),
      searchMessages: () => Promise.resolve([]),
      sendMessage: () => Promise.reject(new Error("unused")),
      disconnect: () => Promise.resolve({ state: "disconnected", wiped: false }),
      dispose: () => Promise.resolve(),
    };
    const coordinator = new SignalCoordinator({ backend });
    const sole = await coordinator.resolveChat("Shaw");
    expect(sole).toEqual({ kind: "found", chat: chats[0] });

    chats.push({
      id: "chat-shaw-lin",
      title: "Shaw Lin",
      type: "direct",
      number: "+14155550177",
      aci: "66666666-6666-4666-8666-666666666666",
      unreadCount: 0,
      lastMessage: null,
      lastMessageAt: null,
    });
    const multiple = await coordinator.resolveChat("Shaw");
    expect(multiple).toEqual({ kind: "several", titles: ["Shaw Walters", "Shaw Lin"] });

    const partialFallback = await coordinator.resolveChat("Bradsh");
    expect(partialFallback).toEqual({ kind: "found", chat: chats[1] });
    await coordinator.dispose();
  });
});
