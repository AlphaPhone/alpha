// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"
import type {
  ChatKind,
  OpKind,
  SignalAttachmentMime,
  SignalDisappearingTimer,
  SignalReceiptStatus,
  Trouble,
} from "@elizaos/plugin-signal-client";
import type { ConversationKind, MessageDeliveryStatus } from "@repo/ui";

/** Disappearing timer options matching `SignalDisappearingTimerWire`. */
export const SIGNAL_TIMER_OPTIONS: ReadonlyArray<{ readonly seconds: SignalDisappearingTimer; readonly label: string }> = [
  { seconds: 0, label: "Off" },
  { seconds: 30, label: "30 seconds" },
  { seconds: 300, label: "5 minutes" },
  { seconds: 3600, label: "1 hour" },
  { seconds: 86400, label: "24 hours" },
  { seconds: 604800, label: "1 week" },
  { seconds: 2419200, label: "4 weeks" },
];

/** Undo window presets in milliseconds for Signal Auto-Reply Allowlist mode. */
export const SIGNAL_UNDO_WINDOWS_MS: ReadonlyArray<{ readonly ms: number; readonly label: string }> = [
  { ms: 5000, label: "5s" },
  { ms: 10000, label: "10s" },
  { ms: 30000, label: "30s" },
];

/** Allowed Signal attachment MIME types matching `SignalAttachmentMimeWire`. */
const ALLOWED_ATTACHMENT_MIMES = new Set<string>([
  "image/jpeg",
  "image/png",
  "image/webp",
  "image/gif",
  "audio/aac",
  "audio/ogg",
  "video/mp4",
  "application/pdf",
  "text/plain",
]);

/** Narrow a MIME string to a Signal-supported attachment MIME type. */
export function asSignalAttachmentMime(mime: string): SignalAttachmentMime | undefined {
  return ALLOWED_ATTACHMENT_MIMES.has(mime) ? (mime as SignalAttachmentMime) : undefined;
}

/** Compact disappearing timer label (`30s`, `5m`, `1h`, `24h`, `1w`, `4w`). */
export function formatDisappearingShort(seconds: number): string {
  if (seconds <= 0) return "";
  if (seconds < 60) return `${seconds}s`;
  if (seconds < 3600) return `${Math.round(seconds / 60)}m`;
  if (seconds < 86400) return `${Math.round(seconds / 3600)}h`;
  if (seconds < 604800) return `${Math.round(seconds / 86400)}d`;
  return `${Math.round(seconds / 604800)}w`;
}

/** Human-readable disappearing timer label from the canonical options list. */
export function formatDisappearingLabel(seconds: number): string {
  return SIGNAL_TIMER_OPTIONS.find((item) => item.seconds === seconds)?.label ?? "Off";
}

/** Formats remaining milliseconds as `M:SS` for QR expiry and resend timers. */
export function formatCountdownMs(remainingMs: number): string {
  const totalSec = Math.max(0, Math.ceil(remainingMs / 1000));
  const minutes = Math.floor(totalSec / 60);
  const seconds = totalSec % 60;
  return `${minutes}:${String(seconds).padStart(2, "0")}`;
}

/** Validates an E.164 phone number (`+` followed by 7-15 digits). */
export function isValidE164Phone(value: string): boolean {
  const cleaned = value.trim().replace(/[\s()-]/gu, "");
  return /^\+[1-9][0-9]{6,14}$/u.test(cleaned);
}

/** Strips formatting spaces and dashes from a phone number while keeping its leading `+`. */
export function normalizeE164Phone(value: string): string {
  return value.trim().replace(/[\s()-]/gu, "");
}

/** Validates a Signal companion linking URI (`sgnl://linkdevice?uuid=...&pub_key=...`). */
export function isValidSignalLinkUri(value: string): boolean {
  return /^sgnl:\/\/linkdevice\?uuid=[A-Za-z0-9._~%-]+&pub_key=[A-Za-z0-9._~%+=/%-]+$/u.test(value.trim());
}

/** Extracts a concise human-reviewable key fingerprint from a `sgnl://linkdevice` URI. */
export function signalLinkFingerprint(uri: string): string {
  const trimmed = uri.trim();
  const queryStart = trimmed.indexOf("?");
  if (queryStart === -1) return trimmed.slice(0, 32);
  const params = new URLSearchParams(trimmed.slice(queryStart + 1));
  const uuid = params.get("uuid") ?? "";
  const pubKey = params.get("pub_key") ?? "";
  const head = pubKey.slice(0, 12);
  const tail = pubKey.length > 12 ? pubKey.slice(-8) : "";
  return `uuid:${uuid} · key:${head}${tail ? `…${tail}` : ""}`;
}

/** Splits a 60-digit safety number into 12 five-digit groups for the 12x5 verification grid. */
export function splitSafetyDigits(digits60: string): readonly string[] {
  const clean = digits60.replace(/\s+/gu, "");
  const groups: string[] = [];
  for (let i = 0; i < clean.length; i += 5) {
    groups.push(clean.slice(i, i + 5));
  }
  return groups;
}

/** Maps a Signal `ChatKind` to `@repo/ui`'s `ConversationKind`. */
export function signalConversationKind(kind: ChatKind): ConversationKind {
  return kind === "GroupV2" ? "group" : "direct";
}

/** Maps Signal wire receipt status to `@repo/ui` `MessageDeliveryStatus`. */
export function signalDeliveryStatus(status: SignalReceiptStatus | undefined): MessageDeliveryStatus | undefined {
  switch (status) {
    case "sending":
      return "sending";
    case "sent":
    case "delivered":
      return "sent";
    case "read":
      return "read";
    case "failed":
      return "failed";
    case undefined:
      return undefined;
  }
}

/** Whether a Signal proposal requires non-empty body text before approval. */
export function proposalRequiresText(opKind: OpKind): boolean {
  return opKind === "SendText" || opKind === "ReplyText" || opKind === "EditMsg";
}

/** Primary action label for an Ask Alpha proposal card based on its `OpKind`. */
export function proposalActionLabel(opKind: OpKind): string {
  switch (opKind) {
    case "SetTimer":
      return "Apply timer";
    case "LinkCompanion":
      return "Approve link";
    case "UnlinkDevice":
      return "Unlink device";
    case "VerifySafety":
      return "Mark verified";
    case "DeleteMsg":
      return "Delete message";
    case "ChangePolicy":
      return "Apply policy";
    case "SendText":
    case "ReplyText":
    case "React":
    case "EditMsg":
    case "ManageChat":
    case "ManageGroup":
      return "Approve & Send";
  }
}

/** User-facing message for account onboarding/auth `Trouble` codes. */
export function signalTroubleMessage(trouble: Trouble): string | undefined {
  switch (trouble) {
    case "Fine":
      return undefined;
    case "InvalidPhone":
      return "Enter a valid E.164 phone number (e.g. +14155550199).";
    case "CaptchaRequired":
      return "Complete Signal's CAPTCHA challenge in your browser and paste the signalcaptcha:// token.";
    case "WrongCode":
      return "That verification code is not valid.";
    case "ExpiredCode":
      return "That verification code expired. Request a new one.";
    case "FloodWait":
      return "Too many attempts. Wait before trying again.";
    case "PinMismatch":
      return "That Signal PIN did not match.";
    case "PinLocked":
      return "Signal PIN recovery is locked after too many failed attempts.";
    case "QrExpired":
      return "This linking QR code expired. Refresh to generate a new code.";
    case "InvalidLinkUri":
      return "Enter a valid sgnl://linkdevice?uuid=...&pub_key=... URI.";
    case "TransferSasMismatch":
      return "SAS codes did not match. Transfer was cancelled without modifying local data.";
    case "BackupCorrupt":
      return "Could not decrypt backup with that passphrase.";
    case "SessionRevoked":
      return "This Signal session was revoked. Sign in or link again.";
    case "Unreachable":
      return "Could not reach the Signal service.";
  }
}
