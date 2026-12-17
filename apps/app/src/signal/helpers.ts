// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "Story: Shield sensitive Signal setup, companion linking and safety surfaces on the phone"
import {
  signalMaxAttachmentBytes,
  type OpKind,
  type SignalAttachmentMime,
  type SignalChat,
  type SignalDisappearingTimer,
  type SignalReceiptStatus,
  type SignalSafetyNumber,
  type Told,
  type Trouble,
} from "@elizaos/plugin-signal-client";
import type { MessageDeliveryStatus } from "@repo/ui";
import { signalChatBefore } from "../../gen/app__signal.ts";

const SIGNAL_CHAT_ID_PATTERN = /^(?:aci:[A-Za-z0-9_-]{1,64}|group:[A-Za-z0-9_-]{1,64}|note:self|\+[1-9][0-9]{6,14})$/u;

/** Orders Signal chats with active pinned chats first, then newest message timestamp descending. */
export function compareSignalChats(a: SignalChat, b: SignalChat): number {
  const aAt = a.lastMessage?.timestamp ?? 0;
  const bAt = b.lastMessage?.timestamp ?? 0;
  if (signalChatBefore(a.pinned, a.archived, aAt, b.pinned, b.archived, bAt)) return -1;
  if (signalChatBefore(b.pinned, b.archived, bAt, a.pinned, a.archived, aAt)) return 1;
  return 0;
}

/**
 * Unescapes valid Signal chat IDs (`aci:...`, `group:...`, `note:self`, `+<e164>`) in route path segments so
 * Android's `RouteGate` (which refuses `%` in path segments) admits Signal chat/group/safety-number routes.
 * @throws {never}
 */
export function normalizeSignalRoutePath(path: string): string {
  const queryAt = path.indexOf("?");
  const pathname = queryAt === -1 ? path : path.slice(0, queryAt);
  if (!pathname.includes("%")) return path;
  const normalized = pathname
    .split("/")
    .map((segment) => {
      if (!segment.includes("%")) return segment;
      try {
        const decoded = decodeURIComponent(segment);
        return SIGNAL_CHAT_ID_PATTERN.test(decoded) ? decoded : segment;
      } catch {
        return segment;
      }
    })
    .join("/");
  return queryAt === -1 ? normalized : `${normalized}${path.slice(queryAt)}`;
}

/** Maximum byte size for a Signal attachment (`4 MiB`). */
export const SIGNAL_MAX_ATTACHMENT_BYTES = signalMaxAttachmentBytes;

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

/** Mute duration options for Signal chats (`durationMs` undefined means always muted). */
export const SIGNAL_MUTE_OPTIONS: ReadonlyArray<{ readonly label: string; readonly durationMs: number | undefined }> = [
  { label: "1 hour", durationMs: 3_600_000 },
  { label: "8 hours", durationMs: 28_800_000 },
  { label: "1 day", durationMs: 86_400_000 },
  { label: "7 days", durationMs: 604_800_000 },
  { label: "Always", durationMs: undefined },
];

/** Undo window presets in milliseconds for Signal Auto-reply mode. */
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
  "application/octet-stream",
]);

/** Narrow a MIME string to a Signal-supported attachment MIME type. */
export function asSignalAttachmentMime(mime: string): SignalAttachmentMime | undefined {
  const normalized = mime.split(";")[0]?.trim().toLowerCase() ?? "";
  return ALLOWED_ATTACHMENT_MIMES.has(normalized) ? (normalized as SignalAttachmentMime) : undefined;
}

/** Formats an attachment byte count as a compact human-readable label. */
export function formatAttachmentSize(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${Math.max(1, Math.round(bytes / 1024))} KB`;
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

/** Human-readable mute status label for a chat row or info sheet. */
export function formatMuteLabel(muted: boolean, mutedUntil: number | undefined, now: number): string {
  if (!muted) return "Off";
  if (mutedUntil === undefined || mutedUntil <= now) return "Always";
  const remaining = mutedUntil - now;
  if (remaining <= 3_600_000) return "1 hour";
  if (remaining <= 28_800_000) return "8 hours";
  if (remaining <= 86_400_000) return "1 day";
  return "7 days";
}

/** Formats remaining milliseconds as `M:SS` for QR expiry and resend timers. */
export function formatCountdownMs(remainingMs: number): string {
  const totalSec = Math.max(0, Math.ceil(remainingMs / 1000));
  const minutes = Math.floor(totalSec / 60);
  const seconds = totalSec % 60;
  return `${minutes}:${String(seconds).padStart(2, "0")}`;
}

/** Validates an international phone number (`+` followed by 7-15 digits). */
export function isValidSignalPhone(value: string): boolean {
  const cleaned = value.trim().replace(/[\s()-]/gu, "");
  return /^\+[1-9][0-9]{6,14}$/u.test(cleaned);
}

/** Strips formatting spaces and dashes from a phone number while keeping its leading `+`. */
export function normalizeSignalPhone(value: string): string {
  return value.trim().replace(/[\s()-]/gu, "");
}

/** Validates a Signal companion linking URI (`sgnl://linkdevice?uuid=...&pub_key=...`). */
export function isValidSignalLinkUri(value: string): boolean {
  return /^sgnl:\/\/linkdevice\?uuid=[A-Za-z0-9._~%-]+&pub_key=[A-Za-z0-9._~%+=/%-]+$/u.test(value.trim());
}

/** Extracts a concise grouped verification code from a Signal device-link URI without raw parameter names. */
export function signalLinkFingerprint(uri: string): string {
  const trimmed = uri.trim();
  const queryStart = trimmed.indexOf("?");
  if (queryStart === -1) return trimmed.slice(0, 24);
  const params = new URLSearchParams(trimmed.slice(queryStart + 1));
  const combined = `${params.get("uuid") ?? ""}${params.get("pub_key") ?? ""}`
    .replace(/[^A-Za-z0-9]/gu, "")
    .toUpperCase();
  if (combined === "") return trimmed.slice(0, 24);
  const sample = combined.length > 24 ? `${combined.slice(0, 12)}${combined.slice(-12)}` : combined;
  const groups: string[] = [];
  for (let i = 0; i < sample.length; i += 4) {
    groups.push(sample.slice(i, i + 4));
  }
  return groups.join(" ");
}

/** Only render a libsignal v2 QR whose two compact fingerprints yield the displayed safety number. */
export function safetyQrBytes(number: SignalSafetyNumber): Uint8Array | undefined {
  const { fingerprint } = number;
  if (!/^CAISIgog[A-Za-z0-9+/]{91}=$/u.test(fingerprint)) return undefined;
  const bytes = Uint8Array.from(atob(fingerprint), (char) => char.charCodeAt(0));
  if (bytes[38] !== 0x1a || bytes[39] !== 34 || bytes[40] !== 0x0a || bytes[41] !== 32) return undefined;
  const halves = [6, 42].map((offset) => {
    let half = "";
    for (let i = offset; i < offset + 30; i += 5) {
      let group = 0;
      for (const byte of bytes.subarray(i, i + 5)) group = group * 256 + byte;
      half += String(group % 100_000).padStart(5, "0");
    }
    return half;
  });
  return halves.sort().join("") === number.digits60.replace(/\s+/gu, "") ? bytes : undefined;
}

/** Splits a 60-digit safety number into 12 five-digit groups for the verification grid. */
export function splitSafetyDigits(digits60: string): readonly string[] {
  const clean = digits60.replace(/\s+/gu, "");
  const groups: string[] = [];
  for (let i = 0; i < clean.length; i += 5) {
    groups.push(clean.slice(i, i + 5));
  }
  return groups;
}

/** Distinct delivery receipt state for Signal outgoing messages (distinguishing sent, delivered, and read). */
export interface SignalReceiptTick {
  readonly kind: SignalReceiptStatus;
  readonly label: string;
  readonly checks: 0 | 1 | 2;
  readonly filled: boolean;
}

/** Returns distinct tick metadata for `"sending"`, `"sent"`, `"delivered"`, `"read"`, and `"failed"`. */
export function signalReceiptTick(status: SignalReceiptStatus | undefined): SignalReceiptTick | undefined {
  switch (status) {
    case "sending":
      return { kind: "sending", label: "Sending", checks: 0, filled: false };
    case "sent":
      return { kind: "sent", label: "Sent", checks: 1, filled: false };
    case "delivered":
      return { kind: "delivered", label: "Delivered", checks: 2, filled: false };
    case "read":
      return { kind: "read", label: "Read", checks: 2, filled: true };
    case "failed":
      return { kind: "failed", label: "Failed to send", checks: 0, filled: false };
    case undefined:
      return undefined;
  }
}

/** Maps Signal wire receipt status to `@repo/ui` `MessageDeliveryStatus`. */
export function signalDeliveryStatus(status: SignalReceiptStatus | undefined): MessageDeliveryStatus | undefined {
  switch (status) {
    case "sending":
      return "sending";
    case "sent":
      return "sent";
    case "delivered":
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

/** Action-specific primary button label for an Ask Alpha Signal proposal card. */
export function proposalActionLabel(opKind: OpKind): string {
  switch (opKind) {
    case "SendText":
      return "Send";
    case "ReplyText":
      return "Reply";
    case "ForwardMsg":
      return "Forward";
    case "React":
      return "React";
    case "EditMsg":
      return "Edit";
    case "DeleteMsg":
      return "Delete";
    case "SetTimer":
      return "Apply timer";
    case "LinkCompanion":
      return "Approve link";
    case "UnlinkDevice":
      return "Unlink device";
    case "VerifySafety":
      return "Mark verified";
    case "ChangePolicy":
      return "Apply policy";
    case "ManageChat":
    case "ManageGroup":
      return "Apply";
  }
}

/** Action-specific failure banner message for a Signal proposal outcome. */
export function proposalOutcomeMessage(opKind: OpKind | undefined, decided: Told | undefined): string | undefined {
  if (decided !== "NotDelivered" && decided !== "Unsure" && decided !== "Stale") return undefined;
  const isMessage = opKind === undefined || opKind === "SendText" || opKind === "ReplyText";
  if (decided === "NotDelivered") {
    switch (opKind) {
      case "SetTimer":
        return "Couldn't update the disappearing timer.";
      case "VerifySafety":
        return "Couldn't verify the safety number.";
      case "LinkCompanion":
        return "Couldn't link the companion device.";
      case "UnlinkDevice":
        return "Couldn't unlink that device.";
      case "ChangePolicy":
        return "Couldn't update Ask Alpha settings.";
      case "DeleteMsg":
        return "Couldn't delete that message.";
      case "EditMsg":
        return "Couldn't edit that message.";
      case "ForwardMsg":
        return "Couldn't forward that message.";
      case "React":
        return "Couldn't send that reaction.";
      case "ManageChat":
      case "ManageGroup":
        return "Couldn't apply that change.";
      case "SendText":
      case "ReplyText":
      case undefined:
        return "Signal didn't send this message.";
    }
  }
  return isMessage
    ? "Signal couldn't confirm this message. Check the chat before sending again."
    : "Signal couldn't confirm that action. Check the current state before trying again.";
}

/** Plain-language user message for Signal onboarding and account `Trouble` codes. */
export function signalTroubleMessage(trouble: Trouble): string | undefined {
  switch (trouble) {
    case "Fine":
      return undefined;
    case "InvalidPhone":
      return "Enter a valid phone number with country code.";
    case "CaptchaRequired":
      return "Complete the CAPTCHA in your browser and paste the link.";
    case "WrongCode":
      return "That verification code isn't valid.";
    case "ExpiredCode":
      return "That verification code expired. Request a new one.";
    case "FloodWait":
      return "Too many attempts. Wait before trying again.";
    case "PinMismatch":
      return "That Signal PIN didn't match.";
    case "PinLocked":
      return "PIN recovery is locked after too many failed attempts.";
    case "QrExpired":
      return "This QR code expired. Refresh for a new one.";
    case "InvalidLinkUri":
      return "Enter a valid device link.";
    case "TransferSasMismatch":
      return "Codes didn't match. Transfer cancelled.";
    case "BackupCorrupt":
      return "Couldn't decrypt backup with that passphrase.";
    case "SessionRevoked":
      return "This Signal session was revoked. Sign in or link again.";
    case "Unreachable":
      return "Can't connect to Signal right now.";
  }
}
