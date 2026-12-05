import { type ChildProcess, execFile, execFileSync, spawn } from "node:child_process";
import fs from "node:fs";
import { scheduler } from "node:timers/promises";
import { promisify } from "node:util";
import { wavSamples } from "./voice-stimuli.ts";

const run = promisify(execFile);

/** This machine's speakers and microphone the lever plays into and records the phone with. */
export const HOST_SINK = "alsa_output.pci-0000_80_1f.3.analog-stereo";
export const HOST_SOURCE = "alsa_input.pci-0000_80_1f.3.analog-stereo";

/** The host's microphone mute and speaker volume as the owner had them. */
export interface HostAudioState {
  readonly sourceMuted: boolean;
  readonly sinkMuted: boolean;
  readonly sinkVolume: string;
}

/** One play of a stimulus, on this machine's clock. */
export interface Played {
  readonly startedAtMs: number;
  readonly endedAtMs: number;
}

/** A recording of this machine's microphone, started at `startedAtMs` on this machine's clock. */
export interface Recording {
  readonly file: string;
  readonly startedAtMs: number;
  readonly stop: () => Promise<void>;
}

/** The host audio the lever took: it plays and records, and puts the owner's settings back. */
export interface HostAudio {
  readonly saved: HostAudioState;
  /** Plays `file` to its end, or until `signal` aborts, which stops the player. */
  readonly play: (file: string, signal?: AbortSignal) => Promise<Played>;
  readonly record: (file: string) => Recording;
  /** Puts back the owner's microphone mute and speaker volume, synchronously so that a signal handler can call it; what it found after. */
  readonly restore: () => HostAudioState;
}

function readState(): HostAudioState {
  const said = (args: readonly string[]) => execFileSync("pactl", args, { encoding: "utf8" });
  return {
    sourceMuted: /Mute: yes/.test(said(["get-source-mute", HOST_SOURCE])),
    sinkMuted: /Mute: yes/.test(said(["get-sink-mute", HOST_SINK])),
    sinkVolume: /(\d+)%/.exec(said(["get-sink-volume", HOST_SINK]))?.[1] ?? "100",
  };
}

/** Saves the host's microphone mute and speaker volume, then unmutes both and sets the speaker to `volumePercent`. */
export function takeHostAudio(volumePercent = 100): HostAudio {
  const saved = readState();
  const set = (args: readonly string[]) => execFileSync("pactl", args, { stdio: "ignore" });
  set(["set-source-mute", HOST_SOURCE, "0"]);
  set(["set-sink-mute", HOST_SINK, "0"]);
  set(["set-sink-volume", HOST_SINK, `${String(volumePercent)}%`]);
  const recorders = new Set<ChildProcess>();
  return {
    saved,
    play: async (file, signal) => {
      const startedAtMs = Date.now();
      await run("pw-play", ["--target", HOST_SINK, "--latency", "20ms", file], { signal });
      return { startedAtMs, endedAtMs: Date.now() };
    },
    record: (file) => {
      const child = spawn("pw-record", ["--target", HOST_SOURCE, "--rate", "48000", "--channels", "1", "--format", "s16", file], { stdio: "ignore" });
      recorders.add(child);
      const startedAtMs = Date.now();
      const exited = new Promise<void>((resolve) => child.once("close", () => resolve()));
      return {
        file,
        startedAtMs,
        stop: async () => {
          child.kill("SIGINT");
          await Promise.race([exited, scheduler.wait(3000)]);
          if (child.exitCode === null) child.kill("SIGKILL");
          recorders.delete(child);
        },
      };
    },
    restore: () => {
      for (const child of recorders) child.kill("SIGKILL");
      recorders.clear();
      set(["set-source-mute", HOST_SOURCE, saved.sourceMuted ? "1" : "0"]);
      set(["set-sink-mute", HOST_SINK, saved.sinkMuted ? "1" : "0"]);
      set(["set-sink-volume", HOST_SINK, `${saved.sinkVolume}%`]);
      return readState();
    },
  };
}

/** The RMS of each 10 ms frame of `samples`. */
export function envelope(samples: Float32Array, rate: number): Float64Array {
  const frame = Math.round(rate / 100);
  const out = new Float64Array(Math.floor(samples.length / frame));
  for (let at = 0; at < out.length; at += 1) {
    let sum = 0;
    for (let one = at * frame; one < (at + 1) * frame; one += 1) sum += (samples[one] ?? 0) ** 2;
    out[at] = Math.sqrt(sum / frame);
  }
  return out;
}

/** Where `probe` best matches inside `track`, in 10 ms frames up to `maxLag`, with its normalised correlation. */
export function bestLag(probe: Float64Array, track: Float64Array, maxLag: number): { readonly lag: number; readonly score: number } {
  const mean = (values: Float64Array, from: number, length: number) => {
    let sum = 0;
    for (let at = from; at < from + length; at += 1) sum += values[at] ?? 0;
    return sum / length;
  };
  const probeMean = mean(probe, 0, probe.length);
  let best = { lag: 0, score: -1 };
  for (let lag = 0; lag <= Math.min(maxLag, track.length - probe.length); lag += 1) {
    const trackMean = mean(track, lag, probe.length);
    let cross = 0;
    let probeSquares = 0;
    let trackSquares = 0;
    for (let at = 0; at < probe.length; at += 1) {
      const one = (probe[at] ?? 0) - probeMean;
      const other = (track[lag + at] ?? 0) - trackMean;
      cross += one * other;
      probeSquares += one * one;
      trackSquares += other * other;
    }
    const score = probeSquares > 0 && trackSquares > 0 ? cross / Math.sqrt(probeSquares * trackSquares) : -1;
    if (score > best.score) best = { lag, score };
  }
  return best;
}

/** What the host microphone heard of one play: how long after the play began the stimulus sounded, and how loud. */
export interface HeardOnHost {
  readonly delayMs: number | undefined;
  readonly score: number;
  readonly peakDbfs: number;
}

/** Finds `stimulusFile` in `recording` by envelope correlation, relative to when `played` began; undefined when the recording is missing or unreadable. */
export function heardOnHost(stimulusFile: string, recording: Recording, played: Played): HeardOnHost | undefined {
  const bytes = fs.existsSync(recording.file) ? fs.readFileSync(recording.file) : undefined;
  if (bytes === undefined || bytes.length <= 44) return undefined;
  const stimulus = wavSamples(fs.readFileSync(stimulusFile));
  const heard = wavSamples(bytes);
  const track = envelope(heard.samples, heard.rate);
  const best = bestLag(envelope(stimulus.samples, stimulus.rate), track, 300);
  const peak = heard.samples.reduce((most, one) => Math.max(most, Math.abs(one)), 0);
  return {
    delayMs: best.score >= 0.5 ? best.lag * 10 - (played.startedAtMs - recording.startedAtMs) : undefined,
    score: Math.round(best.score * 100) / 100,
    peakDbfs: peak > 0 ? Math.round(20 * Math.log10(peak) * 2) / 2 : -120,
  };
}
