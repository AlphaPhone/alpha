import {
  asRecord,
  asString,
  createEmulatorServer,
  sendJson,
  type FaultRuleInput,
  type RecordedRequest,
  type RunningEmulator,
} from "vibestack/emulate";

export interface PostedChatMessage {
  readonly id: string;
  readonly handle: string;
  readonly text: string;
  readonly namespace: string;
}

export interface ChatEmulatorState {
  messages: PostedChatMessage[];
  nextId: number;
}

export interface ChatHttpResponse {
  readonly status: number;
  readonly retryAfter?: number;
  readonly body: unknown;
}

export async function startChatEmulator(): Promise<RunningEmulator<ChatEmulatorState>> {
  return createEmulatorServer<ChatEmulatorState>({
    createInitial: () => ({
      messages: [],
      nextId: 1,
    }),
    onRequest: (req, res, ctx) => {
      const state = ctx.getState();

      if (req.method === "POST" && req.pathname === "/v1/chat/messages") {
        const body = asRecord(req.body);
        const handle = asString(body?.handle);
        const text = asString(body?.text);
        if (!handle || !text) {
          sendJson(res, 400, { error: "invalid_chat_message" });
          return;
        }
        const entry: PostedChatMessage = {
          id: `msg_${state.nextId}`,
          handle,
          text,
          namespace: ctx.namespace,
        };
        state.nextId += 1;
        state.messages.push(entry);
        sendJson(res, 201, { ok: true, message: entry });
        return;
      }

      if (req.method === "GET" && req.pathname === "/v1/chat/messages") {
        sendJson(res, 200, { messages: state.messages });
        return;
      }

      sendJson(res, 404, { error: "not_found", path: req.pathname });
    },
  });
}

async function requestJson(
  origin: string,
  method: "GET" | "POST",
  pathname: string,
  body?: unknown,
  headers?: Readonly<Record<string, string>>,
): Promise<ChatHttpResponse> {
  const res = await fetch(`${origin}${pathname}`, {
    method,
    headers: {
      ...(body !== undefined ? { "content-type": "application/json" } : {}),
      ...headers,
    },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  });
  const retryAfterHeader = res.headers.get("retry-after");
  const retryAfter = retryAfterHeader ? Number(retryAfterHeader) : undefined;
  const parsedBody = await res.json();
  return {
    status: res.status,
    ...(retryAfter !== undefined && Number.isFinite(retryAfter) ? { retryAfter } : {}),
    body: parsedBody,
  };
}

export async function postChatWebhook(
  origin: string,
  handle: string,
  text: string,
  namespace?: string,
): Promise<ChatHttpResponse> {
  return requestJson(
    origin,
    "POST",
    "/v1/chat/messages",
    { handle, text },
    namespace ? { "x-vibestack-namespace": namespace } : undefined,
  );
}

export async function armChatFault(origin: string, fault: FaultRuleInput): Promise<void> {
  const res = await requestJson(origin, "POST", "/__control/fault", fault);
  if (res.status !== 200) {
    throw new Error(`failed to arm chat fault (${res.status})`);
  }
}

export async function listChatControlRequests(
  origin: string,
  query = "",
): Promise<readonly RecordedRequest[]> {
  const suffix = query ? `?${query}` : "";
  const res = await requestJson(origin, "GET", `/__control/requests${suffix}`);
  const requests = asRecord(res.body)?.requests;
  if (res.status !== 200 || !Array.isArray(requests)) {
    throw new Error(`failed to read chat control requests (${res.status})`);
  }
  return requests as readonly RecordedRequest[];
}

export async function listPostedChatMessages(
  origin: string,
  namespace?: string,
): Promise<readonly PostedChatMessage[]> {
  const res = await requestJson(
    origin,
    "GET",
    "/v1/chat/messages",
    undefined,
    namespace ? { "x-vibestack-namespace": namespace } : undefined,
  );
  const messages = asRecord(res.body)?.messages;
  if (res.status !== 200 || !Array.isArray(messages)) {
    throw new Error(`failed to read posted chat messages (${res.status})`);
  }
  return messages as readonly PostedChatMessage[];
}
