import { supersedes, type Stamp } from "../../gen/kit__merge.ts"

/** A stopwatch state as text, to tell whether it changed since it was last sent or taken. @throws {never} */
export function shownOf(state: object): string {
  return JSON.stringify(state)
}

/** Whether the agent's stopwatch stamp replaces the one this phone keeps. @throws {never} */
export function newerStamp(incoming: Stamp, kept: Stamp): boolean {
  return supersedes(incoming, kept)
}
