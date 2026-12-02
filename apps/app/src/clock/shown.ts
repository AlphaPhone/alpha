import type { Stopwatch } from "../../gen/app__clock__stopwatch.ts"
import { supersedes, type Stamp } from "../../gen/kit__merge.ts"

/** A stopwatch state as text in one field order, to tell whether it changed since it was last sent or taken, across restarts too. @throws {never} */
export function shownOf(state: Stopwatch): string {
  return JSON.stringify([state.status, state.startedAt, state.accumulatedMs, state.laps.map((lap) => [lap.number, lap.totalMs, lap.splitMs])])
}

/** Whether the agent's stopwatch stamp replaces the one this phone keeps. @throws {never} */
export function newerStamp(incoming: Stamp, kept: Stamp): boolean {
  return supersedes(incoming, kept)
}
