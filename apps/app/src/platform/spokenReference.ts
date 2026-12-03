// spec/app/voice/index.md, "Only the owner's words interrupt Alpha, thinking or speaking; a sound without words, a voice far from the phone, or Alpha's own voice never does"
import { type Hearing, interruptWords } from "../../gen/app__voice.ts"
import { isFillerWord, spokenWordsOf } from "@elizaos/agent"

/** Speech that starts this long after Alpha's last audio ended is the owner's, whatever it says: a room's echo of the speaker has died away by then. */
export const ECHO_TAIL_MS = 600

/** Heard words are Alpha's echo when at least this share of them are Alpha's own words, in the order Alpha said them. */
export const ECHO_SHARE = 0.6

/** Heard words are Alpha's echo only when at least this many of them, or all of fewer, run on exactly as Alpha said them: common words scattered through a reply are no echo. */
export const ECHO_RUN = 3

/** One heard word is Alpha's echo when it is among this many words that open what Alpha is saying: the phone's echo canceller is still adapting as Alpha starts, so its first words leak into the microphone. */
export const ECHO_OPENING = 3

/** How many of the words Alpha said last a segment the owner took over is compared with: about the two sentences that were sounding as it began. */
export const SAYING_WORDS = 40

/** A recognizer's final arrives up to this long after the words it holds ended: its end-of-speech silence and its decoding. */
export const FINAL_LAG_MS = 2000

const REFERENCE_WORDS = 400
const HEARD_WORDS = 60

/** The time now, for comparing when speech began with when Alpha's audio ended. @throws {never} */
export function nowMs(): number {
  return Date.now()
}

/** About how long the phone's own voice takes to say `text`, with a moment for its player to start: it does not report its end. @throws {never} */
export function localSpeechLastsMs(text: string): number {
  return 1000 + text.length * 75
}

/** The words of `text`, lower case, without punctuation. @throws {never} */
export function spokenWords(text: string): string[] {
  return text.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter((word) => word !== "")
}

/** Whether `heard` appears as consecutive words inside `said`, optionally allowing minor ASR substitutions. @throws {never} */
function containsPhrase(heard: ReadonlyArray<string>, said: ReadonlyArray<string>, fuzzy = false): boolean {
  if (heard.length === 0 || heard.length > said.length) return false
  for (let i = 0; i <= said.length - heard.length; i++) {
    let match = true
    for (let j = 0; j < heard.length; j++) {
      const saidWord = said[i + j] ?? ""
      const heardWord = heard[j] ?? ""
      if (fuzzy ? !wordsMatch(heardWord, saidWord) : saidWord !== heardWord) {
        match = false
        break
      }
    }
    if (match) return true
  }
  return false
}

/** Whether the edit distance between `a` and `b` is at most `max`. @throws {never} */
function editDistanceWithin(a: string, b: string, max: number): boolean {
  if (Math.abs(a.length - b.length) > max) return false
  let prev = Array.from({ length: b.length + 1 }, (_, i) => i)
  for (let i = 1; i <= a.length; i++) {
    const curr = new Array<number>(b.length + 1)
    curr[0] = i
    let rowMin = i
    for (let j = 1; j <= b.length; j++) {
      const cost = a[i - 1] === b[j - 1] ? 0 : 1
      const best = Math.min((prev[j] ?? i) + 1, (curr[j - 1] ?? j) + 1, (prev[j - 1] ?? 0) + cost)
      curr[j] = best
      if (best < rowMin) rowMin = best
    }
    if (rowMin > max) return false
    prev = curr
  }
  return (prev[b.length] ?? max + 1) <= max
}

/** Whether a heard word matches a word Alpha said, allowing minor AEC-distorted ASR substitutions (such as "top"/"tap" or "account"/"accounts"). @throws {never} */
function wordsMatch(heard: string, said: string): boolean {
  if (heard === said) return true
  if (heard.length < 3 || said.length < 3 || heard[0] !== said[0]) return false
  if (heard.length === 3 && said.length === 3) {
    return heard[2] === said[2] && editDistanceWithin(heard, said, 1)
  }
  return editDistanceWithin(heard, said, Math.min(heard.length, said.length) >= 6 ? 2 : 1)
}

/** How many of `heard`, in order, are found in order within `said`. @throws {never} */
function inOrder(heard: ReadonlyArray<string>, said: ReadonlyArray<string>): number {
  let row = new Array<number>(said.length + 1).fill(0)
  for (const word of heard) {
    const next = new Array<number>(said.length + 1).fill(0)
    for (let j = 1; j <= said.length; j++) {
      const saidWord = said[j - 1] ?? ""
      next[j] = wordsMatch(word, saidWord) ? (row[j - 1] ?? 0) + 1 : Math.max(row[j] ?? 0, next[j - 1] ?? 0)
    }
    row = next
  }
  return row[said.length] ?? 0
}

/** The longest run of `heard` found consecutively within `said`. @throws {never} */
function longestRun(heard: ReadonlyArray<string>, said: ReadonlyArray<string>): number {
  let best = 0
  let row = new Array<number>(said.length + 1).fill(0)
  for (const word of heard) {
    const next = new Array<number>(said.length + 1).fill(0)
    for (let j = 1; j <= said.length; j++) {
      if (!wordsMatch(word, said[j - 1] ?? "")) continue
      next[j] = (row[j - 1] ?? 0) + 1
      best = Math.max(best, next[j])
    }
    row = next
  }
  return best
}

/**
 * What Alpha is saying and has just said, the reference the voice service compares what the microphone hears with:
 * the words of the reply being spoken and of the one before it, and when Alpha's audio last ended.
 */
export class SpokenReference {
  #turn = 0
  #current: string[] = []
  #previous: string[] = []
  #playing = 0
  #quietAt = Number.NEGATIVE_INFINITY

  /** A reply of `turn` is about to be spoken: the reply before it stays in the reference. @throws {never} */
  track(turn: number): void {
    if (turn === this.#turn) return
    this.#turn = turn
    this.#previous = this.#current
    this.#current = []
  }

  /** Alpha starts saying `text`, until `said`. @throws {never} */
  saying(text: string): void {
    this.#current = [...this.#current, ...spokenWords(text)].slice(-REFERENCE_WORDS)
    this.#playing += 1
  }

  /** Audio started by `saying` ended, at `at`. @throws {never} */
  said(at: number): void {
    this.#playing = Math.max(0, this.#playing - 1)
    this.#quietAt = Math.max(this.#quietAt, at)
  }

  /** Clear remembered words and quiet window once a Talk session's audio is confirmed quiet. @throws {never} */
  clear(): void {
    this.#turn = 0
    this.#current = []
    this.#previous = []
    this.#playing = 0
    this.#quietAt = Number.NEGATIVE_INFINITY
  }

  /** Whether Alpha is speaking now. */
  get speaking(): boolean {
    return this.#playing > 0
  }

  /** Whether speech starting at `at` may be Alpha's own: Alpha is speaking, or its audio ended a moment ago. @throws {never} */
  near(at: number): boolean {
    return this.#playing > 0 || at - this.#quietAt <= ECHO_TAIL_MS
  }

  /** Whether a recognizer's final arriving at `at` may hold Alpha's own words: they ended up to `FINAL_LAG_MS` before it. @throws {never} */
  nearFinal(at: number): boolean {
    return this.near(at - FINAL_LAG_MS)
  }

  /** Whether `heard` is mostly Alpha's own words, in the order Alpha said them, with a run of them word for word; one word is Alpha's only as a word of what it says now while still being heard, or as one of the words that open it once heard, and two only as words Alpha said together. @throws {never} */
  echoes(heard: string, partial = false): boolean {
    const words = spokenWords(heard).slice(0, HEARD_WORDS)
    if (words.length === 0) return false
    if (words.length === 1) return partial ? containsPhrase(words, this.#current) : containsPhrase(words, this.#current.slice(0, ECHO_OPENING))
    if (words.length === 2) return containsPhrase(words, this.#current, true) || containsPhrase(words, this.#previous, true)
    const said = [...this.#previous, ...this.#current]
    return longestRun(words, said) >= ECHO_RUN && inOrder(words, said) >= Math.ceil(words.length * ECHO_SHARE)
  }

  /**
   * What `heard` holds for the spec's `heardOf` to class: its words and fillers, without sound tags, its first two words
   * besides fillers, whether they are Alpha's echo, and how loud they were. In a segment the owner's words have claimed,
   * nothing is weighed as echo, but it is still heard near Alpha's voice. @throws {never}
   */
  hearing(heard: string, at: { readonly overAlpha: boolean; readonly duringAlpha: boolean; readonly claimed: boolean; readonly partial: boolean; readonly levelDb: number | undefined }): Hearing {
    const words = spokenWordsOf(heard)
    const said = words.filter((word) => !isFillerWord(word))
    return {
      words: said.length,
      fillers: words.length - said.length,
      first: said[0] ?? "",
      second: said[1] ?? "",
      echo: at.overAlpha && !at.claimed && this.echoes(words.join(" "), at.partial),
      overAlpha: at.overAlpha,
      duringAlpha: at.duringAlpha,
      levelDb: Math.round(at.levelDb ?? 0),
    }
  }

  /**
   * `heard` without the words that open it as Alpha had just said them: the echo that opened a segment the owner then
   * took over, a run of at least `ECHO_RUN` words, or one or two words right before the owner's first interrupt word.
   * Its last word is always kept, and a word such as "can't" is never cut. @throws {never}
   */
  ownerPart(heard: string): string {
    const found = [...heard.matchAll(/[\p{L}\p{N}]+(?:['’-][\p{L}\p{N}]+)*/gu)]
    const saying = this.#current.slice(-SAYING_WORDS)
    let echoed = 0
    let run: string[] = []
    while (echoed < found.length - 1) {
      const next = [...run, ...spokenWords(found[echoed]?.[0] ?? "")]
      if (!containsPhrase(next, saying, true)) break
      run = next
      echoed += 1
    }
    const last = found[echoed - 1]
    const beforeInterrupt = run.length > 0 && run.length < ECHO_RUN && interruptWords.includes(spokenWords(found[echoed]?.[0] ?? "")[0] ?? "")
    if ((run.length < ECHO_RUN && !beforeInterrupt) || last === undefined) return heard
    return heard.slice(last.index + last[0].length).replace(/^[^\p{L}\p{N}]+/u, "")
  }
}
