// @vitest-environment happy-dom
// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
import { afterEach, describe, expect, it, vi } from "vitest";
import { SIGNAL_MAX_ATTACHMENT_BYTES } from "../src/signal/helpers.ts";
import { beginSignalVoiceRecording } from "../src/signal/voiceRecorder.ts";

afterEach(() => vi.unstubAllGlobals());

function capture(options: {
  readonly mime?: string;
  readonly defaultMime?: string;
  readonly throws?: "start" | "stop";
} = {}) {
  const stopped = vi.fn();
  const getUserMedia = vi.fn(() => Promise.resolve({ getTracks: () => [{ stop: stopped }] }));
  vi.stubGlobal("navigator", { mediaDevices: { getUserMedia } });
  const requested = vi.fn();
  const events = new EventTarget();
  const start = vi.fn(() => {
    if (options.throws === "start") throw new Error("busy");
  });
  const stop = vi.fn(() => {
    if (options.throws === "stop") throw new Error("closed");
  });
  class Recorder {
    static readonly isTypeSupported = options.defaultMime === undefined
      ? (type: string) => type === (options.mime ?? "audio/ogg;codecs=opus")
      : undefined;
    readonly start = start;
    readonly stop = stop;
    readonly addEventListener = events.addEventListener.bind(events);
    readonly mimeType: string;
    constructor(_stream: unknown, config?: MediaRecorderOptions) {
      requested(config?.mimeType);
      this.mimeType = config?.mimeType ?? options.defaultMime ?? "";
    }
  }
  vi.stubGlobal("MediaRecorder", Recorder);
  const data = (content: BlobPart, type = "audio/ogg") => {
    events.dispatchEvent(Object.assign(new Event("dataavailable"), { data: new Blob([content], { type }) }));
  };
  const emit = (name: "error" | "stop") => events.dispatchEvent(new Event(name));
  return { getUserMedia, stopped, requested, start, stop, data, emit };
}

describe("Signal voice messages", () => {
  it.each(["audio/mp4", "audio/webm"])("does not request a microphone for unsupported %s", async (mime) => {
    const rec = capture({ mime });
    expect((await beginSignalVoiceRecording()).ok).toBe(false);
    expect(rec.getUserMedia).not.toHaveBeenCalled();
  });

  it("rejects an unsupported browser default and releases the stream without starting", async () => {
    const rec = capture({ defaultMime: "audio/webm" });
    expect((await beginSignalVoiceRecording()).ok).toBe(false);
    expect(rec.start).not.toHaveBeenCalled();
    expect(rec.stopped).toHaveBeenCalledTimes(1);
  });

  it.each([
    ["audio/ogg;codecs=opus", "audio/ogg", "voice-note.ogg"],
    ["audio/aac", "audio/aac", "voice-note.aac"],
  ])("uses the real %s type, includes the final chunk and closes the microphone before encoding", async (type, mime, fileName) => {
    const rec = capture({ mime: type });
    const active = await beginSignalVoiceRecording();
    if (!active.ok) throw new Error(active.error);
    expect(rec.requested).toHaveBeenCalledWith(type);
    expect(rec.start).toHaveBeenCalledWith(expect.any(Number));
    rec.data("ab", type);
    const sent = active.value.stop();
    expect(active.value.stop()).toBe(sent);
    expect(rec.stop).toHaveBeenCalledTimes(1);
    expect(rec.stopped).toHaveBeenCalledTimes(1);
    rec.data("c", mime);
    rec.emit("stop");
    await expect(sent).resolves.toEqual({ ok: true, value: { mime, fileName, voiceNote: true, base64: "YWJj" } });
    active.value.cancel();
    expect(rec.stopped).toHaveBeenCalledTimes(1);
  });

  it("rejects a mislabeled chunk and ignores all remaining callbacks", async () => {
    const rec = capture();
    const failure = vi.fn();
    const active = await beginSignalVoiceRecording(undefined, failure);
    if (!active.ok) throw new Error(active.error);
    rec.data("a");
    rec.data("b", "audio/webm;codecs=opus");
    rec.data("c");
    rec.emit("stop");
    expect(failure).toHaveBeenCalledTimes(1);
    expect(rec.stopped).toHaveBeenCalledTimes(1);
    expect((await active.value.stop()).ok).toBe(false);
  });

  it("enforces the cumulative limit before keeping any bytes over the maximum", async () => {
    const rec = capture();
    const failure = vi.fn();
    const active = await beginSignalVoiceRecording(undefined, failure);
    if (!active.ok) throw new Error(active.error);
    rec.data(new Uint8Array(SIGNAL_MAX_ATTACHMENT_BYTES));
    expect(rec.stopped).not.toHaveBeenCalled();
    rec.data("x");
    expect(failure).toHaveBeenCalledWith(expect.stringContaining("too large"));
    expect(rec.stopped).toHaveBeenCalledTimes(1);
    expect((await active.value.stop()).ok).toBe(false);
  });

  it.each(["start", "stop"] as const)("releases tracks when recorder.%s throws", async (throws) => {
    const rec = capture({ throws });
    const active = await beginSignalVoiceRecording();
    expect(active.ok).toBe(throws === "stop");
    if (active.ok) expect((await active.value.stop()).ok).toBe(false);
    expect(rec.stopped).toHaveBeenCalledTimes(1);
  });

  it.each(["error", "stop"] as const)("recovers from an unexpected %s without auto-sending", async (event) => {
    const rec = capture();
    const failure = vi.fn();
    const active = await beginSignalVoiceRecording(undefined, failure);
    if (!active.ok) throw new Error(active.error);
    rec.data("a");
    rec.emit(event);
    expect(rec.stopped).toHaveBeenCalledTimes(1);
    expect(failure).toHaveBeenCalledTimes(1);
    expect((await active.value.stop()).ok).toBe(false);
  });

  it("drops a late final chunk on session cancellation and allows a fresh recording", async () => {
    const rec = capture();
    const scope = new AbortController();
    const active = await beginSignalVoiceRecording(scope.signal);
    if (!active.ok) throw new Error(active.error);
    const pending = active.value.stop();
    scope.abort();
    rec.data("late");
    rec.emit("stop");
    expect((await pending).ok).toBe(false);
    expect(rec.stopped).toHaveBeenCalledTimes(1);
    const next = capture();
    const resumed = await beginSignalVoiceRecording();
    if (!resumed.ok) throw new Error(resumed.error);
    resumed.value.cancel();
    resumed.value.cancel();
    expect(next.stopped).toHaveBeenCalledTimes(1);
  });
});
