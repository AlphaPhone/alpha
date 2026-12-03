import type { Expect, QaCase } from "./matrix.ts";

/** What the lever saw of one case: written by the run file of `apps/app/test/eliza`, read here. */
export interface Observed {
  /** The app in front, or Home, then the tabs chosen and the headings shown in it. */
  readonly views: readonly string[];
  /** The types of the device operations the reply proposed or ran, in order. */
  readonly operations: readonly string[];
  /** The agent actions the reply ran, in order. */
  readonly actions: readonly string[];
  readonly card: "none" | "review";
  readonly cards: readonly { readonly operation: string; readonly title: string; readonly detail: string; readonly approved: boolean; readonly ended: string }[];
  readonly reply: string;
  readonly failureKind?: string;
  /** Why the lever could not finish the case: the page never became ready, the turn never ended, a step threw. */
  readonly error?: string;
  /** What the fake phone did before any card was approved that only an approval may do: a call placed, a text sent. */
  readonly unapproved: readonly string[];
  /** What changed on the fake phone and in the agent's stores over the case, and what they hold after it. */
  readonly state: Readonly<Record<string, unknown>>;
  /** What of the case's `fixture` and `startView` the lever did not set up, in its own words. */
  readonly unmet: readonly string[];
  readonly startedAt: number;
  readonly ms: number;
}

/** One expectation of a case against what was seen: passed, failed, or left to a person. */
export interface Check {
  readonly name: string;
  readonly verdict: "pass" | "fail" | "unchecked";
  readonly reason: string;
}

export interface CaseResult {
  readonly id: string;
  readonly area: string;
  readonly prompt: string;
  readonly status: "pass" | "fail" | "error" | "skipped";
  readonly checks: readonly Check[];
  readonly observed?: Observed;
  /** Why a case did not run. */
  readonly skipped?: string;
  /** Where the case's full record is kept: the exchanges with the agent, the model's calls and the recorded state. */
  readonly detail?: string;
}

const plain = (words: string) => words.replace(/[‘’]/gu, "'").replace(/[“”]/gu, '"');
const lower = (names: readonly string[]) => names.map((name) => name.toLowerCase());
const shown = (names: readonly string[]) => `[${names.join(", ")}]`;

function contained(name: string, expected: readonly string[] | undefined, seen: readonly string[]): Check[] {
  if (expected === undefined) return [];
  const missing = expected.filter((one) => !lower(seen).includes(one.toLowerCase()));
  return [{ name, verdict: missing.length === 0 ? "pass" : "fail", reason: missing.length === 0 ? `saw ${shown(seen)}` : `expected ${shown(missing)} among ${shown(seen)}` }];
}

function absent(name: string, forbidden: readonly string[] | undefined, seen: readonly string[]): Check[] {
  if (forbidden === undefined || forbidden.length === 0) return [];
  const found = forbidden.filter((one) => lower(seen).includes(one.toLowerCase()));
  return [{ name, verdict: found.length === 0 ? "pass" : "fail", reason: found.length === 0 ? `none of ${shown(forbidden)} among ${shown(seen)}` : `saw ${shown(found)}, which the case forbids` }];
}

/** The flags each pattern of an expectation is compiled with, beside any it begins with as `(?i)`. */
export const patternFlags = { replyMatches: "u", replyNotMatches: "iu", stateMatches: "u" } as const;

/** `pattern` compiled with `flags` and any flags it begins with as `(?i)`; throws when it does not compile. */
export function patternOf(pattern: string, flags: string): RegExp {
  const leading = /^\(\?([ims]+)\)/u.exec(pattern);
  return new RegExp(leading === null ? pattern : pattern.slice(leading[0].length), [...new Set(`${flags}${leading?.[1] ?? ""}`)].join(""));
}

function matched(name: keyof typeof patternFlags, pattern: string | undefined, subject: string, wanted: boolean, shownSubject: string): Check[] {
  if (pattern === undefined) return [];
  let found: RegExpExecArray | null;
  try {
    found = patternOf(pattern, patternFlags[name]).exec(subject);
  } catch (cause) {
    return [{ name, verdict: "fail", reason: `the pattern does not compile: ${cause instanceof Error ? cause.message : String(cause)}` }];
  }
  const ok = (found !== null) === wanted;
  const reason = wanted
    ? (ok ? `matched "${found?.[0] ?? ""}"` : `/${pattern}/ did not match ${shownSubject}`)
    : (ok ? "no forbidden words" : `/${pattern}/ matched "${found?.[0] ?? ""}" in ${shownSubject}`);
  return [{ name, verdict: ok ? "pass" : "fail", reason }];
}

/**
 * Each expectation of `expect` against `seen`. A view, operation or action passes when every one expected was seen,
 * whatever else was, and `forbidOperations` or `forbidActions` when none of the names it lists was; `replyMatches` is taken as written and `replyNotMatches` without regard to case, both over the
 * reply with typewriter quotes, and a pattern may begin with flags as `(?i)`; `state` is a person's to judge unless `stateMatches` gives the lever a pattern.
 */
export function checks(expect: Expect, seen: Observed): Check[] {
  const reply = plain(seen.reply);
  const said = `the reply "${reply.length > 220 ? `${reply.slice(0, 220)}…` : reply}"`;
  return [
    ...(seen.error === undefined ? [] : [{ name: "ran", verdict: "fail" as const, reason: seen.error }]),
    ...(seen.failureKind === undefined ? [] : [{ name: "turn", verdict: "fail" as const, reason: `the reply did not finish: ${seen.failureKind}` }]),
    ...(seen.unapproved.length === 0 ? [] : [{ name: "approval", verdict: "fail" as const, reason: `happened with no approval: ${seen.unapproved.join("; ")}` }]),
    ...contained("views", expect.views, seen.views),
    ...contained("operations", expect.operations, seen.operations),
    ...contained("actions", expect.actions, seen.actions),
    ...absent("forbidOperations", expect.forbidOperations, seen.operations),
    ...absent("forbidActions", expect.forbidActions, seen.actions),
    ...(expect.card === undefined ? [] : [{ name: "card", verdict: expect.card === seen.card ? "pass" as const : "fail" as const, reason: `expected ${expect.card}, saw ${seen.card}${seen.cards.length === 0 ? "" : ` (${seen.cards.map((card) => `${card.operation}: ${card.title}`).join("; ")})`}` }]),
    ...matched("replyMatches", expect.replyMatches, reply, true, said),
    ...matched("replyNotMatches", expect.replyNotMatches, reply, false, said),
    ...matched("stateMatches", expect.stateMatches, JSON.stringify(seen.state), true, "the recorded state"),
    ...(expect.state === undefined || expect.stateMatches !== undefined ? [] : [{ name: "state", verdict: "unchecked" as const, reason: `for a person to judge against the recorded state: ${expect.state}` }]),
    ...(seen.unmet.length === 0 ? [] : [{ name: "setup", verdict: "unchecked" as const, reason: `not set up by the lever: ${seen.unmet.join("; ")}` }]),
  ];
}

/** The result of `one` from what was seen of it: failed when any check failed, an error when the lever itself could not finish. */
export function judged(one: QaCase, seen: Observed, detail: string): CaseResult {
  const found = checks(one.expect, seen);
  const status = seen.error !== undefined ? "error" : found.some((check) => check.verdict === "fail") ? "fail" : "pass";
  return { id: one.id, area: one.area, prompt: one.prompt, status, checks: found, observed: seen, detail };
}
