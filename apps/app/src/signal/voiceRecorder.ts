// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
import type { SignalUploadAttachmentInput } from "@elizaos/plugin-signal-client";
import { SIGNAL_MAX_ATTACHMENT_BYTES, asSignalAttachmentMime } from "./helpers.ts";

/** Result of capturing or stopping a Signal voice note recording. */
export type SignalVoiceResult<T> =
  | { readonly ok: true; readonly value: T }
  | { readonly ok: false; readonly error: string };

/** Handle for an active browser microphone recording for Signal voice messages. */
export interface SignalVoiceRecorder {
  stop(): Promise<SignalVoiceResult<SignalUploadAttachmentInput>>;
  cancel(): void;
}

const formats = ["audio/ogg;codecs=opus", "audio/ogg", "audio/aac"];
const unsupported = "This browser can't record Signal voice messages in Ogg or AAC.";
const cancelled = "Voice recording cancelled.";
const interrupted = "Voice recording was interrupted.";
const encodingFailed = "Couldn't encode voice message.";

function voiceMime(type: string) {
  const mime = asSignalAttachmentMime(type);
  return mime === "audio/ogg" || mime === "audio/aac" ? mime : undefined;
}

function startCapture(
  recorder: MediaRecorder,
  release: () => void,
  signal: AbortSignal | undefined,
  onFailure: ((error: string) => void) | undefined,
): SignalVoiceRecorder {
  const parts: Blob[] = [];
  let bytes = 0;
  let mime: ReturnType<typeof voiceMime>;
  let stopping = false;
  let finished = false;
  let reader: FileReader | undefined;
  const result = Promise.withResolvers<SignalVoiceResult<SignalUploadAttachmentInput>>();
  const cancel = () => finish({ ok: false, error: cancelled });

  function halt() {
    try {
      if (recorder.state === "inactive") return false;
      recorder.stop();
      return true;
    } catch {
      return false;
    } finally {
      release();
    }
  }

  function finish(outcome: SignalVoiceResult<SignalUploadAttachmentInput>) {
    if (finished) return;
    finished = true;
    signal?.removeEventListener("abort", cancel);
    parts.length = 0;
    if (!stopping) halt();
    if (reader && reader.readyState === FileReader.LOADING) reader.abort();
    result.resolve(outcome);
    if (!stopping && !outcome.ok && outcome.error !== cancelled) onFailure?.(outcome.error);
  }

  const fail = (error: string) => finish({ ok: false, error });
  recorder.addEventListener("error", () => fail(interrupted));
  recorder.addEventListener("dataavailable", ({ data }) => {
    if (finished || data.size === 0) return;
    const type = voiceMime(data.type || recorder.mimeType);
    if (!type || (mime && mime !== type)) return fail(unsupported);
    if (data.size > SIGNAL_MAX_ATTACHMENT_BYTES - bytes) return fail("Voice message is too large (max 4 MB).");
    mime = type;
    bytes += data.size;
    parts.push(data);
  });
  recorder.addEventListener("stop", () => {
    if (finished) return;
    if (!stopping) return fail(interrupted);
    if (!mime) return fail("Voice message was empty.");
    const type = mime;
    try {
      const encoder = new FileReader();
      reader = encoder;
      encoder.onerror = encoder.onabort = () => fail(encodingFailed);
      encoder.onload = () => {
        const url = typeof encoder.result === "string" ? encoder.result : "";
        const base64 = url.split(",")[1];
        if (!base64) return fail(encodingFailed);
        finish({
          ok: true,
          value: { mime: type, base64, fileName: type === "audio/ogg" ? "voice-note.ogg" : "voice-note.aac", voiceNote: true },
        });
      };
      encoder.readAsDataURL(new Blob(parts, { type }));
      parts.length = 0;
    } catch {
      fail(encodingFailed);
    }
  }, { once: true });
  recorder.start(250);
  signal?.addEventListener("abort", cancel, { once: true });

  return {
    cancel,
    stop() {
      if (!stopping && !finished) {
        stopping = true;
        if (!halt()) fail(interrupted);
      }
      return result.promise;
    },
  };
}

/** Starts capturing one voice note for the current Signal conversation. */
export async function beginSignalVoiceRecording(
  signal?: AbortSignal,
  onFailure?: (error: string) => void,
): Promise<SignalVoiceResult<SignalVoiceRecorder>> {
  if (signal?.aborted) return { ok: false, error: cancelled };
  if (
    typeof navigator === "undefined"
    || typeof navigator.mediaDevices?.getUserMedia !== "function"
    || typeof MediaRecorder === "undefined"
  ) {
    return { ok: false, error: "Voice recording isn't available here." };
  }

  let preferred: string | undefined;
  if (typeof MediaRecorder.isTypeSupported === "function") {
    try {
      preferred = formats.find((type) => MediaRecorder.isTypeSupported(type));
    } catch {
      return { ok: false, error: unsupported };
    }
    if (!preferred) return { ok: false, error: unsupported };
  }

  let stream: MediaStream;
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: true });
  } catch {
    return { ok: false, error: "Couldn't access the microphone." };
  }
  const tracks = stream.getTracks();
  const release = () => {
    for (const track of tracks.splice(0)) track.stop();
  };
  if (signal?.aborted) {
    release();
    return { ok: false, error: cancelled };
  }
  try {
    const recorder = new MediaRecorder(stream, preferred ? { mimeType: preferred } : undefined);
    if (recorder.mimeType && !voiceMime(recorder.mimeType)) {
      release();
      return { ok: false, error: unsupported };
    }
    return { ok: true, value: startCapture(recorder, release, signal, onFailure) };
  } catch {
    release();
    return { ok: false, error: "Couldn't start voice recording." };
  }
}
