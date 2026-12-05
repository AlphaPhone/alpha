// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"

export const SLACK_UPLOAD_MAX_BYTES = 4 * 1024 * 1024;

export type SlackAttachKind = "photo" | "file";

export type PreparedSlackUpload = {
  readonly kind: SlackAttachKind;
  readonly mimeType: string;
  readonly base64: string;
  readonly fileName: string;
  readonly size: number;
  readonly previewSrc?: string | undefined;
};

export type SlackMediaPrepResult =
  | { readonly ok: true; readonly value: PreparedSlackUpload }
  | { readonly ok: false; readonly error: string };

const PHOTO_MIMES: ReadonlySet<string> = new Set([
  "image/jpeg",
  "image/png",
  "image/webp",
  "image/gif",
]);

const MIME_PATTERN = /^[a-z0-9][a-z0-9!#$&^_.+-]{0,63}\/[a-z0-9][a-z0-9!#$&^_.+-]{0,63}$/;

const EXTENSION_MIME: Readonly<Record<string, string>> = {
  jpg: "image/jpeg",
  jpeg: "image/jpeg",
  png: "image/png",
  webp: "image/webp",
  gif: "image/gif",
  pdf: "application/pdf",
  txt: "text/plain",
  md: "text/markdown",
  csv: "text/csv",
  json: "application/json",
  zip: "application/zip",
  mp3: "audio/mpeg",
  m4a: "audio/mp4",
  ogg: "audio/ogg",
  webm: "audio/webm",
};

function encodeBytesBase64(bytes: Uint8Array): string {
  const step = 0x8000;
  const parts: string[] = [];
  for (let start = 0; start < bytes.length; start += step) {
    parts.push(String.fromCharCode(...bytes.subarray(start, start + step)));
  }
  return btoa(parts.join(""));
}

function resolveMimeType(rawType: string, fileName: string, kind: SlackAttachKind): string | undefined {
  const base = rawType.split(";")[0]?.trim().toLowerCase() ?? "";
  if (base === "image/jpg") return "image/jpeg";
  if (MIME_PATTERN.test(base)) return base;
  const dot = fileName.lastIndexOf(".");
  if (dot >= 0 && dot < fileName.length - 1) {
    const ext = EXTENSION_MIME[fileName.slice(dot + 1).toLowerCase()];
    if (ext !== undefined) return ext;
  }
  return kind === "file" ? "application/octet-stream" : undefined;
}

function cleanUploadName(raw: string, fallback: string): string {
  const base = raw.split(/[\\/]/u).at(-1)?.trim() ?? "";
  if (base === "" || base === "." || base === "..") return fallback;
  let safe = "";
  for (let i = 0; i < base.length && safe.length < 255; i++) {
    const code = base.charCodeAt(i);
    if (code > 0x1f && code !== 0x7f) safe += base[i];
  }
  return safe === "" || safe === "." || safe === ".." ? fallback : safe;
}

/** Formats attachment byte sizes cleanly for the staged preview card. */
export function formatSlackAttachmentSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/** Validates and base64-encodes a photo or file for Slack upload within the 4 MiB limit. */
export async function prepareSlackMediaFile(file: File, kind: SlackAttachKind): Promise<SlackMediaPrepResult> {
  if (file.size <= 0) return { ok: false, error: "That file is empty." };
  if (file.size > SLACK_UPLOAD_MAX_BYTES) return { ok: false, error: "Attachments must be 4 MB or smaller." };
  const mimeType = resolveMimeType(file.type, file.name, kind);
  if (mimeType === undefined || (kind === "photo" && !PHOTO_MIMES.has(mimeType))) {
    return { ok: false, error: "Choose a JPEG, PNG, WebP, or GIF image." };
  }
  const bytes = new Uint8Array(await file.arrayBuffer());
  if (bytes.length === 0 || bytes.length > SLACK_UPLOAD_MAX_BYTES) {
    return { ok: false, error: "Attachments must be 4 MB or smaller." };
  }
  const base64 = encodeBytesBase64(bytes);
  const fileName = cleanUploadName(file.name, kind === "photo" ? "photo.jpg" : "file");
  return {
    ok: true,
    value: {
      kind,
      mimeType,
      base64,
      fileName,
      size: bytes.length,
      ...(PHOTO_MIMES.has(mimeType) ? { previewSrc: `data:${mimeType};base64,${base64}` } : {}),
    },
  };
}
