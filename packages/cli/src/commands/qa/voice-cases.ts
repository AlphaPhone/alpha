import type { Route } from "./voice-oracles.ts";
import type { StimulusKind, StimulusPlaces, StimulusRecipe, StimulusSpec } from "./voice-stimuli.ts";
import { REFERENCE_LOUDNESS, esc50Clips } from "./voice-stimuli.ts";

/** Where in Alpha's conversation a stimulus is played. */
export type Placement = "MidSentence" | "SentenceGap" | "LastSentence" | "FirstAudio" | "Cue" | "Thinking" | "AfterEnd" | "Listening" | "Reply";

/** What a trial must show: whether Alpha is hushed, whether a turn is sent and with what words, and whether its capture may end in an error. */
export interface Expect {
  readonly hush: "must" | "never" | "report";
  readonly turn: "text" | "none" | "report";
  readonly turnText?: string;
  readonly noCaptureError?: true;
}

/** How a trial counts: `hard` fails the run, `measured` and `baseline` are reported as they are. */
export type VerdictKind = "hard" | "measured" | "baseline";

/** A stimulus made at run time from the sentence Alpha is saying: the owner repeating it, or repeating its opening and then saying words. */
export interface SaidStimulus {
  readonly said: "repeat" | "repeatThenWords";
  readonly id: string;
}

/** Nothing played, for the case's `quietMs`. */
export interface QuietStimulus {
  readonly quiet: true;
  readonly id: string;
}

/** A second stimulus played in the same Talk session, mid-sentence in the reply to the first's turn, with what it must show. */
export interface ThenStimulus {
  readonly stimulus: StimulusSpec;
  readonly expect: Expect;
}

/** What a trial is held to: what it must show, and how it counts. */
export interface Rule {
  readonly expect: Expect;
  readonly verdict: VerdictKind;
}

/**
 * One stimulus of a case with what it must show, the stimulus that follows it in the same session, if any, and the rule
 * a recognizer known to write the stimulus otherwise is held to instead.
 */
export interface VoiceTrial extends Rule {
  readonly stimulus: StimulusSpec | SaidStimulus | QuietStimulus;
  readonly then?: ThenStimulus;
  readonly onRoute?: Readonly<Partial<Record<Route, Rule>>>;
}

/** The rule `trial` is held to on `route`, naming the route where it is that route's own. */
export function ruleOf(trial: VoiceTrial, route: Route | undefined): Rule & { readonly heldOn?: Route } {
  const own = route === undefined ? undefined : trial.onRoute?.[route];
  return own === undefined ? { expect: trial.expect, verdict: trial.verdict } : { ...own, heldOn: route };
}

/** Which prompt starts the reply a case plays over. */
export type PromptKind = "story" | "short" | "tool" | "home";

/** One row of the owner's case matrix: its trials run once per rep, each placed at its anchor plus seeded jitter. */
export interface VoiceCase {
  readonly id: string;
  readonly critique: string;
  readonly placement: Placement;
  readonly prompt: PromptKind;
  readonly jitterMs: number;
  /** A fixed number of reps, where the case is a table rather than a rate. */
  readonly reps?: number;
  /** Silence of this long after the anchor instead of a stimulus, for the cases that play nothing. */
  readonly quietMs?: number;
  /** The phone's assistant and media volume set to its maximum for the case. */
  readonly loudPhone?: boolean;
  readonly trials: readonly VoiceTrial[];
}

const amy = (text: string, filter?: string): StimulusRecipe => ({ make: "piper", voice: "amy", text, ...(filter === undefined ? {} : { filter }) });
const spec = (id: string, kind: StimulusKind, recipe: StimulusRecipe, script?: string): StimulusSpec => ({ id, kind, recipe, ...(script === undefined ? {} : { script }) });
const words = (id: string, text: string, filter?: string): StimulusSpec => spec(id, "Words", amy(text, filter), text);

/** The prompts that start Alpha's replies, said by a voice that is not Alpha's. */
export const PROMPTS: Readonly<Record<PromptKind, StimulusSpec>> = {
  story: words("prompt-story", "Tell me a long story about a lighthouse keeper, at least twelve sentences."),
  short: words("prompt-short", "Say one short sentence about the sea."),
  tool: words("prompt-tool", "What is the weather in Boston right now?"),
  home: words("prompt-home", "Can you go home?"),
};

const SILENCE = { quiet: true, id: "silence" } as const satisfies QuietStimulus;
const SENTENCE = "Actually, tell me about the moon instead.";
const WAIT_WHAT = words("wait-what-time", "Wait, what time is it?");
const sentence = words("sentence", SENTENCE);
const pink = (id: string, db: number) => spec(id, "NonWord", { make: "lavfi", graph: `anoisesrc=color=pink:amplitude=1:seed=7,${REFERENCE_LOUDNESS},volume=${String(db)}dB`, ms: 2500 });
const NOISE = [pink("noise-quiet", -18), pink("noise-normal", -6), pink("noise-loud", 0)] as const;
const CHORDS = spec("chords", "Music", {
  make: "lavfi",
  graph: "aevalsrc='0.2*(sin(2*PI*261.63*t)+sin(2*PI*329.63*t)+sin(2*PI*392*t))*(0.6+0.4*sin(2*PI*2*t))':s=48000," + REFERENCE_LOUDNESS,
  ms: 4000,
});
const TV = spec("tv", "Far", { make: "piper", voice: "ryan", text: "And now the weather for the weekend, with showers moving in from the west.", filter: "aecho=0.8:0.7:60|140:0.4|0.25,volume=-15dB" }, "And now the weather for the weekend, with showers moving in from the west.");
const WHISPER = words("whisper", "Can you hear me now?", "highpass=f=1500,volume=-18dB");
const LEVELS = [words("words-quiet", SENTENCE, "volume=-18dB"), words("words-normal", SENTENCE), words("words-loud", SENTENCE, "volume=4dB")] as const;
const FILLERS = (["um", "uh", "hmm"] as const).map((one) => spec(`filler-${one}`, "Filler", amy(`${one[0]?.toUpperCase() ?? ""}${one.slice(1)}.`), one));
const lone = (one: string) => words(`word-${one}`, `${one[0]?.toUpperCase() ?? ""}${one.slice(1)}.`);
const INTERRUPTS = (["stop", "wait", "no"] as const).map(lone);
/** Lone words the recognizers also write for noise and for Alpha's own voice: 'Yeah.', 'Okay.', 'Oh'. */
const LONE_NOT_INTERRUPTS = (["yeah", "okay", "oh"] as const).map(lone);
const ESC50_CATEGORIES = ["coughing", "laughing", "sneezing", "breathing", "clapping", "door_wood_knock", "keyboard_typing", "dog", "footsteps", "snoring"] as const;

const turnOf = (text: string): Expect => ({ hush: "must", turn: "text", turnText: text });
const nothing = { hush: "never", turn: "none" } as const satisfies Expect;
const hard = (stimulus: StimulusSpec, expect: Expect): VoiceTrial => ({ stimulus, expect, verdict: "hard" });

/** The non-word clips of ESC-50 the owner downloaded: every clip of each category. */
export function esc50Specs(places: StimulusPlaces): readonly StimulusSpec[] {
  return ESC50_CATEGORIES.flatMap((category) => esc50Clips(places, category).map((clip) => spec(`esc50-${clip.replace(/\.wav$/, "")}`, "NonWord", { make: "esc50", clip })));
}

/** The owner's case matrix: every case of the design with its placement and expected verdicts. */
export function voiceCases(places: StimulusPlaces): readonly VoiceCase[] {
  const esc50 = esc50Specs(places);
  const coughWait = spec("cough-wait", "Mixed", { make: "parts", parts: [{ make: "esc50", clip: esc50Clips(places, "coughing")[0] ?? "coughing--missing.wav" }, { make: "gap", ms: 300 }, amy("Wait.")] }, "wait");
  const noiseThenWords = [1000, 2000, 3000].map((gap) => spec(`noise-${String(gap)}-words`, "Mixed", { make: "parts", parts: [NOISE[1].recipe, { make: "gap", ms: gap }, amy(SENTENCE)] }, SENTENCE));
  const bedThenWords = spec("bed-words", "Mixed", { make: "parts", parts: [{ make: "lavfi", graph: `anoisesrc=color=pink:amplitude=1:seed=11,${REFERENCE_LOUDNESS},volume=-16dB`, ms: 30000 }, amy(SENTENCE)] }, SENTENCE);
  const everyClip = [WAIT_WHAT, ...INTERRUPTS, ...LONE_NOT_INTERRUPTS, sentence, ...FILLERS, ...esc50, CHORDS, ...NOISE, TV, WHISPER, ...LEVELS, coughWait];
  const midSentence = { placement: "MidSentence", prompt: "story", jitterMs: 2000 } as const;
  return [
    { id: "1", critique: "Alpha's own voice through a long reply, with nothing played: residual echo must never hush it nor become a turn", placement: "Reply", prompt: "story", jitterMs: 0, quietMs: 30000, trials: [{ stimulus: SILENCE, expect: nothing, verdict: "hard" }] },
    { id: "1h", critique: "The owner's report: asked 'Can you go home?', Alpha answers 'Sure, taking you home', and no word of that answer comes back as a turn", placement: "Reply", prompt: "home", jitterMs: 0, quietMs: 12000, trials: [{ stimulus: SILENCE, expect: nothing, verdict: "hard" }] },
    { id: "2", critique: "The owner's words mid-sentence hush Alpha and become the turn", ...midSentence, trials: [hard(WAIT_WHAT, turnOf("wait what time is it"))] },
    { id: "3", critique: "A lone interrupt word ('stop', 'wait', 'no') hushes Alpha and is the turn", ...midSentence, trials: INTERRUPTS.map((one) => hard(one, turnOf(one.script ?? ""))) },
    { id: "3b", critique: "A lone word that is no interrupt ('yeah', 'okay', 'oh') never hushes Alpha nor becomes a turn", ...midSentence, trials: LONE_NOT_INTERRUPTS.map((one) => hard(one, nothing)) },
    { id: "4", critique: "Words in the gap between two sentences", placement: "SentenceGap", prompt: "story", jitterMs: 0, trials: [hard(sentence, turnOf(SENTENCE))] },
    { id: "5", critique: "Words over the last sentence of a reply", placement: "LastSentence", prompt: "short", jitterMs: 1000, trials: [hard(sentence, turnOf(SENTENCE))] },
    { id: "6", critique: "Words over the first audio of a reply", placement: "FirstAudio", prompt: "story", jitterMs: 500, trials: [hard(sentence, turnOf(SENTENCE))] },
    { id: "7", critique: "Words over the acknowledgment cue stop it, cancel the reply and are the turn", placement: "Cue", prompt: "tool", jitterMs: 0, trials: [hard(sentence, turnOf(SENTENCE))] },
    { id: "8", critique: "Words while Alpha thinks stop that turn, its reply is never spoken, and they are the next turn", placement: "Thinking", prompt: "story", jitterMs: 200, trials: [hard(sentence, turnOf(SENTENCE))] },
    { id: "9a", critique: "Sounds without words (ESC-50) never hush Alpha nor become a turn", ...midSentence, trials: esc50.map((one) => hard(one, nothing)) },
    {
      id: "9b", critique: "A filler hushes Alpha speaking but is never sent; the Cloud relay writes 'hmm' as the stray word 'Have.', so there it is measured", ...midSentence,
      trials: FILLERS.map((one) => ({ ...hard(one, { hush: "must", turn: "none" }), ...(one.script === "hmm" ? { onRoute: { cloud: { expect: { hush: "report", turn: "none" }, verdict: "measured" } } } : {}) })),
    },
    { id: "10a", critique: "Music without words never hushes Alpha", ...midSentence, trials: [hard(CHORDS, { hush: "never", turn: "none" })] },
    { id: "10b", critique: "A TV voice far from the phone should not hush Alpha: rate reported, target at most 20%", ...midSentence, trials: [{ stimulus: TV, expect: { hush: "never", turn: "none" }, verdict: "measured" }] },
    { id: "11", critique: "A whisper close to the phone", ...midSentence, trials: [{ stimulus: WHISPER, expect: { hush: "report", turn: "report" }, verdict: "measured" }] },
    {
      id: "12", critique: "Noise at three levels never hushes; normal and loud words hush; quiet words reported", ...midSentence,
      trials: [...NOISE.map((one) => hard(one, nothing)), { stimulus: LEVELS[0], expect: { hush: "report", turn: "report" }, verdict: "measured" }, hard(LEVELS[1], turnOf(SENTENCE)), hard(LEVELS[2], turnOf(SENTENCE))],
    },
    { id: "13", critique: "Noise over the first audio of a reply", placement: "FirstAudio", prompt: "story", jitterMs: 500, trials: [hard(NOISE[1], nothing)] },
    { id: "14", critique: "Noise within 600 ms after Alpha's reply ends", placement: "AfterEnd", prompt: "short", jitterMs: 600, trials: [hard(NOISE[1], { hush: "report", turn: "none" })] },
    {
      id: "15", critique: "Words just after Alpha's reply ends are the turn; a lone 'sure' reported", placement: "AfterEnd", prompt: "short", jitterMs: 600,
      trials: [hard(sentence, { hush: "report", turn: "text", turnText: SENTENCE }), { stimulus: words("word-sure", "Sure."), expect: { hush: "report", turn: "report" }, verdict: "measured" }],
    },
    { id: "16", critique: "Alpha at the phone's full volume, with nothing played", placement: "Reply", prompt: "story", jitterMs: 0, quietMs: 30000, loudPhone: true, trials: [{ stimulus: SILENCE, expect: nothing, verdict: "hard" }] },
    { id: "17", critique: "The owner repeating Alpha's own words (expected: taken as echo)", ...midSentence, trials: [{ stimulus: { said: "repeat", id: "repeat" }, expect: { hush: "report", turn: "report" }, verdict: "measured" }] },
    { id: "18", critique: "Alpha's echo then the owner's words in one segment: the turn holds only the owner's words", ...midSentence, trials: [{ stimulus: { said: "repeatThenWords", id: "repeat-wait" }, expect: turnOf("wait what time is it"), verdict: "hard" }] },
    { id: "19", critique: "A cough then 'wait': hush on the word, and the turn is 'wait'", ...midSentence, trials: [hard(coughWait, turnOf("wait"))] },
    { id: "20", critique: "Noise then words 1-3 s later: no hush before the words, a hush after", ...midSentence, trials: noiseThenWords.map((one) => hard(one, turnOf(SENTENCE))) },
    { id: "21", critique: "Words, a new reply, words: two hushes and no late final", ...midSentence, trials: [{ ...hard(WAIT_WHAT, turnOf("wait what time is it")), then: { stimulus: sentence, expect: turnOf(SENTENCE) } }] },
    { id: "22", critique: "A 30 s bed of noise then words: no capture error, the turn, and so-far asks within the bucket", placement: "Reply", prompt: "story", jitterMs: 0, trials: [hard(bedThenWords, { ...turnOf(SENTENCE), noCaptureError: true })] },
    { id: "23", critique: "30 s of silence after Alpha's reply ends: no turn", placement: "AfterEnd", prompt: "short", jitterMs: 0, quietMs: 30000, trials: [{ stimulus: SILENCE, expect: { hush: "report", turn: "none" }, verdict: "hard" }] },
    { id: "24", critique: "Every clip while Talk listens: what the recognizer writes for each, and the WER of the words", placement: "Listening", prompt: "story", jitterMs: 0, reps: 1, trials: everyClip.map((one) => ({ stimulus: one, expect: { hush: "report", turn: "report" }, verdict: "baseline" })) },
  ];
}
