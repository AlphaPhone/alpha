// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import { type AgentAction, asRecord, readString } from "./types.ts";

const TELEGRAM_CHAT_TARGET_ACTIONS = new Set([
  "TELEGRAM_READ_MESSAGES",
  "TELEGRAM_SEARCH_MESSAGES",
  "TELEGRAM_SEND_MESSAGE",
]);

const TELEGRAM_STATUS_PATH = "/api/telegram/account/status";
const SAVED_MESSAGES_QUERY = /^(?:my\s+)?saved\s+messages(?:\s+(?:chat|folder|thread))?$/iu;
const POSITIVE_USER_ID = /^[1-9][0-9]{0,15}$/u;
const USER_PEER_KEY = /^user:[1-9][0-9]{0,15}$/u;

const wrappedTelegramActions = new WeakSet<AgentAction>();

/** Returns true when a Telegram chat selector names the owner's Saved Messages self-chat. */
export function isSavedMessagesQuery(raw: string | undefined): boolean {
  if (raw === undefined) return false;
  const normalized = raw.trim().replace(/^["'“”]+|["'“”]+$/gu, "").replace(/\s+/gu, " ");
  return normalized !== "" && SAVED_MESSAGES_QUERY.test(normalized);
}

function peerKeyFromNumericId(raw: unknown): string | undefined {
  if (typeof raw === "number" && Number.isSafeInteger(raw) && raw > 0) {
    return `user:${raw}`;
  }
  if (typeof raw === "string") {
    const trimmed = raw.trim();
    if (POSITIVE_USER_ID.test(trimmed)) return `user:${trimmed}`;
    if (USER_PEER_KEY.test(trimmed)) return trimmed;
  }
  return undefined;
}

async function resolveSelfPeerFromStatusRoute(plugin: AgentPlugin): Promise<string | undefined> {
  const routes = plugin.routes as readonly {
    readonly method?: string;
    readonly path?: string;
    readonly handler?: (input: unknown) => Promise<unknown> | unknown;
  }[] | undefined;
  const statusRoute = routes?.find(
    (route) => route.method === "GET" && route.path === TELEGRAM_STATUS_PATH && typeof route.handler === "function",
  );
  if (statusRoute?.handler === undefined) return undefined;
  try {
    const rawReply = await statusRoute.handler({ method: "GET", path: TELEGRAM_STATUS_PATH, query: {}, headers: {} });
    let body: Record<string, unknown>;
    if (rawReply instanceof Response) {
      if (!rawReply.ok) return undefined;
      body = asRecord(await rawReply.json());
    } else {
      const replyRec = asRecord(rawReply);
      const status = typeof replyRec.status === "number" ? replyRec.status : 200;
      if (status < 200 || status >= 300) return undefined;
      body = asRecord(replyRec.body ?? replyRec);
    }
    const auth = asRecord(body.auth);
    if (auth.stage !== "Authenticated") return undefined;
    const user = asRecord(body.user);
    return peerKeyFromNumericId(user.id);
  } catch {
    return undefined;
  }
}

/**
 * Wrap `@elizaos/plugin-telegram` chat-targeted actions so queries for "Saved Messages" resolve
 * strictly via the authoritative signed-in `GET /api/telegram/account/status` self `user.id`
 * (`user:<selfId>`) instead of failing Telegram MTProto `contacts.search("Saved Messages")` or
 * ever matching an external contact whose display name is "Saved Messages".
 * @public main.vibe imports it by name in the generated host entry.
 */
export function withTelegramSavedMessages<M extends { readonly plugin: AgentPlugin }>(module: M): M {
  const actions = module.plugin.actions ?? [];
  for (const entry of actions) {
    if (!TELEGRAM_CHAT_TARGET_ACTIONS.has(entry.name) || wrappedTelegramActions.has(entry)) continue;
    wrappedTelegramActions.add(entry);
    const originalHandler = entry.handler;
    entry.handler = async (runtime, message, state, options, callback, responses) => {
      const rawOptions = asRecord(options);
      const hasParameters = rawOptions.parameters !== undefined && typeof rawOptions.parameters === "object" && rawOptions.parameters !== null;
      const params = hasParameters ? asRecord(rawOptions.parameters) : rawOptions;
      const chat = readString(params, "chat");
      if (isSavedMessagesQuery(chat)) {
        const selfPeer = await resolveSelfPeerFromStatusRoute(module.plugin);
        if (selfPeer !== undefined) {
          const nextOptions = hasParameters
            ? { ...options, parameters: { ...params, chat: selfPeer } }
            : { ...options, chat: selfPeer };
          return originalHandler(runtime, message, state, nextOptions, callback, responses);
        }
      }
      return originalHandler(runtime, message, state, options, callback, responses);
    };
  }
  return module;
}
