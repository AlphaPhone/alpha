// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { type AgentRoute, asRecord, readBoolean, readNumber, readRawString, readString } from "../types.ts";
import type { SignalCoordinator } from "./coordinator.ts";
import {
  SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE,
  SIGNAL_MAX_MEDIA_BODY_BYTES,
  SIGNAL_MAX_READ_LIMIT,
  SignalError,
  type SignalOutboundAttachment,
  requireAttachmentId,
} from "./types.ts";

/** Base HTTP path prefix for resident Signal account routes (matching `/api/telegram/account`). */
export const SIGNAL_ACCOUNT_ROUTE_ROOT = "/api/signal/account";

type RouteReply = { readonly status: number; readonly body: Record<string, unknown> };

async function runRoute(work: () => Promise<Record<string, unknown>>): Promise<RouteReply> {
  try {
    return { status: 200, body: await work() };
  } catch (error) {
    if (error instanceof SignalError) {
      return { status: error.status, body: { error: { code: error.code, message: error.message } } };
    }
    const message = error instanceof Error ? error.message : "Unexpected Signal error.";
    return { status: 500, body: { error: { code: "SIGNAL_INTERNAL_ERROR", message } } };
  }
}

function queryText(query: ReadonlyMap<string, string>, key: string): string {
  return query.get(key)?.trim() ?? "";
}

function parsePositiveInt(raw: string, label: string, max: number): number {
  if (!/^[1-9][0-9]{0,6}$/.test(raw)) {
    throw new SignalError(400, "SIGNAL_INVALID_REQUEST", `The ${label} query parameter must be a positive integer.`);
  }
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value > max) {
    throw new SignalError(400, "SIGNAL_INVALID_REQUEST", `The ${label} query parameter exceeds the allowed limit.`);
  }
  return value;
}

function parseLimit(query: ReadonlyMap<string, string>, fallback: number): number {
  const raw = queryText(query, "limit");
  return raw === "" ? fallback : parsePositiveInt(raw, "limit", SIGNAL_MAX_READ_LIMIT);
}

function parseBefore(query: ReadonlyMap<string, string>): number | undefined {
  const raw = queryText(query, "before");
  if (raw === "") return undefined;
  if (!/^[1-9][0-9]{0,15}$/.test(raw)) {
    throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "The before query parameter must be an epoch millisecond timestamp.");
  }
  return Number(raw);
}

function parseOutboundAttachments(body: Record<string, unknown>): readonly SignalOutboundAttachment[] {
  const rawItems: Record<string, unknown>[] = [];
  if (Array.isArray(body.attachments)) {
    if (body.attachments.length === 0 || body.attachments.length > SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE) {
      throw new SignalError(
        400,
        "SIGNAL_INVALID_REQUEST",
        `attachments must contain between 1 and ${SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE} entries.`,
      );
    }
    for (const entry of body.attachments) {
      rawItems.push(asRecord(entry));
    }
  } else if (typeof body.dataBase64 === "string") {
    rawItems.push(body);
  } else {
    throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "attachments array or dataBase64 is required.");
  }

  const parsed: SignalOutboundAttachment[] = [];
  for (const item of rawItems) {
    const dataBase64 = readRawString(item, "dataBase64")?.trim() ?? "";
    if (dataBase64 === "") {
      throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "Each attachment requires non-empty dataBase64.");
    }
    const contentType = readString(item, "contentType") ?? "application/octet-stream";
    const fileName = readString(item, "fileName");
    const caption = readString(item, "caption");
    const width = readNumber(item, "width");
    const height = readNumber(item, "height");
    parsed.push({
      contentType,
      dataBase64,
      ...(fileName === undefined ? {} : { fileName }),
      ...(caption === undefined ? {} : { caption }),
      ...(width === undefined ? {} : { width }),
      ...(height === undefined ? {} : { height }),
    });
  }
  return parsed;
}

/**
 * HTTP routes exposed by the resident agent for the first-party Alpha Signal app (`ai.alphacompute.signal`),
 * Home unread card, and Ask Alpha proposal review surface.
 */
export function signalRoutes(coordinator: SignalCoordinator): readonly AgentRoute[] {
  return [
    {
      method: "GET",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/status`,
      handler: (input) => runRoute(async () => {
        const status = await coordinator.getStatus(input.signal);
        return { ...status, backend: coordinator.backend.kind };
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/sign-in/qr`,
      maxBodyBytes: 1024,
      handler: (input) => runRoute(async () => {
        const body = asRecord(input.body);
        const deviceName = readString(body, "deviceName");
        const timeoutMs = readNumber(body, "timeoutMs");
        const started = await coordinator.startLink(
          {
            ...(deviceName === undefined ? {} : { deviceName }),
            ...(timeoutMs === undefined ? {} : { timeoutMs }),
          },
          input.signal,
        );
        return { ...started };
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/sign-out`,
      maxBodyBytes: 256,
      handler: (input) => runRoute(async () => {
        const body = asRecord(input.body);
        const wipe = readBoolean(body, "wipe");
        const result = await coordinator.disconnect(wipe === undefined ? undefined : { wipe }, input.signal);
        return { ...result };
      }),
    },
    {
      method: "GET",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/chats`,
      query: [
        { key: "query", accepts: { kind: "any" } },
        { key: "unreadOnly", accepts: { kind: "pattern", pattern: "true|false|1|0" } },
        { key: "limit", accepts: { kind: "pattern", pattern: "[1-9][0-9]{0,2}" } },
      ],
      handler: (input) => runRoute(async () => {
        const limit = parseLimit(input.query, SIGNAL_MAX_READ_LIMIT);
        const query = queryText(input.query, "query").slice(0, 128);
        const unreadRaw = queryText(input.query, "unreadOnly");
        const unreadOnly = unreadRaw === "true" || unreadRaw === "1";
        return coordinator.listChats({ limit, query, unreadOnly }, input.signal);
      }),
    },
    {
      method: "GET",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/history`,
      query: [
        { key: "chat", accepts: { kind: "any" } },
        { key: "before", accepts: { kind: "pattern", pattern: "[1-9][0-9]{0,15}" } },
        { key: "limit", accepts: { kind: "pattern", pattern: "[1-9][0-9]{0,2}" } },
      ],
      handler: (input) => runRoute(async () => {
        const chatId = queryText(input.query, "chat");
        if (chatId === "") throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "chat query parameter is required.");
        const limit = parseLimit(input.query, SIGNAL_MAX_READ_LIMIT);
        const before = parseBefore(input.query);
        const messages = await coordinator.getMessages(
          chatId,
          { limit, ...(before === undefined ? {} : { before }) },
          input.signal,
        );
        return { chatId, messages };
      }),
    },
    {
      method: "GET",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/search`,
      query: [
        { key: "query", accepts: { kind: "any" } },
        { key: "chat", accepts: { kind: "any" } },
        { key: "limit", accepts: { kind: "pattern", pattern: "[1-9][0-9]{0,2}" } },
      ],
      handler: (input) => runRoute(async () => {
        const query = queryText(input.query, "query").slice(0, 256);
        if (query === "") throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "query parameter is required.");
        const chatId = queryText(input.query, "chat");
        const limit = parseLimit(input.query, 25);
        const results = await coordinator.searchMessages(
          query,
          { limit, ...(chatId === "" ? {} : { chatId }) },
          input.signal,
        );
        return { query, results };
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/send`,
      maxBodyBytes: 16_384,
      handler: (input) => runRoute(async () => {
        const body = asRecord(input.body);
        const chatId = readString(body, "chat") ?? readString(body, "chatId");
        const text = readString(body, "text");
        if (chatId === undefined || text === undefined) {
          throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "chat and text are required.");
        }
        const sent = await coordinator.sendDirect(chatId, text, input.signal);
        return { ...sent };
      }),
    },
    {
      method: "GET",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/media`,
      query: [
        { key: "id", accepts: { kind: "pattern", pattern: "[A-Za-z0-9_-]{1,128}" } },
      ],
      handler: (input) => runRoute(async () => {
        const rawId = queryText(input.query, "id");
        if (rawId === "") throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "id query parameter is required.");
        const id = requireAttachmentId(rawId);
        const media = await coordinator.getAttachment(id, input.signal);
        return { ...media };
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/send-media`,
      maxBodyBytes: SIGNAL_MAX_MEDIA_BODY_BYTES,
      handler: (input) => runRoute(async () => {
        const body = asRecord(input.body);
        const chatId = readString(body, "chat") ?? readString(body, "chatId");
        if (chatId === undefined) {
          throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "chat is required.");
        }
        const text = readRawString(body, "text") ?? "";
        const attachments = parseOutboundAttachments(body);
        const sent = await coordinator.sendDirectMedia(chatId, text, attachments, input.signal);
        return { ...sent };
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/front`,
      maxBodyBytes: 256,
      handler: (input) => runRoute(() => {
        const body = asRecord(input.body);
        const raw = readRawString(body, "chat");
        if (raw === undefined) throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "chat string is required.");
        return Promise.resolve({ chat: coordinator.setFrontChat(raw) });
      }),
    },
    {
      method: "GET",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals`,
      handler: () => runRoute(() => {
        const pending = coordinator.getPendingProposal();
        return Promise.resolve(pending === undefined ? {} : { pending });
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals/approve`,
      maxBodyBytes: 256,
      handler: (input) => runRoute(async () => {
        const body = asRecord(input.body);
        const id = readNumber(body, "id");
        const revision = readNumber(body, "revision");
        if (id === undefined || revision === undefined || !Number.isInteger(id) || !Number.isInteger(revision) || id <= 0 || revision <= 0) {
          throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "Positive integer id and revision are required.");
        }
        const decision = await coordinator.approveProposal(id, revision, input.signal);
        return { ...decision };
      }),
    },
    {
      method: "POST",
      path: `${SIGNAL_ACCOUNT_ROUTE_ROOT}/proposals/decline`,
      maxBodyBytes: 256,
      handler: (input) => runRoute(() => {
        const body = asRecord(input.body);
        const id = readNumber(body, "id");
        if (id === undefined || !Number.isInteger(id) || id <= 0) {
          throw new SignalError(400, "SIGNAL_INVALID_REQUEST", "Positive integer id is required.");
        }
        const decision = coordinator.declineProposal(id);
        return Promise.resolve({ ...decision });
      }),
    },
  ];
}
