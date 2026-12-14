// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/agent/index.md, "Signal's resident account contract reserves its actions and account routes for Alpha's Signal plugin"
import http from "node:http";

interface RecordedBridgeCall {
  readonly method: string;
  readonly path: string;
  readonly authorization: string | undefined;
  readonly origin: string | undefined;
  readonly host: string | undefined;
  readonly body: Record<string, unknown> | undefined;
}

/** The running fake of `AlphaSignalBridge.java`'s loopback HTTP surface, with the calls it received. */
export interface MockBridgeServer {
  readonly url: string;
  readonly token: string;
  readonly calls: RecordedBridgeCall[];
  setState(next: Partial<MockBridgeState>): void;
  pushEvent(event: Record<string, unknown>): number;
  close(): Promise<void>;
}

/** What the fake bridge reports from `/status`, and whether `/disconnect` or `/send-media` fails. */
export interface MockBridgeState {
  state: string;
  connected: boolean;
  linking: boolean;
  aci: string | null;
  pni: string | null;
  number: string | null;
  deviceId: number | null;
  deviceName: string | null;
  provisioningUri: string | null;
  failDisconnect: boolean;
  failSendMedia: boolean;
}

function str(value: unknown, fallback = ""): string {
  return typeof value === "string" ? value : fallback;
}

/** Starts the fake bridge on a loopback port, enforcing its Bearer token and Origin refusal. */
export async function startMockAlphaSignalBridge(initial?: Partial<MockBridgeState>): Promise<MockBridgeServer> {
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
    failDisconnect: false,
    failSendMedia: false,
    ...initial,
  };
  const first = 1_760_000_008_000;
  const second = 1_760_000_010_000;
  const unread = new Map([
    [peerUuid, new Set([first, second])],
    [groupId, new Set([1_760_000_005_000])],
  ]);
  let nextSentIndex = 1;
  let nextEventSeq = 0;
  const events: Record<string, unknown>[] = [];

  const pushEvent = (event: Record<string, unknown>) => {
    events.push({ ...event, seq: ++nextEventSeq });
    return nextEventSeq;
  };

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
          unreadCount: Array.from(unread.values()).reduce((count, ids) => count + ids.size, 0),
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
              unreadCount: unread.get(peerUuid)?.size,
            },
            {
              id: groupId,
              type: "group",
              title: "Launch Crew",
              number: null,
              aci: null,
              lastMessage: "Ready to ship",
              lastMessageAt: 1_760_000_005_000,
              unreadCount: unread.get(groupId)?.size,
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
              id: first,
              messageId: "msg-in-0",
              chatId: peerUuid,
              senderId: peerUuid,
              senderName: "Jordan",
              direction: "inbound",
              text: "Dinner?",
              timestamp: first,
              read: !unread.get(peerUuid)?.has(first),
            },
            {
              id: second,
              messageId: "msg-in-1",
              chatId: peerUuid,
              senderId: peerUuid,
              senderName: "Jordan",
              direction: "inbound",
              text: "See you at 7",
              timestamp: second,
              read: !unread.get(peerUuid)?.has(second),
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
              id: 1_760_000_012_000,
              messageId: "msg-out-2",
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

      if (req.method === "POST" && reqUrl.pathname === "/read") {
        const chatId = str(parsedBody?.chatId);
        const ids = unread.get(chatId);
        const target = parsedBody?.upTo;
        const raw = typeof target === "number" ? String(target) : str(target);
        const prefix = `${chatId}:last:`;
        const cutoff = raw.startsWith(prefix) ? raw.slice(prefix.length) : raw;
        const readUpTo = /^[0-9]+$/.test(cutoff) ? Number(cutoff) : 0;
        if (!ids || !Number.isSafeInteger(readUpTo) || readUpTo <= 0) {
          sendJson(400, { ok: false, code: "INVALID_ARGUMENT", error: "Invalid chat or read cutoff" });
          return;
        }
        const before = ids.size;
        for (const timestamp of ids) if (timestamp <= readUpTo) ids.delete(timestamp);
        const marked = before - ids.size;
        if (marked > 0) pushEvent({ type: "read", chatId, timestamp: readUpTo, unread: ids.size });
        sendJson(200, { ok: true, chatId, readUpTo, marked, unread: ids.size });
        return;
      }

      if (req.method === "GET" && reqUrl.pathname === "/events") {
        const after = Number(reqUrl.searchParams.get("after") ?? "0");
        const limit = Math.max(1, Math.min(100, Number(reqUrl.searchParams.get("limit") ?? "50")));
        const matched = events.filter((item) => Number(item.seq ?? 0) > (Number.isFinite(after) ? after : 0)).slice(0, limit);
        sendJson(200, { ok: true, events: matched });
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
              id: second,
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

      if (req.method === "POST" && reqUrl.pathname === "/send-media" && state.failSendMedia) {
        sendJson(200, { ok: true, sent: false });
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

      if (req.method === "POST" && reqUrl.pathname === "/disconnect" && state.failDisconnect) {
        sendJson(500, { ok: false, code: "WIPE_FAILED", error: "Signal store wipe failed" });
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
    pushEvent,
    close: () => new Promise<void>((resolve, reject) => server.close((err) => (err ? reject(err) : resolve()))),
  };
}
