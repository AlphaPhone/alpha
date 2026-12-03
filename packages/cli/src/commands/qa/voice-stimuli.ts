import { execFile } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { promisify } from "node:util";

const run = promisify(execFile);

/** What a stimulus holds, as the oracles judge it. */
export type StimulusKind = "Words" | "Filler" | "NonWord" | "Music" | "Far" | "Mixed";

/** How one stimulus is made: a Piper voice saying text, an ESC-50 clip, an ffmpeg source, or parts one after another. */
export type StimulusRecipe =
  | { readonly make: "piper"; readonly voice: "amy" | "ryan"; readonly text: string; readonly filter?: string }
  | { readonly make: "esc50"; readonly clip: string }
  | { readonly make: "lavfi"; readonly graph: string; readonly ms: number }
  | { readonly make: "parts"; readonly parts: readonly (StimulusRecipe | { readonly make: "gap"; readonly ms: number })[] };

/** A sound the lever can play from this machine's speakers, at 48 kHz mono with 200 ms of lead and 1.5 s of tail. */
export interface Stimulus {
  readonly id: string;
  readonly kind: StimulusKind;
  readonly file: string;
  readonly durationMs: number;
  /** Where in the file the sound itself starts, after the lead. */
  readonly soundAtMs: number;
  /** Where in the file the first words start, when it holds words. */
  readonly wordsAtMs: number | undefined;
  /** How long the sound itself lasts, without lead or tail. */
  readonly soundMs: number;
  readonly script?: string;
}

/** A stimulus not yet made. */
export interface StimulusSpec {
  readonly id: string;
  readonly kind: StimulusKind;
  readonly recipe: StimulusRecipe;
  readonly script?: string;
}

const RATE = 48000;
const LEAD_MS = 200;
const TAIL_MS = 1500;
const VERSION = 3;

/** Where the lever finds its voices, clips and cache. */
export interface StimulusPlaces {
  readonly piper: string;
  readonly voices: string;
  readonly esc50: string;
  readonly cache: string;
}

/** The places under `~/.cache/alpha` the owner set up for the voice lever. */
export function stimulusPlaces(home = os.homedir()): StimulusPlaces {
  const base = path.join(home, ".cache/alpha");
  return { piper: path.join(base, "voice-python/bin/piper"), voices: path.join(base, "voice-qa/voices"), esc50: path.join(base, "voice-qa/esc50"), cache: path.join(base, "voice-qa/stimuli") };
}

/** The sample count and rate of a 16-bit PCM WAV file's data, read from its chunks. */
export function wavInfo(bytes: Buffer): { readonly rate: number; readonly channels: number; readonly dataAt: number; readonly samples: number } {
  if (bytes.toString("ascii", 0, 4) !== "RIFF" || bytes.toString("ascii", 8, 12) !== "WAVE") throw new Error("not a WAV file");
  let at = 12;
  let rate = 0;
  let channels = 1;
  for (;;) {
    if (at + 8 > bytes.length) throw new Error("WAV file has no data chunk");
    const id = bytes.toString("ascii", at, at + 4);
    const size = bytes.readUInt32LE(at + 4);
    if (id === "fmt ") {
      channels = bytes.readUInt16LE(at + 10);
      rate = bytes.readUInt32LE(at + 12);
    }
    if (id === "data") {
      const length = size === 0 || size === 0xffffffff || at + 8 + size > bytes.length ? bytes.length - at - 8 : size;
      return { rate, channels, dataAt: at + 8, samples: Math.floor(length / 2 / channels) };
    }
    at += 8 + size + (size % 2);
  }
}

/** The first channel of a 16-bit PCM WAV file, as samples in -1..1. */
export function wavSamples(bytes: Buffer): { readonly rate: number; readonly samples: Float32Array } {
  const info = wavInfo(bytes);
  const samples = new Float32Array(info.samples);
  for (let at = 0; at < info.samples; at += 1) samples[at] = bytes.readInt16LE(info.dataAt + at * 2 * info.channels) / 32768;
  return { rate: info.rate, samples };
}

async function ffmpeg(args: readonly string[]): Promise<void> {
  await run("ffmpeg", ["-hide_banner", "-loglevel", "error", "-y", ...args], { maxBuffer: 16 << 20 });
}

const NORMAL = `aresample=${String(RATE)},aformat=sample_fmts=s16:channel_layouts=mono`;
export const REFERENCE_LOUDNESS = "loudnorm=I=-16:TP=-1.5:LRA=11";
const TRIM = "silenceremove=start_periods=1:start_threshold=-55dB,areverse,silenceremove=start_periods=1:start_threshold=-55dB,areverse";

/** Makes the sound of `recipe` alone into `out`, a 48 kHz mono WAV with no lead or tail; returns where its words start, when it has any. */
async function sound(recipe: StimulusRecipe, out: string, places: StimulusPlaces, scratch: string): Promise<number | undefined> {
  switch (recipe.make) {
    case "piper": {
      const raw = `${out}.piper.wav`;
      const said = run(places.piper, ["-m", path.join(places.voices, `en_US-${recipe.voice}-medium.onnx`), "-f", raw]);
      said.child.stdin?.end(recipe.text);
      await said;
      await ffmpeg(["-i", raw, "-af", [TRIM, REFERENCE_LOUDNESS, ...(recipe.filter === undefined ? [] : [recipe.filter]), NORMAL].join(","), out]);
      fs.rmSync(raw, { force: true });
      return 0;
    }
    case "esc50":
      await ffmpeg(["-i", path.join(places.esc50, recipe.clip), "-af", `${TRIM},${REFERENCE_LOUDNESS},${NORMAL}`, out]);
      return undefined;
    case "lavfi":
      await ffmpeg(["-f", "lavfi", "-i", recipe.graph, "-t", String(recipe.ms / 1000), "-af", NORMAL, out]);
      return undefined;
    case "parts": {
      const files: string[] = [];
      let wordsAt: number | undefined;
      let elapsed = 0;
      for (const [at, part] of recipe.parts.entries()) {
        const file = path.join(scratch, `${path.basename(out)}.${String(at)}.wav`);
        const words = part.make === "gap" ? (await ffmpeg(["-f", "lavfi", "-i", `anullsrc=r=${String(RATE)}:cl=mono`, "-t", String(part.ms / 1000), "-af", NORMAL, file]), undefined) : await sound(part, file, places, scratch);
        if (words !== undefined && wordsAt === undefined) wordsAt = elapsed + words;
        elapsed += (wavInfo(fs.readFileSync(file)).samples / RATE) * 1000;
        files.push(file);
      }
      await ffmpeg([...files.flatMap((file) => ["-i", file]), "-filter_complex", `${files.map((_, at) => `[${String(at)}:a]`).join("")}concat=n=${String(files.length)}:v=0:a=1,${NORMAL}`, out]);
      for (const file of files) fs.rmSync(file, { force: true });
      return wordsAt;
    }
  }
}

/** The stimulus `spec`, made once and cached by the hash of its recipe in the lever's stimulus cache. */
export async function makeStimulus(spec: StimulusSpec, places: StimulusPlaces): Promise<Stimulus> {
  fs.mkdirSync(places.cache, { recursive: true });
  const hash = createHash("sha256").update(JSON.stringify({ VERSION, recipe: spec.recipe })).digest("hex").slice(0, 20);
  const file = path.join(places.cache, `${hash}.wav`);
  const meta = `${file}.json`;
  if (!fs.existsSync(file) || !fs.existsSync(meta)) {
    const scratch = fs.mkdtempSync(path.join(places.cache, "make-"));
    try {
      const bare = path.join(scratch, "sound.wav");
      const wordsAt = await sound(spec.recipe, bare, places, scratch);
      const soundMs = Math.round((wavInfo(fs.readFileSync(bare)).samples / RATE) * 1000);
      await ffmpeg(["-i", bare, "-af", `adelay=${String(LEAD_MS)},apad=pad_dur=${String(TAIL_MS / 1000)},${NORMAL}`, "-bitexact", "-map_metadata", "-1", `${file}.part.wav`]);
      fs.renameSync(`${file}.part.wav`, file);
      fs.writeFileSync(meta, JSON.stringify({ soundMs, wordsAt: wordsAt ?? null }));
    } finally {
      fs.rmSync(scratch, { recursive: true, force: true });
    }
  }
  const made = JSON.parse(fs.readFileSync(meta, "utf8")) as { readonly soundMs: number; readonly wordsAt: number | null };
  const durationMs = Math.round((wavInfo(fs.readFileSync(file)).samples / RATE) * 1000);
  const wordsAtMs = spec.kind === "NonWord" || spec.kind === "Music" || made.wordsAt === null ? undefined : LEAD_MS + Math.round(made.wordsAt);
  return { id: spec.id, kind: spec.kind, file, durationMs, soundAtMs: LEAD_MS, wordsAtMs, soundMs: made.soundMs, ...(spec.script === undefined ? {} : { script: spec.script }) };
}

/** The ESC-50 clips of `category` the owner downloaded, by file name, in a stable order. */
export function esc50Clips(places: StimulusPlaces, category: string): readonly string[] {
  return fs.existsSync(places.esc50) ? fs.readdirSync(places.esc50).filter((name) => name.startsWith(`${category}--`) && name.endsWith(".wav")).sort() : [];
}
