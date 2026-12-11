// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { NotificationServiceLike } from "../types.ts";
import { AndroidLoopbackSignalBackend } from "./android-loopback.ts";
import { LibsignalNodeBackend, type LibsignalModule } from "./libsignal-node.ts";
import {
  SIGNAL_MAX_READ_LIMIT,
  type SignalAttachmentData,
  type SignalBackend,
  type SignalChat,
  type SignalDisconnectOptions,
  type SignalDisconnectResult,
  SignalError,
  type SignalLimitOptions,
  type SignalLinkStartOptions,
  type SignalLinkStartResult,
  type SignalMessage,
  type SignalMessagesOptions,
  type SignalOutboundAttachment,
  type SignalProposalDecision,
  type SignalSearchResult,
  type SignalSendProposal,
  type SignalSendResult,
  type SignalStatus,
  clampLimit,
  disconnectedStatus,
  normalizePhone,
  requireAttachmentId,
  requireMediaSendInputs,
  requireSendInputs,
} from "./types.ts";

/** Result of resolving a human-entered Signal chat name, phone number, ACI, or chat ID. */
export type ResolvedSignalChat =
  | { readonly kind: "found"; readonly chat: SignalChat }
  | { readonly kind: "none" }
  | { readonly kind: "several"; readonly titles: readonly string[] };

/** Configuration for selecting and constructing a `SignalCoordinator`. */
export interface SignalCoordinatorOptions {
  readonly backend?: SignalBackend;
  readonly stateDirectory?: string;
  readonly storageKey?: Buffer;
  readonly environment?: Readonly<Record<string, string | undefined>>;
  readonly platform?: NodeJS.Platform;
  readonly signalEnvironment?: "production" | "staging";
  readonly now?: () => number;
  readonly loadLibsignal?: () => Promise<LibsignalModule>;
  readonly notifications?: NotificationServiceLike;
}

class UnavailableSignalBackend implements SignalBackend {
  readonly kind = "unavailable" as const;
  private readonly reason: string;

  constructor(reason: string) {
    this.reason = reason;
  }

  getStatus(): Promise<SignalStatus> {
    return Promise.resolve(disconnectedStatus(this.reason));
  }

  private unavailable(): Promise<never> {
    return Promise.reject(new SignalError(503, "SIGNAL_BRIDGE_UNCONFIGURED", this.reason));
  }

  startLink(): Promise<SignalLinkStartResult> {
    return this.unavailable();
  }

  listChats(): Promise<readonly SignalChat[]> {
    return this.unavailable();
  }

  getMessages(): Promise<readonly SignalMessage[]> {
    return this.unavailable();
  }

  searchMessages(): Promise<readonly SignalSearchResult[]> {
    return this.unavailable();
  }

  sendMessage(): Promise<SignalSendResult> {
    return this.unavailable();
  }

  sendMediaMessage(): Promise<SignalSendResult> {
    return this.unavailable();
  }

  getAttachment(): Promise<SignalAttachmentData> {
    return this.unavailable();
  }

  disconnect(): Promise<SignalDisconnectResult> {
    return Promise.resolve({ state: "disconnected", wiped: false });
  }

  dispose(): Promise<void> {
    return Promise.resolve();
  }
}

/**
 * Select the real Signal runtime for the current host:
 * 1. Android 17 arm64 Headless Core loopback bridge when `ALPHA_SIGNAL_BRIDGE_URL` and `ALPHA_SIGNAL_BRIDGE_TOKEN` are set.
 * 2. Desktop `@signalapp/libsignal-client` dynamic runtime on macOS/Linux Dev Mode.
 * 3. Fail-closed unavailable backend on Android when bridge env vars are absent (never imports desktop N-API bindings).
 */
export function selectSignalBackend(options: SignalCoordinatorOptions = {}): SignalBackend {
  if (options.backend !== undefined) return options.backend;
  const env = options.environment ?? process.env;
  const bridgeUrl = env.ALPHA_SIGNAL_BRIDGE_URL?.trim() ?? "";
  const bridgeToken = env.ALPHA_SIGNAL_BRIDGE_TOKEN?.trim() ?? "";
  if (bridgeUrl !== "" && bridgeToken !== "") {
    return new AndroidLoopbackSignalBackend({ baseUrl: bridgeUrl, token: bridgeToken });
  }
  const platform = options.platform ?? process.platform;
  if (platform === "android") {
    return new UnavailableSignalBackend(
      "Signal native bridge is not configured (ALPHA_SIGNAL_BRIDGE_URL and ALPHA_SIGNAL_BRIDGE_TOKEN are required on Android).",
    );
  }
  return new LibsignalNodeBackend({
    stateDirectory: options.stateDirectory,
    storageKey: options.storageKey,
    environment: options.signalEnvironment ?? "production",
    platform,
    now: options.now,
    loadLibsignal: options.loadLibsignal,
  });
}

/**
 * Resident Signal coordinator managing backend calls, chat resolution, active front-chat state,
 * and the strict single-active-proposal approval gate for agent-proposed sends.
 */
export class SignalCoordinator {
  readonly backend: SignalBackend;
  private readonly now: () => number;
  private readonly notifications: NotificationServiceLike | undefined;
  private nextProposalId = 1;
  private nextRevision = 1;
  private pendingProposal: SignalSendProposal | undefined;
  private frontChatId = "";

  constructor(options: SignalCoordinatorOptions = {}) {
    this.backend = selectSignalBackend(options);
    this.now = options.now ?? (() => Date.now());
    this.notifications = options.notifications;
  }

  /** Read the current Signal link and transport status. */
  getStatus(signal?: AbortSignal): Promise<SignalStatus> {
    return this.backend.getStatus(signal);
  }

  /** Start linked-device QR provisioning (`sgnl://linkdevice?...`). */
  startLink(options?: SignalLinkStartOptions, signal?: AbortSignal): Promise<SignalLinkStartResult> {
    return this.backend.startLink(options, signal);
  }

  /** List Signal conversations with optional query and unread filtering. */
  async listChats(
    options: SignalLimitOptions & { readonly query?: string; readonly unreadOnly?: boolean } = {},
    signal?: AbortSignal,
  ): Promise<{ readonly chats: readonly SignalChat[]; readonly totalUnread: number }> {
    const limit = clampLimit(options.limit, SIGNAL_MAX_READ_LIMIT);
    const all = await this.backend.listChats({ limit: SIGNAL_MAX_READ_LIMIT }, signal);
    const totalUnread = all.reduce((sum, chat) => sum + chat.unreadCount, 0);
    const needle = (options.query ?? "").trim().toLowerCase();
    const needlePhone = normalizePhone(options.query ?? "");
    const filtered = all.filter((chat) => {
      if (options.unreadOnly === true && chat.unreadCount <= 0) return false;
      if (needle === "") return true;
      if (chat.title.toLowerCase().includes(needle) || chat.id.toLowerCase().includes(needle)) return true;
      if (chat.aci !== null && chat.aci.toLowerCase().includes(needle)) return true;
      if (needlePhone !== "" && chat.number !== null && normalizePhone(chat.number).includes(needlePhone)) return true;
      return false;
    });
    return { chats: filtered.slice(0, limit), totalUnread };
  }

  /** Read newest messages for a Signal conversation. */
  getMessages(chatId: string, options?: SignalMessagesOptions, signal?: AbortSignal): Promise<readonly SignalMessage[]> {
    return this.backend.getMessages(chatId, options, signal);
  }

  /** Search Signal messages across all chats or restricted to one chatId. */
  async searchMessages(
    query: string,
    options: SignalLimitOptions & { readonly chatId?: string } = {},
    signal?: AbortSignal,
  ): Promise<readonly SignalSearchResult[]> {
    const limit = clampLimit(options.limit, 25);
    const chatFilter = options.chatId?.trim() ?? "";
    const hits = await this.backend.searchMessages(query, { limit: chatFilter === "" ? limit : SIGNAL_MAX_READ_LIMIT }, signal);
    const filtered = chatFilter === "" ? hits : hits.filter((hit) => hit.chatId === chatFilter);
    return filtered.slice(0, limit);
  }

  /** Send a Signal message directly on behalf of the owner using the Signal UI. */
  sendDirect(chatId: string, text: string, signal?: AbortSignal): Promise<SignalSendResult> {
    const validated = requireSendInputs(chatId, text);
    return this.backend.sendMessage(validated.chatId, validated.text, signal);
  }

  /** Send a Signal message with encrypted media attachments on behalf of the owner using the Signal UI. */
  sendDirectMedia(
    chatId: string,
    text: string,
    attachments: readonly SignalOutboundAttachment[],
    signal?: AbortSignal,
  ): Promise<SignalSendResult> {
    const validated = requireMediaSendInputs(chatId, text, attachments);
    if (this.backend.sendMediaMessage === undefined) {
      return Promise.reject(new SignalError(501, "SIGNAL_MEDIA_UNSUPPORTED", "Signal media attachments are not supported by this backend."));
    }
    return this.backend.sendMediaMessage(validated.chatId, validated.text, validated.attachments, signal);
  }

  /** Fetch and decrypt a stored Signal attachment by its validated attachment identifier. */
  getAttachment(attachmentId: string, signal?: AbortSignal): Promise<SignalAttachmentData> {
    const safeId = requireAttachmentId(attachmentId);
    if (this.backend.getAttachment === undefined) {
      return Promise.reject(new SignalError(501, "SIGNAL_MEDIA_UNSUPPORTED", "Signal media attachments are not supported by this backend."));
    }
    return this.backend.getAttachment(safeId, signal);
  }

  /** Disconnect Signal and immediately drop any pending send proposal. */
  async disconnect(options?: SignalDisconnectOptions, signal?: AbortSignal): Promise<SignalDisconnectResult> {
    this.pendingProposal = undefined;
    this.frontChatId = "";
    return this.backend.disconnect(options, signal);
  }

  /** Resolve a chat by exact ID, ACI, normalized phone number, exact/word-token title, or substring title. */
  async resolveChat(query: string, signal?: AbortSignal): Promise<ResolvedSignalChat> {
    const trimmed = query.trim();
    if (trimmed === "") return { kind: "none" };
    const chats = await this.backend.listChats({ limit: SIGNAL_MAX_READ_LIMIT }, signal);
    const lower = trimmed.normalize("NFKC").toLowerCase();
    const phone = normalizePhone(trimmed);

    const exact = chats.filter((chat) =>
      chat.id === trimmed
      || (chat.aci !== null && chat.aci.toLowerCase() === lower)
      || (phone !== "" && chat.number !== null && normalizePhone(chat.number) === phone)
      || chat.title.normalize("NFKC").toLowerCase() === lower,
    );
    if (exact.length === 1) return { kind: "found", chat: exact[0] };
    if (exact.length > 1) return { kind: "several", titles: exact.slice(0, 5).map((chat) => chat.title) };

    const queryTokens = lower.match(/[\p{L}\p{N}]+/gu) ?? [];
    if (queryTokens.length > 0) {
      const wordMatched = chats.filter((chat) => {
        const titleTokens = chat.title.normalize("NFKC").toLowerCase().match(/[\p{L}\p{N}]+/gu) ?? [];
        return queryTokens.every((qt) => titleTokens.some((tt) => tt === qt));
      });
      if (wordMatched.length === 1) return { kind: "found", chat: wordMatched[0] };
      if (wordMatched.length > 1) return { kind: "several", titles: wordMatched.slice(0, 5).map((chat) => chat.title) };
    }

    const partial = chats.filter((chat) => chat.title.normalize("NFKC").toLowerCase().includes(lower));
    if (partial.length === 1) return { kind: "found", chat: partial[0] };
    if (partial.length > 1) return { kind: "several", titles: partial.slice(0, 5).map((chat) => chat.title) };
    return { kind: "none" };
  }

  /** Record which Signal chat is currently open on screen to suppress duplicate notifications. */
  setFrontChat(chatId: string): string {
    this.frontChatId = chatId.trim();
    return this.frontChatId;
  }

  /** Return the currently open Signal chat ID, or empty string if Signal is not in front. */
  getFrontChat(): string {
    return this.frontChatId;
  }

  /** Return the currently pending agent-proposed Signal send, if any. */
  getPendingProposal(): SignalSendProposal | undefined {
    return this.pendingProposal;
  }

  /**
   * Queue an agent-proposed Signal send for owner review without sending anything.
   * Replaces any previously unapproved proposal and bumps both id and revision.
   */
  async proposeSend(chat: Pick<SignalChat, "id" | "title">, text: string): Promise<SignalSendProposal> {
    const { text: trimmedText } = requireSendInputs(chat.id, text);
    const status = await this.backend.getStatus();
    if (!status.connected) {
      throw new SignalError(409, "NOT_LINKED", "Signal is not linked on this phone.");
    }
    const proposal: SignalSendProposal = {
      id: this.nextProposalId++,
      revision: this.nextRevision++,
      chatId: chat.id,
      chatTitle: chat.title,
      text: trimmedText,
      createdAt: this.now(),
    };
    this.pendingProposal = proposal;
    if (this.notifications !== undefined && this.frontChatId !== chat.id) {
      await this.notifications.notify({
        title: `Review Signal message to ${chat.title}`,
        body: trimmedText.slice(0, 140),
        category: "signal",
        source: "alpha-signal",
        groupKey: "signal-proposal",
        data: { proposalId: proposal.id, revision: proposal.revision, chatId: chat.id },
      }).catch(() => undefined);
    }
    return proposal;
  }

  /**
   * Approve and send the exact pending Signal proposal matching both `id` and `revision`.
   * Clears the pending slot atomically before sending so a proposal can never send twice.
   */
  async approveProposal(id: number, revision: number, signal?: AbortSignal): Promise<SignalProposalDecision> {
    const current = this.pendingProposal;
    if (current === undefined || current.id !== id || current.revision !== revision) {
      throw new SignalError(409, "SIGNAL_PROPOSAL_STALE", "That Signal send is no longer waiting for approval.");
    }
    this.pendingProposal = undefined;
    try {
      const sent = await this.backend.sendMessage(current.chatId, current.text, signal);
      return { id: current.id, outcome: "sent", message: sent.message };
    } catch (error) {
      const message = error instanceof Error ? error.message : String(error);
      return { id: current.id, outcome: "failed", error: message };
    }
  }

  /** Decline and clear the currently pending Signal send proposal. */
  declineProposal(id: number): SignalProposalDecision {
    const current = this.pendingProposal;
    if (current === undefined || current.id !== id) {
      throw new SignalError(409, "SIGNAL_PROPOSAL_STALE", "That Signal send is no longer waiting for approval.");
    }
    this.pendingProposal = undefined;
    return { id: current.id, outcome: "declined" };
  }

  /** Dispose underlying backend connections cleanly on agent shutdown. */
  dispose(): Promise<void> {
    this.pendingProposal = undefined;
    return this.backend.dispose();
  }
}
