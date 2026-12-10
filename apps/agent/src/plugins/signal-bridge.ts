// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/agent/index.md, "Signal's resident account contract reserves its four actions and account routes for Alpha's Signal plugin"
import { createHash, randomUUID } from "node:crypto";
import http from "node:http";
import type { AgentModule, LocalRoute, ModuleContext, ModuleFactory, RouteInput } from "@elizaos/agent-host";
import {
  type SignalAccountOptions,
  type SignalAccountUpdate,
  type SignalAuthResult,
  type SignalChatQuery,
  type SignalUserApi,
  SignalWireError,
  troubleOf,
} from "@elizaos/plugin-signal";
import { Effect } from "effect";

type SignalChatPage = Awaited<ReturnType<SignalUserApi["chats"]>>;
type SignalChat = SignalChatPage["chats"][number];
type SignalMessagePage = Awaited<ReturnType<SignalUserApi["history"]>>;
type SignalMessage = SignalMessagePage["messages"][number];
type SignalAttachmentMime = Parameters<SignalUserApi["uploadAttachment"]>[0];
type SignalAttachment = NonNullable<SignalMessage["attachments"]>[number];
type SignalDevice = Awaited<ReturnType<SignalUserApi["listDevices"]>>[number];
type RouteReply = Awaited<ReturnType<LocalRoute["handler"]>>;

interface AlphaAndroidBridgeStatus {
  readonly state: string;
  readonly connected: boolean;
  readonly linking: boolean;
  readonly aci?: string;
  readonly pni?: string;
  readonly number?: string;
  readonly deviceId?: number;
  readonly deviceName?: string;
  readonly provisioningUri?: string;
  readonly chatCount: number;
  readonly unreadCount: number;
  readonly websocketConnected: boolean;
  readonly lastSyncAt?: number;
  readonly error?: string;
}

interface AlphaAndroidSignalApi extends SignalUserApi {
  disconnect(signal?: AbortSignal): Promise<void>;
  probeBridgeStatus(signal?: AbortSignal): Promise<AlphaAndroidBridgeStatus>;
  beginAdoptExisting(): void;
  endAdoptExisting(): void;
  isAutoAdoptSuppressed(): boolean;
  withUploadMime<T>(rawMime: string, base64: string, fileName: string | undefined, run: () => Promise<T> | T): Promise<T>;
}

const DEFAULT_TIMEOUT_MS = 20_000;
const MAX_BRIDGE_RESPONSE_BYTES = 8 * 1024 * 1024;
const MAX_ATTACHMENT_PLAINTEXT_BYTES = 4 * 1024 * 1024;
const MAX_ATTACHMENTS_PER_MESSAGE = 4;
const MAX_STAGED_ATTACHMENTS = 32;
const MAX_REMEMBERED_IDS = 4096;
const MAX_CACHED_CHATS = 512;
const STAGED_ATTACHMENT_TTL_MS = 10 * 60 * 1000;

const SIGNAL_CHAT_ID_PATTERN = /^(?:aci:[A-Za-z0-9_-]{1,64}|group:[A-Za-z0-9_-]{1,64}|note:self|\+[1-9][0-9]{6,14})$/;
const SAFE_SEGMENT_PATTERN = /^[A-Za-z0-9_-]{1,64}$/;
const POSITIVE_INT_PATTERN = /^[1-9][0-9]{0,14}$/;

const WIRE_MIMES: readonly SignalAttachmentMime[] = [
  "image/jpeg",
  "image/png",
  "image/webp",
  "image/gif",
  "audio/aac",
  "audio/ogg",
  "video/mp4",
  "application/pdf",
  "text/plain",
];

const WIRE_MIME_SET = new Set<string>(WIRE_MIMES);

interface StagedAttachment {
  readonly id: string;
  readonly wireMime: SignalAttachmentMime;
  readonly bridgeContentType: string;
  readonly base64: string;
  readonly fileName?: string;
  readonly size: number;
  readonly createdAt: number;
}

interface BridgeState {
  readonly wireToBridgeChatId: Map<string, string>;
  readonly bridgeMsgIdToNum: Map<string, number>;
  readonly numToBridgeMsgId: Map<number, string>;
  readonly stagedAttachments: Map<string, StagedAttachment>;
  readonly sentByKey: Map<string, SignalMessage>;
  readonly cachedChats: Map<string, SignalChat>;
  readonly listeners: Set<(update: SignalAccountUpdate) => void>;
  readonly uploadMimes: Map<string, string>;
  activeProfile: SignalAuthResult["profile"] | undefined;
  lastProvisioningUuid: string | undefined;
  adoptExistingDepth: number;
  autoAdoptSuppressed: boolean;
  bridgeDisconnected: boolean;
  point: number;
}

interface BridgeContext {
  readonly state: BridgeState;
  readonly bridgeJson: (method: "GET" | "POST", endpoint: string, body?: Record<string, unknown>, signal?: AbortSignal) => Promise<Record<string, unknown>>;
  readonly probeBridgeStatus: (signal?: AbortSignal) => Promise<AlphaAndroidBridgeStatus>;
  readonly toWireChatId: (rawChatId: string, chatType?: string) => string;
  readonly toBridgeChatId: (wireChatId: string) => string;
  readonly toNumericMessageId: (rawId: unknown) => number;
  readonly mapMessage: (raw: Record<string, unknown>, fallbackWireChatId?: string) => SignalMessage;
  readonly mapChat: (raw: Record<string, unknown>) => SignalChat;
  readonly buildAuthResultFromStatus: (status: AlphaAndroidBridgeStatus, requestedDeviceName?: string) => SignalAuthResult;
  readonly emit: (update: SignalAccountUpdate) => void;
  readonly pruneStagedAttachments: (now: number) => void;
}

function rememberBounded<K, V>(map: Map<K, V>, key: K, value: V, limit: number): void {
  map.delete(key);
  map.set(key, value);
  for (const oldest of map.keys()) {
    if (map.size <= limit) break;
    map.delete(oldest);
  }
}

function asRecord(raw: unknown): Record<string, unknown> {
  return typeof raw === "object" && raw !== null && !Array.isArray(raw) ? (raw as Record<string, unknown>) : {};
}

function readStr(obj: Record<string, unknown>, key: string): string | undefined {
  const val = obj[key];
  return typeof val === "string" && val.trim() !== "" ? val.trim() : undefined;
}

function readRawStr(obj: Record<string, unknown>, key: string): string | undefined {
  const val = obj[key];
  return typeof val === "string" ? val : undefined;
}

function readNum(obj: Record<string, unknown>, key: string): number | undefined {
  const val = obj[key];
  return typeof val === "number" && Number.isFinite(val) ? val : undefined;
}

function readBool(obj: Record<string, unknown>, key: string): boolean | undefined {
  const val = obj[key];
  return typeof val === "boolean" ? val : undefined;
}

function parseLoopbackUrl(raw: string): URL {
  let parsed: URL;
  try {
    parsed = new URL(raw.trim());
  } catch {
    throw new SignalWireError(500, "SIGNAL_INVALID_BRIDGE_URL", "ALPHA_SIGNAL_BRIDGE_URL is not a valid URL.");
  }
  if (parsed.protocol !== "http:" || parsed.hostname !== "127.0.0.1" || parsed.username !== "" || parsed.password !== "") {
    throw new SignalWireError(500, "SIGNAL_INVALID_BRIDGE_URL", "ALPHA_SIGNAL_BRIDGE_URL must target http://127.0.0.1:<port> with no credentials.");
  }
  const port = Number(parsed.port);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new SignalWireError(500, "SIGNAL_INVALID_BRIDGE_URL", "ALPHA_SIGNAL_BRIDGE_URL must include an explicit loopback port.");
  }
  return parsed;
}

function normalizeWireMime(raw: string | undefined): SignalAttachmentMime {
  const clean = (raw ?? "").split(";")[0]?.trim().toLowerCase() ?? "";
  if (WIRE_MIME_SET.has(clean)) {
    return clean as SignalAttachmentMime;
  }
  if (clean === "image/jpg") return "image/jpeg";
  if (clean === "audio/mp4" || clean === "audio/m4a" || clean === "audio/mpeg") return "audio/aac";
  return "text/plain";
}

function isWireMime(raw: string): raw is SignalAttachmentMime {
  return WIRE_MIME_SET.has(raw);
}

function uploadKey(base64: string, fileName: string | undefined): string {
  return createHash("sha256").update(fileName ?? "").update("\0").update(base64).digest("hex");
}

function unsupportedOnAndroidBridge(operation: string): never {
  throw new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", `${operation} is not supported on the Android linked-device Signal bridge.`);
}

function parseBridgeStatusPayload(raw: Record<string, unknown>): AlphaAndroidBridgeStatus {
  const state = readStr(raw, "state") ?? "disconnected";
  const connected = readBool(raw, "connected") ?? (state === "connected");
  const linking = readBool(raw, "linking") ?? (state === "linking");
  const aci = readStr(raw, "aci");
  const pni = readStr(raw, "pni");
  const number = readStr(raw, "number");
  const deviceIdRaw = readNum(raw, "deviceId");
  const deviceId = deviceIdRaw !== undefined && deviceIdRaw >= 1 ? Math.trunc(deviceIdRaw) : undefined;
  const deviceName = readStr(raw, "deviceName");
  const provisioningUri = readStr(raw, "provisioningUri");
  const chatCount = Math.max(0, Math.trunc(readNum(raw, "chatCount") ?? 0));
  const unreadCount = Math.max(0, Math.trunc(readNum(raw, "unreadCount") ?? 0));
  const websocketConnected = readBool(raw, "websocketConnected") ?? false;
  const lastSyncRaw = readNum(raw, "lastSyncAt");
  const lastSyncAt = lastSyncRaw !== undefined && lastSyncRaw > 0 ? Math.trunc(lastSyncRaw) : undefined;
  const error = readStr(raw, "error");
  return {
    state,
    connected,
    linking,
    ...(aci === undefined ? {} : { aci }),
    ...(pni === undefined ? {} : { pni }),
    ...(number === undefined ? {} : { number }),
    ...(deviceId === undefined ? {} : { deviceId }),
    ...(deviceName === undefined ? {} : { deviceName }),
    ...(provisioningUri === undefined ? {} : { provisioningUri }),
    chatCount,
    unreadCount,
    websocketConnected,
    ...(lastSyncAt === undefined ? {} : { lastSyncAt }),
    ...(error === undefined ? {} : { error }),
  };
}

function mapAttachment(raw: Record<string, unknown>): SignalAttachment | undefined {
  const id = readStr(raw, "id");
  if (id === undefined) return undefined;
  const mime = normalizeWireMime(readStr(raw, "mime") ?? readStr(raw, "contentType"));
  const size = Math.max(0, Math.trunc(readNum(raw, "size") ?? 0));
  const fileName = readStr(raw, "fileName");
  const widthRaw = readNum(raw, "width");
  const heightRaw = readNum(raw, "height");
  const durationRaw = readNum(raw, "duration");
  return {
    id,
    mime,
    size,
    ...(fileName === undefined ? {} : { fileName }),
    ...(widthRaw !== undefined && widthRaw > 0 ? { width: Math.trunc(widthRaw) } : {}),
    ...(heightRaw !== undefined && heightRaw > 0 ? { height: Math.trunc(heightRaw) } : {}),
    ...(durationRaw !== undefined && durationRaw > 0 ? { duration: Math.trunc(durationRaw) } : {}),
  };
}

function matchesChatFilter(chat: SignalChat, query: SignalChatQuery): boolean {
  if (query.filter === "archived") return chat.archived;
  if (chat.archived && query.filter !== "all") return false;
  if (query.filter === "unread" && chat.unread <= 0) return false;
  if (query.filter === "direct" && chat.kind !== "DirectChat") return false;
  if (query.filter === "groups" && chat.kind !== "GroupV2") return false;
  if (query.filter === "requests" && chat.requestState === "Accepted") return false;
  if (query.filter === "note-to-self" && chat.kind !== "NoteToSelf") return false;
  const needle = query.query.trim().toLowerCase();
  if (needle === "") return true;
  return chat.title.toLowerCase().includes(needle)
    || chat.chat.toLowerCase().includes(needle)
    || (chat.phone?.toLowerCase().includes(needle) ?? false)
    || (chat.lastMessage?.text.toLowerCase().includes(needle) ?? false);
}

function makeBridgeTransport(
  port: number,
  basePath: string,
  token: string,
  timeoutMs: number,
): BridgeContext["bridgeJson"] {
  const hostHeader = `127.0.0.1:${port}`;
  return (method, endpoint, body, signal) => {
    const payload = body === undefined ? undefined : Buffer.from(JSON.stringify(body), "utf8");
    return new Promise((resolve, reject) => {
      if (signal?.aborted) {
        reject(new SignalWireError(499, "ABORTED", "Signal bridge request aborted."));
        return;
      }
      const headers: Record<string, string | number> = {
        Host: hostHeader,
        Authorization: `Bearer ${token}`,
        Accept: "application/json",
        ...(payload === undefined ? {} : { "Content-Type": "application/json", "Content-Length": payload.length }),
      };
      let settled = false;
      const done = (fn: () => void) => {
        if (settled) return;
        settled = true;
        signal?.removeEventListener("abort", onAbort);
        fn();
      };
      const req = http.request(
        {
          host: "127.0.0.1",
          port,
          method,
          path: `${basePath}${endpoint}`,
          headers,
          timeout: timeoutMs,
        },
        (res) => {
          const chunks: Buffer[] = [];
          let total = 0;
          res.on("data", (chunk: Buffer) => {
            total += chunk.length;
            if (total > MAX_BRIDGE_RESPONSE_BYTES) {
              req.destroy();
              done(() => reject(new SignalWireError(502, "BRIDGE_RESPONSE_TOO_LARGE", "Signal bridge response exceeded size limit.")));
              return;
            }
            chunks.push(chunk);
          });
          res.on("end", () => {
            const status = res.statusCode ?? 502;
            const text = Buffer.concat(chunks).toString("utf8");
            let parsed: Record<string, unknown>;
            try {
              parsed = asRecord(text.trim() === "" ? {} : JSON.parse(text));
            } catch {
              done(() => reject(new SignalWireError(502, "BRIDGE_MALFORMED_JSON", "Signal bridge returned invalid JSON.")));
              return;
            }
            if (status < 200 || status >= 300 || parsed.ok === false) {
              const rawCode = readStr(parsed, "code");
              const mappedCode = status === 401 ? "UNAUTHORIZED" : rawCode ?? "UPSTREAM_ERROR";
              const msg = readStr(parsed, "error") ?? `Bridge HTTP ${status}`;
              done(() => reject(new SignalWireError(status >= 400 ? status : 502, mappedCode, msg)));
              return;
            }
            done(() => resolve(parsed));
          });
        },
      );
      const onAbort = () => {
        req.destroy();
        done(() => reject(new SignalWireError(499, "ABORTED", "Signal bridge request aborted.")));
      };
      signal?.addEventListener("abort", onAbort, { once: true });
      req.on("timeout", () => {
        req.destroy();
        done(() => reject(new SignalWireError(504, "BRIDGE_TIMEOUT", "Signal bridge timed out.")));
      });
      req.on("error", (err) => {
        done(() => reject(new SignalWireError(502, "BRIDGE_UNREACHABLE", err.message)));
      });
      if (payload !== undefined) req.write(payload);
      req.end();
    });
  };
}

function createBridgeContext(baseUrl: string, bearerToken: string, timeoutMs: number): BridgeContext {
  const url = parseLoopbackUrl(baseUrl);
  const token = bearerToken.trim();
  if (token.length < 16 || /[\r\n\0]/.test(token)) {
    throw new SignalWireError(500, "SIGNAL_INVALID_BRIDGE_TOKEN", "ALPHA_SIGNAL_BRIDGE_TOKEN must be at least 16 printable characters.");
  }
  const bridgeJson = makeBridgeTransport(Number(url.port), url.pathname.replace(/\/+$/, ""), token, timeoutMs);
  const state: BridgeState = {
    wireToBridgeChatId: new Map(),
    bridgeMsgIdToNum: new Map(),
    numToBridgeMsgId: new Map(),
    stagedAttachments: new Map(),
    sentByKey: new Map(),
    cachedChats: new Map(),
    listeners: new Set(),
    uploadMimes: new Map(),
    activeProfile: undefined,
    lastProvisioningUuid: undefined,
    adoptExistingDepth: 0,
    autoAdoptSuppressed: false,
    bridgeDisconnected: false,
    point: 1,
  };

  function toWireChatId(rawChatId: string, chatType?: string): string {
    const clean = rawChatId.trim();
    if (clean === "") return "note:self";
    if (SIGNAL_CHAT_ID_PATTERN.test(clean)) {
      rememberBounded(state.wireToBridgeChatId, clean, clean, MAX_REMEMBERED_IDS);
      return clean;
    }
    if (chatType === "group" || clean.startsWith("group:")) {
      const suffix = clean.startsWith("group:") ? clean.slice(6) : clean;
      const safe = SAFE_SEGMENT_PATTERN.test(suffix)
        ? suffix
        : createHash("sha256").update(clean, "utf8").digest("hex").slice(0, 32);
      const wireId = `group:${safe}`;
      rememberBounded(state.wireToBridgeChatId, wireId, clean, MAX_REMEMBERED_IDS);
      return wireId;
    }
    if (SAFE_SEGMENT_PATTERN.test(clean)) {
      const wireId = `aci:${clean}`;
      rememberBounded(state.wireToBridgeChatId, wireId, clean, MAX_REMEMBERED_IDS);
      return wireId;
    }
    const digest = createHash("sha256").update(clean, "utf8").digest("hex").slice(0, 32);
    const wireId = `aci:${digest}`;
    rememberBounded(state.wireToBridgeChatId, wireId, clean, MAX_REMEMBERED_IDS);
    return wireId;
  }

  function toBridgeChatId(wireChatId: string): string {
    const clean = wireChatId.trim();
    const mapped = state.wireToBridgeChatId.get(clean);
    if (mapped !== undefined) return mapped;
    if (clean.startsWith("aci:")) return clean.slice(4);
    return clean;
  }

  function rememberMessageId(key: string, num: number): number {
    state.bridgeMsgIdToNum.set(key, num);
    rememberBounded(state.numToBridgeMsgId, num, key, MAX_REMEMBERED_IDS);
    for (const [staleKey, staleNum] of state.bridgeMsgIdToNum) {
      if (state.bridgeMsgIdToNum.size <= state.numToBridgeMsgId.size) break;
      if (state.numToBridgeMsgId.get(staleNum) !== staleKey) state.bridgeMsgIdToNum.delete(staleKey);
    }
    return num;
  }

  function toNumericMessageId(rawId: unknown): number {
    if (typeof rawId === "number" && Number.isSafeInteger(rawId) && rawId > 0) return rawId;
    const key = typeof rawId === "string" ? rawId.trim() : "";
    if (key !== "") {
      const existing = state.bridgeMsgIdToNum.get(key);
      if (existing !== undefined) return existing;
      if (POSITIVE_INT_PATTERN.test(key)) {
        const parsed = Number.parseInt(key, 10);
        if (Number.isSafeInteger(parsed) && parsed > 0 && !state.numToBridgeMsgId.has(parsed)) {
          return rememberMessageId(key, parsed);
        }
      }
      const digest = createHash("sha256").update(key, "utf8").digest();
      let candidate = (digest.readUInt32BE(0) & 0x7fffffff) || 1;
      while (state.numToBridgeMsgId.has(candidate)) {
        candidate = candidate >= 0x7fffffff ? 1 : candidate + 1;
      }
      return rememberMessageId(key, candidate);
    }
    let fallback = Math.max(1, state.numToBridgeMsgId.size + 1);
    while (state.numToBridgeMsgId.has(fallback)) fallback += 1;
    return rememberMessageId(`synthetic:${fallback}`, fallback);
  }

  function mapMessage(raw: Record<string, unknown>, fallbackWireChatId?: string): SignalMessage {
    const rawChat = readStr(raw, "chat") ?? readStr(raw, "chatId");
    const chat = rawChat !== undefined ? toWireChatId(rawChat) : (fallbackWireChatId ?? "note:self");
    const id = toNumericMessageId(raw.id);
    const senderId = readStr(raw, "senderId") ?? "";
    const senderName = readStr(raw, "senderName");
    const timestamp = Math.max(0, Math.trunc(readNum(raw, "timestamp") ?? Date.now()));
    const text = readRawStr(raw, "text") ?? "";
    const direction = readStr(raw, "direction");
    const out = readBool(raw, "out") ?? (direction === "outbound");
    const read = readBool(raw, "read") ?? false;
    const rawAttachments = Array.isArray(raw.attachments) ? raw.attachments : [];
    const attachments = rawAttachments
      .map((item) => mapAttachment(asRecord(item)))
      .filter((item): item is SignalAttachment => item !== undefined);
    return {
      id,
      chat,
      senderId,
      ...(senderName === undefined ? {} : { senderName }),
      timestamp,
      text,
      out,
      reactions: [],
      ...(attachments.length === 0 ? {} : { attachments }),
      ...(out ? { receiptStatus: read ? "read" : "sent" } : {}),
    };
  }

  function mapChat(raw: Record<string, unknown>): SignalChat {
    const rawId = readStr(raw, "chat") ?? readStr(raw, "id") ?? "note:self";
    const rawType = readStr(raw, "type") ?? readStr(raw, "kind") ?? "direct";
    const isGroup = rawType.toLowerCase() === "group" || rawType === "GroupV2" || rawId.startsWith("group:");
    const kind: SignalChat["kind"] = isGroup ? "GroupV2" : rawId === "note:self" ? "NoteToSelf" : "DirectChat";
    const chat = toWireChatId(rawId, isGroup ? "group" : "direct");
    const phone = readStr(raw, "phone") ?? readStr(raw, "number");
    const aci = readStr(raw, "aci");
    const title = readStr(raw, "title") ?? phone ?? rawId;
    const unread = Math.max(0, Math.trunc(readNum(raw, "unread") ?? readNum(raw, "unreadCount") ?? 0));
    const lastMessageText = readRawStr(raw, "lastMessage");
    const lastMessageAt = Math.max(0, Math.trunc(readNum(raw, "lastMessageAt") ?? 0));
    const lastMessageObj = typeof raw.lastMessage === "object" && raw.lastMessage !== null && !Array.isArray(raw.lastMessage)
      ? mapMessage(asRecord(raw.lastMessage), chat)
      : lastMessageText !== undefined && lastMessageText.trim() !== ""
        ? {
            id: toNumericMessageId(`last:${rawId}:${lastMessageAt}`),
            chat,
            senderId: aci ?? rawId,
            senderName: title,
            timestamp: lastMessageAt,
            text: lastMessageText,
            out: false,
            reactions: [],
          }
        : undefined;
    const mapped: SignalChat = {
      chat,
      title,
      kind,
      ...(phone === undefined ? {} : { phone }),
      ...(aci === undefined ? {} : { aci }),
      unread,
      pinned: false,
      muted: false,
      archived: false,
      blocked: false,
      requestState: "Accepted",
      safetyState: "Unverified",
      disappearingSeconds: 0,
      isMember: true,
      isAdmin: false,
      adminOnly: false,
      ...(lastMessageObj === undefined ? {} : { lastMessage: lastMessageObj }),
    };
    rememberBounded(state.cachedChats, chat, mapped, MAX_CACHED_CHATS);
    return mapped;
  }

  function buildAuthResultFromStatus(status: AlphaAndroidBridgeStatus, requestedDeviceName?: string): SignalAuthResult {
    const aci = status.aci;
    if (!status.connected || aci === undefined) {
      throw new SignalWireError(409, "LINK_PENDING", "Waiting for QR scan confirmation on primary Signal device.");
    }
    const deviceId = Math.max(1, status.deviceId ?? 2);
    const deviceName = status.deviceName ?? requestedDeviceName ?? "Alpha Phone";
    const mode: SignalAuthResult["profile"]["mode"] = deviceId === 1 ? "PrimaryDevice" : "LinkedDevice";
    const profile: SignalAuthResult["profile"] = {
      aci,
      ...(status.pni === undefined ? {} : { pni: status.pni }),
      ...(status.number === undefined ? {} : { phone: status.number }),
      displayName: deviceName,
      deviceId,
      deviceName,
      mode,
      regLock: false,
    };
    state.activeProfile = profile;
    const now = status.lastSyncAt ?? Date.now();
    const device: SignalDevice = { deviceId, name: deviceName, isPrimary: deviceId === 1, createdAt: now, lastSeenAt: now };
    const session = JSON.stringify({
      kind: "alpha-android-loopback",
      aci,
      ...(status.pni === undefined ? {} : { pni: status.pni }),
      ...(status.number === undefined ? {} : { phone: status.number }),
      deviceId,
      deviceName,
    });
    return { profile, linkedDevices: [device], session };
  }

  function emit(update: SignalAccountUpdate): void {
    state.point += 1;
    for (const listener of state.listeners) listener(update);
  }

  function pruneStagedAttachments(now: number): void {
    for (const [id, entry] of state.stagedAttachments.entries()) {
      if (now - entry.createdAt > STAGED_ATTACHMENT_TTL_MS) {
        state.stagedAttachments.delete(id);
      }
    }
    while (state.stagedAttachments.size >= MAX_STAGED_ATTACHMENTS) {
      const oldest = state.stagedAttachments.keys().next().value;
      if (oldest === undefined) break;
      state.stagedAttachments.delete(oldest);
    }
  }

  return {
    state,
    bridgeJson,
    async probeBridgeStatus(signal) {
      const raw = await bridgeJson("GET", "/status", undefined, signal);
      return parseBridgeStatusPayload(raw);
    },
    toWireChatId,
    toBridgeChatId,
    toNumericMessageId,
    mapMessage,
    mapChat,
    buildAuthResultFromStatus,
    emit,
    pruneStagedAttachments,
  };
}

function accountBridgeMethods(ctx: BridgeContext): Pick<
  AlphaAndroidSignalApi,
  | "probeBridgeStatus" | "beginAdoptExisting" | "endAdoptExisting" | "isAutoAdoptSuppressed" | "withUploadMime"
  | "registerStart" | "registerCaptcha" | "registerResend" | "registerVerify" | "registerIdentity" | "saveProfilePin"
  | "startLinkQr" | "pollProvisioning" | "finishLink" | "listDevices" | "sendProvisionEnvelope" | "unlinkDevice"
  | "submitSvr2Pin" | "startTransferSession" | "applyTransfer" | "abortTransfer" | "importBackup"
  | "cancelOnboarding" | "restore" | "disconnect" | "signOut" | "forget" | "close" | "trouble"
> {
  const { state, bridgeJson, probeBridgeStatus, buildAuthResultFromStatus } = ctx;
  const resetLocalState = () => {
    state.lastProvisioningUuid = undefined;
    state.activeProfile = undefined;
    state.stagedAttachments.clear();
    state.sentByKey.clear();
    state.cachedChats.clear();
  };
  const disconnectIfNeeded = async (): Promise<void> => {
    state.autoAdoptSuppressed = true;
    resetLocalState();
    if (!state.bridgeDisconnected) {
      await bridgeJson("POST", "/disconnect", { wipe: true });
      state.bridgeDisconnected = true;
    }
  };

  return {
    probeBridgeStatus,
    beginAdoptExisting() {
      state.adoptExistingDepth += 1;
    },
    endAdoptExisting() {
      state.adoptExistingDepth = Math.max(0, state.adoptExistingDepth - 1);
    },
    isAutoAdoptSuppressed() {
      return state.autoAdoptSuppressed;
    },
    async withUploadMime<T>(rawMime: string, base64: string, fileName: string | undefined, run: () => Promise<T> | T): Promise<T> {
      const key = uploadKey(base64, fileName);
      state.uploadMimes.set(key, rawMime);
      try {
        return await run();
      } finally {
        if (state.uploadMimes.get(key) === rawMime) state.uploadMimes.delete(key);
      }
    },
    registerStart: () => Promise.reject(new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", "Primary phone registration is not supported on the Android linked-device bridge.")),
    registerCaptcha: () => Promise.reject(new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", "Primary phone registration is not supported on the Android linked-device bridge.")),
    registerResend: () => Promise.reject(new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", "Primary phone registration is not supported on the Android linked-device bridge.")),
    registerVerify: () => Promise.reject(new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", "Primary phone registration is not supported on the Android linked-device bridge.")),
    registerIdentity: () => Promise.reject(new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", "Primary phone registration is not supported on the Android linked-device bridge.")),
    saveProfilePin: () => Promise.reject(new SignalWireError(501, "NOT_SUPPORTED_ON_ANDROID_BRIDGE", "Primary phone registration is not supported on the Android linked-device bridge.")),

    async startLinkQr(deviceName, signal) {
      if (state.adoptExistingDepth > 0) {
        const uuid = `adopt-${randomUUID()}`;
        state.lastProvisioningUuid = uuid;
        return {
          provisioningUuid: uuid,
          provisioningUri: `sgnl://linkdevice?uuid=${encodeURIComponent(uuid)}&pub_key=existing`,
          expiresAt: Date.now() + 60_000,
        };
      }
      state.autoAdoptSuppressed = false;
      state.bridgeDisconnected = false;
      const body = await bridgeJson("POST", "/link/start", { deviceName }, signal);
      const provisioningUuid = readStr(body, "provisioningUuid");
      const provisioningUri = readStr(body, "provisioningUri");
      const expiresAt = readNum(body, "expiresAt");
      if (provisioningUuid === undefined || provisioningUri === undefined || expiresAt === undefined) {
        throw new SignalWireError(502, "BRIDGE_MALFORMED_RESPONSE", "Incomplete link/start response from Signal bridge.");
      }
      state.lastProvisioningUuid = provisioningUuid;
      return { provisioningUuid, provisioningUri, expiresAt: Math.trunc(expiresAt) };
    },

    pollProvisioning() {
      return Promise.resolve(state.lastProvisioningUuid !== undefined);
    },

    async finishLink(deviceName, signal) {
      const status = await probeBridgeStatus(signal);
      const auth = buildAuthResultFromStatus(status, deviceName);
      state.autoAdoptSuppressed = false;
      state.bridgeDisconnected = false;
      return auth;
    },

    async listDevices(signal) {
      const status = await probeBridgeStatus(signal);
      if (!status.connected || status.aci === undefined) return [];
      const deviceId = Math.max(1, status.deviceId ?? 2);
      const now = status.lastSyncAt ?? Date.now();
      return [{ deviceId, name: status.deviceName ?? state.activeProfile?.deviceName ?? "Alpha Phone", isPrimary: deviceId === 1, createdAt: now, lastSeenAt: now }];
    },

    sendProvisionEnvelope: () => unsupportedOnAndroidBridge("Linking companion devices"),
    unlinkDevice: () => unsupportedOnAndroidBridge("Unlinking remote companion devices"),
    submitSvr2Pin: () => unsupportedOnAndroidBridge("SVR2 PIN recovery"),
    startTransferSession: () => unsupportedOnAndroidBridge("Direct device transfer"),
    applyTransfer: () => unsupportedOnAndroidBridge("Direct device transfer"),
    abortTransfer: () => Promise.resolve(),
    importBackup: () => unsupportedOnAndroidBridge("Encrypted backup import"),

    cancelOnboarding() {
      state.lastProvisioningUuid = undefined;
      return Promise.resolve();
    },

    async restore(_session, signal) {
      const status = await probeBridgeStatus(signal);
      if (!status.connected || status.aci === undefined) {
        throw new SignalWireError(401, "SESSION_REVOKED", "Android Signal bridge is not linked.");
      }
      const auth = buildAuthResultFromStatus(status);
      state.autoAdoptSuppressed = false;
      state.bridgeDisconnected = false;
      return auth;
    },

    async disconnect(signal) {
      await bridgeJson("POST", "/disconnect", { wipe: true }, signal);
      state.bridgeDisconnected = true;
      state.autoAdoptSuppressed = true;
      resetLocalState();
    },

    signOut: () => disconnectIfNeeded(),

    forget: () => disconnectIfNeeded(),

    close() {
      state.listeners.clear();
      return Promise.resolve();
    },

    trouble(cause) {
      return troubleOf(cause);
    },
  };
}

function chatBridgeMethods(ctx: BridgeContext): Pick<
  SignalUserApi,
  | "chats" | "chat" | "createChat" | "pinChat" | "muteChat" | "archiveChat" | "respondRequest" | "setDisappearing"
  | "history" | "search" | "createGroup" | "updateGroup" | "addGroupMembers" | "removeGroupMember" | "leaveGroup"
  | "safetyNumber" | "verifySafetyNumber" | "catchUp" | "listen"
> {
  const { state, bridgeJson, toWireChatId, toBridgeChatId, mapMessage, mapChat } = ctx;

  async function chats(query: SignalChatQuery, signal?: AbortSignal): Promise<SignalChatPage> {
    const fetchLimit = Math.max(1, Math.min(200, Math.max(query.limit, 50)));
    const res = await bridgeJson("GET", `/chats?limit=${fetchLimit}`, undefined, signal);
    const rawChats = Array.isArray(res.chats) ? res.chats : [];
    const mapped = rawChats.map((entry) => mapChat(asRecord(entry)));
    const filtered = mapped.filter((chat) => matchesChatFilter(chat, query));
    const offset = query.cursor !== "" && /^\d+$/.test(query.cursor) ? Number.parseInt(query.cursor, 10) : 0;
    const limit = Math.max(1, Math.min(50, query.limit));
    const slice = filtered.slice(offset, offset + limit);
    const nextCursor = offset + limit < filtered.length ? String(offset + limit) : "";
    const unread = mapped.reduce((sum, item) => sum + item.unread, 0);
    return { chats: slice, cursor: nextCursor, found: filtered.length, unread, requests: 0, now: Date.now() };
  }

  return {
    chats,

    async chat(chatId, signal) {
      const existing = state.cachedChats.get(chatId);
      if (existing !== undefined) return existing;
      const page = await chats({ filter: "all", query: "", cursor: "", limit: 50 }, signal);
      return page.chats.find((item) => item.chat === chatId) ?? state.cachedChats.get(chatId);
    },

    createChat(recipient, title) {
      const wireId = toWireChatId(recipient);
      const existing = state.cachedChats.get(wireId);
      if (existing !== undefined) return Promise.resolve(existing);
      const isGroup = wireId.startsWith("group:");
      const created: SignalChat = {
        chat: wireId,
        title: title?.trim() || recipient,
        kind: isGroup ? "GroupV2" : wireId === "note:self" ? "NoteToSelf" : "DirectChat",
        ...(recipient.startsWith("+") ? { phone: recipient } : {}),
        unread: 0,
        pinned: false,
        muted: false,
        archived: false,
        blocked: false,
        requestState: "Accepted",
        safetyState: "Unverified",
        disappearingSeconds: 0,
        isMember: true,
        isAdmin: false,
        adminOnly: false,
      };
      rememberBounded(state.cachedChats, wireId, created, MAX_CACHED_CHATS);
      return Promise.resolve(created);
    },

    pinChat: () => unsupportedOnAndroidBridge("Pinning chats"),
    muteChat: () => unsupportedOnAndroidBridge("Muting chats"),
    archiveChat: () => unsupportedOnAndroidBridge("Archiving chats"),
    respondRequest: () => unsupportedOnAndroidBridge("Answering message requests"),
    setDisappearing: () => unsupportedOnAndroidBridge("Disappearing message timers"),

    async history(chatId, cursor, limit, signal) {
      const bridgeChatId = toBridgeChatId(chatId);
      const safeLimit = Math.max(1, Math.min(200, limit));
      const beforeParam = cursor !== "" && /^\d+$/.test(cursor) ? `&before=${encodeURIComponent(cursor)}` : "";
      const res = await bridgeJson(
        "GET",
        `/chats/${encodeURIComponent(bridgeChatId)}/messages?limit=${safeLimit}${beforeParam}`,
        undefined,
        signal,
      );
      const rawMessages = Array.isArray(res.messages) ? res.messages : [];
      const messages = rawMessages
        .map((entry) => mapMessage(asRecord(entry), chatId))
        .sort((a, b) => (a.timestamp - b.timestamp) || (a.id - b.id));
      const oldestTimestamp = messages.length >= safeLimit && messages[0] !== undefined && messages[0].timestamp > 0
        ? String(messages[0].timestamp)
        : "";
      const lastId = messages.at(-1)?.id ?? 0;
      const unread = messages.filter((item) => !item.out && item.receiptStatus === undefined).length;
      return { messages, cursor: oldestTimestamp, unread, readUpTo: lastId };
    },

    async search(text, chatFilter, _cursor, limit, signal) {
      const safeLimit = Math.max(1, Math.min(100, limit));
      const res = await bridgeJson("GET", `/search?q=${encodeURIComponent(text)}&limit=${safeLimit}`, undefined, signal);
      const rawResults = Array.isArray(res.results) ? res.results : [];
      const messages: SignalMessage[] = [];
      const chatsById = new Map<string, SignalChat>();
      for (const entry of rawResults) {
        const rec = asRecord(entry);
        const rawChatId = readStr(rec, "chatId") ?? readStr(rec, "chat");
        if (rawChatId === undefined) continue;
        const wireChatId = toWireChatId(rawChatId);
        if (chatFilter !== "" && wireChatId !== chatFilter) continue;
        const msg = mapMessage(
          {
            id: rec.messageId ?? rec.id,
            chatId: rawChatId,
            senderId: rec.senderId,
            senderName: rec.senderName,
            text: rec.text,
            timestamp: rec.timestamp,
            direction: rec.direction ?? "inbound",
          },
          wireChatId,
        );
        messages.push(msg);
        if (!chatsById.has(wireChatId)) {
          const existing = state.cachedChats.get(wireChatId);
          chatsById.set(
            wireChatId,
            existing ?? mapChat({
              id: rawChatId,
              title: readStr(rec, "chatTitle") ?? rawChatId,
              type: rawChatId.startsWith("group:") ? "group" : "direct",
              lastMessage: msg.text,
              lastMessageAt: msg.timestamp,
              unreadCount: 0,
            }),
          );
        }
      }
      return { messages, chats: [...chatsById.values()], cursor: "" };
    },

    createGroup: () => unsupportedOnAndroidBridge("Creating groups"),
    updateGroup: () => unsupportedOnAndroidBridge("Updating groups"),
    addGroupMembers: () => unsupportedOnAndroidBridge("Adding group members"),
    removeGroupMember: () => unsupportedOnAndroidBridge("Removing group members"),
    leaveGroup: () => unsupportedOnAndroidBridge("Leaving groups"),

    safetyNumber: () => unsupportedOnAndroidBridge("Safety numbers"),
    verifySafetyNumber: () => unsupportedOnAndroidBridge("Verifying safety numbers"),

    catchUp() {
      return Promise.resolve({ point: state.point });
    },

    listen(receive) {
      state.listeners.add(receive);
      return Promise.resolve(() => {
        state.listeners.delete(receive);
      });
    },
  };
}

function sendAndMediaBridgeMethods(ctx: BridgeContext): Pick<
  SignalUserApi,
  "send" | "reply" | "react" | "edit" | "remove" | "markRead" | "sendTyping" | "uploadAttachment" | "getAttachment"
> {
  const { state, bridgeJson, toBridgeChatId, mapMessage, emit, pruneStagedAttachments } = ctx;

  return {
    uploadAttachment(mime, base64, fileName) {
      const rawMime = state.uploadMimes.get(uploadKey(base64, fileName)) ?? mime;
      const decoded = Buffer.from(base64, "base64");
      if (decoded.length === 0) {
        return Promise.reject(new SignalWireError(400, "INVALID_ATTACHMENT", "Attachment payload must not be empty."));
      }
      if (decoded.length > MAX_ATTACHMENT_PLAINTEXT_BYTES) {
        return Promise.reject(new SignalWireError(413, "PAYLOAD_TOO_LARGE", "Attachment exceeds 4 MiB limit."));
      }
      const now = Date.now();
      pruneStagedAttachments(now);
      const id = `staged_${randomUUID().replace(/-/g, "")}`;
      const wireMime = normalizeWireMime(rawMime);
      const entry: StagedAttachment = {
        id,
        wireMime,
        bridgeContentType: rawMime,
        base64,
        ...(fileName === undefined ? {} : { fileName }),
        size: decoded.length,
        createdAt: now,
      };
      state.stagedAttachments.set(id, entry);
      return Promise.resolve({ id, mime: wireMime, base64, ...(fileName === undefined ? {} : { fileName }) });
    },

    async getAttachment(id, signal) {
      const staged = state.stagedAttachments.get(id);
      if (staged !== undefined) {
        return {
          id: staged.id,
          mime: staged.wireMime,
          base64: staged.base64,
          ...(staged.fileName === undefined ? {} : { fileName: staged.fileName }),
        };
      }
      const res = await bridgeJson("GET", `/attachments/${encodeURIComponent(id)}`, undefined, signal);
      const attachment = asRecord(res.attachment);
      const dataBase64 = readRawStr(res, "dataBase64") ?? readRawStr(res, "base64");
      if (dataBase64 === undefined || dataBase64.trim() === "") {
        throw new SignalWireError(502, "BRIDGE_MALFORMED_RESPONSE", "Signal bridge attachment missing dataBase64.");
      }
      const resolvedId = readStr(attachment, "id") ?? id;
      const mime = normalizeWireMime(readStr(attachment, "contentType") ?? readStr(attachment, "mime"));
      const fileName = readStr(attachment, "fileName");
      return { id: resolvedId, mime, base64: dataBase64, ...(fileName === undefined ? {} : { fileName }) };
    },

    async send(chatId, text, key, attachmentIds, signal, observeReceipt) {
      if (key !== "") {
        const cached = state.sentByKey.get(key);
        if (cached !== undefined) {
          observeReceipt?.(cached.id);
          return cached;
        }
      }
      const bridgeChatId = toBridgeChatId(chatId);
      let res: Record<string, unknown>;
      if (attachmentIds.length > 0) {
        if (attachmentIds.length > MAX_ATTACHMENTS_PER_MESSAGE) {
          throw new SignalWireError(
            400,
            "TOO_MANY_ATTACHMENTS",
            `At most ${MAX_ATTACHMENTS_PER_MESSAGE} attachments per Signal message.`,
          );
        }
        const seen = new Set<string>();
        let totalBytes = 0;
        const resolved = attachmentIds.map((attId) => {
          if (seen.has(attId)) {
            throw new SignalWireError(400, "DUPLICATE_ATTACHMENT_ID", `Duplicate attachment id ${attId}.`);
          }
          seen.add(attId);
          const item = state.stagedAttachments.get(attId);
          if (item === undefined) {
            throw new SignalWireError(400, "ATTACHMENT_NOT_FOUND", `Staged attachment ${attId} was not found.`);
          }
          totalBytes += item.size;
          if (totalBytes > MAX_ATTACHMENT_PLAINTEXT_BYTES) {
            throw new SignalWireError(413, "PAYLOAD_TOO_LARGE", "Attachments exceed 4 MiB total limit.");
          }
          return item;
        });
        res = await bridgeJson(
          "POST",
          "/send-media",
          {
            chatId: bridgeChatId,
            text: text,
            attachments: resolved.map((item) => ({
              contentType: item.bridgeContentType,
              ...(item.fileName === undefined ? {} : { fileName: item.fileName }),
              dataBase64: item.base64,
            })),
          },
          signal,
        );
      } else {
        res = await bridgeJson("POST", "/send", { chatId: bridgeChatId, text: text }, signal);
      }
      if (res.sent === false) {
        throw new SignalWireError(502, "BRIDGE_SEND_FAILED", "Signal bridge reported message was not sent.");
      }
      const rawMessage = asRecord(res.message);
      const message = Object.keys(rawMessage).length > 0
        ? mapMessage({ ...rawMessage, direction: "outbound" }, chatId)
        : mapMessage(
            {
              id: `out-${Date.now()}-${randomUUID().slice(0, 8)}`,
              chatId: bridgeChatId,
              senderId: state.activeProfile?.aci ?? "self",
              senderName: "You",
              direction: "outbound",
              text: text,
              timestamp: Date.now(),
              read: true,
            },
            chatId,
          );
      for (const attId of attachmentIds) state.stagedAttachments.delete(attId);
      if (key !== "") rememberBounded(state.sentByKey, key, message, MAX_REMEMBERED_IDS);
      observeReceipt?.(message.id);
      emit({
        kind: "message",
        update: {
          point: state.point + 1,
          message,
          kind: state.cachedChats.get(chatId)?.kind ?? "DirectChat",
          isPendingRequest: false,
        },
      });
      return message;
    },

    reply: () => unsupportedOnAndroidBridge("Quoted replies"),
    react: () => unsupportedOnAndroidBridge("Message reactions"),
    edit: () => unsupportedOnAndroidBridge("Editing sent messages"),
    remove: () => unsupportedOnAndroidBridge("Deleting messages"),
    markRead: () => unsupportedOnAndroidBridge("Read receipts"),
    sendTyping: () => Promise.resolve(),
  };
}

function createInternalAndroidSignalApi(
  baseUrl: string,
  bearerToken: string,
  timeoutMs = DEFAULT_TIMEOUT_MS,
): AlphaAndroidSignalApi {
  const ctx = createBridgeContext(baseUrl, bearerToken, timeoutMs);
  return {
    ...accountBridgeMethods(ctx),
    ...chatBridgeMethods(ctx),
    ...sendAndMediaBridgeMethods(ctx),
  };
}

/**
 * Complete Android loopback implementation of `SignalUserApi` backed by `AlphaSignalBridge.java`
 * (`http://127.0.0.1:<port>` with constant-time Bearer authentication and strict loopback Host header).
 */
export function createAlphaAndroidSignalApi(
  baseUrl: string,
  bearerToken: string,
  timeoutMs = DEFAULT_TIMEOUT_MS,
): SignalUserApi {
  return createInternalAndroidSignalApi(baseUrl, bearerToken, timeoutMs);
}

function makeInternalRouteInput(body: unknown, signal?: AbortSignal): RouteInput {
  return {
    parameters: new Map(),
    query: new Map(),
    headers: new Map(),
    body,
    signal: signal ?? new AbortController().signal,
  };
}

function readStage(reply: unknown): string | undefined {
  const body = asRecord(asRecord(reply).body);
  return readStr(asRecord(body.auth), "stage");
}

function settingString(context: ModuleContext, key: string): string {
  const envVal = context.launch.environment?.[key];
  if (typeof envVal === "string" && envVal.trim() !== "") return envVal.trim();
  const rtVal = context.runtime.getSetting(key);
  return typeof rtVal === "string" ? rtVal.trim() : typeof rtVal === "number" ? String(rtVal) : "";
}

/**
 * Hosted Signal module wrapper used by Alpha's agent entry.
 * When `ALPHA_SIGNAL_BRIDGE_URL` and `ALPHA_SIGNAL_BRIDGE_TOKEN` are present in the launch environment,
 * replaces the upstream partial loopback stub with `createAlphaAndroidSignalApi` and keeps the
 * `@elizaos/plugin-signal` state machine synchronized with `AlphaSignalBridge`'s real `libsignal` status
 * and arbitrary file attachment MIME types.
 * @public
 */
export function withAlphaSignalAndroidBridge(
  defaultModule: ModuleFactory<never>,
  moduleWith: (options?: SignalAccountOptions) => ModuleFactory<never>,
): ModuleFactory<never> {
  return (context: ModuleContext) => {
    const bridgeUrl = settingString(context, "ALPHA_SIGNAL_BRIDGE_URL");
    const bridgeToken = settingString(context, "ALPHA_SIGNAL_BRIDGE_TOKEN");
    if (bridgeUrl === "" || bridgeToken === "") {
      return defaultModule(context);
    }

    const api = createInternalAndroidSignalApi(bridgeUrl, bridgeToken);
    return Effect.map(moduleWith({ api })(context), (built): AgentModule => {
      const originalRoutes = built.plugin.routes ?? [];
      const routeByKey = new Map<string, LocalRoute>(
        originalRoutes.map((route) => [`${route.method} ${route.path}`, route]),
      );

      const originalStatus = routeByKey.get("GET /api/signal/account/status");
      const originalStartQr = routeByKey.get("POST /api/signal/account/sign-in/qr");
      const originalLinkStart = routeByKey.get("POST /api/signal/account/link/start");
      const originalLinkConfirm = routeByKey.get("POST /api/signal/account/link/confirm");
      const originalSignOut = routeByKey.get("POST /api/signal/account/sign-out");
      const originalUpload = routeByKey.get("POST /api/signal/account/attachments");

      let signedOutExplicitly = false;
      let lastDeviceName = "Alpha Phone";
      let syncInFlight: Promise<RouteReply> | undefined;

      async function reconcileStatus(input: RouteInput): Promise<RouteReply> {
        if (originalStatus === undefined) return { status: 404, body: { error: "not_found" } };
        if (syncInFlight !== undefined) return syncInFlight;
        const work: Promise<RouteReply> = (async () => {
          const initial = await originalStatus.handler(input);
          const stage = readStage(initial);
          if (stage === "LinkSecondaryQr" || stage === "LinkSecondaryNaming") {
            const bridge = await api.probeBridgeStatus(input.signal).catch(() => undefined);
            if (bridge !== undefined && bridge.connected && bridge.aci !== undefined && originalLinkConfirm !== undefined) {
              const confirmed = await originalLinkConfirm.handler(
                makeInternalRouteInput({ deviceName: bridge.deviceName ?? lastDeviceName }, input.signal),
              );
              if (asRecord(confirmed).status === 200) return confirmed;
            }
            return initial;
          }
          if ((stage === "SignedOut" || stage === "ModeChoice") && !signedOutExplicitly && !api.isAutoAdoptSuppressed()) {
            const bridge = await api.probeBridgeStatus(input.signal).catch(() => undefined);
            if (
              bridge !== undefined
              && bridge.connected
              && bridge.aci !== undefined
              && originalStartQr !== undefined
              && originalLinkConfirm !== undefined
            ) {
              const resolvedName = bridge.deviceName ?? lastDeviceName;
              api.beginAdoptExisting();
              try {
                await originalStartQr.handler(makeInternalRouteInput({ deviceName: resolvedName }, input.signal));
              } finally {
                api.endAdoptExisting();
              }
              const confirmed = await originalLinkConfirm.handler(
                makeInternalRouteInput({ deviceName: resolvedName }, input.signal),
              );
              if (asRecord(confirmed).status === 200) return confirmed;
            }
          }
          return initial;
        })();
        syncInFlight = work;
        try {
          return await work;
        } finally {
          if (syncInFlight === work) syncInFlight = undefined;
        }
      }

      const wrappedRoutes: LocalRoute[] = originalRoutes.map((route): LocalRoute => {
        if (route === originalStatus) {
          return { ...route, handler: (input) => reconcileStatus(input) };
        }
        if (route === originalStartQr || route === originalLinkStart) {
          return {
            ...route,
            handler: async (input) => {
              signedOutExplicitly = false;
              const requested = readStr(asRecord(input.body), "deviceName");
              if (requested !== undefined) lastDeviceName = requested;
              return route.handler(input);
            },
          };
        }
        if (route === originalSignOut) {
          return {
            ...route,
            handler: async (input) => {
              const failed = await api.disconnect(input.signal).then(() => undefined, (cause: unknown) => cause ?? "failed");
              if (failed !== undefined) {
                const code = failed instanceof SignalWireError ? failed.code : "BRIDGE_UNREACHABLE";
                return { status: 502, body: { error: { code, message: `Signal operation failed (${code}).` } } };
              }
              signedOutExplicitly = true;
              return route.handler(input);
            },
          };
        }
        if (route === originalUpload) {
          return {
            ...route,
            handler: (input) => {
              const rec = asRecord(input.body);
              const rawMime = readStr(rec, "mime");
              if (rawMime !== undefined && !isWireMime(rawMime)) {
                return api.withUploadMime(rawMime, readRawStr(rec, "base64") ?? "", readStr(rec, "fileName"), () =>
                  route.handler({ ...input, body: { ...rec, mime: normalizeWireMime(rawMime) } }),
                );
              }
              return route.handler(input);
            },
          };
        }
        return route;
      });

      const originalInit = built.plugin.init;
      return {
        ...built,
        plugin: {
          ...built.plugin,
          routes: wrappedRoutes,
          init: async (config, started) => {
            if (originalInit !== undefined) await originalInit(config, started);
            void reconcileStatus(makeInternalRouteInput(undefined)).catch(() => undefined);
          },
        },
      };
    });
  };
}
