// spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import {
  telegramMediaMaxBytes,
  type TelegramProfilePhotoMime,
  type TelegramProfilePhotoUpload,
  type TelegramSendMediaKind,
  type TelegramSendMediaMime,
} from "@elizaos/plugin-telegram-client";

const PROFILE_PHOTO_MIMES: ReadonlySet<TelegramProfilePhotoMime> = new Set([
  "image/jpeg",
  "image/png",
  "image/webp",
]);

const PHOTO_SEND_MIMES: ReadonlySet<TelegramSendMediaMime> = new Set([
  "image/jpeg",
  "image/png",
  "image/webp",
]);

const VOICE_SEND_MIMES: ReadonlySet<TelegramSendMediaMime> = new Set([
  "audio/ogg",
  "audio/opus",
  "audio/mpeg",
  "audio/mp4",
  "audio/webm",
]);

const ALL_SEND_MIMES: ReadonlySet<TelegramSendMediaMime> = new Set([
  "image/jpeg",
  "image/png",
  "image/webp",
  "image/gif",
  "application/pdf",
  "text/plain",
  "text/csv",
  "application/json",
  "audio/ogg",
  "audio/opus",
  "audio/mpeg",
  "audio/mp4",
  "audio/webm",
]);

const EXTENSION_MIME: Readonly<Record<string, TelegramSendMediaMime>> = {
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  png: "image/png",
  webp: "image/webp",
  gif: "image/gif",
  pdf: "application/pdf",
  txt: "text/plain",
  csv: "text/csv",
  json: "application/json",
  ogg: "audio/ogg",
  oga: "audio/ogg",
  opus: "audio/opus",
  mp3: "audio/mpeg",
  m4a: "audio/mp4",
  mp4: "audio/mp4",
  webm: "audio/webm",
};

const RECORDER_MIMES: ReadonlyArray<{ readonly recorder: string; readonly wire: TelegramSendMediaMime; readonly ext: string }> = [
  { recorder: "audio/ogg;codecs=opus", wire: "audio/ogg", ext: "ogg" },
  { recorder: "audio/ogg", wire: "audio/ogg", ext: "ogg" },
  { recorder: "audio/webm;codecs=opus", wire: "audio/webm", ext: "webm" },
  { recorder: "audio/webm", wire: "audio/webm", ext: "webm" },
  { recorder: "audio/mp4", wire: "audio/mp4", ext: "m4a" },
];

export type PreparedMediaUpload = {
  readonly kind: TelegramSendMediaKind;
  readonly mime: TelegramSendMediaMime;
  readonly base64: string;
  readonly fileName: string;
  readonly size: number;
  readonly previewSrc?: string | undefined;
  readonly duration?: number | undefined;
};

export type MediaPrepResult<T> =
  | { readonly ok: true; readonly value: T }
  | { readonly ok: false; readonly error: string };

/** Encodes raw bytes to base64 in bounded chunks without hitting call-stack limits. */
export function encodeBase64Bytes(bytes: Uint8Array): string {
  const chunkSize = 0x8000;
  let binary = "";
  for (let offset = 0; offset < bytes.length; offset += chunkSize) {
    binary += String.fromCharCode(...bytes.subarray(offset, offset + chunkSize));
  }
  return btoa(binary);
}

function normalizeMime(rawType: string, fileName: string): TelegramSendMediaMime | undefined {
  const base = rawType.split(";")[0]?.trim().toLowerCase() ?? "";
  if (base === "image/jpg") return "image/jpeg";
  if (ALL_SEND_MIMES.has(base as TelegramSendMediaMime)) return base as TelegramSendMediaMime;
  const dot = fileName.lastIndexOf(".");
  if (dot < 0 || dot === fileName.length - 1) return undefined;
  return EXTENSION_MIME[fileName.slice(dot + 1).toLowerCase()];
}

function safeFileName(raw: string, fallback: string): string {
  const base = raw.split(/[\\/]/u).at(-1)?.trim() ?? "";
  if (base === "" || base === "." || base === ".." || base.includes("\0")) return fallback;
  return base.slice(0, 255);
}

/** Validates and base64-encodes a JPEG, PNG, or WebP file for own-profile photo upload. */
export async function prepareProfilePhotoFile(file: File): Promise<MediaPrepResult<{ readonly upload: TelegramProfilePhotoUpload; readonly previewSrc: string }>> {
  if (file.size <= 0) return { ok: false, error: "That image file is empty." };
  if (file.size > telegramMediaMaxBytes) return { ok: false, error: "Profile photos must be 4 MB or smaller." };
  const mime = normalizeMime(file.type, file.name);
  if (mime === undefined || !PROFILE_PHOTO_MIMES.has(mime as TelegramProfilePhotoMime)) {
    return { ok: false, error: "Choose a JPEG, PNG, or WebP image." };
  }
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (bytes.length === 0 || bytes.length > telegramMediaMaxBytes) {
    return { ok: false, error: "Profile photos must be 4 MB or smaller." };
  }
  const base64 = encodeBase64Bytes(bytes);
  const photoMime = mime as TelegramProfilePhotoMime;
  return {
    ok: true,
    value: {
      upload: { mime: photoMime, base64 },
      previewSrc: `data:${photoMime};base64,${base64}`,
    },
  };
}

/** Validates and prepares a Photo, File, or Voice Note upload within the 4 MiB payload limit. */
export async function prepareTelegramMediaFile(
  file: File,
  kind: TelegramSendMediaKind,
  duration?: number,
): Promise<MediaPrepResult<PreparedMediaUpload>> {
  if (file.size <= 0) return { ok: false, error: "That file is empty." };
  if (file.size > telegramMediaMaxBytes) return { ok: false, error: "Attachments must be 4 MB or smaller." };
  const mime = normalizeMime(file.type, file.name);
  if (mime === undefined) {
    return {
      ok: false,
      error: kind === "photo"
        ? "Choose a JPEG, PNG, or WebP photo."
        : kind === "voice"
          ? "Choose an OGG, MP3, M4A, or WebM audio file."
          : "Unsupported file type. Supported: PDF, text, CSV, JSON, images, and audio.",
    };
  }
  if (kind === "photo" && !PHOTO_SEND_MIMES.has(mime)) {
    return { ok: false, error: "Photos must be JPEG, PNG, or WebP." };
  }
  if (kind === "voice" && !VOICE_SEND_MIMES.has(mime)) {
    return { ok: false, error: "Voice notes must be OGG, Opus, MP3, M4A, or WebM audio." };
  }
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (bytes.length === 0 || bytes.length > telegramMediaMaxBytes) {
    return { ok: false, error: "Attachments must be 4 MB or smaller." };
  }
  const base64 = encodeBase64Bytes(bytes);
  const fallbackName = kind === "photo" ? "photo.jpg" : kind === "voice" ? "voice.ogg" : "file";
  const fileName = safeFileName(file.name, fallbackName);
  return {
    ok: true,
    value: {
      kind,
      mime,
      base64,
      fileName,
      size: bytes.length,
      ...(kind === "photo" ? { previewSrc: `data:${mime};base64,${base64}` } : {}),
      ...(duration !== undefined && Number.isFinite(duration) && duration >= 0 ? { duration: Math.min(86_400, Math.round(duration)) } : {}),
    },
  };
}

export interface ActiveVoiceRecorder {
  readonly signal: AbortSignal;
  stop(): Promise<MediaPrepResult<PreparedMediaUpload>>;
}

/** Only the open picker can start a recording or keep its microphone. */
export async function startVoiceNoteRecorder(signal: AbortSignal, onInterrupted: (error: string) => void): Promise<MediaPrepResult<ActiveVoiceRecorder>> {
  const cancelled = { ok: false, error: "Voice recording cancelled." } as const;
  if (signal.aborted) return cancelled;
  if (typeof navigator === "undefined" || typeof navigator.mediaDevices?.getUserMedia !== "function" || typeof MediaRecorder === "undefined") {
    return { ok: false, error: "Microphone recording isn't available here. Choose an audio file instead." };
  }
  const chosen = RECORDER_MIMES.find((entry) => typeof MediaRecorder.isTypeSupported === "function" && MediaRecorder.isTypeSupported(entry.recorder));
  if (chosen === undefined) {
    return { ok: false, error: "This browser can't record Telegram voice audio. Choose an audio file instead." };
  }
  let stream: MediaStream;
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: true });
  } catch {
    return { ok: false, error: "Microphone access was denied. Allow microphone access or choose an audio file." };
  }
  const tracks = stream.getTracks();
  const release = () => {
    for (const track of tracks.splice(0)) track.stop();
  };
  if (signal.aborted) {
    release();
    return cancelled;
  }
  try {
    const recorder = new MediaRecorder(stream, { mimeType: chosen.recorder });
    const startedAt = performance.now();
    const chunks: Blob[] = [];
    const result = Promise.withResolvers<MediaPrepResult<PreparedMediaUpload>>();
    let stopping = false;
    let size = 0;
    const halt = () => {
      try {
        if (recorder.state !== "inactive") recorder.stop();
      } catch {
        result.resolve({ ok: false, error: "Couldn't stop voice recording." });
      } finally {
        release();
      }
    };
    const interrupt = (error: string) => {
      release();
      result.resolve({ ok: false, error });
      if (!stopping && !signal.aborted) onInterrupted(error);
    };
    recorder.addEventListener("error", () => interrupt("Voice recording was interrupted."), { once: true });
    recorder.addEventListener("dataavailable", ({ data }) => {
      if (signal.aborted || !data.size) return;
      size += data.size;
      if (size > telegramMediaMaxBytes) return interrupt("Attachments must be 4 MB or smaller.");
      chunks.push(data);
    });
    recorder.addEventListener("stop", () => {
      if (signal.aborted) return;
      if (!stopping) return interrupt("Voice recording was interrupted.");
      const seconds = Math.max(1, Math.round((performance.now() - startedAt) / 1000));
      const file = new File(chunks, `voice-note.${chosen.ext}`, { type: chosen.wire });
      void prepareTelegramMediaFile(file, "voice", seconds).then(result.resolve, () => interrupt("Couldn't read voice recording."));
    }, { once: true });
    recorder.start(250);
    signal.addEventListener("abort", () => {
      chunks.length = 0;
      result.resolve(cancelled);
      if (!stopping) halt();
    }, { once: true });
    return {
      ok: true,
      value: {
        signal,
        stop() {
          if (!stopping && !signal.aborted) {
            stopping = true;
            halt();
          }
          return result.promise;
        },
      },
    };
  } catch {
    release();
    return { ok: false, error: "Couldn't start voice recording." };
  }
}
