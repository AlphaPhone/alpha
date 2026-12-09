// spec/agent/index.md, "Story: Run Alpha's agent on the phone"

/** Connection lifecycle state reported by the Signal backend. */
export type SignalConnectionState = "disconnected" | "linking" | "connected" | "error";

/** Chat classification matching the AlphaSignalBridge loopback schema. */
export type SignalChatType = "direct" | "group";

/** Message direction matching the AlphaSignalBridge loopback schema. */
export type SignalMessageDirection = "inbound" | "outbound";

/** Snapshot of the linked Signal account and transport state. */
export interface SignalStatus {
  readonly state: SignalConnectionState;
  readonly connected: boolean;
  readonly linking: boolean;
  readonly aci: string | null;
  readonly pni: string | null;
  readonly number: string | null;
  readonly deviceId: number | null;
  readonly deviceName: string | null;
  readonly provisioningUri: string | null;
  readonly chatCount: number;
  readonly unreadCount: number;
  readonly websocketConnected: boolean;
  readonly lastSyncAt: number | null;
  readonly error: string | null;
}

/** Result returned when starting Signal linked-device QR provisioning. */
export interface SignalLinkStartResult {
  readonly state: "linking";
  readonly provisioningUuid: string;
  readonly provisioningUri: string;
  readonly deviceName: string;
  readonly expiresAt: number;
}

/** Summary of one Signal direct or group conversation. */
export interface SignalChat {
  readonly id: string;
  readonly type: SignalChatType;
  readonly title: string;
  readonly number: string | null;
  readonly aci: string | null;
  readonly lastMessage: string | null;
  readonly lastMessageAt: number | null;
  readonly unreadCount: number;
}

/** Public metadata for an end-to-end encrypted Signal attachment (never exposes raw keys). */
export interface SignalAttachment {
  readonly id: string;
  readonly contentType: string;
  readonly fileName: string | null;
  readonly size: number;
  readonly width: number;
  readonly height: number;
  readonly caption: string | null;
  readonly cdnNumber: number;
  readonly cached: boolean;
}

/** Outbound media attachment payload submitted to `/api/signal/account/send-media`. */
export interface SignalOutboundAttachment {
  readonly contentType: string;
  readonly fileName?: string | null;
  readonly dataBase64: string;
  readonly width?: number;
  readonly height?: number;
  readonly caption?: string | null;
}

/** Decrypted Signal attachment metadata plus Base64 bytes returned by `/api/signal/account/media`. */
export interface SignalAttachmentData {
  readonly attachment: SignalAttachment;
  readonly dataBase64: string;
}

/** Single Signal message in a conversation history or send receipt. */
export interface SignalMessage {
  readonly id: string;
  readonly chatId: string;
  readonly senderId: string;
  readonly senderName: string;
  readonly direction: SignalMessageDirection;
  readonly text: string;
  readonly timestamp: number;
  readonly read: boolean;
  readonly attachments?: readonly SignalAttachment[];
}

/** Message search hit returned by Signal search. */
export interface SignalSearchResult {
  readonly chatId: string;
  readonly chatTitle: string;
  readonly messageId: string;
  readonly senderId: string;
  readonly senderName: string;
  readonly text: string;
  readonly timestamp: number;
}

/** Receipt returned after sending an encrypted Signal message. */
export interface SignalSendResult {
  readonly sent: true;
  readonly message: SignalMessage;
}

/** Receipt returned after disconnecting or wiping the Signal session. */
export interface SignalDisconnectResult {
  readonly state: "disconnected";
  readonly wiped: boolean;
}

/** Pending agent-proposed Signal send waiting for owner approval on the phone. */
export interface SignalSendProposal {
  readonly id: number;
  readonly revision: number;
  readonly chatId: string;
  readonly chatTitle: string;
  readonly text: string;
  readonly createdAt: number;
}

/** Result of approving or declining a pending Signal send proposal. */
export interface SignalProposalDecision {
  readonly id: number;
  readonly outcome: "sent" | "declined" | "failed";
  readonly message?: SignalMessage;
  readonly error?: string;
}

/** Options accepted when starting linked-device provisioning. */
export interface SignalLinkStartOptions {
  readonly deviceName?: string;
  readonly timeoutMs?: number;
}

/** Options accepted when reading conversation history. */
export interface SignalMessagesOptions {
  readonly limit?: number;
  readonly before?: number;
}

/** Options accepted when listing chats or searching messages. */
export interface SignalLimitOptions {
  readonly limit?: number;
}

/** Options accepted when disconnecting a linked Signal device. */
export interface SignalDisconnectOptions {
  readonly wipe?: boolean;
}

/**
 * Runtime-agnostic Signal protocol backend shared between:
 * - Android 17 arm64 (`AndroidLoopbackSignalBackend` talking to Headless Core's `AlphaSignalBridge`), and
 * - macOS/Linux Dev Mode (`LibsignalNodeBackend` dynamically loading `@signalapp/libsignal-client`).
 */
export interface SignalBackend {
  readonly kind: "android-loopback" | "libsignal-node" | "unavailable";
  getStatus(signal?: AbortSignal): Promise<SignalStatus>;
  startLink(options?: SignalLinkStartOptions, signal?: AbortSignal): Promise<SignalLinkStartResult>;
  listChats(options?: SignalLimitOptions, signal?: AbortSignal): Promise<readonly SignalChat[]>;
  getMessages(chatId: string, options?: SignalMessagesOptions, signal?: AbortSignal): Promise<readonly SignalMessage[]>;
  searchMessages(query: string, options?: SignalLimitOptions, signal?: AbortSignal): Promise<readonly SignalSearchResult[]>;
  sendMessage(chatId: string, text: string, signal?: AbortSignal): Promise<SignalSendResult>;
  sendMediaMessage?(
    chatId: string,
    text: string,
    attachments: readonly SignalOutboundAttachment[],
    signal?: AbortSignal,
  ): Promise<SignalSendResult>;
  getAttachment?(attachmentId: string, signal?: AbortSignal): Promise<SignalAttachmentData>;
  disconnect(options?: SignalDisconnectOptions, signal?: AbortSignal): Promise<SignalDisconnectResult>;
  dispose(): Promise<void>;
}

/** Typed failure surfaced by Signal backends, coordinator, and HTTP routes. */
export class SignalError extends Error {
  readonly status: number;
  readonly code: string;

  constructor(status: number, code: string, message: string) {
    super(message);
    this.name = "SignalError";
    this.status = status;
    this.code = code;
  }
}

/** Maximum number of chats or messages returned by a single agent action read. */
export const SIGNAL_MAX_READ_LIMIT = 50;

/** Maximum UTF-16 length of an outbound Signal text message. */
export const SIGNAL_MAX_MESSAGE_CHARS = 4096;

/** Maximum number of attachments sent in a single Signal media message. */
export const SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE = 4;

/** Maximum raw attachment bytes accepted in a single Signal media send. */
export const SIGNAL_MAX_MEDIA_RAW_BYTES = 4 * 1024 * 1024;

/** Maximum JSON body size accepted by `/api/signal/account/send-media` (6 MiB). */
export const SIGNAL_MAX_MEDIA_BODY_BYTES = 6 * 1024 * 1024;

/** Default linked device name shown in the primary Signal app. */
export const SIGNAL_DEFAULT_DEVICE_NAME = "Alpha Phone";

const SAFE_ATTACHMENT_ID_PATTERN = /^[A-Za-z0-9_-]{1,128}$/;

/** Validate and clamp a requested positive integer limit into `[1, max]`. */
export function clampLimit(value: number | undefined, fallback: number, max: number = SIGNAL_MAX_READ_LIMIT): number {
  if (value === undefined || !Number.isFinite(value)) return fallback;
  const rounded = Math.trunc(value);
  if (rounded < 1) return 1;
  return rounded > max ? max : rounded;
}

/** Normalize a Signal phone number to comparable digits with leading `+` when present. */
export function normalizePhone(value: string): string {
  const trimmed = value.trim();
  const digits = trimmed.replace(/[^0-9]/g, "");
  if (digits.length < 7) return "";
  return trimmed.startsWith("+") ? `+${digits}` : digits;
}

/** Validate non-empty trimmed chatId and outbound message text, throwing 400 on invalid input. */
export function requireSendInputs(chatId: string, text: string): { readonly chatId: string; readonly text: string } {
  const trimmedChat = chatId.trim();
  const trimmedText = text.trim();
  if (trimmedChat === "" || trimmedText === "") {
    throw new SignalError(400, "INVALID_ARGUMENT", "chatId and text are required.");
  }
  if (trimmedText.length > SIGNAL_MAX_MESSAGE_CHARS) {
    throw new SignalError(400, "MESSAGE_TOO_LONG", `Signal messages cannot exceed ${SIGNAL_MAX_MESSAGE_CHARS} characters.`);
  }
  return { chatId: trimmedChat, text: trimmedText };
}

/** Validate a Signal attachment identifier against strict safe characters (no path traversal). */
export function requireAttachmentId(raw: string): string {
  const trimmed = raw.trim();
  if (!SAFE_ATTACHMENT_ID_PATTERN.test(trimmed)) {
    throw new SignalError(400, "INVALID_ARGUMENT", "A valid attachment id is required.");
  }
  return trimmed;
}

/** Validate outbound Signal media send inputs and decoded byte bounds. */
export function requireMediaSendInputs(
  chatId: string,
  text: string,
  attachments: readonly SignalOutboundAttachment[],
): {
  readonly chatId: string;
  readonly text: string;
  readonly attachments: readonly SignalOutboundAttachment[];
} {
  const trimmedChat = chatId.trim();
  const trimmedText = text.trim();
  if (trimmedChat === "") {
    throw new SignalError(400, "INVALID_ARGUMENT", "chatId is required.");
  }
  if (trimmedText.length > SIGNAL_MAX_MESSAGE_CHARS) {
    throw new SignalError(400, "MESSAGE_TOO_LONG", `Signal captions cannot exceed ${SIGNAL_MAX_MESSAGE_CHARS} characters.`);
  }
  if (attachments.length === 0 || attachments.length > SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE) {
    throw new SignalError(
      400,
      "INVALID_ARGUMENT",
      `attachments must include between 1 and ${SIGNAL_MAX_ATTACHMENTS_PER_MESSAGE} items.`,
    );
  }
  let totalRawBytes = 0;
  const normalized: SignalOutboundAttachment[] = [];
  for (const item of attachments) {
    const contentType = item.contentType.trim();
    if (contentType === "" || contentType.length > 128) {
      throw new SignalError(400, "INVALID_ARGUMENT", "Attachment contentType is invalid.");
    }
    const dataBase64 = item.dataBase64.trim();
    if (dataBase64 === "" || !/^[A-Za-z0-9+/=\r\n]+$/.test(dataBase64)) {
      throw new SignalError(400, "INVALID_ARGUMENT", "Attachment dataBase64 is invalid.");
    }
    const rawBytes = Buffer.from(dataBase64, "base64");
    if (rawBytes.length === 0) {
      throw new SignalError(400, "INVALID_ARGUMENT", "Attachment data must not be empty.");
    }
    totalRawBytes += rawBytes.length;
    if (rawBytes.length > SIGNAL_MAX_MEDIA_RAW_BYTES || totalRawBytes > SIGNAL_MAX_MEDIA_RAW_BYTES) {
      throw new SignalError(413, "PAYLOAD_TOO_LARGE", "Attachment payload exceeds the 4 MiB limit.");
    }
    const fileName = typeof item.fileName === "string" && item.fileName.trim() !== "" ? item.fileName.trim().slice(0, 180) : null;
    const caption = typeof item.caption === "string" && item.caption.trim() !== "" ? item.caption.trim().slice(0, SIGNAL_MAX_MESSAGE_CHARS) : null;
    const width = typeof item.width === "number" && Number.isFinite(item.width) && item.width > 0 ? Math.trunc(item.width) : 0;
    const height = typeof item.height === "number" && Number.isFinite(item.height) && item.height > 0 ? Math.trunc(item.height) : 0;
    normalized.push({
      contentType,
      fileName,
      dataBase64: rawBytes.toString("base64"),
      width,
      height,
      caption,
    });
  }
  return { chatId: trimmedChat, text: trimmedText, attachments: normalized };
}

/** Create a canonical disconnected SignalStatus snapshot. */
export function disconnectedStatus(error: string | null = null): SignalStatus {
  return {
    state: error === null ? "disconnected" : "error",
    connected: false,
    linking: false,
    aci: null,
    pni: null,
    number: null,
    deviceId: null,
    deviceName: null,
    provisioningUri: null,
    chatCount: 0,
    unreadCount: 0,
    websocketConnected: false,
    lastSyncAt: null,
    error,
  };
}
