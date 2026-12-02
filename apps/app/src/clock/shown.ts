/** A stopwatch state as text, to tell whether it changed since it was last sent or taken. @throws {never} */
export function shownOf(state: object): string {
  return JSON.stringify(state)
}
