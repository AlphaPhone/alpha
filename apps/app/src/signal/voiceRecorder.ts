// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
import type { SignalAttachmentMime, SignalUploadAttachmentInput } from "@elizaos/plugin-signal-client";
import { SIGNAL_MAX_ATTACHMENT_BYTES } from "./helpers.ts";

/** Result of capturing or stopping a Signal voice note recording. */
export type SignalVoiceResult<T> =
  | { readonly ok: true; readonly value: T }
  | { readonly ok: false; readonly error: string };

/** Handle for an active browser microphone recording for Signal voice messages. */
export interface SignalVoiceRecorder {
  stop(): Promise<SignalVoiceResult<SignalUploadAttachmentInput>>;
  cancel(): void;
}

const SIGNAL_AUDIO_CANDIDATES: ReadonlyArray<{
  readonly recorderMime: string;
  readonly wireMime: SignalAttachmentMime;
  readonly ext: string;
}> = [
  { recorderMime: "audio/ogg;codecs=opus", wireMime: "audio/ogg", ext: "ogg" },
  { recorderMime: "audio/ogg", wireMime: "audio/ogg", ext: "ogg" },
  { recorderMime: "audio/mp4", wireMime: "audio/aac", ext: "m4a" },
  { recorderMime: "audio/aac", wireMime: "audio/aac", ext: "aac" },
];

function blobToBase64(blob: Blob): Promise<string | undefined> {
  return new Promise((resolve) => {
    const reader = new FileReader();
    reader.onerror = () => resolve(undefined);
    reader.onload = () => {
      const text = typeof reader.result === "string" ? reader.result : "";
      const comma = text.indexOf(",");
      resolve(comma >= 0 ? text.slice(comma + 1) : text);
    };
    reader.readAsDataURL(blob);
  });
}

/** Starts recording a Signal voice note using the browser MediaRecorder API when available. */
export async function beginSignalVoiceRecording(): Promise<SignalVoiceResult<SignalVoiceRecorder>> {
  if (
    typeof navigator === "undefined"
    || typeof navigator.mediaDevices?.getUserMedia !== "function"
    || typeof MediaRecorder === "undefined"
  ) {
    return { ok: false, error: "Voice recording isn't available here." };
  }
  const chosen = SIGNAL_AUDIO_CANDIDATES.find(
    (entry) => typeof MediaRecorder.isTypeSupported === "function" && MediaRecorder.isTypeSupported(entry.recorderMime),
  ) ?? { recorderMime: "audio/ogg", wireMime: "audio/ogg" as const, ext: "ogg" };

  let stream: MediaStream;
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: true });
  } catch {
    return { ok: false, error: "Microphone access was denied." };
  }

  const parts: Blob[] = [];
  let recorder: MediaRecorder;
  try {
    recorder = typeof MediaRecorder.isTypeSupported === "function" && MediaRecorder.isTypeSupported(chosen.recorderMime)
      ? new MediaRecorder(stream, { mimeType: chosen.recorderMime })
      : new MediaRecorder(stream);
  } catch {
    for (const track of stream.getTracks()) track.stop();
    return { ok: false, error: "Couldn't start voice recording." };
  }

  const stopTracks = () => {
    for (const track of stream.getTracks()) track.stop();
  };

  recorder.addEventListener("dataavailable", (event) => {
    if (event.data.size > 0) parts.push(event.data);
  });
  recorder.start();

  return {
    ok: true,
    value: {
      cancel() {
        if (recorder.state !== "inactive") recorder.stop();
        stopTracks();
      },
      stop() {
        return new Promise((resolve) => {
          const finalize = () => {
            stopTracks();
            const audioBlob = new Blob(parts, { type: chosen.wireMime });
            if (audioBlob.size === 0) {
              resolve({ ok: false, error: "Voice message was empty." });
              return;
            }
            if (audioBlob.size > SIGNAL_MAX_ATTACHMENT_BYTES) {
              resolve({ ok: false, error: "Voice message is too large (max 4 MB)." });
              return;
            }
            void blobToBase64(audioBlob).then((base64) => {
              if (!base64) {
                resolve({ ok: false, error: "Couldn't encode voice message." });
                return;
              }
              resolve({
                ok: true,
                value: {
                  mime: chosen.wireMime,
                  base64,
                  fileName: `voice-note.${chosen.ext}`,
                  voiceNote: true,
                },
              });
            });
          };
          if (recorder.state === "inactive") {
            finalize();
            return;
          }
          recorder.addEventListener("stop", finalize, { once: true });
          recorder.stop();
        });
      },
    },
  };
}
