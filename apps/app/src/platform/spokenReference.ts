// spec/app/voice/index.md, "The owner speaking over Alpha interrupts it and starts the next turn, but Alpha's own voice never does"

/** Speech that starts this long after Alpha's last audio ended is the owner's, whatever it says: a room's echo of the speaker has died away by then. */
export const ECHO_TAIL_MS = 600

/** Heard words are Alpha's echo when at least this share of them are Alpha's own words, in the order Alpha said them. */
export const ECHO_SHARE = 0.6

/** Heard words are Alpha's echo only when at least this many of them, or all of fewer, run on exactly as Alpha said them: common words scattered through a reply are no echo. */
export const ECHO_RUN = 3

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

/** Whether `heard` appears as consecutive words inside `said`. @throws {never} */
function containsPhrase(heard: ReadonlyArray<string>, said: ReadonlyArray<string>): boolean {
  if (heard.length === 0 || heard.length > said.length) return false
  for (let i = 0; i <= said.length - heard.length; i++) {
    let match = true
    for (let j = 0; j < heard.length; j++) {
      if (said[i + j] !== heard[j]) {
        match = false
        break
      }
    }
    if (match) return true
  }
  return false
}

/** How many of `heard`, in order, are found in order within `said`. @throws {never} */
function inOrder(heard: ReadonlyArray<string>, said: ReadonlyArray<string>): number {
  let row = new Array<number>(said.length + 1).fill(0)
  for (const word of heard) {
    const next = new Array<number>(said.length + 1).fill(0)
    for (let j = 1; j <= said.length; j++) {
      next[j] = said[j - 1] === word ? row[j - 1] + 1 : Math.max(row[j], next[j - 1])
    }
    row = next
  }
  return row[said.length]
}

/** The longest run of `heard` found word for word within `said`. @throws {never} */
function longestRun(heard: ReadonlyArray<string>, said: ReadonlyArray<string>): number {
  let best = 0
  let row = new Array<number>(said.length + 1).fill(0)
  for (const word of heard) {
    const next = new Array<number>(said.length + 1).fill(0)
    for (let j = 1; j <= said.length; j++) {
      if (said[j - 1] !== word) continue
      next[j] = row[j - 1] + 1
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

  /** Alpha says `text` on a player that does not report its end, from `at` for about `lastsMs`. @throws {never} */
  spoken(text: string, at: number, lastsMs: number): void {
    this.#current = [...this.#current, ...spokenWords(text)].slice(-REFERENCE_WORDS)
    this.#quietAt = Math.max(this.#quietAt, at) + lastsMs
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

  /** Whether `heard` is mostly Alpha's own words, in the order Alpha said them, with a run of them word for word; one word is Alpha's only as a word of what it says now while still being heard, or as all it said once heard, and two only as words Alpha said together. @throws {never} */
  echoes(heard: string, partial = false): boolean {
    const words = spokenWords(heard).slice(0, HEARD_WORDS)
    if (words.length === 0) return false
    if (words.length === 1) {
      if (partial) return containsPhrase(words, this.#current)
      return this.#current.length === 1 && this.#current[0] === words[0]
    }
    if (words.length === 2) return containsPhrase(words, this.#current) || containsPhrase(words, this.#previous)
    const said = [...this.#previous, ...this.#current]
    return longestRun(words, said) >= ECHO_RUN && inOrder(words, said) >= Math.ceil(words.length * ECHO_SHARE)
  }
}
