// spec/app/voice/index.md, "Only the owner's words interrupt Alpha, thinking or speaking; a sound without words, a voice far from the phone, or Alpha's own voice never does"

/** Floor in dBFS for silence or non-finite linear levels. */
export const LEVEL_FLOOR_DBFS = -120

/** Minimum near-field RMS-equivalent level in dBFS expected from the owner speaking to the phone. */
export const NEAR_FIELD_DBFS = -38

/** Minimum SNR margin in dB above the rolling ambient room noise floor to count as near-field over Alpha. */
export const LOUD_ROOM_SNR_MARGIN_DB = 8

const PEAK_TO_RMS_OFFSET_DB = 6
const AMBIENT_WINDOW_SIZE = 60
const AMBIENT_MIN_SAMPLES = 4
const AMBIENT_PERCENTILE = 0.2
const RECENT_PREROLL_SAMPLES = 6
const UTTERANCE_MAX_SAMPLES = 120
const UTTERANCE_PERCENTILE = 0.9

/** Convert a normalized linear peak amplitude (`0..1`) to RMS-equivalent dBFS. @throws {never} */
export function peakToDbfs(peak: number): number {
  if (!Number.isFinite(peak) || peak <= 0) return LEVEL_FLOOR_DBFS
  const clamped = Math.min(1, peak)
  return Math.max(LEVEL_FLOOR_DBFS, Math.round((20 * Math.log10(clamped) - PEAK_TO_RMS_OFFSET_DB) * 2) / 2)
}

function percentile(values: readonly number[], fraction: number): number {
  const sorted = [...values].sort((a, b) => a - b)
  return sorted[Math.max(0, Math.min(sorted.length - 1, Math.ceil(sorted.length * fraction) - 1))] ?? LEVEL_FLOOR_DBFS
}

/**
 * Tracks live microphone loudness in dBFS and a rolling ambient noise floor so distant voices and loud-room
 * background chatter stay below `NEAR_FIELD_DBFS` after ambient adjustment.
 */
export class VoiceLevelTracker {
  #ambient: number[] = []
  #recent: number[] = []
  #utterance: number[] = []
  #inUtterance = false

  /** Observe one normalized linear peak (`0..1`) from the microphone. @throws {never} */
  observe(peak: number, alphaSpeaking: boolean): void {
    const db = peakToDbfs(peak)
    this.#recent.push(db)
    if (this.#recent.length > RECENT_PREROLL_SAMPLES) this.#recent.shift()
    if (this.#inUtterance) {
      this.#utterance.push(db)
      if (this.#utterance.length > UTTERANCE_MAX_SAMPLES) this.#utterance.shift()
    }
    if (!alphaSpeaking) {
      this.#ambient.push(db)
      if (this.#ambient.length > AMBIENT_WINDOW_SIZE) this.#ambient.shift()
    }
  }

  /** Begin tracking the loudness of a new spoken utterance, seeding with recent pre-roll frames. @throws {never} */
  startUtterance(): void {
    this.#inUtterance = true
    this.#utterance = [...this.#recent]
  }

  /** Finish the current utterance window while keeping the rolling ambient noise floor. @throws {never} */
  endUtterance(): void {
    this.#inUtterance = false
    this.#utterance = []
  }

  /** Reset all state when a Talk session shuts down. @throws {never} */
  clear(): void {
    this.#ambient = []
    this.#recent = []
    this.#utterance = []
    this.#inUtterance = false
  }

  /** Rolling ambient noise floor in dBFS once enough baseline frames have been observed. */
  get noiseFloorDbfs(): number | undefined {
    if (this.#ambient.length < AMBIENT_MIN_SAMPLES) return undefined
    return percentile(this.#ambient, AMBIENT_PERCENTILE)
  }

  /** 90th-percentile loudness in dBFS of the current utterance, or undefined when no level frames arrived. */
  get utteranceDbfs(): number | undefined {
    const sample = this.#utterance.length > 0 ? this.#utterance : this.#recent
    if (sample.length === 0) return undefined
    return percentile(sample, UTTERANCE_PERCENTILE)
  }

  /** Effective near-field threshold in dBFS, adapting upward in loud rooms by `LOUD_ROOM_SNR_MARGIN_DB`. @throws {never} */
  thresholdDbfs(): number {
    const floor = this.noiseFloorDbfs
    return floor === undefined ? NEAR_FIELD_DBFS : Math.max(NEAR_FIELD_DBFS, floor + LOUD_ROOM_SNR_MARGIN_DB)
  }

  /**
   * Shift a measured level in dBFS (or the current utterance level when omitted) down by any excess loud-room
   * threshold above `NEAR_FIELD_DBFS`, so callers comparing against `nearFieldDb` enforce `LOUD_ROOM_SNR_MARGIN_DB`.
   * Returns `undefined` when no loudness measurement is available. @throws {never}
   */
  adjustLevelDb(measuredDb: number | undefined): number | undefined {
    const base = measuredDb !== undefined && Number.isFinite(measuredDb) ? measuredDb : this.utteranceDbfs
    if (base === undefined || !Number.isFinite(base)) return undefined
    const excess = Math.max(0, this.thresholdDbfs() - NEAR_FIELD_DBFS)
    return Math.max(LEVEL_FLOOR_DBFS, Math.round((base - excess) * 2) / 2)
  }

  /** Ambient-adjusted loudness in dBFS of the current utterance, or `undefined` when no level frames arrived. @throws {never} */
  effectiveLevelDb(): number | undefined {
    return this.adjustLevelDb(undefined)
  }
}
