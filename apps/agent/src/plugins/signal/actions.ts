// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { OWNER_EXCLUSIVE_DISCLOSURE_GATE } from "@elizaos/core";
import { type AgentAction, type AgentProvider, asRecord, readBoolean, readNumber, readString } from "../types.ts";
import type { SignalCoordinator } from "./coordinator.ts";
import {
  SIGNAL_MAX_READ_LIMIT,
  type SignalChat,
  SignalError,
  type SignalMessage,
} from "./types.ts";

/** Eliza action name for listing the owner's Signal conversations. */
export const SIGNAL_LIST_CHATS_ACTION = "SIGNAL_LIST_CHATS";

/** Eliza action name for reading messages in one Signal conversation. */
export const SIGNAL_READ_MESSAGES_ACTION = "SIGNAL_READ_MESSAGES";

/** Eliza action name for searching Signal messages. */
export const SIGNAL_SEARCH_MESSAGES_ACTION = "SIGNAL_SEARCH_MESSAGES";

/** Eliza action name for proposing an approval-gated Signal send. */
export const SIGNAL_SEND_MESSAGE_ACTION = "SIGNAL_SEND_MESSAGE";

/** Dynamic provider name summarizing the owner's Signal connection and unread state. */
export const SIGNAL_PROVIDER_NAME = "SIGNAL_ACCOUNT";

const SIGNAL_CONTEXTS = ["general", "signal"];

function refusal(text: string, code: string) {
  return {
    success: false as const,
    text,
    userFacingText: text,
    verifiedUserFacing: true,
    data: { refusal: code },
  };
}

function errorToRefusal(error: unknown) {
  if (error instanceof SignalError) {
    if (error.code === "NOT_LINKED") {
      return refusal("Signal is not linked on this phone. Open Signal on the phone and scan the QR code to link your account, then ask again.", error.code);
    }
    if (error.code === "SIGNAL_BRIDGE_UNCONFIGURED" || error.code === "SIGNAL_LIBSIGNAL_UNAVAILABLE") {
      return refusal("Signal is not available on this device right now.", error.code);
    }
    return refusal(error.message, error.code);
  }
  return refusal("Signal could not be reached right now. Try again shortly.", "SIGNAL_UNREACHABLE");
}

function validateLimit(raw: number | undefined, fallback: number): number | undefined {
  if (raw === undefined) return fallback;
  if (!Number.isInteger(raw) || raw < 1 || raw > SIGNAL_MAX_READ_LIMIT) return undefined;
  return raw;
}

function formatChatLine(chat: SignalChat): string {
  const unreadPart = chat.unreadCount > 0 ? `, ${chat.unreadCount} unread` : "";
  const whenPart = chat.lastMessageAt === null ? "" : `; latest ${new Date(chat.lastMessageAt).toISOString()}`;
  const previewPart = chat.lastMessage === null || chat.lastMessage === "" ? "" : `: ${chat.lastMessage.slice(0, 120)}`;
  return `${chat.title} [${chat.id}] ${chat.type}${unreadPart}${whenPart}${previewPart}`;
}

function formatMessageLine(msg: SignalMessage): string {
  const who = msg.direction === "outbound" ? "Owner" : msg.senderName;
  let content = msg.text;
  if (content === "" && msg.attachments !== undefined && msg.attachments.length > 0) {
    const labels = msg.attachments.map((att) =>
      att.contentType.toLowerCase().startsWith("image/")
        ? "[Photo]"
        : (att.fileName !== null && att.fileName !== "" ? `[File: ${att.fileName}]` : "[File]"),
    );
    content = labels.join(" ");
  }
  return `${who} (${new Date(msg.timestamp).toISOString()}) [${msg.id}]: ${content === "" ? "(no text)" : content}`;
}

async function ensureConnected(coordinator: SignalCoordinator) {
  const status = await coordinator.getStatus();
  if (!status.connected) {
    return refusal("Signal is not linked on this phone. Open Signal on the phone and scan the QR code to link your account, then ask again.", "NOT_LINKED");
  }
  return undefined;
}

async function resolveChatOrRefuse(
  coordinator: SignalCoordinator,
  named: string,
): Promise<{ readonly ok: true; readonly chat: SignalChat } | { readonly ok: false; readonly response: ReturnType<typeof refusal> }> {
  const found = await coordinator.resolveChat(named);
  if (found.kind === "none") {
    return { ok: false, response: refusal(`No Signal chat or person matches ${JSON.stringify(named)}.`, "no-chat") };
  }
  if (found.kind === "several") {
    return {
      ok: false,
      response: refusal(`More than one Signal chat matches ${JSON.stringify(named)}: ${found.titles.join(", ")}. Say which one.`, "several-chats"),
    };
  }
  return { ok: true, chat: found.chat };
}

function limitParameter(description: string): NonNullable<AgentAction["parameters"]>[number] {
  return { name: "limit", description, required: false, schema: { type: "number" } };
}

function chatParameter(description: string, required: boolean): NonNullable<AgentAction["parameters"]>[number] {
  return { name: "chat", description, required, schema: { type: "string" } };
}

function makeSignalAction(
  coordinator: SignalCoordinator,
  config: {
    readonly name: string;
    readonly similes: readonly string[];
    readonly description: string;
    readonly parameters: NonNullable<AgentAction["parameters"]>;
    readonly run: (params: Record<string, unknown>) => ReturnType<AgentAction["handler"]>;
  },
): AgentAction {
  return {
    name: config.name,
    similes: [...config.similes],
    contexts: SIGNAL_CONTEXTS,
    disclosureGate: OWNER_EXCLUSIVE_DISCLOSURE_GATE,
    description: config.description,
    parameters: config.parameters,
    validate: () => Promise.resolve(true),
    handler: async (_runtime, _message, _state, options) => {
      try {
        const blocked = await ensureConnected(coordinator);
        if (blocked !== undefined) return blocked;
        return await config.run(asRecord(options?.parameters));
      } catch (error) {
        return errorToRefusal(error);
      }
    },
  };
}

/**
 * Create the 4 first-party Signal Eliza actions:
 * - Read-only: `SIGNAL_LIST_CHATS`, `SIGNAL_READ_MESSAGES`, `SIGNAL_SEARCH_MESSAGES`
 * - Strictly approval-gated: `SIGNAL_SEND_MESSAGE` (proposes for owner approval; never sends directly)
 */
export function signalActions(coordinator: SignalCoordinator): readonly AgentAction[] {
  const listChats = makeSignalAction(coordinator, {
    name: SIGNAL_LIST_CHATS_ACTION,
    similes: ["LIST_SIGNAL_CHATS", "SIGNAL_UNREAD"],
    description: "List the owner's Signal conversations newest first with unread counts and latest message preview; read-only.",
    parameters: [
      limitParameter(`Max chats to return (1-${SIGNAL_MAX_READ_LIMIT}).`),
      { name: "unreadOnly", description: "When true, return only chats with unread messages.", required: false, schema: { type: "boolean" } },
      { name: "query", description: "Optional filter by contact name, group title, or phone number.", required: false, schema: { type: "string" } },
    ],
    run: async (params) => {
      const limit = validateLimit(readNumber(params, "limit"), 25);
      if (limit === undefined) return refusal(`Say how many Signal chats to read, from 1 to ${SIGNAL_MAX_READ_LIMIT}.`, "bounds");
      const { chats, totalUnread } = await coordinator.listChats({
        limit,
        unreadOnly: readBoolean(params, "unreadOnly") === true,
        query: readString(params, "query"),
      });
      return {
        success: true,
        text: chats.length === 0 ? "No Signal chats match." : chats.map(formatChatLine).join("\n"),
        data: { chats, totalUnread },
      };
    },
  });

  const readMessages = makeSignalAction(coordinator, {
    name: SIGNAL_READ_MESSAGES_ACTION,
    similes: ["READ_SIGNAL", "SIGNAL_HISTORY"],
    description: "Read the newest messages of one Signal conversation named by contact title, group title, phone number, ACI, or chat ID; read-only.",
    parameters: [
      chatParameter("Signal contact name, group title, phone number, ACI, or chat ID.", true),
      limitParameter(`Max messages to return (1-${SIGNAL_MAX_READ_LIMIT}).`),
    ],
    run: async (params) => {
      const named = readString(params, "chat") ?? "";
      if (named === "") return refusal("Say which Signal chat or person to read.", "missing-chat");
      const limit = validateLimit(readNumber(params, "limit"), 25);
      if (limit === undefined) return refusal(`Say how many Signal messages to read, from 1 to ${SIGNAL_MAX_READ_LIMIT}.`, "bounds");
      const resolved = await resolveChatOrRefuse(coordinator, named);
      if (!resolved.ok) return resolved.response;
      const messages = await coordinator.getMessages(resolved.chat.id, { limit });
      return {
        success: true,
        text: messages.length === 0
          ? `No messages in ${resolved.chat.title}.`
          : `${resolved.chat.title}:\n${messages.map(formatMessageLine).join("\n")}`,
        data: { chatId: resolved.chat.id, chatTitle: resolved.chat.title, messages },
      };
    },
  });

  const searchMessages = makeSignalAction(coordinator, {
    name: SIGNAL_SEARCH_MESSAGES_ACTION,
    similes: ["SEARCH_SIGNAL"],
    description: "Search the owner's Signal messages across all chats or within one named chat; read-only.",
    parameters: [
      { name: "query", description: "Words or phrase to search for.", required: true, schema: { type: "string" } },
      chatParameter("Optional Signal chat title, phone number, or ID to narrow the search.", false),
      limitParameter(`Max results to return (1-${SIGNAL_MAX_READ_LIMIT}).`),
    ],
    run: async (params) => {
      const query = readString(params, "query") ?? "";
      if (query === "") return refusal("Say what to search for in Signal.", "missing-query");
      const limit = validateLimit(readNumber(params, "limit"), 25);
      if (limit === undefined) return refusal(`Say how many Signal search results to return, from 1 to ${SIGNAL_MAX_READ_LIMIT}.`, "bounds");
      const chatParam = readString(params, "chat");
      let chatId: string | undefined;
      if (chatParam !== undefined) {
        const resolved = await resolveChatOrRefuse(coordinator, chatParam);
        if (!resolved.ok) return resolved.response;
        chatId = resolved.chat.id;
      }
      const results = await coordinator.searchMessages(query, { limit, ...(chatId === undefined ? {} : { chatId }) });
      return {
        success: true,
        text: results.length === 0
          ? "No Signal messages match."
          : results.map((hit) => `${hit.chatTitle} (${new Date(hit.timestamp).toISOString()}) ${hit.senderName}: ${hit.text}`).join("\n"),
        data: { query, results },
      };
    },
  });

  const sendMessage = makeSignalAction(coordinator, {
    name: SIGNAL_SEND_MESSAGE_ACTION,
    similes: ["SEND_SIGNAL", "SIGNAL_MESSAGE", "MESSAGE_ON_SIGNAL"],
    description: "Propose an end-to-end encrypted Signal message to a contact or group; the owner reviews the recipient and exact text on the phone and it is sent only after approval. Never sends directly.",
    parameters: [
      chatParameter("Signal contact name, group title, phone number, ACI, or chat ID.", true),
      { name: "text", description: "Exact message text written as the owner.", required: true, schema: { type: "string" } },
    ],
    run: async (params) => {
      const named = readString(params, "chat") ?? "";
      const text = readString(params, "text") ?? "";
      if (named === "") return refusal("Say which Signal chat or person to message.", "missing-chat");
      if (text === "") return refusal("Say what the Signal message should say.", "missing-text");
      const resolved = await resolveChatOrRefuse(coordinator, named);
      if (!resolved.ok) return resolved.response;
      const proposal = await coordinator.proposeSend(resolved.chat, text);
      const said = `The Signal message to ${proposal.chatTitle} is waiting for your approval on the phone. Nothing has been sent.`;
      return {
        success: true,
        text: `${said} The review is in the owner's Signal view: where a view can be shown, show Signal now, so the owner sees it.`,
        userFacingText: said,
        verifiedUserFacing: true,
        data: { proposal },
      };
    },
  });

  return [listChats, readMessages, searchMessages, sendMessage];
}

/** Dynamic Eliza provider exposing Signal link state, unread count, and any pending send proposal. */
export function signalProvider(coordinator: SignalCoordinator): AgentProvider {
  return {
    name: SIGNAL_PROVIDER_NAME,
    description: "Whether the owner's Signal account is linked, its unread counts, and any pending send proposal waiting for approval.",
    dynamic: true,
    get: async () => {
      try {
        const status = await coordinator.getStatus();
        if (!status.connected) {
          const text = status.linking
            ? "Signal device linking is in progress; the owner needs to scan the QR code in the Signal app."
            : "Signal is not linked on this phone; reading or sending Signal messages requires linking Signal on the phone first.";
          return {
            text,
            values: { signalConnected: false, signalLinking: status.linking, signalUnread: 0 },
            data: { status },
          };
        }
        const pending = coordinator.getPendingProposal();
        const pendingLine = pending === undefined
          ? ""
          : ` Pending Signal send proposal #${pending.id} to ${pending.chatTitle} is waiting for owner approval.`;
        const identityLabel = status.number ?? status.deviceName ?? "linked device";
        return {
          text: `Signal is linked (${identityLabel}): ${status.chatCount} chats, ${status.unreadCount} unread messages. Outbound sends are always proposed for owner approval on the phone.${pendingLine}`,
          values: {
            signalConnected: true,
            signalLinking: false,
            signalChatCount: status.chatCount,
            signalUnread: status.unreadCount,
            signalHasPendingProposal: pending !== undefined,
          },
          data: { status, ...(pending === undefined ? {} : { pendingProposal: pending }) },
        };
      } catch {
        return {
          text: "Signal status could not be read right now.",
          values: { signalConnected: false, signalLinking: false, signalUnread: 0 },
        };
      }
    },
  };
}
