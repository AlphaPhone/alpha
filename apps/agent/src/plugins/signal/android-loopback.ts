// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import http from "node:http";
import { asRecord, readBoolean, readNumber, readString } from "../types.ts";
import {
  SIGNAL_MAX_READ_LIMIT,
  type SignalAttachment,
  type SignalAttachmentData,
  type SignalBackend,
  type SignalChat,
  type SignalConnectionState,
  type SignalDisconnectOptions,
  type SignalDisconnectResult,
  SignalError,
  type SignalLimitOptions,
  type SignalLinkStartOptions,
  type SignalLinkStartResult,
  type SignalMessage,
  type SignalMessagesOptions,
  type SignalOutboundAttachment,
  type SignalSearchResult,
  type SignalSendResult,
  type SignalStatus,
  clampLimit,
  requireAttachmentId,
  requireMediaSendInputs,
  requireSendInputs,
} from "./types.ts";

const DEFAULT_TIMEOUT_MS = 15_000;
const MEDIA_TIMEOUT_MS = 30_000;
const MAX_RESPONSE_BYTES = 12 * 1024 * 1024;
const VALID_STATES = new Set<SignalConnectionState>(["disconnected", "linking", "connected", "error"]);

/** Configuration for the Android Headless Core loopback Signal bridge client. */
export interface AndroidLoopbackSignalConfig {
  readonly baseUrl: string;
  readonly token: string;
  readonly timeoutMs?: number;
}

function parseLoopbackUrl(raw: string): URL {
  let parsed: URL;
  try {
    parsed = new URL(raw.trim());
  } catch {
    throw new SignalError(500, "SIGNAL_INVALID_BRIDGE_URL", "ALPHA_SIGNAL_BRIDGE_URL is not a valid URL.");
  }
  if (parsed.protocol !== "http:" || parsed.hostname !== "127.0.0.1" || parsed.username !== "" || parsed.password !== "") {
    throw new SignalError(500, "SIGNAL_INVALID_BRIDGE_URL", "ALPHA_SIGNAL_BRIDGE_URL must target http://127.0.0.1:<port> with no credentials.");
  }
  const port = Number(parsed.port);
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new SignalError(500, "SIGNAL_INVALID_BRIDGE_URL", "ALPHA_SIGNAL_BRIDGE_URL must include an explicit loopback port.");
  }
  return parsed;
}

function readNullableString(record: Record<string, unknown>, key: string): string | null {
  const value = record[key];
  return typeof value === "string" ? value : null;
}

function readNullableNumber(record: Record<string, unknown>, key: string): number | null {
  const value = record[key];
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function decodeStatus(raw: unknown): SignalStatus {
  const record = asRecord(raw);
  const stateRaw = readString(record, "state") ?? "disconnected";
  const state: SignalConnectionState = VALID_STATES.has(stateRaw as SignalConnectionState)
    ? (stateRaw as SignalConnectionState)
    : "error";
  return {
    state,
    connected: readBoolean(record, "connected") === true,
    linking: readBoolean(record, "linking") === true,
    aci: readNullableString(record, "aci"),
    pni: readNullableString(record, "pni"),
    number: readNullableString(record, "number"),
    deviceId: readNullableNumber(record, "deviceId"),
    deviceName: readNullableString(record, "deviceName"),
    provisioningUri: readNullableString(record, "provisioningUri"),
    chatCount: Math.max(0, Math.trunc(readNumber(record, "chatCount") ?? 0)),
    unreadCount: Math.max(0, Math.trunc(readNumber(record, "unreadCount") ?? 0)),
    websocketConnected: readBoolean(record, "websocketConnected") === true,
    lastSyncAt: readNullableNumber(record, "lastSyncAt"),
    error: readNullableString(record, "error"),
  };
}

function decodeChat(raw: unknown): SignalChat | undefined {
  const record = asRecord(raw);
  const id = readString(record, "id");
  const title = readString(record, "title");
  if (id === undefined || title === undefined) return undefined;
  const type = readString(record, "type") === "group" ? "group" : "direct";
  return {
    id,
    type,
    title,
    number: readNullableString(record, "number"),
    aci: readNullableString(record, "aci"),
    lastMessage: readNullableString(record, "lastMessage"),
    lastMessageAt: readNullableNumber(record, "lastMessageAt"),
    unreadCount: Math.max(0, Math.trunc(readNumber(record, "unreadCount") ?? 0)),
  };
}

function decodeAttachment(raw: unknown): SignalAttachment | undefined {
  const record = asRecord(raw);
  const id = readString(record, "id");
  const contentType = readString(record, "contentType");
  if (id === undefined || contentType === undefined) return undefined;
  return {
    id,
    contentType,
    fileName: readNullableString(record, "fileName"),
    size: Math.max(0, Math.trunc(readNumber(record, "size") ?? 0)),
    width: Math.max(0, Math.trunc(readNumber(record, "width") ?? 0)),
    height: Math.max(0, Math.trunc(readNumber(record, "height") ?? 0)),
    caption: readNullableString(record, "caption"),
    cdnNumber: Math.max(0, Math.trunc(readNumber(record, "cdnNumber") ?? 0)),
    cached: readBoolean(record, "cached") === true,
  };
}

function decodeMessage(raw: unknown): SignalMessage | undefined {
  const record = asRecord(raw);
  const id = readString(record, "id");
  const chatId = readString(record, "chatId");
  const senderId = readString(record, "senderId");
  const text = typeof record.text === "string" ? record.text : undefined;
  const timestamp = readNumber(record, "timestamp");
  if (id === undefined || chatId === undefined || senderId === undefined || text === undefined || timestamp === undefined) {
    return undefined;
  }
  const direction = readString(record, "direction") === "outbound" ? "outbound" : "inbound";
  const rawAttachments = Array.isArray(record.attachments) ? record.attachments : [];
  const attachments: SignalAttachment[] = [];
  for (const entry of rawAttachments) {
    const parsed = decodeAttachment(entry);
    if (parsed !== undefined) attachments.push(parsed);
  }
  return {
    id,
    chatId,
    senderId,
    senderName: readString(record, "senderName") ?? senderId,
    direction,
    text,
    timestamp: Math.trunc(timestamp),
    read: readBoolean(record, "read") === true,
    ...(attachments.length === 0 ? {} : { attachments }),
  };
}

function decodeSearchResult(raw: unknown): SignalSearchResult | undefined {
  const record = asRecord(raw);
  const chatId = readString(record, "chatId");
  const messageId = readString(record, "messageId");
  const senderId = readString(record, "senderId");
  const text = typeof record.text === "string" ? record.text : undefined;
  const timestamp = readNumber(record, "timestamp");
  if (chatId === undefined || messageId === undefined || senderId === undefined || text === undefined || timestamp === undefined) {
    return undefined;
  }
  return {
    chatId,
    chatTitle: readString(record, "chatTitle") ?? chatId,
    messageId,
    senderId,
    senderName: readString(record, "senderName") ?? senderId,
    text,
    timestamp: Math.trunc(timestamp),
  };
}

/**
 * Authenticated `127.0.0.1` loopback HTTP client for Android Headless Core's `AlphaSignalBridge`.
 * Enforces explicit loopback `Host`, `Authorization: Bearer <token>`, and omits `Origin`.
 */
export class AndroidLoopbackSignalBackend implements SignalBackend {
  readonly kind = "android-loopback" as const;
  private readonly hostHeader: string;
  private readonly port: number;
  private readonly basePath: string;
  private readonly token: string;
  private readonly timeoutMs: number;

  constructor(config: AndroidLoopbackSignalConfig) {
    const url = parseLoopbackUrl(config.baseUrl);
    const token = config.token.trim();
    if (token.length < 16) {
      throw new SignalError(500, "SIGNAL_INVALID_BRIDGE_TOKEN", "ALPHA_SIGNAL_BRIDGE_TOKEN must be a non-empty bearer token.");
    }
    this.port = Number(url.port);
    this.hostHeader = `127.0.0.1:${this.port}`;
    this.basePath = url.pathname.replace(/\/+$/, "");
    this.token = token;
    this.timeoutMs = config.timeoutMs ?? DEFAULT_TIMEOUT_MS;
  }

  private requestJson(
    method: "GET" | "POST",
    endpoint: string,
    body?: Record<string, unknown>,
    signal?: AbortSignal,
    timeoutOverrideMs?: number,
  ): Promise<Record<string, unknown>> {
    const payload = body === undefined ? undefined : Buffer.from(JSON.stringify(body), "utf8");
    const requestPath = `${this.basePath}${endpoint}`;
    const timeoutMs = timeoutOverrideMs ?? this.timeoutMs;

    return new Promise<Record<string, unknown>>((resolve, reject) => {
      if (signal?.aborted) {
        reject(new SignalError(499, "ABORTED", "Signal bridge request was aborted."));
        return;
      }
      const headers: Record<string, string | number> = {
        Host: this.hostHeader,
        Authorization: `Bearer ${this.token}`,
        Accept: "application/json",
        ...(payload === undefined ? {} : { "Content-Type": "application/json", "Content-Length": payload.length }),
      };
      let settled = false;
      const onAbort = () => {
        req.destroy();
        fail(new SignalError(499, "ABORTED", "Signal bridge request was aborted."));
      };
      const succeed = (value: Record<string, unknown>) => {
        if (settled) return;
        settled = true;
        signal?.removeEventListener("abort", onAbort);
        resolve(value);
      };
      const fail = (error: SignalError) => {
        if (settled) return;
        settled = true;
        signal?.removeEventListener("abort", onAbort);
        reject(error);
      };
      const req = http.request(
        { host: "127.0.0.1", port: this.port, method, path: requestPath, headers, timeout: timeoutMs },
        (res) => {
          const chunks: Buffer[] = [];
          let totalBytes = 0;
          res.on("data", (chunk: Buffer) => {
            totalBytes += chunk.length;
            if (totalBytes > MAX_RESPONSE_BYTES) {
              req.destroy();
              fail(new SignalError(502, "BRIDGE_RESPONSE_TOO_LARGE", "Signal bridge response exceeded size limit."));
              return;
            }
            chunks.push(chunk);
          });
          res.on("error", (error) => {
            fail(new SignalError(502, "BRIDGE_UNREACHABLE", `Signal bridge response stream error: ${error.message}`));
          });
          res.on("close", () => {
            if (!settled && !res.complete) {
              fail(new SignalError(502, "BRIDGE_UNREACHABLE", "Signal bridge closed connection before completing response."));
            }
          });
          res.on("end", () => {
            const status = res.statusCode ?? 502;
            const rawText = Buffer.concat(chunks).toString("utf8");
            let parsed: Record<string, unknown>;
            try {
              parsed = asRecord(rawText.trim() === "" ? {} : JSON.parse(rawText));
            } catch {
              fail(new SignalError(502, "BRIDGE_MALFORMED_JSON", "Signal bridge returned invalid JSON."));
              return;
            }
            if (status < 200 || status >= 300 || parsed.ok === false) {
              const code = readString(parsed, "code") ?? "UPSTREAM_ERROR";
              const message = readString(parsed, "error") ?? `Signal bridge returned HTTP ${status}.`;
              fail(new SignalError(status >= 400 ? status : 502, code, message));
              return;
            }
            succeed(parsed);
          });
        },
      );
      signal?.addEventListener("abort", onAbort, { once: true });
      req.on("timeout", () => {
        req.destroy();
        fail(new SignalError(504, "BRIDGE_TIMEOUT", "Signal bridge request timed out."));
      });
      req.on("error", (error) => {
        fail(new SignalError(502, "BRIDGE_UNREACHABLE", `Signal bridge unreachable: ${error.message}`));
      });
      req.on("close", () => {
        if (!settled) {
          fail(new SignalError(502, "BRIDGE_UNREACHABLE", "Signal bridge request closed before receiving a response."));
        }
      });
      if (payload !== undefined) req.write(payload);
      req.end();
    });
  }

  async getStatus(signal?: AbortSignal): Promise<SignalStatus> {
    const body = await this.requestJson("GET", "/status", undefined, signal);
    return decodeStatus(body);
  }

  async startLink(options?: SignalLinkStartOptions, signal?: AbortSignal): Promise<SignalLinkStartResult> {
    const requestBody: Record<string, unknown> = {};
    if (options?.deviceName !== undefined && options.deviceName.trim() !== "") {
      requestBody.deviceName = options.deviceName.trim();
    }
    if (options?.timeoutMs !== undefined && Number.isFinite(options.timeoutMs) && options.timeoutMs > 0) {
      requestBody.timeoutMs = Math.trunc(options.timeoutMs);
    }
    const body = await this.requestJson("POST", "/link/start", requestBody, signal, Math.max(this.timeoutMs, options?.timeoutMs ?? 0));
    const provisioningUuid = readString(body, "provisioningUuid");
    const provisioningUri = readString(body, "provisioningUri");
    const deviceName = readString(body, "deviceName");
    const expiresAt = readNumber(body, "expiresAt");
    if (provisioningUuid === undefined || provisioningUri === undefined || deviceName === undefined || expiresAt === undefined) {
      throw new SignalError(502, "BRIDGE_MALFORMED_RESPONSE", "Signal bridge link/start response is incomplete.");
    }
    return {
      state: "linking",
      provisioningUuid,
      provisioningUri,
      deviceName,
      expiresAt: Math.trunc(expiresAt),
    };
  }

  async listChats(options?: SignalLimitOptions, signal?: AbortSignal): Promise<readonly SignalChat[]> {
    const limit = clampLimit(options?.limit, SIGNAL_MAX_READ_LIMIT);
    const body = await this.requestJson("GET", `/chats?limit=${limit}`, undefined, signal);
    const rawList = Array.isArray(body.chats) ? body.chats : [];
    const chats: SignalChat[] = [];
    for (const entry of rawList) {
      const chat = decodeChat(entry);
      if (chat !== undefined) chats.push(chat);
    }
    return chats;
  }

  async getMessages(chatId: string, options?: SignalMessagesOptions, signal?: AbortSignal): Promise<readonly SignalMessage[]> {
    const trimmed = chatId.trim();
    if (trimmed === "") throw new SignalError(400, "INVALID_ARGUMENT", "chatId is required.");
    const limit = clampLimit(options?.limit, SIGNAL_MAX_READ_LIMIT);
    const params = new URLSearchParams({ limit: String(limit) });
    if (options?.before !== undefined && Number.isFinite(options.before) && options.before > 0) {
      params.set("before", String(Math.trunc(options.before)));
    }
    const body = await this.requestJson("GET", `/chats/${encodeURIComponent(trimmed)}/messages?${params.toString()}`, undefined, signal);
    const rawList = Array.isArray(body.messages) ? body.messages : [];
    const messages: SignalMessage[] = [];
    for (const entry of rawList) {
      const message = decodeMessage(entry);
      if (message !== undefined) messages.push(message);
    }
    return messages;
  }

  async searchMessages(query: string, options?: SignalLimitOptions, signal?: AbortSignal): Promise<readonly SignalSearchResult[]> {
    const trimmed = query.trim();
    if (trimmed === "") throw new SignalError(400, "INVALID_ARGUMENT", "Search query is required.");
    const limit = clampLimit(options?.limit, 25);
    const params = new URLSearchParams({ q: trimmed, limit: String(limit) });
    const body = await this.requestJson("GET", `/search?${params.toString()}`, undefined, signal);
    const rawList = Array.isArray(body.results) ? body.results : [];
    const results: SignalSearchResult[] = [];
    for (const entry of rawList) {
      const hit = decodeSearchResult(entry);
      if (hit !== undefined) results.push(hit);
    }
    return results;
  }

  async sendMessage(chatId: string, text: string, signal?: AbortSignal): Promise<SignalSendResult> {
    const validated = requireSendInputs(chatId, text);
    const body = await this.requestJson("POST", "/send", { chatId: validated.chatId, text: validated.text }, signal);
    const message = decodeMessage(body.message);
    if (body.sent !== true || message === undefined) {
      throw new SignalError(502, "BRIDGE_MALFORMED_RESPONSE", "Signal bridge send response is incomplete.");
    }
    return { sent: true, message };
  }

  async sendMediaMessage(
    chatId: string,
    text: string,
    attachments: readonly SignalOutboundAttachment[],
    signal?: AbortSignal,
  ): Promise<SignalSendResult> {
    const validated = requireMediaSendInputs(chatId, text, attachments);
    const body = await this.requestJson(
      "POST",
      "/send-media",
      {
        chatId: validated.chatId,
        text: validated.text,
        attachments: validated.attachments,
      },
      signal,
      Math.max(this.timeoutMs, MEDIA_TIMEOUT_MS),
    );
    const message = decodeMessage(body.message);
    if (body.sent !== true || message === undefined) {
      throw new SignalError(502, "BRIDGE_MALFORMED_RESPONSE", "Signal bridge media send response is incomplete.");
    }
    return { sent: true, message };
  }

  async getAttachment(attachmentId: string, signal?: AbortSignal): Promise<SignalAttachmentData> {
    const safeId = requireAttachmentId(attachmentId);
    const body = await this.requestJson(
      "GET",
      `/attachments/${encodeURIComponent(safeId)}`,
      undefined,
      signal,
      Math.max(this.timeoutMs, MEDIA_TIMEOUT_MS),
    );
    const attachment = decodeAttachment(body.attachment);
    const dataBase64 = readString(body, "dataBase64");
    if (attachment === undefined || dataBase64 === undefined) {
      throw new SignalError(502, "BRIDGE_MALFORMED_RESPONSE", "Signal bridge attachment response is incomplete.");
    }
    return { attachment, dataBase64 };
  }

  async disconnect(options?: SignalDisconnectOptions, signal?: AbortSignal): Promise<SignalDisconnectResult> {
    const wipe = options?.wipe !== false;
    const body = await this.requestJson("POST", "/disconnect", { wipe }, signal);
    return {
      state: "disconnected",
      wiped: readBoolean(body, "wiped") === true,
    };
  }

  dispose(): Promise<void> {
    return Promise.resolve();
  }
}
