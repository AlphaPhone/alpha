// spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"

/** A Cloud streaming turn is sent this long after the relay's final words, unless speech starts again or Send flushes it first. */
export const CLOUD_TURN_GAP_MS = 250;

/** Shorter automatic turn gap used on unified low-latency voice streams when the owner does not tap Send. */
export const UNIFIED_TURN_GAP_MS = 150;

export interface TurnClock {
  readonly set: (run: () => void, ms: number) => unknown;
  readonly clear: (handle: unknown) => void;
}

/**
 * One utterance over the Cloud relay, joined from its finals as v119's voice session joined its segments
 * (45f6bed30 .eliza/client-features/packages/voice/src/voice-assistant-session.ts:15-16): each final starts the
 * gap again, speech before it ends keeps the utterance open, and the gap or an explicit Send sends the joined words once.
 */
export class TurnGap {
  #held = "";
  #timer: unknown;
  #done = false;
  #speaking = false;
  #closed = false;
  #flushed = false;
  #keepBuffered = false;

  /** @throws {never} */
  constructor(
    private readonly finish: (text: string) => void,
    private readonly clock: TurnClock,
    private readonly gapMs: number = CLOUD_TURN_GAP_MS,
  ) {}

  /** The words of this utterance not yet sent. */
  get held(): string {
    return this.#held;
  }

  /** Whether speech is currently in progress awaiting its final transcript. */
  get speaking(): boolean {
    return !this.#done && this.#speaking;
  }

  /** Whether this utterance still has words to send: words held for the gap, or speech whose final has not come yet. */
  get waiting(): boolean {
    return !this.#done && (this.#held !== "" || this.#speaking);
  }

  /** Speech started again: the turn is not sent at the gap, and the utterance continues. @throws {never} */
  speechStarted(): void {
    if (this.#done) return;
    this.#speaking = true;
    this.#flushed = false;
    this.#stopTimer();
  }

  /** A final joins the utterance and restarts the gap (or sends at once when `immediate` is true), or reports an empty utterance when it holds no words. @throws {never} */
  segment(text: string | null, immediate = false): void {
    if (this.#done) return;
    this.#speaking = false;
    this.#flushed = false;
    const words = text?.trim() ?? "";
    if (words !== "") this.#held = this.#held === "" ? words : `${this.#held} ${words}`;
    this.#stopTimer();
    if (this.#held === "") {
      if (this.#closed) {
        if (this.#keepBuffered) this.cancel();
        else this.#end("");
      } else {
        this.finish("");
      }
      return;
    }
    if (immediate || this.gapMs <= 0) {
      this.#sendHeld();
      return;
    }
    this.#timer = this.clock.set(() => {
      this.#timer = undefined;
      this.#sendHeld();
    }, this.gapMs);
  }

  /** Immediately flush any held words with zero gap wait (for explicit Send), returning the flushed words or empty string. @throws {never} */
  flushNow(): string {
    if (this.#done) return "";
    this.#stopTimer();
    if (this.#held === "") {
      if (this.#closed) {
        if (this.#keepBuffered) this.cancel();
        else this.#end("");
      }
      return "";
    }
    const text = this.#held;
    this.#held = "";
    this.#speaking = false;
    this.#flushed = true;
    if (this.#closed) this.#done = true;
    this.finish(text);
    return text;
  }

  /** Send what is held once the gap has passed. @throws {never} */
  #sendHeld(): void {
    this.#stopTimer();
    if (this.#done || this.#held === "") return;
    const text = this.#held;
    this.#held = "";
    this.finish(text);
  }

  /** Keep held words and let the relay finish buffered audio even if no transcript has arrived. @throws {never} */
  close(hasBufferedAudio = false): void {
    if (this.#done) return;
    this.#closed = true;
    if (hasBufferedAudio) this.#keepBuffered = true;
    if (this.#flushed && !this.waiting) {
      this.#done = true;
      return;
    }
    if (!this.waiting) {
      if (this.#keepBuffered) this.cancel();
      else this.#end("");
    }
  }

  #end(text: string): void {
    this.#stopTimer();
    this.#held = "";
    this.#speaking = false;
    this.#done = true;
    this.finish(text);
  }

  /** Clear any held words, pending gap timer, and closing flags without retiring the gap so subsequent turns on an open duplex mic still fire. @throws {never} */
  reset(): void {
    this.#stopTimer();
    this.#held = "";
    this.#speaking = false;
    this.#flushed = false;
    this.#keepBuffered = false;
    this.#closed = false;
    this.#done = false;
  }

  /** Drop what is held and send nothing more. @throws {never} */
  cancel(): void {
    this.#stopTimer();
    this.#held = "";
    this.#speaking = false;
    this.#done = true;
  }

  /** The words heard so far for the preview: what is held, then the speech in progress. @throws {never} */
  joined(interim: string): string {
    const now = interim.trim();
    if (this.#held === "") return interim;
    return now === "" ? this.#held : `${this.#held} ${now}`;
  }

  #stopTimer(): void {
    if (this.#timer === undefined) return;
    this.clock.clear(this.#timer);
    this.#timer = undefined;
  }
}
